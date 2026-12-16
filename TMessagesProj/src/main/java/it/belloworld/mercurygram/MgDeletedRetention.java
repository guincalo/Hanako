package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * hanako: how long saved deleted / edited messages are kept, modelled on
 * Telegram's Storage usage → "Keep media": one period per chat type (private
 * chats, groups, channels) plus per-chat exceptions. A period can also be
 * "Don't save", which stops archiving for that type / chat altogether.
 *
 * <p>The clock is the time the copy was saved (deletion or edit), not the
 * message date: "1 week" keeps a deleted message for a week after it was
 * deleted. Defaults are Forever everywhere, which is the old behaviour.</p>
 *
 * <p>Per account, like the main toggle. Pruning is local only.</p>
 */
public final class MgDeletedRetention {

    public static final int TYPE_PRIVATE = 0;
    public static final int TYPE_GROUP = 1;
    public static final int TYPE_CHANNEL = 2;
    public static final int TYPE_COUNT = 3;

    /** Keep forever. */
    public static final int KEEP_FOREVER = 0;
    /** Don't save at all. */
    public static final int KEEP_OFF = -1;
    /** Exception value meaning "use the chat type's period" (only used by the chat menu). */
    public static final int KEEP_DEFAULT = -2;
    /** Periods offered, in days (plus FOREVER and OFF). */
    public static final int[] PERIODS = {KEEP_FOREVER, 365, 30, 7, 1};

    private static final String PREFS = "hanako_deleted_retention";
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    private static final long PRUNE_EVERY_MS = 6L * 60 * 60 * 1000;

    private static final long[] lastPrune = new long[UserConfig.MAX_ACCOUNT_COUNT];
    private static final long[] pruneOwners = new long[UserConfig.MAX_ACCOUNT_COUNT];
    private static final long[] exceptionOwners = new long[UserConfig.MAX_ACCOUNT_COUNT];
    private static final long[] ruleOwners = new long[UserConfig.MAX_ACCOUNT_COUNT];
    private static volatile Boolean legacyRules;

    /** account -> dialogId -> {type, value}; loaded lazily, written through. */
    @SuppressWarnings("unchecked")
    private static final LinkedHashMap<Long, int[]>[] exceptions = new LinkedHashMap[UserConfig.MAX_ACCOUNT_COUNT];

    private MgDeletedRetention() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- chat type ----

    private static final int TYPE_UNKNOWN = -1;

    /** Keep the existing group bucket for menus and exception lists only. */
    public static int typeOf(int account, long dialogId) {
        int type = cachedType(account, dialogId);
        return type == TYPE_UNKNOWN ? TYPE_GROUP : type;
    }

    private static int cachedType(int account, long dialogId) {
        if (DialogObject.isUserDialog(dialogId) || DialogObject.isEncryptedDialog(dialogId)) {
            return TYPE_PRIVATE;
        }
        TLRPC.Chat chat = MessagesController.getInstance(account).getChat(-dialogId);
        if (chat == null && DialogObject.isChatDialog(dialogId)) {
            return TYPE_UNKNOWN;
        }
        return ChatObject.isChannelAndNotMegaGroup(chat) ? TYPE_CHANNEL : TYPE_GROUP;
    }

    // ---- per-type periods ----

    // Old per-slot policies may include private chat IDs or a “never save” rule.
    // Neither claim them on login nor silently replace restrictions with “forever”.
    private static boolean hasLegacyRules() {
        Boolean cached = legacyRules;
        if (cached != null) return cached;
        for (Map.Entry<String, ?> entry : prefs().getAll().entrySet()) {
            String key = entry.getKey();
            if ((key.matches("[rx][0-9]+") && !"".equals(entry.getValue()))
                    || key.matches("mo[0-9]+_.*")
                    || (key.matches("t[0-9]+_[0-9]+") && !Integer.valueOf(KEEP_FOREVER).equals(entry.getValue()))) {
                legacyRules = true;
                return true;
            }
        }
        legacyRules = false;
        return false;
    }

    public static boolean needsPeriodReview(int account) {
        if (!hasLegacyRules()) return false;
        long owner = PlusUtil.archiveOwner(account);
        for (int type = 0; type < TYPE_COUNT; type++) {
            if (!prefs().contains("t" + owner + "_" + type)) return true;
        }
        return false;
    }

