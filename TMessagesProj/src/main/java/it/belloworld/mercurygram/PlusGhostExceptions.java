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
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.WeakHashMap;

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
 * Storing an exception alone never sends a packet.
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
    public record OpenChat(long owner, long dialog, int session, int view) {}
    private static final OpenChat[] openChat = new OpenChat[UserConfig.MAX_ACCOUNT_COUNT];
    private static final OpenChat[] possiblyOnline = new OpenChat[UserConfig.MAX_ACCOUNT_COUNT];
    private record Offline(OpenChat captured, boolean exactView) {}
    private static final Map<TLObject, Offline> scopedOffline = new WeakHashMap<>();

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

    private static synchronized boolean setFlags(int account, long owner, long dialogId, int flags, int session) {
        if (dialogId == 0 || !validFlags(flags) || !sameSession(account, owner, session)) return false;
        String key = prefix(account, owner) + dialogId;
        int previous = storedFlags(key);
        SharedPreferences.Editor edit = prefs().edit();
        if (flags == 0) edit.remove(key);
        else edit.putInt(key, flags);
        if (!sameSession(account, owner, session)) return false;
        edit.apply();
        HanakoTelemetry.count(HanakoTelemetry.GHOST_EXCEPTION); // usage statistics are off by default

        OpenChat chat = openChat[account];
        if (((previous ^ flags) & FLAG_ONLINE) != 0 && chat != null && chat.dialog() == dialogId
                && chat.owner() == owner && chat.session() == session) {
            changeChat(account, new OpenChat(owner, dialogId, session, chat.view()));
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

    private static boolean isOnlineView(int account, OpenChat chat) {
        return chat != null && chat.dialog() != 0 && !ApplicationLoader.mainInterfacePaused
                && ApplicationLoader.isScreenOn && !SharedConfig.appLocked
                && account == UserConfig.selectedAccount && sameSession(account, chat.owner(), chat.session())
                && has(account, chat.dialog(), FLAG_ONLINE)
                && PlusGhost.isEnabled(account) && PlusGhost.isHidden(account, PlusGhost.OPT_ONLINE);
    }

    public static synchronized boolean onlineExceptedNow(int account) {
        return PlusUtil.validAccount(account) && isOnlineView(account, openChat[account]);
    }

    /** Snapshot at enqueue, not later when an unrelated chat may be visible. */
    public static OpenChat captureStatus(int account, TLObject request) {
        if (!(request instanceof TL_account.updateStatus)) return null;
        synchronized (PlusGhostExceptions.class) {
            Offline closing = scopedOffline.get(request);
            if (closing != null) return closing.captured();
            return !((TL_account.updateStatus) request).offline && onlineExceptedNow(account) ? openChat[account] : null;
        }
    }

    static synchronized OpenChat offlineWindow(int account) {
        long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER) return null;
        OpenChat current = openChat[account];
        if (current == null || !sameSession(account, current.owner(), current.session())) {
            current = new OpenChat(owner, 0, sessions.get(account), 0);
        }
        return current;
    }

    static synchronized boolean tagOffline(int account, TL_account.updateStatus request, OpenChat expected, boolean exactView) {
        OpenChat current = openChat[account];
        if (!sameSession(account, expected.owner(), expected.session()) || isOnlineView(account, current)
                || exactView && current != expected) return false;
        scopedOffline.put(request, new Offline(expected, exactView));
        return true;
    }

    static synchronized boolean isScopedOffline(TLObject request) {
        return scopedOffline.containsKey(request);
    }

    static synchronized boolean statusIsCurrent(int account, TLObject request, OpenChat expected) {
        OpenChat current = openChat[account];
        if (!sameSession(account, expected.owner(), expected.session())) return false;
        Offline closing = scopedOffline.get(request);
        if (closing != null) {
            return closing.captured() == expected && (!closing.exactView() || current == expected)
                    && !isOnlineView(account, current)
                    && PlusGhost.isEnabled(account) && PlusGhost.isHidden(account, PlusGhost.OPT_ONLINE);
        }
        return current == expected && isOnlineView(account, current);
    }

    public static synchronized boolean dispatchStatus(int account, TLObject request, OpenChat expected, Runnable send) {
        if (!statusIsCurrent(account, request, expected)) return false;
        Offline closing = scopedOffline.get(request);
        if (closing != null && closing.exactView() && possiblyOnline[account] == null) return false;
        // Order the final check and JNI handoff with pause, view replacement and session reset.
        send.run();
        if (((TL_account.updateStatus) request).offline) {
            possiblyOnline[account] = null;
        } else {
            possiblyOnline[account] = expected;
            PlusGhost.markMaybeOnline(account);
        }
        return true;
    }

    /** Logout/backend switch invalidates even a future login with the same user ID. */
    public static synchronized void clearSession(int account) {
        if (!PlusUtil.validAccount(account)) return;
        sessions.incrementAndGet(account);
        openChat[account] = null;
        possiblyOnline[account] = null;
    }

    public static synchronized void onChatResumed(int account, long dialogId, int view) {
        long owner = owner(account);
        if (owner == PlusUtil.NO_OWNER || dialogId == 0 || account != UserConfig.selectedAccount
                || ApplicationLoader.mainInterfacePaused || !ApplicationLoader.isScreenOn || SharedConfig.appLocked) return;
        OpenChat next = new OpenChat(owner, dialogId, sessions.get(account), view);
        if (!next.equals(openChat[account]) && sameSession(account, owner, next.session())) {
            changeChat(account, next);
        }
    }

    public static synchronized void onChatPaused(int account, int view) {
        OpenChat current = openChat[account];
        if (current != null && current.dialog() != 0 && current.view() == view) leaveChat(account);
    }

    public static synchronized void leaveChat(int account) {
        OpenChat current = openChat[account];
        if (current != null && current.dialog() != 0) {
            changeChat(account, new OpenChat(current.owner(), 0, current.session(), 0));
        }
    }

    private static void changeChat(int account, OpenChat next) {
        openChat[account] = next;
        OpenChat sent = possiblyOnline[account];
        if (sent != null && (sent.owner() != next.owner() || sent.session() != next.session())) {
            possiblyOnline[account] = sent = null;
        }
        try {
            if (isOnlineView(account, next)) {
                if (sent == null) ConnectionsManager.getInstance(account).sendRequest(new TL_account.updateStatus(), null);
            } else if (sent != null && sameSession(account, next.owner(), next.session())
                    && PlusGhost.isEnabled(account) && PlusGhost.isHidden(account, PlusGhost.OPT_ONLINE)) {
                TL_account.updateStatus req = new TL_account.updateStatus();
                req.offline = true;
                PlusGhost.sendOffline(account, req, next, true);
            }
        } catch (Exception e) {
            FileLog.e(e);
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
