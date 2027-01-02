package io.librefiles.app;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Internal-storage staging, with the restore destination stored only in app-private storage. */
final class TrashStore {
    private final Path root;
    private final Path bin;
    private final Path index;

    static final class Item {
        final String id;
        final Path original;
        final long time;

        private Item(String id, Path original, long time) {
            this.id = id;
            this.original = original;
            this.time = time;
        }
    }

    TrashStore(File storage, File privateFiles) {
        root = storage.toPath().toAbsolutePath().normalize();
        bin = root.resolve(".trash").resolve("LibreFiles");
        index = privateFiles.toPath().toAbsolutePath().resolve("trash-index");
    }

    private static boolean exists(Path file) {
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS);
    }

    private static void directory(Path path) throws IOException {
        if (!exists(path)) Files.createDirectory(path);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || !path.toFile().equals(path.toFile().getCanonicalFile())) {
            throw new IOException("Unsafe trash directory.");
        }
    }

    Path original(String name) throws IOException {
        Path path = FileSafety.checked(new File(name)).toPath();
        if (!path.startsWith(root) || path.equals(root) || path.startsWith(root.resolve(".trash"))
                || FileSafety.sidecar(path.getFileName().toString())) {
            throw new IOException("The Recycle Bin only supports ordinary files and folders on internal storage.");
        }
        return path;
    }

    private Path slot(String id) throws IOException {
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IOException("Invalid trash ID.");
        }
        return bin.resolve(id);
    }

    private Set<Path> sources(List<String> paths, SafeArchive.Progress progress) throws IOException {
        Set<Path> sources = new HashSet<>();
        for (String name : paths) {
            progress.check();
            Path path = original(name);
            if (!sources.add(path)) throw new IOException("Repeated file.");
        }
        for (Path path : sources) {
            for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
                if (sources.contains(parent)) throw new IOException("Select only the parent folder.");
            }
        }
        return sources;
    }

    DeletePlan inspect(List<String> paths, SafeArchive.Progress progress) throws IOException {
        sources(paths, progress);
        return DeletePlan.inspect(paths, progress);
    }

    synchronized int stage(List<String> paths, SafeArchive.Progress progress) throws IOException {
        Set<Path> sources = sources(paths, progress);
        for (Path path : sources) {
            progress.check();
            FileSafety.tree(path.toFile(), 0);
        }
        return moveToBin(sources, progress);
    }

    synchronized int stage(DeletePlan plan, SafeArchive.Progress progress) throws IOException {
        Set<Path> sources = sources(plan.paths, progress);
        plan.verify(progress);
        return moveToBin(sources, progress);
    }

    private int moveToBin(Set<Path> sources, SafeArchive.Progress progress) throws IOException {
        directory(index);
        directory(bin.getParent());
        directory(bin);
        int count = 0;
        for (Path source : sources) {
            progress.check();
            String id = UUID.randomUUID().toString();
            Path location = Files.createDirectory(slot(id));
            Path record = index.resolve(id);
            Path temp = Files.createTempFile(index, "pending-", ".tmp");
            try {
                try (FileOutputStream stream = new FileOutputStream(temp.toFile());
                        DataOutputStream out = new DataOutputStream(stream)) {
                    out.writeUTF(source.toString());
                    out.writeLong(System.currentTimeMillis());
                    out.flush();
                    stream.getFD().sync();
                }
                Files.move(temp, record, StandardCopyOption.ATOMIC_MOVE);
                progress.check();
                Files.move(source, location.resolve("item"), StandardCopyOption.ATOMIC_MOVE);
                count++;
            } catch (IOException e) {
                Files.deleteIfExists(temp);
                if (!exists(location.resolve("item"))) {
                    Files.deleteIfExists(record);
                    Files.deleteIfExists(location);
                }
                throw e;
            }
        }
        return count;
    }

    private Item read(String id) throws IOException {
        Path payload = slot(id).resolve("item");
        Path record = index.resolve(id);
        if (!Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)
                || !exists(payload) || !payload.toFile().equals(payload.toFile().getCanonicalFile())) {
            throw new IOException("Trash item unavailable.");
        }
        try (DataInputStream in = new DataInputStream(new FileInputStream(record.toFile()))) {
            Path path = original(in.readUTF());
            long time = in.readLong();
            if (time <= 0 || in.read() != -1) throw new IOException("Invalid trash record.");
            return new Item(id, path, time);
        }
    }

    synchronized List<Item> list() throws IOException {
        List<Item> items = new ArrayList<>();
        if (!exists(index)) return items;
        if (!Files.isDirectory(index, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid index.");
        try (DirectoryStream<Path> records = Files.newDirectoryStream(index)) {
            for (Path file : records) {
                String id = file.getFileName().toString();
                if (id.startsWith("pending-")) continue;
                if (exists(slot(id).resolve("item"))) items.add(read(id));
            }
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Long.compare(b.time, a.time);
            }
        });
        return items;
    }

    private static void inspect(Path path, int depth, boolean remove, SafeArchive.Progress progress)
            throws IOException {
        progress.check();
        String name = path.getFileName().toString();
        if (depth > 64 || Files.isSymbolicLink(path) || "Android".equalsIgnoreCase(name)
                || FileSafety.sidecar(name) || ".trash".equalsIgnoreCase(name)) {
            throw new IOException("Blocked or unsafe trash entry.");
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) inspect(child, depth + 1, remove, progress);
            }
        } else if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Unsupported trash entry.");
        }
        if (remove) Files.delete(path);
    }

    synchronized void restore(Item item, SafeArchive.Progress progress) throws IOException {
        Item record = read(item.id);
        if (exists(record.original)) throw new IOException("Original name is in use. Nothing was overwritten.");
        FileSafety.forWrite(record.original.toFile());
        Path payload = slot(record.id).resolve("item");
        inspect(payload, 0, false, progress);
        progress.check();
        Files.move(payload, record.original);
        finish(record.id);
    }

    private void finish(String id) throws IOException {
        Files.deleteIfExists(index.resolve(id));
        Files.deleteIfExists(slot(id));
    }

    synchronized void purge(List<Item> items, SafeArchive.Progress progress) throws IOException {
        for (Item item : items) {
            Item record = read(item.id);
            Path payload = slot(record.id).resolve("item");
            inspect(payload, 0, false, progress);
            inspect(payload, 0, true, progress);
            finish(record.id);
        }
    }

    synchronized List<Item> clean(int days, long now, SafeArchive.Progress progress) throws IOException {
        List<Item> items = list();
        if (days == 0) return items;
        if (days != 7 && days != 30 && days != 90) throw new IOException("Invalid retention setting.");
        List<Item> expired = new ArrayList<>();
        for (Item item : items) {
            if (now - item.time >= days * 86400000L) expired.add(item);
        }
        purge(expired, progress);
        items.removeAll(expired);
        return items;
    }
}
