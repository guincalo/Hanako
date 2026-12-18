package it.belloworld.mercurygram;

import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.secretmedia.EncryptedFileInputStream;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;

/**
 * Mercurygram saved-history media: copies the cached file of a message that is
 * being archived (deleted, or replaced by an edit, or a self-destructing media
 * that expires) into app-private storage ({@code files/mg_history_media/owned}), so it
 * survives a Telegram cache clear and keep-media cleanup.
 *
 * <p>Destination paths are decided up front ({@link #plan}) on the storage
 * queue from the message alone (no disk access) and stored in the history DB;
 * the copy itself runs later on a dedicated serial queue ({@link #copyAsync}).
 * File deletions for trimmed / cleared entries go through the same queue, so a
 * delete never overtakes the copy of the same file.</p>
 *
 * <p>When an entry is read back, {@link #apply} points the message's media at
 * the saved copy: photo sizes / document thumbs get a {@link MgFileLocation},
 * documents get {@code localPath} and {@code attachPath}. {@link #redirect} is
 * the {@code FileLoader.getPathToAttach} hook that resolves those.</p>
 */
public final class MgHistoryMedia {

    public static final String DIR_NAME = "mg_history_media";

    private static volatile File dir;
    private static volatile String dirPrefix;
    private static volatile DispatchQueue queue;

    private MgHistoryMedia() {
    }

    /** One planned copy: the message as archived plus its destination path(s). */
    public static final class Plan {
        public final int account;
        final long owner;
        public final TLRPC.Message message;
        public final String mediaPath;
        public final String thumbPath;

        Plan(int account, long owner, TLRPC.Message message, String mediaPath, String thumbPath) {
            this.account = account;
            this.owner = owner;
            this.message = message;
            this.mediaPath = mediaPath;
            this.thumbPath = thumbPath;
        }
    }

    public static File getDir() {
        File d = dir;
        if (d == null) {
            d = new File(ApplicationLoader.getFilesDirFixed(), DIR_NAME + "/owned");
            dirPrefix = d.getAbsolutePath() + File.separator;
            dir = d;
        }
        return d;
    }

    private static String getDirPrefix() {
        getDir();
        return dirPrefix;
    }

    private static DispatchQueue getQueue() {
        DispatchQueue q = queue;
        if (q == null) {
            synchronized (MgHistoryMedia.class) {
                q = queue;
                if (q == null) {
                    q = queue = new DispatchQueue("mgHistoryMedia");
                }
            }
        }
        return q;
    }

    private static TLRPC.MessageMedia mediaOf(TLRPC.Message m) {
        if (m == null || m.media == null) {
            return null;
        }
        return MessageObject.getMedia(m);
    }

    private static TLRPC.Photo photoOf(TLRPC.MessageMedia media) {
        if (media instanceof TLRPC.TL_messageMediaPhoto && media.photo != null
                && !(media.photo instanceof TLRPC.TL_photoEmpty) && !media.photo.sizes.isEmpty()) {
            return media.photo;
        }
        return null;
    }

    private static TLRPC.Document documentOf(TLRPC.MessageMedia media) {
        if (media instanceof TLRPC.TL_messageMediaDocument && media.document != null
                && !(media.document instanceof TLRPC.TL_documentEmpty)) {
            return media.document;
        }
        return null;
    }

    /** Photo, video, voice, round video, GIF, sticker or file media that can be copied. */
    public static boolean hasSavableMedia(TLRPC.Message m) {
        TLRPC.MessageMedia media = mediaOf(m);
        return photoOf(media) != null || documentOf(media) != null;
    }

    /** True when both messages carry the same photo / document (or neither has one). */
    public static boolean sameMedia(TLRPC.Message a, TLRPC.Message b) {
        TLRPC.MessageMedia ma = mediaOf(a);
        TLRPC.MessageMedia mb = mediaOf(b);
        TLRPC.Photo pa = photoOf(ma);
        TLRPC.Photo pb = photoOf(mb);
        if (pa != null || pb != null) {
            return pa != null && pb != null && pa.id == pb.id;
        }
        TLRPC.Document da = documentOf(ma);
        TLRPC.Document db = documentOf(mb);
        if (da != null || db != null) {
            return da != null && db != null && da.id == db.id;
        }
        return true;
    }

