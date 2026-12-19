package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

/**
 * Passive last-seen & active-hint cache.
 * Records exact visible online/offline timestamps before a peer hides status, plus tentative
 * passive hints when a hidden-status peer types, reads an outbox PM, or sends a DM.
 * Never polls peers or pretends hints are exact timestamps.
 */
public final class HnkLastSeen {

    private static final String PREFS = "hnk_last_seen";
    private static final String KEY_ON = "on";

    private HnkLastSeen() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(int account) {
        SharedPreferences p = prefs();
        return p.getBoolean(PlusUtil.accountKey(p, KEY_ON, account), true);
    }

    public static void setEnabled(int account, boolean on) {
        SharedPreferences p = prefs();
        p.edit().putBoolean(PlusUtil.accountKey(p, KEY_ON, account), on).apply();
    }

    public static void onUserStatus(int account, long userId, TLRPC.UserStatus status) {
        if (!PlusUtil.validAccount(account) || userId <= 0 || status == null || !isEnabled(account)) {
            return;
        }
        if (status instanceof TLRPC.TL_userStatusOnline) {
            record(account, userId, true, ConnectionsManager.getInstance(account).getCurrentTime(), "online");
        } else if (status instanceof TLRPC.TL_userStatusOffline && status.expires > 0) {
            int ts = Math.min(status.expires, ConnectionsManager.getInstance(account).getCurrentTime());
            record(account, userId, true, ts, "offline");
        }
    }

    public static void onUserActive(int account, long userId, int serverDate, String kind) {
        if (!PlusUtil.validAccount(account) || userId <= 0 || !isEnabled(account)) {
            return;
        }
        TLRPC.User user = MessagesController.getInstance(account).getUser(userId);
        if (user == null || user.bot || user.self) {
            return;
        }
        int now = ConnectionsManager.getInstance(account).getCurrentTime();
        int ts = serverDate > 0 && serverDate <= now + 60 ? serverDate : now;
        if (record(account, userId, false, ts, kind) && hasAmbiguousStatus(user.status)) {
            SharedPreferences p = prefs();
            int exactTs = p.getInt(PlusUtil.accountKey(p, "e_" + userId, account) + "_ts", 0);
            if (ts > exactTs) {
                AndroidUtilities.runOnUIThread(() ->
                        NotificationCenter.getInstance(account).postNotificationName(
                                NotificationCenter.hanakoLastSeenHintChanged, userId));
            }
        }
    }

    private static boolean record(int account, long userId, boolean exact, int ts, String kind) {
        if (ts <= 0) return false;
        String base = (exact ? "e_" : "h_") + userId;
        SharedPreferences p = prefs();
        String key = PlusUtil.accountKey(p, base, account);
        int prevTs = p.getInt(key + "_ts", 0);
        if (ts < prevTs) return false;
        boolean hasKind = !exact && !TextUtils.isEmpty(kind);
        if (ts == prevTs && (!hasKind || TextUtils.equals(kind, p.getString(key + "_k", "")))) {
            return false;
        }
        SharedPreferences.Editor e = p.edit().putInt(key + "_ts", ts);
        if (hasKind) {
            e.putString(key + "_k", kind);
        }
        e.apply();
        return true;
    }

    private static boolean hasAmbiguousStatus(TLRPC.UserStatus status) {
        return !(status instanceof TLRPC.TL_userStatusOnline || status instanceof TLRPC.TL_userStatusOffline)
                && (status == null || status.expires < 0 || status instanceof TLRPC.TL_userStatusEmpty);
    }

    public static String savedLastSeenSuffix(int account, TLRPC.User user) {
        if (!PlusUtil.validAccount(account) || user == null || user.bot || user.self || !isEnabled(account)) {
            return null;
        }
        if (!hasAmbiguousStatus(user.status)) {
            return null;
        }
        SharedPreferences p = prefs();
        int exactTs = p.getInt(PlusUtil.accountKey(p, "e_" + user.id, account) + "_ts", 0);
        int hintTs = p.getInt(PlusUtil.accountKey(p, "h_" + user.id, account) + "_ts", 0);
        String hintKind = p.getString(PlusUtil.accountKey(p, "h_" + user.id, account) + "_k", "");
        if (hintTs > exactTs && hintTs > 0) {
            String t = LocaleController.getInstance().getFormatterDay().format((long) hintTs * 1000L);
            String why = TextUtils.isEmpty(hintKind) ? "" : " " + hintKind;
            return " (hint ~" + t + why + ")";
        }
        if (exactTs > 0) {
            return " (saved: " + LocaleController.formatDateOnline(exactTs, null) + ")";
        }
        return null;
    }

    // Only keys written by record(). A substring check for _u12 also matched _u123.
    static boolean isSavedTimeKey(String key, long owner) {
        if (key == null || owner <= 0) return false;
        int split = key.indexOf("_u", 2);
        if (split <= 2) return false;
        try {
            long peer = Long.parseLong(key.substring(2, split));
            if (peer <= 0) return false;
            String id = peer + "_u" + owner;
            return key.equals("e_" + id + "_ts") || key.equals("h_" + id + "_ts") || key.equals("h_" + id + "_k");
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public static void clearAccount(int account) {
        if (!PlusUtil.validAccount(account)) return;
        long owner = org.telegram.messenger.UserConfig.getInstance(account).getClientUserId();
        if (owner <= 0) return;
        SharedPreferences p = prefs();
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) {
            if (isSavedTimeKey(k, owner)) {
                e.remove(k);
            }
        }
        e.apply();
    }
}
