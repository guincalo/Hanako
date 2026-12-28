package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * plus f01: per-chat ghost exceptions. Ghost mode stays on everywhere except the chats
 * listed here, where the chosen packets behave like a normal client:
 * - FLAG_READS: read receipts for that chat go out (incl. secret-chat read receipts)
 * - FLAG_TYPING: typing / "choosing sticker" / upload actions go out
 * - FLAG_ONLINE: while that chat is open on screen, the normal online status packets go
 *   out (online is account-wide, so this is scoped to "while the chat is open");
 *   one offline packet is sent when the chat is left.
 *
 * Idea and UI shape from NagramX (GPL-3.0):
 *   com/radolyn/ayugram/utils/AyuGhostPreferences.java (read/typing exclusion per chat)
 *   tw/nekomimi/nekogram/menu/ghostmode/GhostModeExclusionPopupWrapper.java (chat menu toggles)
 * Differences: per signed-in owner and slot, signed dialog ids (NagramX uses Math.abs(chatId) globally, which
 * mixes a user and a group with the same numeric id), an optional "online while open"
 * flag, and a settings list.
 *
 * Nothing is ever sent just because an exception exists; it only stops PlusGhost from
 * dropping packets the client sends on its own. With no exceptions everything is as before.
 */
public final class PlusGhostExceptions {

    public static final int FLAG_READS = 1;
    public static final int FLAG_TYPING = 2;
    public static final int FLAG_ONLINE = 4;
    /** Flags a new exception starts with when added from the chat menu. */
    public static final int DEFAULT_FLAGS = FLAG_READS | FLAG_TYPING;

    private static final String PREFS = "plus_ghost_exceptions";

    private static final int ALL_FLAGS = FLAG_READS | FLAG_TYPING | FLAG_ONLINE;
    private static final AtomicIntegerArray sessions = new AtomicIntegerArray(UserConfig.MAX_ACCOUNT_COUNT);
    private record OpenChat(long owner, long dialog, int session) {}
    private static final AtomicReferenceArray<OpenChat> openChat = new AtomicReferenceArray<>(UserConfig.MAX_ACCOUNT_COUNT);
    private static final AtomicReferenceArray<OpenChat> onlineChat = new AtomicReferenceArray<>(UserConfig.MAX_ACCOUNT_COUNT);

    private PlusGhostExceptions() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Reuse the verified signed-in UID + backend encoding, not the current slot as identity. */
    private static long owner(int account) {
        return PlusUtil.archiveOwner(account);
    }

    private static String prefix(int account, long owner) {
        // Old slot-only keys have no verifiable owner. Do not copy or remove them.
        return "u" + owner + "_" + account + "_";
    }

    private static boolean validFlags(int flags) {
        return (flags & ~ALL_FLAGS) == 0;
    }

    private static int storedFlags(String key) {
        try {
            return prefs().getInt(key, 0);
        } catch (ClassCastException ignored) {
            return 0;
        }
    }

    private static boolean sameSession(int account, long owner, int session) {
        return PlusUtil.ownsArchive(account, owner) && sessions.get(account) == session;
    }

