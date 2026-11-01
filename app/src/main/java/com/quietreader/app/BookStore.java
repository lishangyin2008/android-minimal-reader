package com.quietreader.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Owns imported books: the SQLite catalogue plus one raw byte file per book.
 * Every method is synchronous; callers are expected to run them off the main thread.
 */
final class BookStore {
    private static final String TABLE = "books";
    private static final String ERROR_TITLE = "未找到书籍";
    private static final String[] COLUMNS = {
            "id", "title", "author", "chars", "last_offset", "last_read_at"};
    private static final String CREATE_TABLE = "CREATE TABLE " + TABLE + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "title TEXT NOT NULL, author TEXT NOT NULL, file TEXT NOT NULL, "
            + "chars INTEGER NOT NULL, hash TEXT NOT NULL UNIQUE, added_at INTEGER NOT NULL, "
            + "last_offset INTEGER NOT NULL DEFAULT 0, last_read_at INTEGER NOT NULL DEFAULT 0)";

    private final Context context;
    private final Db db;

    BookStore(Context context) {
        Context app = context.getApplicationContext();
        this.context = app == null ? context : app;
        this.db = new Db(this.context);
    }

    /** All books, most recently read first, then newest id first. */
    List<Book> list() {
        List<Book> books = new ArrayList<>();
        SQLiteDatabase database;
        try {
            database = db.getReadableDatabase();
        } catch (RuntimeException unavailable) {
            return books;
        }
        try (Cursor cursor = database.query(TABLE, COLUMNS, null, null, null, null,
                "last_read_at DESC, id DESC")) {
            while (cursor.moveToNext()) books.add(fromCursor(cursor));
        } catch (RuntimeException broken) {
            // A damaged catalogue should leave the home screen empty rather than crash it.
            books.clear();
        }
        return books;
    }

    /**
     * Parses, deduplicates by SHA-256, stores the raw bytes and inserts the catalogue row.
     * Returns the existing book when the same content is already imported, null on failure.
     */
    Book add(String displayName, byte[] data) {
        if (data == null || data.length == 0) return null;
        String hash = sha256(data);
        if (hash == null) return null;
        Book existing = findByHash(hash);
        if (existing != null) return existing;
        TxtBook parsed;
        try {
            parsed = TxtBook.parse(data, displayName);
        } catch (RuntimeException malformed) {
            return null;
        }
        if (parsed == null || ERROR_TITLE.equals(parsed.title) || parsed.text.isEmpty()) return null;

        SQLiteDatabase database;
        try {
            database = db.getWritableDatabase();
        } catch (RuntimeException unavailable) {
            return null;
        }
        ContentValues values = new ContentValues();
        values.put("title", parsed.title);
        values.put("author", parsed.author);
        values.put("file", "");
        values.put("chars", parsed.readableChars);
        values.put("hash", hash);
        values.put("added_at", System.currentTimeMillis());
        long id = database.insert(TABLE, null, values);
        if (id == -1) return findByHash(hash);
        File file = new File(bookDir(), id + ".txt");
        try {
            writeFile(file, data);
        } catch (IOException writeFailed) {
            database.delete(TABLE, "id = ?", new String[]{Long.toString(id)});
            deleteQuietly(file);
            return null;
        }
        ContentValues name = new ContentValues();
        name.put("file", file.getName());
        int updated = database.update(TABLE, name, "id = ?", new String[]{Long.toString(id)});
        if (updated != 1) {
            database.delete(TABLE, "id = ?", new String[]{Long.toString(id)});
            deleteQuietly(file);
            return null;
        }
        return new Book(id, parsed.title, parsed.author, parsed.readableChars, 0, 0);
    }

    /** Raw bytes of the imported file, or null when the row or its file is missing. */
    byte[] read(Book book) {
        if (book == null) return null;
        String name = fileName(book.id);
        if (name == null || name.isEmpty()) return null;
        File file = new File(bookDir(), name);
        try (FileInputStream input = new FileInputStream(file)) {
            return readAll(input, (int) Math.min(Integer.MAX_VALUE, file.length()));
        } catch (IOException missing) {
            return null;
        }
    }