    public static int getTypePeriod(int account, int type) {
        long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return KEEP_OFF;
        return prefs().getInt("t" + owner + "_" + type, hasLegacyRules() ? KEEP_OFF : KEEP_FOREVER);
    }

    public static void setTypePeriod(int account, int type, int period) {
        long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return;
        prefs().edit().putInt("t" + owner + "_" + type, period).apply();
        requestPrune(account, true);
    }

    // ---- exceptions ----

    private static LinkedHashMap<Long, int[]> exc(int account) {
        synchronized (exceptions) {
            long owner = PlusUtil.archiveOwner(account);
            LinkedHashMap<Long, int[]> m = exceptions[account];
            if (m == null || exceptionOwners[account] != owner) {
                m = new LinkedHashMap<>();
                String raw = prefs().getString("x" + owner, "");
                if (raw != null && !raw.isEmpty()) {
                    for (String part : raw.split(";")) {
                        String[] f = part.split(":");
                        if (f.length != 3) {
                            continue;
                        }
                        try {
                            m.put(Long.parseLong(f[0]), new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])});
                        } catch (NumberFormatException ignore) {
                        }
                    }
                }
                exceptionOwners[account] = owner;
                exceptions[account] = m;
            }
            return m;
        }
    }

    private static void saveExc(int account) {
        final long owner = PlusUtil.archiveOwner(account);
        StringBuilder sb = new StringBuilder();
        synchronized (exceptions) {
            for (Map.Entry<Long, int[]> e : exc(account).entrySet()) {
                if (sb.length() > 0) {
                    sb.append(';');
                }
                sb.append(e.getKey()).append(':').append(e.getValue()[0]).append(':').append(e.getValue()[1]);
            }
        }
        if (PlusUtil.ownsArchive(account, owner)) prefs().edit().putString("x" + owner, sb.toString()).apply();
    }

    /** The chat's own period, or {@link #KEEP_DEFAULT} when it has no exception. */
    public static int getException(int account, long dialogId) {
        synchronized (exceptions) {
            int[] v = exc(account).get(dialogId);
            return v != null ? v[1] : KEEP_DEFAULT;
        }
    }

    /** Sets (or with {@link #KEEP_DEFAULT} removes) a chat's exception. */
    public static void setException(int account, long dialogId, int period) {
        synchronized (exceptions) {
            if (period == KEEP_DEFAULT) {
                exc(account).remove(dialogId);
            } else {
                exc(account).put(dialogId, new int[]{typeOf(account, dialogId), period});
            }
        }
        saveExc(account);
        requestPrune(account, true);
    }

    /** Dialog ids with an exception of the given type, in the order they were added. */
    public static ArrayList<Long> exceptionsOf(int account, int type) {
        ArrayList<Long> out = new ArrayList<>();
        synchronized (exceptions) {
            for (Map.Entry<Long, int[]> e : exc(account).entrySet()) {
                if (e.getValue()[0] == type) {
                    out.add(e.getKey());
                }
            }
        }
        Collections.reverse(out); // newest first, like Telegram's list
        return out;
    }

    public static void clearExceptions(int account, int type) {
        synchronized (exceptions) {
            exc(account).entrySet().removeIf(e -> e.getValue()[0] == type);
        }
        saveExc(account);
    }

    // ---- effective rule ----

    /** Use a chat's exception first. An unloaded chat needs matching group and channel rules. */
    public static int periodFor(int account, long dialogId) {
        int e = getException(account, dialogId);
        if (e != KEEP_DEFAULT) {
            return e;
        }
        int type = cachedType(account, dialogId);
        if (type != TYPE_UNKNOWN) {
            return getTypePeriod(account, type);
        }
        int group = getTypePeriod(account, TYPE_GROUP);
        return group == getTypePeriod(account, TYPE_CHANNEL) ? group : KEEP_OFF;
    }

    /** Whether new deletions / edits in this chat are saved at all. */
    public static boolean shouldSave(int account, long dialogId) {
        return periodFor(account, dialogId) != KEEP_OFF;
    }

    /**
     * Saved copies older than this (ms since epoch, by save time) are dropped;
     * 0 keeps everything. "Don't save" only stops new copies: what is already
     * saved stays until the user clears it (never delete data on a toggle).
     * Returns 0 when the chat type is unknown and it has no exception, so
     * nothing is deleted on a guess.
     */
    public static long cutoffFor(int account, long dialogId, long now) {
        int e = getException(account, dialogId);
        int period;
        if (e != KEEP_DEFAULT) {
            period = e;
        } else {
            int type = cachedType(account, dialogId);
            if (type == TYPE_UNKNOWN) {
                return 0;
            }
            period = getTypePeriod(account, type);
        }
        if (period == KEEP_FOREVER || period == KEEP_OFF) {
            return 0;
        }
        return now - period * DAY_MS;
    }

    private static boolean isTimed(int period) {
        return period > 0;
    }

    /** True when no rule of the account has a time limit (no pruning ever needed). */
    public static boolean keepsEverything(int account) {
        for (int t = 0; t < TYPE_COUNT; t++) {
            if (isTimed(getTypePeriod(account, t))) {
                return false;
            }
        }
        synchronized (exceptions) {
            for (int[] v : exc(account).values()) {
                if (isTimed(v[1])) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Drops copies past their period, at most every 6 hours unless forced.
     * Runs on a background queue.
     */
    public static void requestPrune(int account, boolean force) {
        if (account < 0 || account >= lastPrune.length) {
            return;
        }
        long now = System.currentTimeMillis();
        final long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return;
        synchronized (lastPrune) {
            if (!force && pruneOwners[account] == owner && now - lastPrune[account] < PRUNE_EVERY_MS) {
                return;
            }
            lastPrune[account] = now;
            pruneOwners[account] = owner;
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                MgMessageHistory.getInstance().enforceMediaCap(false);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
        if (keepsEverything(account)) {
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                if (PlusUtil.ownsArchive(account, owner)) MgMessageHistory.getInstance().pruneByRetention(account);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    // ---- media of deleted / edited messages (hanako 2.01) ----
    //
    // Everything is kept, stickers and GIFs included, with three plain limits the user can see:
    //  1. the size limit for one file (or "don't keep media"),
    //  2. keep rules per chat / person (see below), which can leave out media types,
    //  3. the storage limit: over it, the oldest copies are dropped first (the messages stay).
    // Only files already on the device are copied; nothing is downloaded again. Copies are shared
    // by photo / document id, so a picture or sticker posted a hundred times is stored once.
    // Every message whose media was not kept gets a reason (NOTE_*), shown in the media browser.

    /** Why a message's media was not kept (media_note column); 0 = kept. */
    public static final int NOTE_KEPT = 0;
    public static final int NOTE_MEDIA_OFF = 1;
    public static final int NOTE_TOO_BIG = 2;
    public static final int NOTE_CHAT_OFF = 3;
    public static final int NOTE_NOT_DOWNLOADED = 4;
    public static final int NOTE_PRUNED = 5;
    public static final int NOTE_COUNT = 6;

    /** Size limit choices for one copied file, bytes; 0 = don't copy media, -1 = any size. */
    public static final long[] MEDIA_MAX = {0, 5L << 20, 20L << 20, 100L << 20, -1};
    /** Storage limit choices for all copies together, bytes; 0 = no limit. */
    public static final long[] MEDIA_CAP = {250L << 20, 1L << 30, 5L << 30, 0};

    public static long getMediaMax() {
        return prefs().getLong("media_max", 20L << 20);
    }

    public static void setMediaMax(long v) {
        prefs().edit().putLong("media_max", v).apply();
    }

    public static long getMediaCap() {
        return prefs().getLong("media_cap", 1L << 30);
    }

    public static void setMediaCap(long v) {
        prefs().edit().putLong("media_cap", v).apply();
        Utilities.globalQueue.postRunnable(() -> MgMessageHistory.getInstance().enforceMediaCap(true));
    }

    public static String mediaMaxLabel(long v) {
        if (v == 0) {
            return LocaleController.getString(R.string.HanakoDeletedMediaNone);
        }
        if (v < 0) {
            return LocaleController.getString(R.string.HanakoDeletedMediaAny);
        }
        return LocaleController.formatString(R.string.HanakoDeletedMediaUpTo, org.telegram.messenger.AndroidUtilities.formatFileSize(v));
    }

    public static String mediaCapLabel(long v) {
        return v <= 0 ? LocaleController.getString(R.string.HanakoDeletedMediaNoCap)
                : org.telegram.messenger.AndroidUtilities.formatFileSize(v);
    }

    // ---- keep rules (hanako 2.02): what to keep, per chat and / or per person ----
    //
    // A rule is (chat, person, what). chat 0 = every chat, person 0 = everyone in the chat.
    // The most specific rule wins: chat + person, then person in every chat, then the chat;
    // without a rule everything is kept (the global switches above still apply).

    public static final int KEEP_TEXT = 1;
    public static final int KEEP_PHOTO = 2;
    public static final int KEEP_VIDEO = 4; // videos and GIFs
    public static final int KEEP_STICKER = 8;
    public static final int KEEP_VOICE = 16; // voice and round video messages
    public static final int KEEP_FILE = 32; // files and music
    public static final int KEEP_MEDIA = KEEP_PHOTO | KEEP_VIDEO | KEEP_STICKER | KEEP_VOICE | KEEP_FILE;
    public static final int KEEP_ALL = KEEP_TEXT | KEEP_MEDIA;

    public static final class Rule {
        public final long chat;
        public final long user;
        public final int keep;

        Rule(long chat, long user, int keep) {
            this.chat = chat;
            this.user = user;
            this.keep = keep;
        }
    }

    @SuppressWarnings("unchecked")
    private static final LinkedHashMap<String, Rule>[] rules = new LinkedHashMap[UserConfig.MAX_ACCOUNT_COUNT];

    private static LinkedHashMap<String, Rule> ruleMap(int account) {
        synchronized (rules) {
            long owner = PlusUtil.archiveOwner(account);
            LinkedHashMap<String, Rule> m = rules[account];
            if (m != null && ruleOwners[account] == owner) {
                return m;
            }
            m = new LinkedHashMap<>();
            String raw = prefs().getString("r" + owner, "");
            for (String part : raw.split(";")) {
                String[] f = part.split(":");
                if (f.length == 3) {
                    try {
                        Rule r = new Rule(Long.parseLong(f[0]), Long.parseLong(f[1]), Integer.parseInt(f[2]));
                        m.put(r.chat + ":" + r.user, r);
                    } catch (NumberFormatException ignore) {
                    }
                }
            }
            ruleOwners[account] = owner;
            rules[account] = m;
            return m;
        }
    }

    private static void saveRules(int account) {
        final long owner = PlusUtil.archiveOwner(account);
        StringBuilder sb = new StringBuilder();
        synchronized (rules) {
            for (Rule r : ruleMap(account).values()) {
                if (sb.length() > 0) sb.append(';');
                sb.append(r.chat).append(':').append(r.user).append(':').append(r.keep);
            }
        }
        if (PlusUtil.ownsArchive(account, owner)) prefs().edit().putString("r" + owner, sb.toString()).apply();
    }

    /** Every rule of the account, newest first. */
    public static ArrayList<Rule> rules(int account) {
        ArrayList<Rule> out;
        synchronized (rules) {
            out = new ArrayList<>(ruleMap(account).values());
        }
        Collections.reverse(out);
        return out;
    }

    /** The rule for exactly this chat and person, or null. */
    public static Rule getRule(int account, long chat, long user) {
        synchronized (rules) {
            return ruleMap(account).get(chat + ":" + user);
        }
    }

    /** Saves a rule; keep &lt; 0 removes it. */
    public static void setRule(int account, long chat, long user, int keep) {
        synchronized (rules) {
            LinkedHashMap<String, Rule> m = ruleMap(account);
            String key = chat + ":" + user;
            m.remove(key);
            if (keep >= 0) {
                m.put(key, new Rule(chat, user, keep));
            }
        }
        saveRules(account);
    }

    /** What is kept for a message from {@code user} in {@code chat} (KEEP_* bits). */
    public static int keepFor(int account, long chat, long user) {
        synchronized (rules) {
            LinkedHashMap<String, Rule> m = ruleMap(account);
            Rule r = user != 0 ? m.get(chat + ":" + user) : null;
            if (r == null && user != 0) r = m.get("0:" + user);
            if (r == null) r = m.get(chat + ":0");
            return r != null ? r.keep : KEEP_ALL;
        }
    }

    /** Who sent a message: the sender peer, else the private chat's peer; 0 when unknown. */
    public static long senderOf(long dialogId, TLRPC.Message m) {
        long from = m != null ? MessageObject.getFromChatId(m) : 0;
        return from != 0 ? from : (DialogObject.isUserDialog(dialogId) ? dialogId : 0);
    }

    /** KEEP_* bit of a message's media, 0 for text-only messages. */
    public static int mediaKind(TLRPC.Message m) {
        TLRPC.MessageMedia media = MessageObject.getMedia(m);
        if (media instanceof TLRPC.TL_messageMediaPhoto) {
            return KEEP_PHOTO;
        }
        if (media instanceof TLRPC.TL_messageMediaDocument && media.document != null) {
            TLRPC.Document d = media.document;
            if (MessageObject.isStickerDocument(d) || MessageObject.isAnimatedStickerDocument(d, true) || MessageObject.isVideoStickerDocument(d)) {
                return KEEP_STICKER;
            }
            if (MessageObject.isVoiceDocument(d) || MessageObject.isRoundVideoDocument(d)) {
                return KEEP_VOICE;
            }
            if (MessageObject.isVideoDocument(d) || MessageObject.isGifDocument(d)) {
                return KEEP_VIDEO;
            }
            return KEEP_FILE;
        }
        return 0;
    }

    /** Whether a deleted / edited message is kept at all under the rules. */
    public static boolean keepsMessage(int keep, TLRPC.Message m) {
        int kind = mediaKind(m);
        return (keep & KEEP_TEXT) != 0 || kind != 0 && (keep & kind) != 0;
    }

    /** "Text, photos, stickers" / "Nothing" for a rule. */
    public static String keepLabel(int keep) {
        if (keep == KEEP_ALL) {
            return LocaleController.getString(R.string.HanakoRuleKeepAll);
        }
        if (keep == 0) {
            return LocaleController.getString(R.string.HanakoRuleKeepNothing);
        }
        final int[] bits = {KEEP_TEXT, KEEP_PHOTO, KEEP_VIDEO, KEEP_STICKER, KEEP_VOICE, KEEP_FILE};
        final int[] names = {R.string.HanakoRuleText, R.string.PlusF20FilterPhotos, R.string.PlusF20FilterVideos,
                R.string.PlusF20FilterStickers, R.string.HanakoRuleVoice, R.string.PlusF20FilterFiles};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bits.length; i++) {
            if ((keep & bits[i]) != 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(LocaleController.getString(names[i]));
            }
        }
        return sb.toString();
    }

    /**
     * Messages not worth keeping at all: service notices ("X joined", pins, title changes).
     * Everything people send, bots included, is kept.
     */
    public static boolean skipMessage(int account, long dialogId, TLRPC.Message m) {
        return m == null || m instanceof TLRPC.TL_messageService;
    }

    /**
     * Whether the media of this message is copied when it is deleted / edited away
     * ({@code keep} = {@link #keepFor} of its chat and sender):
     * {@link #NOTE_KEPT}, or the NOTE_* reason it is not.
     */
    public static int mediaNote(int account, long dialogId, TLRPC.Message m, int keep) {
        long max = getMediaMax();
        if (max == 0) {
            return NOTE_MEDIA_OFF;
        }
        if ((keep & mediaKind(m)) == 0) {
            return NOTE_CHAT_OFF; // a keep rule for this chat or person leaves this media type out
        }
        TLRPC.MessageMedia media = MessageObject.getMedia(m);
        long size = 0;
        if (media instanceof TLRPC.TL_messageMediaDocument && media.document != null) {
            size = media.document.size;
        } else if (media instanceof TLRPC.TL_messageMediaPhoto && media.photo != null) {
            for (int i = 0; i < media.photo.sizes.size(); i++) {
                size = Math.max(size, media.photo.sizes.get(i).size);
            }
        }
        if (max > 0 && size > max) {
            return NOTE_TOO_BIG;
        }
        return NOTE_KEPT;
    }

    // ---- labels ----

    public static String periodLabel(int period) {
        switch (period) {
            case KEEP_FOREVER:
                return LocaleController.getString(R.string.KeepMediaForever);
            case KEEP_OFF:
                return LocaleController.getString(R.string.HanakoKeepDeletedOff);
            case KEEP_DEFAULT:
                return LocaleController.getString(R.string.HanakoKeepDeletedDefault);
            case 365:
                return LocaleController.formatPluralString("Years", 1);
            case 30:
                return LocaleController.formatPluralString("Months", 1);
            case 7:
                return LocaleController.formatPluralString("Weeks", 1);
            default:
                return LocaleController.formatPluralString("Days", period);
        }
    }

    public static String typeLabel(int type) {
        switch (type) {
            case TYPE_PRIVATE:
                return LocaleController.getString(R.string.PrivateChats);
            case TYPE_GROUP:
                return LocaleController.getString(R.string.GroupChats);
            default:
                return LocaleController.getString(R.string.CacheChannels);
        }
    }
}
