package it.belloworld.mercurygram;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;

import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** A read-only view of the pre-owner-key archive. The old slot is never interpreted as an account. */
public final class HanakoLegacyArchive {
    private static final int PAGE_SIZE = 24;
    // Android's default corruption handler deletes the database, even after a read-only open.
    static final DatabaseErrorHandler PRESERVE_DAMAGED_ARCHIVE = ignored -> {};

    public enum Kind {
        DELETED("mg_message_history.db", "deleted_messages"),
        EDITS("mg_message_history.db", "edited_messages"),
        VANISHED("plus_f07_dialogs.db", "deleted_dialogs");

        final String database;
        final String table;

        Kind(String database, String table) {
            this.database = database;
            this.table = table;
        }
    }

    public static final class Item {
        public final long savedAt;
        public final String title;
        public final String text;
        public final boolean unreadable;
        public final String media;
        public final String thumb;

        Item(long savedAt, String title, String text, boolean unreadable, String media, String thumb) {
            this.savedAt = savedAt;
            this.title = title;
            this.text = text;
            this.unreadable = unreadable;
            this.media = media;
            this.thumb = thumb;
        }
    }

    public static final class Page {
        public final List<Item> items = new ArrayList<>();
        public Long more;
    }

    private HanakoLegacyArchive() {}

    static String query(Kind kind, boolean older) {
        String fields = kind == Kind.VANISHED ? "title, last_text" : "CASE WHEN length(data)<=262144 THEN data END, media_path, thumb_path";
        return "SELECT rowid, when_ms, " + fields + " FROM " + kind.table
                + " WHERE ((typeof(account)='integer' AND account >= 0) OR account IS NULL)" + (older ? " AND rowid < ?" : "")
                + " ORDER BY rowid DESC LIMIT " + (PAGE_SIZE + 1);
    }

    public static Page read(Context context, Kind kind, Long before) throws IOException {
        Page page = new Page();
        File file = context.getDatabasePath(kind.database);
        if (!file.isFile()) {
            if (file.exists() || new File(file.getPath() + "-wal").exists() || new File(file.getPath() + "-journal").exists()) {
                throw new IOException("old archive is not readable");
            }
            return page;
        }
        boolean[] corrupt = {false};
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, ignored -> corrupt[0] = true);
             Cursor c = db.rawQuery(query(kind, before != null),
                     before == null ? null : new String[]{Long.toString(before)})) {
            long last = 0;
            while (c.moveToNext()) {
                if (page.items.size() == PAGE_SIZE) {
                    page.more = last;
                    break;
                }
                last = c.getLong(0);
                if (kind == Kind.VANISHED) {
                    page.items.add(new Item(c.getLong(1), c.getString(2), c.getString(3), false, null, null));
                } else {
                    TLRPC.Message message = MgMessageHistory.deserialize(c.getBlob(2));
                    page.items.add(new Item(c.getLong(1), null, message == null ? null : message.message,
                            message == null, c.getString(3), c.getString(4)));
                }
            }
        }
        if (corrupt[0]) throw new IOException("old archive is damaged");
        return page;
    }

    /** Resolve only stored media directly under the original app-private archive directory. */
    public static File mediaFile(Context context, String path) throws IOException {
        if (path == null) return null;
        File root = new File(context.getFilesDir().getCanonicalFile(), MgHistoryMedia.DIR_NAME);
        File file = new File(path);
        File expected = new File(root, file.getName());
        return expected.equals(file.getCanonicalFile()) && expected.isFile() ? expected : null;
    }

    public static void copyMedia(Context context, String path, OutputStream out) throws IOException {
        File file = mediaFile(context, path);
        if (file == null) throw new IOException("old archive media missing");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            long remaining = file.length();
            for (int n; (n = in.read(buffer)) != -1;) {
                if (n > remaining) throw new IOException("old media changed during copy");
                out.write(buffer, 0, n);
                remaining -= n;
            }
            if (remaining != 0) throw new IOException("incomplete media copy");
        }
    }
}
