package io.librefiles.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Framework ContentProvider that exposes single files to other apps for
 * ACTION_VIEW / ACTION_SEND (replaces the androidx FileProvider, which we do
 * not use). Only explicitly granted URIs can be opened by other apps.
 * The provider never accepts writes or deletes.
 */
public class LibreFilesProvider extends ContentProvider {

    public static final String AUTHORITY = "io.librefiles.app.files";

    public static Uri uriFor(String path) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(path)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private static File resolve(Uri uri) throws FileNotFoundException {
        String path = uri.getLastPathSegment();
        if (TextUtils.isEmpty(path)) {
            throw new FileNotFoundException("empty path");
        }
        File f = new File(path);
        File canonical;
        try {
            canonical = f.getCanonicalFile();
        } catch (IOException e) {
            throw new FileNotFoundException("bad path: " + path);
        }
        // Guard: serve real files only, never directories or special paths.
        if (!canonical.isFile() || !canonical.canRead()) {
            throw new FileNotFoundException("not a readable file: " + path);
        }
        return canonical;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("Read-only provider");
        }
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        try {
            return Util.mimeFor(resolve(uri).getName()) != null
                    ? Util.mimeFor(resolve(uri).getName())
                    : "application/octet-stream";
        } catch (FileNotFoundException e) {
            return "application/octet-stream";
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        return null; // metadata queries are not needed for VIEW/SEND
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