    /** Stores the reading offset and stamps the read time; out-of-range offsets are clamped to 0. */
    void savePosition(long id, int offset) {
        ContentValues values = new ContentValues();
        values.put("last_offset", Math.max(0, offset));
        values.put("last_read_at", System.currentTimeMillis());
        update(values, id);
    }

    /** Stamps the read time without touching the saved offset. */
    void touch(long id) {
        ContentValues values = new ContentValues();
        values.put("last_read_at", System.currentTimeMillis());
        update(values, id);
    }

    /** Removes the catalogue row and its content file. */
    void remove(long id) {
        String name = fileName(id);
        try {
            db.getWritableDatabase().delete(TABLE, "id = ?", new String[]{Long.toString(id)});
        } catch (RuntimeException ignored) {
            return;
        }
        if (name != null && !name.isEmpty()) deleteQuietly(new File(bookDir(), name));
    }

    boolean isEmpty() {
        try (Cursor cursor = db.getReadableDatabase()
                .rawQuery("SELECT 1 FROM " + TABLE + " LIMIT 1", null)) {
            return !cursor.moveToFirst();
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    /** Imports the given assets, skipping content that is already in the library; returns how many were added. */
    int seedFromAssets(String[] assetNames) {
        if (assetNames == null) return 0;
        int added = 0;
        for (String name : assetNames) {
            if (name == null || name.isEmpty()) continue;
            byte[] data;
            try (InputStream input = context.getAssets().open(name)) {
                data = readAll(input, -1);
            } catch (IOException missing) {
                continue;
            }
            if (data == null || data.length == 0) continue;
            String hash = sha256(data);
            if (hash == null || findByHash(hash) != null) continue;
            if (add(name, data) != null) added++;
        }
        return added;
    }

    private void update(ContentValues values, long id) {
        try {
            db.getWritableDatabase().update(TABLE, values, "id = ?", new String[]{Long.toString(id)});
        } catch (RuntimeException ignored) {
            // Position saving is best effort; a failed write must not interrupt reading.
        }
    }

    private Book findByHash(String hash) {
        try (Cursor cursor = db.getReadableDatabase().query(TABLE, COLUMNS, "hash = ?",
                new String[]{hash}, null, null, null, "1")) {
            return cursor.moveToFirst() ? fromCursor(cursor) : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    private String fileName(long id) {
        try (Cursor cursor = db.getReadableDatabase().query(TABLE, new String[]{"file"},
                "id = ?", new String[]{Long.toString(id)}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    private static Book fromCursor(Cursor cursor) {
        return new Book(
                cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                cursor.getString(cursor.getColumnIndexOrThrow("title")),
                cursor.getString(cursor.getColumnIndexOrThrow("author")),
                cursor.getInt(cursor.getColumnIndexOrThrow("chars")),
                cursor.getInt(cursor.getColumnIndexOrThrow("last_offset")),
                cursor.getLong(cursor.getColumnIndexOrThrow("last_read_at")));
    }

    private File bookDir() {
        return new File(context.getFilesDir(), "books");
    }

    private static void writeFile(File file, byte[] data) throws IOException {
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create " + dir);
        }
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(data);
            output.flush();
            output.getFD().sync();
        }
    }

    private static byte[] readAll(InputStream input, int expected) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(expected > 0 ? expected : 8192);
        byte[] buffer = new byte[16_384];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.isFile()) file.delete();
    }

    /** Lowercase hex SHA-256 of the raw bytes, or null if the platform lacks the digest. */
    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            return null;
        }
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context context) {
            super(context, "quietreader.db", null, 1);
        }

        @Override public void onCreate(SQLiteDatabase database) {
            database.execSQL(CREATE_TABLE);
        }

        @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            // Version 1 is the first schema; future versions add migrations here.
        }
    }
}
