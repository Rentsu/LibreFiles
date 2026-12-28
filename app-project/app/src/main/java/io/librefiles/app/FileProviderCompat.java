package io.librefiles.app;

import android.content.Context;

import java.io.File;

/** Indirection so callers use one provider URI builder. */
public final class FileProviderCompat {
    public static android.net.Uri uriFor(Context c, File f) {
        return LibreFilesProvider.uriFor(f.getAbsolutePath());
    }

    private FileProviderCompat() {
    }
}
