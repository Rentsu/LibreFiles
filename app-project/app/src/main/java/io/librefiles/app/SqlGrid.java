package io.librefiles.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Only simple, standalone rowid tables can be edited, and only into a new file. */
final class SqlGrid {
    static final class Row {
        long id;
        final List<String> values = new ArrayList<>();
        final List<Boolean> editable = new ArrayList<>();
        final List<String> input = new ArrayList<>();
    }

    final List<String> tables = new ArrayList<>();
    final List<String> columns = new ArrayList<>();
    final List<Row> rows = new ArrayList<>();
    final List<String> keys = new ArrayList<>();
    final File source;
    SqlQuery query;
    String schema;
    SafeWrite.Revision revision;
    boolean writable;

    private SqlGrid(File file) {
        source = file;
    }

    static SqlGrid load(File file, SqlQuery selected, SafeArchive.Progress progress) throws IOException {
        FileSafety.checked(file);
        if (file.length() > 32L * 1024 * 1024) throw new IOException("SQLite preview limit: 32 MiB.");
        SqlGrid grid = new SqlGrid(file);
        if (file.length() <= SafeWrite.MAX && standalone(file) && file.canWrite()
                && file.getParentFile().canWrite()) grid.revision = SafeWrite.revision(file);
        int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, flags)) {
            try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' "
                    + "AND name NOT GLOB 'sqlite_*' AND upper(sql) NOT LIKE 'CREATE VIRTUAL%' "
                    + "ORDER BY name LIMIT 200", null)) {
                while (c.moveToNext()) {
                    progress.check();
                    grid.tables.add(c.getString(0));
                }
            }
            if (grid.tables.isEmpty()) return grid;
            grid.query = selected == null ? new SqlQuery(grid.tables.get(0)) : selected;
            if (!grid.tables.contains(grid.query.table)) throw new IOException("Table unavailable.");
            grid.read(db, progress);
        }
        if (grid.revision != null) grid.revision.check();
        return grid;
    }

    private void read(SQLiteDatabase db, SafeArchive.Progress progress) throws IOException {
        try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{query.table})) {
            if (!c.moveToFirst() || c.isNull(0)) throw new IOException("Missing schema.");
            schema = c.getString(0);
        }
        String upper = schema.toUpperCase(Locale.ROOT);
        writable = revision != null && !upper.contains("WITHOUT ROWID") && !upper.contains("VIRTUAL")
                && !upper.contains("REFERENCES") && !upper.contains("GENERATED");
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='trigger' "
                + "OR upper(sql) LIKE '%REFERENCES%' OR type='view' LIMIT 1", null)) {
            if (c.moveToFirst()) writable = false;
        }
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + SqlQuery.quote(query.table) + ")", null)) {
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (name.equalsIgnoreCase("rowid")) writable = false;
                if (c.getInt(5) > 0) keys.add(name);
                columns.add(name);
            }
        }
        if (columns.isEmpty() || columns.size() > 64) throw new IOException("Supported range: 1–64 columns.");
        try (Cursor c = db.rawQuery(query.sql(columns, writable), query.arguments)) {
            int start = writable ? 1 : 0;
            if (c.getColumnCount() != columns.size() + start) throw new IOException("Unsupported columns.");
            while (c.moveToNext()) {
                progress.check();
                Row row = new Row();
                if (writable) row.id = c.getLong(0);
                for (int i = 0; i < Math.min(12, columns.size()); i++) {
                    int type = c.getType(start + i);
                    boolean blob = type == Cursor.FIELD_TYPE_BLOB;
                    String value = blob ? "[BLOB]" : c.isNull(start + i) ? "NULL" : c.getString(start + i);
                    row.editable.add(writable && !blob && value.length() <= 512 && !keys.contains(columns.get(i)));
                    row.input.add(value.length() <= 512 && !c.isNull(start + i) ? value : "");
                    row.values.add(value.length() <= 96 ? value : value.substring(0, 96) + "…");
                }
                rows.add(row);
            }
        }
    }

    private static boolean standalone(File file) {
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            if (Files.exists(new File(file.getPath() + suffix).toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        }
        return true;
    }

    File saveCopy(File privateDir, Row row, int column, String value, SafeArchive.Progress progress)
            throws IOException {
        if (!writable || !standalone(source) || value.length() > 512 || column < 0 || column >= columns.size()
                || keys.contains(columns.get(column)) || (row != null && !row.editable.get(column))) {
            throw new IOException("This database or field is read-only.");
        }
        File output = new File(source.getParentFile(), source.getName() + ".edited.db");
        FileSafety.forWrite(output);
        revision.check();
        File temp = File.createTempFile("database-", ".db", privateDir);
        try {
            Files.copy(source.toPath(), temp.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (!java.util.Arrays.equals(revision.hash, SafeWrite.revision(temp).hash)) {
                throw new IOException("Database changed.");
            }
            progress.check();
            change(temp, row, column, value);
            if (!standalone(temp) || !standalone(source) || temp.length() > SafeWrite.MAX) {
                throw new IOException("Database has pending changes or is too large.");
            }
            revision.check();
            SafeWrite.saveAs(output, Files.readAllBytes(temp.toPath()), progress);
            return output;
        } finally {
            for (String suffix : new String[]{"-wal", "-shm", "-journal", ""}) {
                new File(temp.getPath() + suffix).delete();
            }
        }
    }

    private void change(File temp, Row row, int column, String value) throws IOException {
        int flags = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(temp.getPath(), null, flags)) {
            db.execSQL("PRAGMA foreign_keys=ON");
            db.execSQL("PRAGMA trusted_schema=OFF");
            db.beginTransaction();
            try {
                ContentValues fields = new ContentValues();
                fields.put(SqlQuery.quote(columns.get(column)), value);
                String name = SqlQuery.quote(query.table);
                if (row == null) {
                    db.insertOrThrow(name, null, fields);
                } else if (db.update(name, fields, "rowid=?", new String[]{Long.toString(row.id)}) != 1) {
                    throw new IOException("Row changed.");
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            try (Cursor c = db.rawQuery("PRAGMA quick_check(1)", null)) {
                if (!c.moveToFirst() || !"ok".equals(c.getString(0))) throw new IOException("Invalid database.");
            }
        }
    }
}
