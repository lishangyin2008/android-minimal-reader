package com.quietreader.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Owns imported books: the SQLite catalogue plus one raw byte file per book.
 * Every method is synchronous; callers are expected to run them off the main thread.
 *
 * <p>Schema 2 adds persistent shelf groups ({@code groups} table plus {@code group_id} on books)
 * and the book statistics shown in the shelf corner ({@code reading_millis},
 * {@code chapter_count}, {@code current_chapter}). The upgrade is non destructive: it only
 * appends defaulted columns and creates one new table, so existing rows keep their
 * {@code last_offset}/{@code last_read_at} and every book starts out ungrouped.
 *
 * <p>The upgrade either fully applies or not at all: a migration step that really fails throws out
 * of {@link SQLiteOpenHelper#onUpgrade}, which lets the helper roll the whole thing back and keep
 * the previous schema version. Half-migrated tables are never committed.
 *
 * <p>The built-in bucket {@link ShelfGroup#UNGROUPED_ID} (0) is synthesised rather than stored, so
 * it can never be renamed, reordered or deleted, and no group row can ever take id 0.
 *
 * <p>A network book grows through {@link #appendNetworkText(long, String)}. That method never edits
 * the existing body file in place: it writes "preserved old prefix + new chapter" into a fresh,
 * uniquely named file, commits the catalogue row, and only then unlinks the old file. A database
 * failure therefore rolls the row back and leaves the previous file untouched.
 */
final class BookStore {
    private static final String TABLE = "books";
    private static final String GROUPS = "groups";
    private static final int SCHEMA_VERSION = 2;
    private static final String ERROR_TITLE = "未找到书籍";
    /**
     * Ceiling for one network book body (old prefix plus appended chapter) in UTF-8 bytes, and for
     * the decoded old prefix that has to be held in memory while the new file is written. Bodies
     * above this are refused instead of risking an {@link OutOfMemoryError} on a long book.
     */
    private static final int MAX_NETWORK_FILE_BYTES = 32 * 1024 * 1024;
    /**
     * Ceiling for one appended payload, in characters. It must stay at or above the 追更 screen's
     * per-update character budget ({@code SourceScreenKt.MAX_IMPORT_CHARS}, 5,000,000): the UI can
     * legitimately build a batch that large, and refusing it would look like a shelf failure.
     * tests/NetworkTextAppendTest cross-checks the two numbers.
     */
    private static final int MAX_NETWORK_APPEND_CHARS = 5_000_000;
    /**
     * Shortest already-appended run that is recognised as a retry overlap. Long enough that a
     * coincidental match is impossible for prose, short enough to cover any real chapter fragment.
     */
    private static final int MIN_RETRY_OVERLAP = 64;
    private static final String[] COLUMNS = {
            "id", "title", "author", "chars", "last_offset", "last_read_at",
            "group_id", "reading_millis", "chapter_count", "current_chapter"};
    private static final String CREATE_TABLE = "CREATE TABLE " + TABLE + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "title TEXT NOT NULL, author TEXT NOT NULL, file TEXT NOT NULL, "
            + "chars INTEGER NOT NULL, hash TEXT NOT NULL UNIQUE, added_at INTEGER NOT NULL, "
            + "last_offset INTEGER NOT NULL DEFAULT 0, last_read_at INTEGER NOT NULL DEFAULT 0, "
            + "group_id INTEGER NOT NULL DEFAULT 0, reading_millis INTEGER NOT NULL DEFAULT 0, "
            + "chapter_count INTEGER NOT NULL DEFAULT 0, current_chapter INTEGER NOT NULL DEFAULT 0)";
    private static final String CREATE_GROUPS = "CREATE TABLE IF NOT EXISTS " + GROUPS + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, "
            + "sort_order INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL DEFAULT 0)";
    private static final String CREATE_GROUP_NAME_INDEX =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_groups_name ON " + GROUPS + " (name)";
    private static final String CREATE_BOOK_GROUP_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_books_group ON " + TABLE + " (group_id)";
    /** Columns schema 2 appends; each has a constant default, which SQLite allows for existing rows. */
    private static final String[][] SCHEMA_2_COLUMNS = {
            {"group_id", "INTEGER NOT NULL DEFAULT 0"},
            {"reading_millis", "INTEGER NOT NULL DEFAULT 0"},
            {"chapter_count", "INTEGER NOT NULL DEFAULT 0"},
            {"current_chapter", "INTEGER NOT NULL DEFAULT 0"},
    };

    private final Context context;
    private final Db db;

    BookStore(Context context) {
        Context app = context.getApplicationContext();
        this.context = app == null ? context : app;
        this.db = new Db(this.context);
    }

    /** All books, most recently read first, then newest id first. */
    List<Book> list() {
        return query(null, null);
    }

    /**
     * One group's complete shelf, most recently read first. {@link ShelfGroup#UNGROUPED_ID} also
     * picks up books whose group id no longer exists, so no book can ever fall off every shelf.
     */
    List<Book> listInGroup(long groupId) {
        long target = Math.max(ShelfGroup.UNGROUPED_ID, groupId);
        if (target == ShelfGroup.UNGROUPED_ID) {
            return query("(COALESCE(group_id, 0) = ?"
                    + " OR group_id NOT IN (SELECT id FROM " + GROUPS + "))",
                    new String[]{Long.toString(ShelfGroup.UNGROUPED_ID)});
        }
        return query("COALESCE(group_id, 0) = ?", new String[]{Long.toString(target)});
    }

    /** Every group for the rail: the built-in bucket first (order 0), then stored groups in order. */
    List<ShelfGroup> listGroups() {
        List<ShelfGroup> groups = new ArrayList<>();
        groups.add(ShelfGroup.ungrouped());
        SQLiteDatabase database = readable();
        if (database == null) return groups;
        try (Cursor cursor = database.query(GROUPS, new String[]{"id", "name"}, null, null,
                null, null, "sort_order ASC, id ASC")) {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (id <= ShelfGroup.UNGROUPED_ID) continue; // never let a stray row shadow the bucket
                String name = cursor.isNull(1) ? "" : cursor.getString(1);
                groups.add(new ShelfGroup(id, name, groups.size()));
            }
        } catch (RuntimeException broken) {
            // A broken groups table still leaves the built-in bucket usable.
            groups.clear();
            groups.add(ShelfGroup.ungrouped());
        }
        return groups;
    }

    /**
     * Creates a group at the end of the rail. Returns the new id, or -1 when the name is blank,
     * too long, contains control characters, is the reserved {@link ShelfGroup#UNGROUPED_NAME},
     * duplicates an existing group, or the database is unavailable.
     */
    long createGroup(String name) {
        String clean = ShelfGroup.cleanName(name);
        if (clean == null) return -1;
        SQLiteDatabase database = writable();
        if (database == null) return -1;
        if (groupNameTaken(clean, ShelfGroup.UNGROUPED_ID)) return -1;
        ContentValues values = new ContentValues();
        values.put("name", clean);
        values.put("sort_order", nextGroupOrder(database));
        values.put("created_at", System.currentTimeMillis());
        try {
            long id = database.insert(GROUPS, null, values);
            return id > ShelfGroup.UNGROUPED_ID ? id : -1;
        } catch (RuntimeException failed) {
            return -1;
        }
    }

    /**
     * Renames one stored group. Returns false for the built-in bucket, a missing group, an invalid
     * name, or a name already used by another group. Renaming to the same name is a no-op success.
     */
    boolean renameGroup(long groupId, String name) {
        if (groupId <= ShelfGroup.UNGROUPED_ID) return false;
        String clean = ShelfGroup.cleanName(name);
        if (clean == null) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        if (!groupExists(database, groupId)) return false;
        if (groupNameTaken(clean, groupId)) return false;
        ContentValues values = new ContentValues();
        values.put("name", clean);
        try {
            return database.update(GROUPS, values, "id = ?", new String[]{Long.toString(groupId)}) == 1;
        } catch (RuntimeException failed) {
            return false;
        }
    }

    /**
     * Deletes one stored group and moves its books back to {@link ShelfGroup#UNGROUPED_ID}.
     * Books are only ever un-grouped, never deleted. Returns false for the built-in bucket or a
     * missing group; both steps run in one transaction.
     */
    boolean deleteGroup(long groupId) {
        if (groupId <= ShelfGroup.UNGROUPED_ID) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return false;
        }
        try {
            if (!groupExists(database, groupId)) return false;
            ContentValues ungrouped = new ContentValues();
            ungrouped.put("group_id", ShelfGroup.UNGROUPED_ID);
            database.update(TABLE, ungrouped, "COALESCE(group_id, 0) = ?",
                    new String[]{Long.toString(groupId)});
            int removed = database.delete(GROUPS, "id = ?", new String[]{Long.toString(groupId)});
            database.setTransactionSuccessful();
            return removed == 1;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            try {
                database.endTransaction();
            } catch (RuntimeException ignored) {
                // Nothing left to roll back.
            }
        }
    }

    /**
     * Moves one book to a group. {@code groupId} must be {@link ShelfGroup#UNGROUPED_ID} or an
     * existing group; unknown books and unknown groups return false and change nothing.
     *
     * <p>The "does the target group still exist" check and the move share one transaction, so a
     * concurrent {@link #deleteGroup(long)} can never slip in between them and leave the book
     * pointing at a group id that no longer exists.
     */
    boolean moveToGroup(long bookId, long groupId) {
        if (bookId <= 0 || groupId < ShelfGroup.UNGROUPED_ID) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return false;
        }
        try {
            if (groupId != ShelfGroup.UNGROUPED_ID && !groupExists(database, groupId)) return false;
            ContentValues values = new ContentValues();
            values.put("group_id", groupId);
            boolean moved = database.update(TABLE, values, "id = ?",
                    new String[]{Long.toString(bookId)}) == 1;
            database.setTransactionSuccessful();
            return moved;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            try {
                database.endTransaction();
            } catch (RuntimeException ignored) {
                // Nothing left to roll back.
            }
        }
    }

    /**
     * Moves several books to one group as one transaction. Only {@code group_id} is rewritten, so
     * book ids, content hashes, saved offsets, timestamps and reading statistics are unchanged.
     * The operation is all-or-none: an invalid/deleted book, an unknown target group or a database
     * failure changes no row.
     */
    boolean moveBooksToGroup(List<Long> bookIds, long groupId) {
        List<Long> ids = distinctBookIds(bookIds);
        if (ids.isEmpty() || groupId < ShelfGroup.UNGROUPED_ID) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return false;
        }
        boolean committed = false;
        try {
            if (groupId != ShelfGroup.UNGROUPED_ID && !groupExists(database, groupId)) return false;
            if (!moveRows(database, ids, groupId)) return false;
            database.setTransactionSuccessful();
            committed = true;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            try {
                database.endTransaction();
            } catch (RuntimeException ignored) {
                committed = false; // Commit failed; never report a successful move.
            }
        }
        return committed;
    }

    /**
     * Creates a named group and moves the selected books into it in one transaction. Returns the
     * new group id, or -1 with nothing changed when the name is invalid/duplicate, any book is
     * missing, or storage fails. This avoids leaving a new empty group after a failed batch move.
     */
    long moveBooksToNewGroup(List<Long> bookIds, String name) {
        String clean = ShelfGroup.cleanName(name);
        List<Long> ids = distinctBookIds(bookIds);
        if (clean == null || ids.isEmpty()) return -1;
        SQLiteDatabase database = writable();
        if (database == null) return -1;
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return -1;
        }
        long committedGroup = -1;
        try {
            if (groupNameTaken(database, clean, ShelfGroup.UNGROUPED_ID)) return -1;
            ContentValues group = new ContentValues();
            group.put("name", clean);
            group.put("sort_order", nextGroupOrder(database));
            group.put("created_at", System.currentTimeMillis());
            long groupId = database.insert(GROUPS, null, group);
            if (groupId <= ShelfGroup.UNGROUPED_ID) return -1;
            if (!moveRows(database, ids, groupId)) return -1;
            database.setTransactionSuccessful();
            committedGroup = groupId;
        } catch (RuntimeException failed) {
            return -1;
        } finally {
            try {
                database.endTransaction();
            } catch (RuntimeException ignored) {
                committedGroup = -1; // Commit failed; do not report a completed move.
            }
        }
        return committedGroup;
    }

    /**
     * Applies a new rail order. Listed groups come first in the given order; groups left out keep
     * their relative place at the end. Returns false, with nothing written, when the request names
     * an unknown or duplicated id or the database is unavailable. All rows are rewritten inside
     * one transaction so the rail can never show a half-applied order.
     */
    boolean reorderGroups(List<Long> orderedIds) {
        SQLiteDatabase database = writable();
        if (database == null) return false;
        List<Long> existing = groupIds(database);
        if (orderedIds != null) {
            List<Long> seen = new ArrayList<>();
            for (Long id : orderedIds) {
                if (id == null || !existing.contains(id)) return false;
                if (seen.contains(id)) return false;
                seen.add(id);
            }
        }
        List<Long> order = ShelfGroup.planOrder(orderedIds, existing);
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return false;
        }
        try {
            for (int i = 0; i < order.size(); i++) {
                ContentValues values = new ContentValues();
                values.put("sort_order", i + 1);
                database.update(GROUPS, values, "id = ?", new String[]{Long.toString(order.get(i))});
            }
            database.setTransactionSuccessful();
            return true;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            try {
                database.endTransaction();
            } catch (RuntimeException ignored) {
                // Nothing left to roll back.
            }
        }
    }

    /**
     * Adds foreground reading time to one book. Non-positive durations (a paused session with no
     * elapsed time) are ignored and change nothing. Only real session time lands here; it is never
     * derived from {@code last_read_at}.
     */
    boolean addReadingTime(long bookId, long millis) {
        if (bookId <= 0 || millis <= 0) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        SQLiteStatement statement = null;
        try {
            // One atomic statement: concurrent flushes must not lose each other's milliseconds.
            statement = database.compileStatement(
                    "UPDATE " + TABLE + " SET reading_millis = reading_millis + ? WHERE id = ?");
            statement.bindLong(1, millis);
            statement.bindLong(2, bookId);
            return statement.executeUpdateDelete() == 1;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            if (statement != null) {
                try {
                    statement.close();
                } catch (RuntimeException ignored) {
                    // Statement already closed.
                }
            }
        }
    }

    /**
     * Stores the chapter total and the 1-based chapter holding the saved offset. A negative total
     * is treated as 0 (unknown) and the current chapter is clamped into 0..total, so the corner
     * label can never print something like "7/6".
     */
    boolean saveChapterStats(long bookId, int chapterCount, int currentChapter) {
        if (bookId <= 0) return false;
        SQLiteDatabase database = writable();
        if (database == null) return false;
        int total = Math.max(0, chapterCount);
        int current = total == 0 ? 0 : Math.max(0, Math.min(total, currentChapter));
        ContentValues values = new ContentValues();
        values.put("chapter_count", total);
        values.put("current_chapter", current);
        try {
            return database.update(TABLE, values, "id = ?", new String[]{Long.toString(bookId)}) == 1;
        } catch (RuntimeException failed) {
            return false;
        }
    }

    /**
     * Parses, deduplicates by SHA-256, stores the raw bytes and inserts the catalogue row.
     * Returns the existing book when the same content is already imported, null on failure.
     * A newly imported book starts ungrouped with no reading time.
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

    /**
     * True when the catalogue still holds a book with this id. The source screen uses it to check
     * in the background whether a remote book is already in the library before starting an import.
     * It looks at the row only: the body file is never opened or decoded, so the check stays cheap
     * even for a very long book.
     *
     * <p>Invalid ids (zero or negative), a missing row and an unavailable database all answer false;
     * nothing is mutated either way.
     */
    boolean contains(long bookId) {
        if (bookId <= 0) return false;
        SQLiteDatabase database = readable();
        if (database == null) return false;
        try (Cursor cursor = database.query(TABLE, new String[]{"id"}, "id = ?",
                new String[]{Long.toString(bookId)}, null, null, null, "1")) {
            return cursor.moveToFirst();
        } catch (RuntimeException broken) {
            return false;
        }
    }

    /**
     * Appends one downloaded chapter to an existing network book. The book keeps its id, its shelf
     * group, its reading time and its saved {@code last_offset}.
     *
     * <p><b>Offsets never drift.</b> What gets written is the <em>original decoded file prefix,
     * unchanged</em>, then one '\n' when the prefix does not already end with one, then
     * {@code appendedText}. The old body is never re-parsed and never re-flowed, so every character
     * offset the reader could have saved still points at the same character after the append: only
     * the tail of the text grows. The result is stored as UTF-8.
     *
     * <p><b>Recovery.</b> Everything runs inside one SQLite transaction. The new content is written
     * to a fresh, uniquely named file; the row's {@code file}, {@code hash} and {@code chars} are
     * updated; the transaction is committed; only then is the previous file deleted. A failure
     * rolls the row back, deletes the new file and leaves the old file and every column exactly as
     * they were. The existing file is never overwritten in place, so a database failure can never
     * lose the book body or silently drop the book from the shelf.
     *
     * <p><b>Chapter stats.</b> {@code chapter_count} and {@code current_chapter} are reset to 0,
     * i.e. "needs recount" (the shelf shows them as unknown); the caller recomputes and stores them
     * with {@link #saveChapterStats(long, int, int)} once it has re-read the text. Every other
     * column, notably {@code last_offset}, {@code group_id}, {@code reading_millis},
     * {@code last_read_at}, {@code title}, {@code author} and {@code added_at}, is left untouched.
     * No new book row is ever created, so {@link #add(String, byte[])} is never called.
     *
     * <p><b>Concurrency.</b> The row read, the hash uniqueness check and the update all run inside
     * that one transaction, so two concurrent appends to the same book are serialised: the second
     * one reads the row (and therefore the file name) the first one committed.
     *
     * <p><b>Duplicates.</b> This method does <b>not</b> generally de-duplicate chapters: appending
     * the same chapter twice is a caller error, and the source UI must decide "this chapter URL is
     * new" from the chapter's own URL/title metadata before calling. Two retry guards exist,
     * because the usual failure is "body append succeeded, saving the remote chapter metadata
     * failed, request retried": when the file already ends with exactly this payload the call
     * succeeds without writing anything, and when the payload merely <em>starts</em> with text the
     * file already ends with (the retried batch grew by a few chapters) only the missing tail is
     * appended. Both guards compare the body suffix, never the whole book, so they can not skip a
     * chapter that sits earlier in the book.
     *
     * @return true only when the book ends with {@code appendedText} and the row is committed (or
     *         already was before the call); false for an invalid id, a null/blank/oversized payload,
     *         a missing or oversized file, a hash collision with another book, or any I/O/SQLite
     *         failure. If ending the transaction fails, its commit outcome is unknown: both files are
     *         preserved and false lets the caller retain its pending payload.
     */
    boolean appendNetworkText(long bookId, String appendedText) {
        if (bookId <= 0) return false;
        String addition = cleanAppendedText(appendedText);
        if (addition == null || addition.length() > MAX_NETWORK_APPEND_CHARS) return false;
        if (readableChars(addition) <= 0) return false;

        SQLiteDatabase database = writable();
        if (database == null) return false;
        try {
            database.beginTransaction();
        } catch (RuntimeException unavailable) {
            return false;
        }
        File previous = null;
        File temporary = null;
        boolean committed = false;
        try {
            NetworkRow row = networkRow(database, bookId);
            if (row == null || !safeFileName(row.file)) return false;
            File oldFile = new File(bookDir(), row.file);
            if (!oldFile.isFile() || oldFile.length() <= 0) return false;
            String prefix = readNetworkText(oldFile, MAX_NETWORK_FILE_BYTES);
            if (prefix == null || prefix.isEmpty()) return false;
            if (alreadyAppendedTail(prefix, addition)) {
                // Retry of an append that already landed: report success and write nothing, so the
                // reader can not end up with the same chapter twice.
                database.setTransactionSuccessful();
                committed = true;
                return true;
            }
            // A retried batch may repeat the chapters that already landed and add a few more, so
            // only the part the file does not have yet is appended.
            int overlap = appendedOverlap(prefix, addition);
            String remainder = overlap > 0 ? addition.substring(overlap) : addition;
            int addedChars = readableChars(remainder);
            if (addedChars <= 0) return false;
            long newChars = (long) row.chars + addedChars;
            if (newChars > Integer.MAX_VALUE) return false;

            File dir = bookDir();
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return false;
            temporary = new File(dir, newBookFileName(bookId));
            String hash = writeNetworkFile(temporary, prefix, remainder, MAX_NETWORK_FILE_BYTES);
            if (hash == null) return false;
            // hash is UNIQUE: a collision with another book must fail the append, not overwrite
            // that book's hash and not leave this book pointing at the wrong content.
            if (hashTaken(database, hash, bookId)) return false;

            ContentValues values = new ContentValues();
            values.put("file", temporary.getName());
            values.put("hash", hash);
            values.put("chars", (int) newChars);
            values.put("chapter_count", 0); // stats are stale now: the caller recounts the chapters
            values.put("current_chapter", 0);
            if (database.update(TABLE, values, "id = ?", new String[]{Long.toString(bookId)}) != 1) {
                return false;
            }
            database.setTransactionSuccessful();
            committed = true;
            previous = oldFile;
        } catch (RuntimeException failed) {
            return false;
        } finally {
            boolean ended = false;
            try {
                database.endTransaction();
                ended = true;
            } catch (RuntimeException uncertainCommit) {
                // The row may reference either file. Preserve both and let the pending payload
                // retry, including when the already-appended branch was about to return true.
                return false;
            }
            if (!committed) {
                // Rolled back: the row still points at the old file, so the new one is garbage.
                deleteQuietly(temporary);
            } else {
                // Committed: the row points at the new file, so the old one is dead weight.
                deleteQuietly(previous);
            }
            // Commit outcome unknown: keep both files. Deleting the wrong one would leave the row
            // pointing at a file that no longer exists, which is strictly worse than an orphan.
        }
        return true;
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

    /**
     * Removes the catalogue row and its content file. Group rows are untouched: deleting a book is
     * an explicit operation and is never a side effect of deleting a group.
     */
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

    // ------------------------------------------------- network append helpers

    /**
     * Normalises one chapter payload before it is appended: line endings become '\n', NULs are
     * dropped, and surrounding blank space is trimmed. Returns null when nothing readable is left.
     * Interior line breaks and indentation are preserved exactly.
     */
    static String cleanAppendedText(String text) {
        if (text == null) return null;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "");
        int start = 0;
        int end = normalized.length();
        while (start < end && isBlank(normalized.charAt(start))) start++;
        while (end > start && isBlank(normalized.charAt(end - 1))) end--;
        if (start == end) return null;
        return normalized.substring(start, end);
    }

    /** Non-whitespace characters, counted exactly like {@link TxtBook#readableChars}. */
    static int readableChars(String text) {
        if (text == null || text.isEmpty()) return 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!isBlank(text.charAt(i))) count++;
        }
        return count;
    }

    private static boolean isBlank(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c)
                || c == '\uFEFF' || c == '\u200B';
    }

    /**
     * True when {@code prefix} already ends with {@code addition}, ignoring trailing whitespace.
     * This is the exact-retry guard described on {@link #appendNetworkText(long, String)}; it is a
     * tail comparison only, so it can never mistake an earlier identical chapter in the middle of
     * the book for this append.
     */
    static boolean alreadyAppendedTail(String prefix, String addition) {
        if (prefix == null || addition == null || addition.isEmpty()) return false;
        int end = prefix.length();
        while (end > 0 && isBlank(prefix.charAt(end - 1))) end--;
        if (end < addition.length()) return false;
        return prefix.regionMatches(end - addition.length(), addition, 0, addition.length());
    }

    /**
     * Length of the leading run of {@code addition} that the book already ends with, i.e. how much
     * of a retried payload is already stored. Returns 0 when there is no such run.
     *
     * <p>Only chapter boundaries count: the run must end where {@code addition} continues with the
     * blank line between two chapters ("\n\n", the shape the 追更 screen writes), and it must be at
     * least {@link #MIN_RETRY_OVERLAP} characters long. Both limits exist so that a few coincidentally
     * equal characters can never swallow the beginning of a genuinely new chapter.
     */
    static int appendedOverlap(String prefix, String addition) {
        if (prefix == null || addition == null || addition.isEmpty()) return 0;
        int end = prefix.length();
        while (end > 0 && isBlank(prefix.charAt(end - 1))) end--;
        if (end < MIN_RETRY_OVERLAP) return 0;
        int longest = Math.min(addition.length(), end);
        for (int cut = longest; cut >= MIN_RETRY_OVERLAP; cut--) {
            boolean boundary = cut == addition.length()
                    || (cut + 1 < addition.length()
                    && addition.charAt(cut) == '\n' && addition.charAt(cut + 1) == '\n');
            if (!boundary) continue;
            if (prefix.regionMatches(end - cut, addition, 0, cut)) return cut;
        }
        return 0;
    }

    /**
     * Writes the preserved {@code prefix}, one separating '\n' when the prefix does not already end
     * with one, and {@code addition}, all as UTF-8, and returns the lowercase hex SHA-256 of the
     * written bytes. Returns null — and removes the partial file — on any failure, including a
     * result larger than {@code maxBytes}. The caller passes a fresh unique file name, so an
     * existing book body is never truncated or overwritten by this method.
     */
    static String writeNetworkFile(File target, String prefix, String addition, int maxBytes) {
        if (target == null || prefix == null || addition == null || maxBytes <= 0) return null;
        File dir = target.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return null;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            return null;
        }
        long written;
        try (FileOutputStream raw = new FileOutputStream(target)) {
            CountingOutputStream counted = new CountingOutputStream(raw);
            DigestOutputStream digested = new DigestOutputStream(counted, digest);
            Writer writer = new OutputStreamWriter(digested, StandardCharsets.UTF_8);
            writer.write(prefix);
            if (!prefix.isEmpty() && prefix.charAt(prefix.length() - 1) != '\n') writer.write('\n');
            writer.write(addition);
            writer.flush(); // push every encoded byte through the digest before it is read below
            raw.getFD().sync();
            written = counted.count;
        } catch (IOException failed) {
            deleteQuietly(target);
            return null;
        }
        if (written <= 0 || written > maxBytes) {
            deleteQuietly(target);
            return null;
        }
        return hex(digest.digest());
    }

    /**
     * Decodes the current body file so its characters can be kept as the prefix of the new file.
     * UTF-8 is expected (that is what a network import writes); UTF-16 with a BOM and GB18030/GBK
     * fall back the same way {@link TxtBook#decode(byte[])} does, so an older import still appends
     * instead of failing. Returns null when the file is missing, empty, larger than
     * {@code maxBytes} or undecodable — never a truncated prefix.
     */
    static String readNetworkText(File file, int maxBytes) {
        if (file == null || maxBytes <= 0 || !file.isFile()) return null;
        long length = file.length();
        if (length <= 0 || length > maxBytes) return null;
        Charset charset = StandardCharsets.UTF_8;
        int skip = 0;
        try (FileInputStream probe = new FileInputStream(file)) {
            byte[] head = new byte[3];
            int got = 0;
            int count;
            while (got < head.length && (count = probe.read(head, got, head.length - got)) > 0) {
                got += count;
            }
            if (got >= 2 && (head[0] & 0xff) == 0xFF && (head[1] & 0xff) == 0xFE) {
                charset = StandardCharsets.UTF_16LE;
                skip = 2;
            } else if (got >= 2 && (head[0] & 0xff) == 0xFE && (head[1] & 0xff) == 0xFF) {
                charset = StandardCharsets.UTF_16BE;
                skip = 2;
            } else if (got >= 3 && (head[0] & 0xff) == 0xEF && (head[1] & 0xff) == 0xBB
                    && (head[2] & 0xff) == 0xBF) {
                skip = 3;
            }
        } catch (IOException unreadable) {
            return null;
        }
        try {
            return decodeFile(file, charset, skip);
        } catch (CharacterCodingException notUtf8) {
            if (charset != StandardCharsets.UTF_8) return null;
            try {
                return decodeFile(file, fallbackCharset(), 0);
            } catch (IOException stillUnreadable) {
                return null;
            }
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static String decodeFile(File file, Charset charset, int skipBytes) throws IOException {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        StringBuilder out = new StringBuilder(
                (int) Math.min(1 << 20, Math.max(64L, file.length())));
        try (FileInputStream input = new FileInputStream(file)) {
            int left = skipBytes;
            while (left > 0) {
                long skipped = input.skip(left);
                if (skipped <= 0) break;
                left -= (int) skipped;
            }
            Reader reader = new BufferedReader(new InputStreamReader(input, decoder));
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) != -1) out.append(buffer, 0, count);
        }
        String text = out.toString();
        return !text.isEmpty() && text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
    }

    /** GB18030 when the platform provides it, GBK otherwise; a few Android builds omit the former. */
    private static Charset fallbackCharset() {
        for (String name : new String[]{"GB18030", "GBK"}) {
            try {
                if (Charset.isSupported(name)) return Charset.forName(name);
            } catch (IllegalArgumentException ignored) {
                // Fall through to the next candidate.
            }
        }
        return StandardCharsets.ISO_8859_1;
    }

    /** Unique per append, so a half-written or rolled-back file can never shadow a live body. */
    static String newBookFileName(long bookId) {
        return bookId + "-" + UUID.randomUUID().toString().replace("-", "") + ".txt";
    }

    /**
     * True for a plain file name inside the book directory: non-blank, no surrounding spaces, no
     * path separators and not a dot entry, so a stored name can never escape {@link #bookDir()}.
     */
    static boolean safeFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (!name.equals(name.trim())) return false;
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return false;
        return !".".equals(name) && !"..".equals(name);
    }

    // ---------------------------------------------------------------- internals

    /** The two columns an append needs from the existing row; nothing else is read or written. */
    private static final class NetworkRow {
        final String file;
        final int chars;

        NetworkRow(String file, int chars) {
            this.file = file == null ? "" : file;
            this.chars = Math.max(0, chars);
        }
    }

    private static NetworkRow networkRow(SQLiteDatabase database, long bookId) {
        try (Cursor cursor = database.query(TABLE, new String[]{"file", "chars"}, "id = ?",
                new String[]{Long.toString(bookId)}, null, null, null, "1")) {
            if (!cursor.moveToFirst()) return null;
            String file = cursor.isNull(0) ? "" : cursor.getString(0);
            int chars = cursor.isNull(1) ? 0 : cursor.getInt(1);
            return new NetworkRow(file, chars);
        } catch (RuntimeException broken) {
            return null;
        }
    }

    /** True when another book already owns this hash; an unverifiable check counts as taken. */
    private static boolean hashTaken(SQLiteDatabase database, String hash, long bookId) {
        try (Cursor cursor = database.query(TABLE, new String[]{"id"}, "hash = ? AND id <> ?",
                new String[]{hash, Long.toString(bookId)}, null, null, null, "1")) {
            return cursor.moveToFirst();
        } catch (RuntimeException broken) {
            return true;
        }
    }

    private List<Book> query(String selection, String[] arguments) {
        List<Book> books = new ArrayList<>();
        SQLiteDatabase database = readable();
        if (database == null) return books;
        try (Cursor cursor = database.query(TABLE, COLUMNS, selection, arguments, null, null,
                "last_read_at DESC, id DESC")) {
            while (cursor.moveToNext()) books.add(fromCursor(cursor));
        } catch (RuntimeException broken) {
            // A damaged catalogue should leave the home screen empty rather than crash it.
            books.clear();
        }
        return books;
    }

    private SQLiteDatabase readable() {
        try {
            return db.getReadableDatabase();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private SQLiteDatabase writable() {
        try {
            return db.getWritableDatabase();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** True when another stored group (excluding {@code excludingId}) already answers to this name. */
    private boolean groupNameTaken(String clean, long excludingId) {
        if (ShelfGroup.sameName(clean, ShelfGroup.UNGROUPED_NAME)) return true;
        SQLiteDatabase database = readable();
        if (database == null) return true; // cannot verify: refuse rather than risk a duplicate
        return groupNameTaken(database, clean, excludingId);
    }

    private static boolean groupNameTaken(SQLiteDatabase database, String clean, long excludingId) {
        if (ShelfGroup.sameName(clean, ShelfGroup.UNGROUPED_NAME)) return true;
        try (Cursor cursor = database.query(GROUPS, new String[]{"id", "name"}, null, null,
                null, null, null)) {
            while (cursor.moveToNext()) {
                if (cursor.getLong(0) == excludingId) continue;
                if (ShelfGroup.sameName(cursor.isNull(1) ? null : cursor.getString(1), clean)) return true;
            }
        } catch (RuntimeException broken) {
            return true;
        }
        return false;
    }

    /** A stable, duplicate-free id list; invalid ids make the batch invalid. */
    private static List<Long> distinctBookIds(List<Long> requested) {
        List<Long> ids = new ArrayList<>();
        if (requested == null) return ids;
        for (Long id : requested) {
            if (id == null || id <= 0) {
                ids.clear();
                return ids;
            }
            if (!ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    /** Must run inside the caller's transaction; a missing row rolls the whole batch back. */
    private static boolean moveRows(SQLiteDatabase database, List<Long> ids, long groupId) {
        ContentValues values = new ContentValues();
        values.put("group_id", groupId);
        for (Long id : ids) {
            if (database.update(TABLE, values, "id = ?", new String[]{Long.toString(id)}) != 1) {
                return false;
            }
        }
        return true;
    }

    private static boolean groupExists(SQLiteDatabase database, long groupId) {
        if (groupId <= ShelfGroup.UNGROUPED_ID) return false;
        try (Cursor cursor = database.query(GROUPS, new String[]{"id"}, "id = ?",
                new String[]{Long.toString(groupId)}, null, null, null, "1")) {
            return cursor.moveToFirst();
        } catch (RuntimeException broken) {
            return false;
        }
    }

    private static List<Long> groupIds(SQLiteDatabase database) {
        List<Long> ids = new ArrayList<>();
        try (Cursor cursor = database.query(GROUPS, new String[]{"id"}, null, null,
                null, null, "sort_order ASC, id ASC")) {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (id > ShelfGroup.UNGROUPED_ID) ids.add(id);
            }
        } catch (RuntimeException broken) {
            ids.clear();
        }
        return ids;
    }

    private static int nextGroupOrder(SQLiteDatabase database) {
        try (Cursor cursor = database.rawQuery(
                "SELECT COALESCE(MAX(sort_order), 0) + 1 FROM " + GROUPS, null)) {
            return cursor.moveToFirst() ? Math.max(1, cursor.getInt(0)) : 1;
        } catch (RuntimeException broken) {
            return 1;
        }
    }

    private void update(ContentValues values, long id) {
        try {
            db.getWritableDatabase().update(TABLE, values, "id = ?", new String[]{Long.toString(id)});
        } catch (RuntimeException ignored) {
            // Position saving is best effort; a failed write must not interrupt reading.
        }
    }

    private Book findByHash(String hash) {
        SQLiteDatabase database = readable();
        if (database == null) return null;
        try (Cursor cursor = database.query(TABLE, COLUMNS, "hash = ?",
                new String[]{hash}, null, null, null, "1")) {
            return cursor.moveToFirst() ? fromCursor(cursor) : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    private String fileName(long id) {
        SQLiteDatabase database = readable();
        if (database == null) return null;
        try (Cursor cursor = database.query(TABLE, new String[]{"file"},
                "id = ?", new String[]{Long.toString(id)}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    /** Maps one row, defaulting columns a half-migrated database might still be missing. */
    private static Book fromCursor(Cursor cursor) {
        return new Book(
                longOr(cursor, "id", 0L),
                stringOr(cursor, "title", ""),
                stringOr(cursor, "author", ""),
                intOr(cursor, "chars", 0),
                intOr(cursor, "last_offset", 0),
                longOr(cursor, "last_read_at", 0L),
                longOr(cursor, "group_id", ShelfGroup.UNGROUPED_ID),
                longOr(cursor, "reading_millis", 0L),
                intOr(cursor, "chapter_count", 0),
                intOr(cursor, "current_chapter", 0));
    }

    private static int intOr(Cursor cursor, String column, int fallback) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getInt(index);
    }

    private static long longOr(Cursor cursor, String column, long fallback) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getLong(index);
    }

    private static String stringOr(Cursor cursor, String column, String fallback) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) return fallback;
        String value = cursor.getString(index);
        return value == null ? fallback : value;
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

    /** Output stream that counts the bytes handed to it, used to enforce the file size cap. */
    private static final class CountingOutputStream extends FilterOutputStream {
        long count;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        @Override public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            count += length;
        }
    }

    /** Lowercase hex SHA-256 of the raw bytes, or null if the platform lacks the digest. */
    private static String sha256(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            return null;
        }
    }

    private static String hex(byte[] digest) {
        StringBuilder text = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            text.append(Character.forDigit((value >> 4) & 0xf, 16));
            text.append(Character.forDigit(value & 0xf, 16));
        }
        return text.toString();
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context context) {
            super(context, "quietreader.db", null, SCHEMA_VERSION);
        }

        @Override public void onCreate(SQLiteDatabase database) {
            database.execSQL(CREATE_TABLE);
            database.execSQL(CREATE_GROUPS);
            createIndexes(database);
        }

        @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            // Non destructive: schema 2 only appends defaulted columns to `books` and adds `groups`.
            // Existing titles, hashes, reading offsets and timestamps are never rewritten.
            if (oldVersion < 2) upgradeToSchema2(database);
        }

        @Override public void onDowngrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            // Schema 2 is a strict superset of schema 1 (books keeps every original column), so an
            // older build can keep reading the same file instead of the helper recreating it.
        }

        private static void createIndexes(SQLiteDatabase database) {
            try {
                database.execSQL(CREATE_GROUP_NAME_INDEX);
                database.execSQL(CREATE_BOOK_GROUP_INDEX);
            } catch (RuntimeException ignored) {
                // Indexes are an optimisation; a failure must not abort the migration.
            }
        }

        /**
         * Applies schema 2 in full or not at all. The helper runs {@code onUpgrade} inside its own
         * transaction, so anything thrown here rolls the migration back and leaves the file on the
         * old schema version; the next open simply retries. That is why no step below swallows an
         * exception: committing schema 2 with a missing column would hand the app an empty shelf.
         */
        private static void upgradeToSchema2(SQLiteDatabase database) {
            for (String[] column : SCHEMA_2_COLUMNS) {
                // hasColumn is the only reason to skip an ALTER: the column is provably there
                // already. Any real ALTER failure (locked table, bad schema, exhausted disk) is
                // allowed to escape so the whole upgrade is rolled back instead of half applied.
                if (hasColumn(database, TABLE, column[0])) continue;
                database.execSQL("ALTER TABLE " + TABLE + " ADD COLUMN "
                        + column[0] + " " + column[1]);
            }
            database.execSQL(CREATE_GROUPS);
            createIndexes(database);
        }

        /**
         * True only when {@code table} provably contains {@code column}. Failing to inspect the
         * table is an error, not a "no": swallowing it would send the caller straight into an ALTER
         * whose failure used to be ignored too, and the version would still be bumped to 2.
         */
        private static boolean hasColumn(SQLiteDatabase database, String table, String column) {
            try (Cursor cursor = database.rawQuery("PRAGMA table_info(" + table + ")", null)) {
                int nameIndex = cursor.getColumnIndexOrThrow("name");
                while (cursor.moveToNext()) {
                    String name = cursor.getString(nameIndex);
                    if (name != null && name.equalsIgnoreCase(column)) return true;
                }
            }
            return false;
        }
    }
}
