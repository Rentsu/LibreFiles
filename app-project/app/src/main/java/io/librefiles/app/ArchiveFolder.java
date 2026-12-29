package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A read-only listing. Virtual locations never become filesystem paths. */
final class ArchiveFolder {
    private static final String PREFIX = "archive://";
    private final String file;
    private final long modified;
    private final long size;
    private final ArchiveEntry[] entries;
    final String format;

    ArchiveFolder(File source, ArchiveEntry[] entries) {
        file = source.getAbsolutePath();
        modified = source.lastModified();
        size = source.length();
        this.entries = entries;
        String label = "Archive";
        if (source.isFile()) {
            try {
                label = FileFormat.inspect(source, null).label;
            } catch (java.io.IOException ignored) {
            }
        }
        format = label;
    }

    boolean isCurrent(File source) {
        return file.equals(source.getAbsolutePath()) && source.isFile()
                && modified == source.lastModified() && size == source.length();
    }

    static boolean supports(String extension) {
        switch (extension) {
            case "zip": case "jar": case "7z": case "tar": case "tgz": case "gz":
                return true;
            default:
                return false;
        }
    }

    static String root(String path) {
        return PREFIX + path.replace("%", "%25").replace("!", "%21") + "!/";
    }

    static boolean isLocation(String path) {
        return path != null && path.startsWith(PREFIX) && path.indexOf("!/") > PREFIX.length();
    }

    static String filePath(String location) {
        return location.substring(PREFIX.length(), location.indexOf("!/"))
                .replace("%21", "!").replace("%25", "%");
    }

    /** Mirror the containing folder, never a virtual entry, into a transfer destination. */
    static String syncPath(String location) {
        if (isLocation(location)) {
            String file = filePath(location);
            return PaneTransfer.isLocal(file) ? new File(file).getParent() : null;
        }
        return PaneTransfer.isLocal(location) ? location : null;
    }

    static String inside(String location) {
        return location.substring(location.indexOf("!/") + 2);
    }

    static String displayPath(String location) {
        return filePath(location) + "!/" + inside(location);
    }

    static String parent(String location) {
        String child = inside(location);
        if (child.isEmpty()) {
            return new File(filePath(location)).getParent();
        }
        int last = child.lastIndexOf('/');
        return last < 0 ? root(filePath(location))
                : location.substring(0, location.length() - child.length() + last);
    }

    /** Reject absolute paths, traversal, and names ambiguous on different platforms. */
    static String safeName(String name) {
        if (name == null || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            return null;
        }
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        if (name.endsWith("/")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || name.startsWith("/") || name.endsWith("/")
                || name.contains("//") || (name.length() >= 2 && name.charAt(1) == ':')) {
            return null;
        }
        for (String part : name.split("/")) {
            if (part.equals(".") || part.equals("..")) {
                return null;
            }
        }
        return name;
    }

    static boolean matches(ArchiveEntry entry, String selected) {
        String name = safeName(entry.name);
        return !entry.isSymlink && name != null
                && (name.equals(selected) || name.startsWith(selected + "/"));
    }

    List<FileEntry> children(String location, boolean showHidden, int key, boolean reverse) {
        String directory = inside(location);
        String prefix = directory.isEmpty() ? "" : directory + "/";
        String base = root(file) + prefix;
        Map<String, FileEntry> rows = new LinkedHashMap<>();
        for (ArchiveEntry entry : entries) {
            if (entry == null || entry.isSymlink) {
                continue;
            }
            String name = safeName(entry.name);
            if (name == null || !name.startsWith(prefix) || name.length() == prefix.length()) {
                continue;
            }
            int slash = name.indexOf('/', prefix.length());
            boolean implicit = slash >= 0;
            String label = name.substring(prefix.length(), implicit ? slash : name.length());
            boolean hidden = label.startsWith(".");
            if (hidden && !showHidden) {
                continue;
            }
            boolean folder = implicit || entry.isDir;
            FileEntry previous = rows.get(label);
            if (previous != null && (!folder || (implicit && previous.isDir))) {
                continue;
            }
            rows.put(label, new FileEntry(label, base + label, folder, folder ? 0 : entry.size,
                    implicit ? 0 : entry.mtimeMs, hidden, false, 0));
        }
        List<FileEntry> result = new ArrayList<>(rows.values());
        SortOrder.sortDocuments(result, key, reverse);
        return result;
    }
}
