package io.librefiles.app;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.content.Intent;
import java.io.File;
import android.widget.Toast;

/**
 * SAF (Storage Access Framework) access layer. Content URIs are NEVER passed
 * to the Rust engine as paths — files are enumerated here and streamed through
 * ParcelFileDescriptor fds into the fd-based engine natives.
 *
 * A SAF location is encoded as: saf://<treeUriToken>/<docId> where the tree
 * URIs are persisted with takePersistableUriPermission.
 */
public final class SafAccess {
    private static final Map<String, Uri> TREES = new HashMap<>();

    public static void registerTree(Context c, Uri treeUri) {
        int flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            c.getContentResolver().takePersistableUriPermission(treeUri, flags);
        } catch (SecurityException ignored) {
            // Grant may already be released; the tree will fail on use and the
            // user can re-add it.
        }
        TREES.put(tokenFor(treeUri), treeUri);
        prefs(c).edit().putString("saf_tree_" + tokenFor(treeUri), treeUri.toString()).apply();
    }

    public static String tokenFor(Uri treeUri) {
        return Integer.toHexString(treeUri.hashCode());
    }

    /** Restore persisted trees on startup. Returns display names + tokens. */
    public static List<String> restoreTrees(Context c) {
        List<String> out = new ArrayList<>();
        Map<String, ?> all = prefs(c).getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (e.getKey().startsWith("saf_tree_")) {
                try {
                    Uri uri = Uri.parse(String.valueOf(e.getValue()));
                    String token = e.getKey().substring("saf_tree_".length());
                    TREES.put(token, uri);
                    out.add(token);
                } catch (RuntimeException ignored) {
                }
            }
        }
        return out;
    }

    /** Human label for a tree token (last path segment of the tree Uri). */
    public static String displayName(Context c, String token) {
        Uri uri = TREES.get(token);
        if (uri == null) {
            return token;
        }
        try {
            String docId = DocumentsContract.getTreeDocumentId(uri);
            return decodeLabel(docId);
        } catch (Exception e) {
            return token;
        }
    }

    private static String decodeLabel(String docId) {
        if (docId == null) {
            return "storage";
        }
        int i = docId.lastIndexOf(':');
        String tail = i >= 0 ? docId.substring(i + 1) : docId;
        if (tail.isEmpty()) {
            i = docId.lastIndexOf('/');
            tail = i >= 0 ? docId.substring(i + 1) : docId;
        }
        return tail.isEmpty() ? "storage" : tail;
    }

    public static Uri tree(String token) {
        return TREES.get(token);
    }

    /** An added tree without a child ID refers to its granted root document. */
    private static Uri directoryUri(String location) throws FileNotFoundException {
        Uri grant = tree(tokenOf(location));
        if (grant == null) {
            throw new FileNotFoundException("Missing folder grant");
        }
        String id = docIdOf(location);
        if (id.isEmpty()) {
            id = DocumentsContract.getTreeDocumentId(grant);
        }
        return DocumentsContract.buildDocumentUriUsingTree(grant, id);
    }

    /** Child documents of a SAF directory, encoded as saf://token/docId. */
    public static List<SafEntry> listChildren(Context c, String location) throws FileNotFoundException {
        String token = tokenOf(location);
        String docId = docIdOf(location);
        Uri treeUri = TREES.get(token);
        if (treeUri == null) {
            throw new FileNotFoundException("SAF tree not registered: " + token);
        }
        Uri childrenUri;
        if (docId.isEmpty()) {
            docId = DocumentsContract.getTreeDocumentId(treeUri);
        }
        childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        ContentResolver cr = c.getContentResolver();
        List<SafEntry> out = new ArrayList<>();
        android.database.Cursor cursor = cr.query(childrenUri, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        }, null, null, null);
        if (cursor == null) {
            throw new FileNotFoundException("provider returned no cursor");
        }
        try {
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                long size = cursor.isNull(3) ? 0 : cursor.getLong(3);
                long mtime = cursor.isNull(4) ? 0 : cursor.getLong(4);
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                out.add(new SafEntry("saf://" + token + "/" + id, name, isDir, size, mtime));
            }
        } finally {
            cursor.close();
        }
        return out;
    }

    /** Open a document read-only; caller owns the descriptor. */
    public static ParcelFileDescriptor openRead(Context c, String location) throws FileNotFoundException {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree(tokenOf(location)), docIdOf(location));
        return c.getContentResolver().openFileDescriptor(doc, "r");
    }

    /** Open a document writable (creates via provider when missing). */
    public static ParcelFileDescriptor openWrite(Context c, String location) throws FileNotFoundException {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree(tokenOf(location)), docIdOf(location));
        String mode = exists(c, location) ? "rw" : "rwt";
        return c.getContentResolver().openFileDescriptor(doc, mode);
    }

    public static boolean exists(Context c, String location) {
        try {
            openRead(c, location).close();
            return true;
        } catch (FileNotFoundException e) {
            return false;
        } catch (Exception e) {
            return true; // directory or provider quirk — treat as existing
        }
    }

    public static boolean isDirectory(Context c, String location) {
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree(tokenOf(location)), docIdOf(location));
            android.database.Cursor cur = c.getContentResolver().query(doc, new String[]{
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            if (cur == null) {
                return false;
            }
            try {
                if (cur.moveToFirst()) {
                    String mime = cur.getString(0);
                    return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                }
                return false;
            } finally {
                cur.close();
            }
        } catch (Exception e) {
            return location.endsWith("/") || !docIdOf(location).contains(".");
        }
    }

    /** Delete a document via the provider. */
    public static boolean delete(Context c, String location) {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree(tokenOf(location)), docIdOf(location));
        try {
            return DocumentsContract.deleteDocument(c.getContentResolver(), doc);
        } catch (FileNotFoundException e) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Create a directory; returns its encoded location. */
    public static String createDirectory(Context c, String parent, String name) throws FileNotFoundException {
        Uri parentDoc = directoryUri(parent);
        checkDocumentWrite(parentDoc, name);
        try {
            Uri newDir = DocumentsContract.createDocument(c.getContentResolver(), parentDoc,
                    DocumentsContract.Document.MIME_TYPE_DIR, name);
            return "saf://" + tokenOf(parent) + "/" + DocumentsContract.getDocumentId(newDir);
        } catch (Exception e) {
            throw new FileNotFoundException("cannot create directory: " + name);
        }
    }

    private static void checkDocumentWrite(Uri parent, String name) throws FileNotFoundException {
        try {
            FileSafety.checkDocumentWrite(DocumentsContract.getTreeDocumentId(parent),
                    DocumentsContract.getDocumentId(parent), name);
        } catch (java.io.IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    /** Create an empty file; returns its encoded location. */
    public static String createFile(Context c, String parent, String name, String mime) throws FileNotFoundException {
        Uri parentDoc = directoryUri(parent);
        checkDocumentWrite(parentDoc, name);
        try {
            Uri newDoc = DocumentsContract.createDocument(c.getContentResolver(), parentDoc, mime, name);
            return "saf://" + tokenOf(parent) + "/" + DocumentsContract.getDocumentId(newDoc);
        } catch (Exception e) {
            throw new FileNotFoundException("cannot create file: " + name);
        }
    }

    public static String tokenOf(String location) {
        // saf://token/docId
        String rest = location.substring("saf://".length());
        int i = rest.indexOf('/');
        return i >= 0 ? rest.substring(0, i) : rest;
    }

    public static String docIdOf(String location) {
        String rest = location.substring("saf://".length());
        int i = rest.indexOf('/');
        return i >= 0 ? rest.substring(i + 1) : "";
    }

    /** Entry model for SAF listings. */
    public static final class SafEntry {
        public final String location;
        public final String name;
        public final boolean isDir;
        public final long size;
        public final long mtime;

        SafEntry(String location, String name, boolean isDir, long size, long mtime) {
            this.location = location;
            this.name = name;
            this.isDir = isDir;
            this.size = size;
            this.mtime = mtime;
        }
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
    }

    private SafAccess() {
    }
}
