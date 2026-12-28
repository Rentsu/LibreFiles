package io.librefiles.app.engine;

/** One row of {@link NativeEngine#listArchive}. Fields mirror lf-core ArchiveEntry. */
public final class ArchiveEntry {
    public final String name;
    public final boolean isDir;
    public final long size;
    public final long compressedSize;
    public final long mtimeMs;
    public final boolean encrypted;
    public final boolean isSymlink;
    public boolean selected;

    public ArchiveEntry(String name, boolean isDir, long size, long compressedSize, long mtimeMs,
            boolean encrypted, boolean isSymlink, boolean unused) {
        this.name = name;
        this.isDir = isDir;
        this.size = size;
        this.compressedSize = compressedSize;
        this.mtimeMs = mtimeMs;
        this.encrypted = encrypted;
        this.isSymlink = isSymlink;
    }
}
