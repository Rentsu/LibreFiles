package io.librefiles.app.engine;

/**
 * Bridge to the Rust engine (lf-jni). Every method maps 1:1 to a native in
 * engine/lf-jni/src/{natives,natives_rest}.rs. See that crate for semantics:
 * cancellation returns documented sentinels; other failures throw IOException.
 */
public final class NativeEngine {
    static {
        System.loadLibrary("librefiles");
    }

    public interface ProgressListener {
        void onProgress(long filesDone, long filesTotal, long bytesDone, long bytesTotal, String currentItem);
    }

    public interface ConflictListener {
        int onConflict(String src, String dst);
    }

    public interface PasswordListener {
        String onPassword(String archivePath);
    }

    public interface SearchListener {
        boolean onResult(String path, boolean isDir, long size, long mtime);
    }

    public interface HashListener {
        void onHashed(String path, String hex);

        void onError(String path, String message);
    }

    public static final int CONFLICT_SKIP = 0;
    public static final int CONFLICT_REPLACE = 1;
    public static final int CONFLICT_KEEP_BOTH = 2;
    public static final int CONFLICT_CANCEL = 3;
    public static final int CONFLICT_SKIP_ALL = 4;
    public static final int CONFLICT_REPLACE_ALL = 5;
    public static final int CONFLICT_KEEP_BOTH_ALL = 6;

    public static native String engineVersion();

    public static native long createCancelToken();

    public static native void cancelToken(long handle);

    public static native void destroyToken(long handle);

    public static native FileEntry[] listDir(String path, boolean showHidden, int sortKey,
            boolean reverse, boolean dirsFirst, String filter);

    public static final int TRANSFER_CANCELLED = -2;
    public static final int TRANSFER_SKIPPED = -3;

    /** Returns the file count, a negative status, or throws on an I/O failure. */
    public static native int copyFiles(String[] srcs, String destDir, boolean move, boolean verify,
            long cancelToken, ProgressListener l, ConflictListener c);

    public static native int deleteFiles(String[] paths, long cancelToken, ProgressListener l);

    public static native boolean mkdirs(String path, long cancelToken);

    public static native boolean rename(String src, String dst, boolean replace, long cancelToken);

    public static native int searchFiles(String root, String query, int mode, boolean includeHidden,
            int maxResults, long cancelToken, SearchListener l);

    public static native String hashFile(String path, String algo, long cancelToken);

    public static native int hashFiles(String[] paths, String algo, long cancelToken, HashListener l);

    public static native String hashStreamFd(int fd, String algo, long cancelToken);

    public static native long copyFdToFile(int fd, String destPath, boolean verify,
            long cancelToken, ProgressListener l);

    public static native long copyPathToFd(String src, int fd, long cancelToken, ProgressListener l);

    public static native ArchiveEntry[] listArchive(String path, PasswordListener p);

    public static native int[] extractArchive(String path, String destDir, String[] only,
            long cancelToken, ProgressListener l, ConflictListener c, PasswordListener p);

    public static native int[] createZip(String[] srcs, String dest, int level, String password,
            long cancelToken, ProgressListener l, ConflictListener c);

    public static native int[] createTarGz(String[] srcs, String dest, int level, String password,
            long cancelToken, ProgressListener l, ConflictListener c);

    public static native int[] create7z(String[] srcs, String dest, int level, String password,
            long cancelToken, ProgressListener l, ConflictListener c);

    public static native int[] verifyArchive(String path, String password);

    public static native Object[] analyzeStorage(String root, long cancelToken, ProgressListener l);

    public static native Object[] findDuplicates(String[] roots, long cancelToken, ProgressListener l);

    public static native byte[] readHexPage(String path, long offset, int len, long cancelToken);

    public static native long writeHexBytes(String path, long offset, byte[] data,
            boolean makeBackup, long cancelToken);

    public static native byte[] hexSearch(String path, byte[] pattern, int max, long cancelToken);

    public static native String detectEncoding(String path);

    public static native long openText(String path, long cancelToken);

    public static native Object[] textInfo(long handle);

    public static native String readText(long handle);

    public static native void setText(long handle, String content);

    public static native void saveText(long handle, String encoding, String newline, boolean keepBom,
            boolean keepBackup, long cancelToken);

    public static native void closeText(long handle);

    public static native Object[] readTextPage(String path, String encoding, long offset,
            int maxBytes, long cancelToken);

    public static native Object[][] renamePreview(String dir, String[] names, String find,
            String replace, boolean caseSensitive, String prefix, String suffix,
            String renumberPattern, int renumberStart, int renumberStep, int renumberWidth,
            String newExtension, boolean lowercase, boolean uppercase, int insertPos,
            String insertText);

    public static native Object[] renameApply(String[] oldPaths, String[] newPaths,
            long cancelToken, ProgressListener l);

    public static native Object[] apkInspect(String apkPath);

    private NativeEngine() {
    }
}