    private static boolean isFileSize(TLRPC.PhotoSize s) {
        return s != null && s.location != null
                && !(s instanceof TLRPC.TL_photoStrippedSize)
                && !(s instanceof TLRPC.TL_photoPathSize);
    }

    /** Largest real (downloadable) thumbnail of a document, or null. */
    private static TLRPC.PhotoSize pickThumb(TLRPC.Document document) {
        if (document == null || document.thumbs == null) {
            return null;
        }
        TLRPC.PhotoSize best = null;
        for (int i = 0; i < document.thumbs.size(); i++) {
            TLRPC.PhotoSize s = document.thumbs.get(i);
            if (!isFileSize(s) || s instanceof TLRPC.TL_photoCachedSize) {
                continue;
            }
            if (best == null || s.w * s.h > best.w * best.h) {
                best = s;
            }
        }
        return best;
    }

    private static String extOf(TLRPC.Document document) {
        String name = FileLoader.getAttachFileName(document);
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || name.length() - dot > 8) {
            return "";
        }
        return name.substring(dot).replace(File.separatorChar, '_');
    }

    /**
     * Decide where the media of {@code m} will be saved. No disk access, safe on
     * the storage queue. Returns null when the message has nothing to copy.
     */
    public static Plan plan(int account, long owner, long dialogId, TLRPC.Message m, String tag) {
        TLRPC.MessageMedia media = mediaOf(m);
        TLRPC.Photo photo = photoOf(media);
        TLRPC.Document document = documentOf(media);
        if (photo == null && document == null) {
            return null;
        }
        // hanako 2.01: deleted / edited copies are named by the photo / document id, so the
        // same picture posted many times (welcome spam, forwards) is stored once. View-once
        // copies ("x" tag) keep the per-message name the deleted-media browser reads.
        String base = tag.startsWith("x") ? "a" + (-owner) + "_" + dialogId + "_" + m.id + "_" + tag
                : "h" + (-owner) + "_" + (document != null ? document.id : photo.id);
        File d = getDir();
        String mediaPath;
        String thumbPath = null;
        if (document != null) {
            mediaPath = new File(d, base + extOf(document)).getAbsolutePath();
            if (pickThumb(document) != null) {
                thumbPath = new File(d, base + "_thumb.jpg").getAbsolutePath();
            }
        } else {
            mediaPath = new File(d, base + ".jpg").getAbsolutePath();
        }
        return new Plan(account, owner, m, mediaPath, thumbPath);
    }

    public static void copyAsync(Collection<Plan> plans) {
        if (plans == null || plans.isEmpty()) {
            return;
        }
        final ArrayList<Plan> copy = new ArrayList<>(plans);
        getQueue().postRunnable(() -> {
            ArrayList<String> missing = new ArrayList<>();
            for (int i = 0; i < copy.size(); i++) {
                Plan p = copy.get(i);
                if (!runCopy(p) && p != null && p.mediaPath != null) {
                    missing.add(p.mediaPath);
                }
            }
            // hanako 2.01: say "not downloaded" instead of pointing at a file that is not there
            MgMessageHistory.getInstance().markNotDownloaded(missing);
            MgMessageHistory.getInstance().enforceMediaCap(false); // hanako 2.01: storage limit
        });
    }

    /** Copies the planned file(s) on the calling thread; false when the media file was not on the device. */
    public static boolean runCopy(Plan p) {
        if (p == null || !PlusUtil.ownsArchive(p.account, p.owner)) {
            return false;
        }
        boolean ok = false;
        try {
            TLRPC.MessageMedia media = mediaOf(p.message);
            TLRPC.Photo photo = photoOf(media);
            TLRPC.Document document = documentOf(media);
            FileLoader fl = FileLoader.getInstance(p.account);
            ArrayList<File> candidates = new ArrayList<>();
            candidates.add(fl.getPathToMessage(p.message));
            candidates.add(fl.getPathToMessage(p.message, true, true));
            if (photo != null) {
                for (int i = photo.sizes.size() - 1; i >= 0; i--) {
                    TLRPC.PhotoSize s = photo.sizes.get(i);
                    if (isFileSize(s)) {
                        candidates.add(fl.getPathToAttach(s, null, false, true));
                        candidates.add(fl.getPathToAttach(s, null, true, true));
                    }
                }
            } else if (document != null) {
                candidates.add(fl.getPathToAttach(document, null, false, true));
                candidates.add(fl.getPathToAttach(document, null, true, true));
            }
            long max = MgDeletedRetention.getMediaMax();
            if (p.mediaPath == null || !copyFirst(candidates, new File(p.mediaPath), max)) {
                return false;
            }
            ok = true;
            TLRPC.PhotoSize thumb = pickThumb(document);
            if (p.thumbPath != null && thumb != null) {
                ArrayList<File> thumbCandidates = new ArrayList<>();
                thumbCandidates.add(fl.getPathToAttach(thumb, null, true, true));
                thumbCandidates.add(fl.getPathToAttach(thumb, null, false, true));
                copyFirst(thumbCandidates, new File(p.thumbPath), max);
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return ok;
    }

    // Metadata can be absent or stale. Check the actual file before opening it.
    static boolean copyFirst(ArrayList<File> candidates, File dest, long max) {
        if (max == 0) return false;
        if (dest.exists()) {
            return dest.isFile() && dest.length() > 0 && (max < 0 || dest.length() <= max);
        }
        for (File src : candidates) {
            if (src == null || src.getPath().isEmpty()) continue;
            File key = null;
            if (!src.isFile() || src.length() == 0) {
                src = new File(src.getAbsolutePath() + ".enc");
                if (!src.isFile()) continue;
                key = new File(FileLoader.getInternalCacheDir(), src.getName() + ".key");
                if (!key.isFile()) continue;
            }
            long size = src.length();
            if (size <= 0 || (max > 0 && size > max)) return false;
            if (copyStream(src, key, dest, size)) return true;
        }
        return false;
    }

    private static boolean copyStream(File src, File keyFile, File dest, long remaining) {
        File parent = dest.getParentFile();
        if (parent == null) return false;
        if (!parent.exists()) parent.mkdirs();
        // An existing media file can itself end in .tmp. Never truncate a name we did not create.
        File tmp;
        try {
            tmp = File.createTempFile("mg-copy-", ".tmp", parent);
        } catch (IOException e) {
            FileLog.e(e);
            return false;
        }
        boolean ok = false;
        try (InputStream in = keyFile != null ? new EncryptedFileInputStream(src, keyFile) : new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int read;
            while ((read = in.read(buf, 0, buf.length)) > 0) {
                remaining -= read;
                if (remaining < 0) break;
                out.write(buf, 0, read);
            }
            if (remaining == 0) {
                out.getFD().sync();
                ok = true;
            }
        } catch (Throwable e) {
            ok = false;
            FileLog.e(e);
        }
        if (ok) ok = tmp.renameTo(dest);
        if (!ok) tmp.delete();
        return ok;
    }

    // The writer only generates direct children here. Do not follow a link into the legacy directory.
    static File ownedMediaFile(String path) {
        String prefix = getDirPrefix();
        if (path == null || !path.startsWith(prefix)
                || path.indexOf(File.separatorChar, prefix.length()) != -1) return null;
        File file = new File(path);
        if (!file.isFile()) return null;
        try {
            File expected = new File(ApplicationLoader.getFilesDirFixed().getCanonicalFile(), DIR_NAME + "/owned");
            return file.getCanonicalFile().equals(new File(expected, file.getName())) ? file : null;
        } catch (IOException e) {
            FileLog.e(e);
            return null;
        }
    }

    /** Deletes saved files (paths from trimmed / forgotten entries) after any pending copy. */
    public static void deleteAsync(Collection<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        final ArrayList<String> copy = new ArrayList<>(paths);
        getQueue().postRunnable(() -> {
            LinkedHashSet<String> candidates = new LinkedHashSet<>();
            for (String path : copy) {
                if (ownedMediaFile(path) != null) candidates.add(path);
            }
            // Even per-message files and thumbnails can be referenced by an unassigned old row.
            MgMessageHistory.getInstance().removeReferencedMediaPaths(candidates, false);
            for (String path : candidates) {
                try {
                    new File(path).delete();
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
        });
    }

    /** Cap and retention jobs on globalQueue enqueue deletions on the file queue. Wait behind both. */
    public static void measureAsync(long owner, Utilities.Callback<Long> result) {
        Utilities.globalQueue.postRunnable(() -> getQueue().postRunnable(() -> {
            long bytes = 0;
            File[] files = getDir().listFiles();
            if (files != null) {
                String shared = "h" + (-owner) + "_", single = "a" + (-owner) + "_";
                for (File file : files) {
                    String name = file.getName();
                    if (name.startsWith(shared) || name.startsWith(single)) bytes += file.length();
                }
            }
            result.run(bytes);
        }));
    }

    private static boolean exists(String path) {
        return !TextUtils.isEmpty(path) && new File(path).isFile();
    }

    /**
     * Points a message rebuilt from the history DB at its saved media copies,
     * and strips self-destruct state so the kept copy shows like a normal
     * message. Call off the UI thread (checks the files exist).
     */
    public static void apply(TLRPC.Message m, String mediaPath, String thumbPath) {
        if (m == null) {
            return;
        }
        m.ttl = 0;
        m.destroyTime = 0;
        m.destroyTimeMillis = 0;
        TLRPC.MessageMedia media = mediaOf(m);
        if (media == null) {
            return;
        }
        TLRPC.Photo photo = photoOf(media);
        TLRPC.Document document = documentOf(media);
        if (exists(mediaPath)) {
            if (photo != null) {
                for (int i = 0; i < photo.sizes.size(); i++) {
                    TLRPC.PhotoSize s = photo.sizes.get(i);
                    if (isFileSize(s) && !(s.location instanceof MgFileLocation)) {
                        s.location = new MgFileLocation(s.location, mediaPath);
                    }
                }
            } else if (document != null) {
                document.localPath = mediaPath;
                m.attachPath = mediaPath;
            }
            // A saved view-once / timed media is shown as a normal one.
            media.ttl_seconds = 0;
        }
        if (document != null && exists(thumbPath)) {
            for (int i = 0; i < document.thumbs.size(); i++) {
                TLRPC.PhotoSize s = document.thumbs.get(i);
                if (isFileSize(s) && !(s instanceof TLRPC.TL_photoCachedSize) && !(s.location instanceof MgFileLocation)) {
                    s.location = new MgFileLocation(s.location, thumbPath);
                }
            }
        }
    }

    /**
     * FileLoader.getPathToAttach hook: resolves objects that {@link #apply}
     * pointed at a saved copy. Returns null (fall through to the normal path)
     * for everything else, or when the saved copy is gone.
     */
    public static File redirect(TLObject attach) {
        String path = null;
        if (attach instanceof TLRPC.PhotoSize) {
            TLRPC.FileLocation loc = ((TLRPC.PhotoSize) attach).location;
            if (loc instanceof MgFileLocation) {
                path = ((MgFileLocation) loc).path;
            }
        } else if (attach instanceof MgFileLocation) {
            path = ((MgFileLocation) attach).path;
        } else if (attach instanceof TLRPC.Document) {
            String lp = ((TLRPC.Document) attach).localPath;
            if (lp != null && lp.startsWith(getDirPrefix())) {
                path = lp;
            }
        } else if (attach instanceof TLRPC.Photo) {
            ArrayList<TLRPC.PhotoSize> sizes = ((TLRPC.Photo) attach).sizes;
            if (sizes != null) {
                for (int i = 0; i < sizes.size(); i++) {
                    TLRPC.PhotoSize s = sizes.get(i);
                    if (s != null && s.location instanceof MgFileLocation) {
                        path = ((MgFileLocation) s.location).path;
                        break;
                    }
                }
            }
        }
        if (path == null) {
            return null;
        }
        File f = new File(path);
        return f.exists() ? f : null;
    }
}