    // SharedPreferences already keeps an in-process snapshot. A separate cache keyed
    // by login slot can outlive that slot's user and must not grant an exception.
    public static int getFlags(int account, long dialogId) {
        long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER || dialogId == 0) return 0;
        int session = sessions.get(account);
        int flags = storedFlags(prefix(account, owner) + dialogId);
        return flags != 0 && validFlags(flags) && sameSession(account, owner, session) ? flags : 0;
    }

    public static boolean has(int account, long dialogId, int flag) {
        return (getFlags(account, dialogId) & flag) != 0;
    }

    private static boolean setFlags(int account, long owner, long dialogId, int flags, int session) {
        if (dialogId == 0 || !validFlags(flags) || !sameSession(account, owner, session)) return false;
        String key = prefix(account, owner) + dialogId;
        int previous = storedFlags(key);
        SharedPreferences.Editor edit = prefs().edit();
        if (flags == 0) edit.remove(key);
        else edit.putInt(key, flags);
        if (!sameSession(account, owner, session)) return false;
        edit.apply();
        if (((previous ^ flags) & FLAG_READS) != 0) {
            org.telegram.messenger.MessagesController.getInstance(account).refreshOrdinaryReadCounters();
        }
        HanakoTelemetry.count(HanakoTelemetry.GHOST_EXCEPTION); // usage statistics are off by default

        OpenChat chat = openChat.get(account);
        if (((previous ^ flags) & FLAG_ONLINE) != 0 && chat != null && chat.dialog() == dialogId
                && chat.owner() == owner && chat.session() == session) {
            if ((flags & FLAG_ONLINE) != 0) allowOnline(account, chat);
            else stopOnline(account, chat);
        }
        return sameSession(account, owner, session);
    }

    /** Exception dialog ids of the currently signed-in owner in this slot. */
    public static ArrayList<Long> list(int account) {
        ArrayList<Long> out = new ArrayList<>();
        long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER) return out;
        int session = sessions.get(account);
        String scope = prefix(account, owner);
        for (Map.Entry<String, ?> entry : prefs().getAll().entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith(scope) || !(entry.getValue() instanceof Integer flags) || flags == 0 || !validFlags(flags)) continue;
            try {
                long dialog = Long.parseLong(key.substring(scope.length()));
                if (dialog != 0) out.add(dialog);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!sameSession(account, owner, session)) out.clear();
        return out;
    }

    public static int count(int account) {
        return list(account).size();
    }

    // ---- PlusGhost hooks (any thread) ----

    public static boolean readsExcepted(int account, long dialogId) {
        return has(account, dialogId, FLAG_READS);
    }

    public static boolean typingExcepted(int account, long dialogId) {
        return has(account, dialogId, FLAG_TYPING);
    }

    private static OpenChat activeOnlineChat(int account) {
        if (!PlusUtil.validAccount(account)) return null;
        OpenChat chat = onlineChat.get(account);
        if (chat == null || !sameSession(account, chat.owner(), chat.session())) return null;
        return chat;
    }

    public static boolean onlineExceptedNow(int account) {
        return activeOnlineChat(account) != null;
    }

    public static boolean onlineExceptedNow(int account, long dialogId) {
        OpenChat chat = activeOnlineChat(account);
        return chat != null && chat.dialog() == dialogId;
    }

    /** A logout or login in this slot does not carry an open window or an old popup into the next session. */
    public static void clearSession(int account) {
        if (!PlusUtil.validAccount(account)) return;
        sessions.incrementAndGet(account);
        openChat.set(account, null);
        onlineChat.set(account, null);
    }

    // ---- ChatActivity hooks (UI thread) ----

    public static void onChatResumed(int account, long dialogId) {
        long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER || dialogId == 0) return;
        OpenChat chat = new OpenChat(owner, dialogId, sessions.get(account));
        if (!sameSession(account, owner, chat.session())) return;
        openChat.set(account, chat);
        allowOnline(account, chat);
    }

    private static void allowOnline(int account, OpenChat chat) {
        if (!sameSession(account, chat.owner(), chat.session())
                || !has(account, chat.dialog(), FLAG_ONLINE)
                || !PlusGhost.isEnabled(account) || !PlusGhost.isHidden(account, PlusGhost.OPT_ONLINE)) return;
        boolean wasOnline = activeOnlineChat(account) != null;
        onlineChat.set(account, chat);
        if (!wasOnline && sameSession(account, chat.owner(), chat.session())) {
            try {
                TL_account.updateStatus req = new TL_account.updateStatus();
                req.offline = false;
                ConnectionsManager.getInstance(account).sendRequest(req, null);
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }

    public static void onChatPaused(int account, long dialogId) {
        if (!PlusUtil.validAccount(account) || dialogId == 0) return;
        OpenChat chat = openChat.get(account);
        if (chat != null && chat.dialog() == dialogId && sameSession(account, chat.owner(), chat.session())) {
            openChat.compareAndSet(account, chat, null);
            stopOnline(account, chat);
        }
    }

    private static void stopOnline(int account, OpenChat chat) {
        OpenChat current = activeOnlineChat(account);
        if (chat.equals(current) && onlineChat.compareAndSet(account, current, null)
                && sameSession(account, chat.owner(), chat.session())) {
            PlusGhost.goOfflineNow(account); // offline=true only while Stay offline is in effect
        }
    }

    // ---- UI ----

    /** Chat title for lists ("Deleted account"-safe); secret chats get a lock prefix. */
    public static String dialogTitle(int account, long dialogId) {
        String fallback = String.valueOf(dialogId);
        String title = PlusUtil.dialogTitle(account, dialogId, fallback);
        return DialogObject.isEncryptedDialog(dialogId) && !fallback.equals(title) ? "\uD83D\uDD12 " + title : title;
    }

    /** "Read receipts, typing" style summary of an exception. */
    public static String flagsSummary(int flags) {
        StringBuilder sb = new StringBuilder();
        if ((flags & FLAG_READS) != 0) {
            sb.append(LocaleController.getString(R.string.PlusGhostExcSummaryReads));
        }
        if ((flags & FLAG_TYPING) != 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(LocaleController.getString(R.string.PlusGhostExcSummaryTyping));
        }
        if ((flags & FLAG_ONLINE) != 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(LocaleController.getString(R.string.PlusGhostExcSummaryOnline));
        }
        return sb.toString();
    }

    /**
     * Per-chat dialog: three check boxes (send reads / send typing / online while open).
     * A chat without an exception starts with {@link #DEFAULT_FLAGS} pre-ticked; nothing is
     * saved until Save. Unticking everything removes the exception.
     */
    public static void showDialog(BaseFragment fragment, long dialogId, Runnable onChanged) {
        if (fragment == null || fragment.getParentActivity() == null || dialogId == 0) {
            return;
        }
        final int account = fragment.getCurrentAccount();
        final long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER) return;
        final int session = sessions.get(account);
        final Context context = fragment.getParentActivity();
        final Theme.ResourcesProvider rp = fragment.getResourceProvider();
        final int current = getFlags(account, dialogId);
        final int initial = current != 0 ? current : DEFAULT_FLAGS;

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        final int[] flagOf = {FLAG_READS, FLAG_TYPING, FLAG_ONLINE};
        final int[] labels = {R.string.PlusGhostExcSendReads, R.string.PlusGhostExcSendTyping, R.string.PlusGhostExcOnlineWhileOpen};
        final CheckBoxCell[] cells = new CheckBoxCell[flagOf.length];
        for (int i = 0; i < flagOf.length; i++) {
            final CheckBoxCell cell = new CheckBoxCell(context, 1, rp);
            cell.setBackground(Theme.getSelectorDrawable(false));
            cell.setText(LocaleController.getString(labels[i]), "", (initial & flagOf[i]) != 0, false);
            cell.setPadding(LocaleController.isRTL ? AndroidUtilities.dp(16) : AndroidUtilities.dp(8), 0, LocaleController.isRTL ? AndroidUtilities.dp(8) : AndroidUtilities.dp(16), 0);
            cell.setOnClickListener(v -> cell.setChecked(!cell.isChecked(), true));
            layout.addView(cell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            cells[i] = cell;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(context, rp);
        builder.setTitle(LocaleController.getString(R.string.PlusGhostExcDialogTitle));
        builder.setMessage(LocaleController.getString(PlusGhost.isEnabled(account)
                ? R.string.PlusGhostExcDialogInfo : R.string.PlusGhostExcDialogInfoGhostOff));
        builder.setView(layout);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), (dialog, which) -> {
            int flags = 0;
            for (int i = 0; i < cells.length; i++) {
                if (cells[i].isChecked()) {
                    flags |= flagOf[i];
                }
            }
            if (setFlags(account, owner, dialogId, flags, session) && onChanged != null) {
                onChanged.run();
            }
        });
        if (current != 0) {
            builder.setNeutralButton(LocaleController.getString(R.string.PlusGhostExcRemove), (dialog, which) -> {
                if (setFlags(account, owner, dialogId, 0, session) && onChanged != null) {
                    onChanged.run();
                }
            });
        }
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        if (sameSession(account, owner, session)) fragment.showDialog(builder.create());
    }
}
