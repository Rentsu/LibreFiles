package io.librefiles.app.engine;

/** One row of {@link NativeEngine#listDir}. Fields mirror lf-core FileEntry. */
public final class FileEntry {
    public final String name;
    public final String path;
    public final boolean isDir;
    public final long size;
    public final long mtimeMs;
    public final boolean hidden;
    public final boolean isSymlink;
    public final int mode;

    public FileEntry(String name, String path, boolean isDir, long size, long mtimeMs,
            boolean hidden, boolean isSymlink, int mode) {
        this.name = name;
        this.path = path;
        this.isDir = isDir;
        this.size = size;
        this.mtimeMs = mtimeMs;
        this.hidden = hidden;
        this.isSymlink = isSymlink;
        this.mode = mode;
    }

    /** Lowercase extension without dot, or "" when none. */
    public String ext() {
        int i = name.lastIndexOf('.');
        if (i <= 0 || i == name.length() - 1) {
            return "";
        }
        return name.substring(i + 1).toLowerCase(java.util.Locale.ROOT);
    }
}
