package it.belloworld.mercurygram;

import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Local overflow pins in All Chats past the server limit, with explicit local-only tracking
 * and auto-promotion into freed server slots.
 */
public final class MgPins {

    private MgPins() {}

    public static int maxPinned(int currentAccount) {
        final MessagesController messagesController = MessagesController.getInstance(currentAccount);
        return UserConfig.getInstance(currentAccount).isPremium()
            ? messagesController.maxFolderPinnedDialogsCountPremium
            : messagesController.maxFolderPinnedDialogsCountDefault;
    }

    public static int serverMaxPinned(int currentAccount) {
        final MessagesController messagesController = MessagesController.getInstance(currentAccount);
        return UserConfig.getInstance(currentAccount).isPremium()
            ? messagesController.config.maxPinnedDialogsCountPremium.get()
            : messagesController.config.maxPinnedDialogsCountDefault.get();
    }

    public static boolean isLocalOnly(int currentAccount, long dialogId) {
        ArrayList<Long> pins = UserConfig.getInstance(currentAccount).mg.mainPins;
        int idx = pins.indexOf(dialogId);
        return idx >= serverMaxPinned(currentAccount);
    }

    private static boolean skip(TLRPC.Dialog dialog) {
        return dialog instanceof TLRPC.TL_dialogFolder || dialog.folder_id != 0;
    }

    public static void apply(int currentAccount, List<TLRPC.Dialog> allDialogs) {
        final UserConfig userConfig = UserConfig.getInstance(currentAccount);
        if (apply(userConfig.mg.mainPins, allDialogs)) {
            userConfig.saveConfig(false);
        }
    }

    static boolean apply(ArrayList<Long> order, List<TLRPC.Dialog> dialogs) {
        final HashSet<Long> known = new HashSet<>(order);
        final HashMap<Long, TLRPC.Dialog> byId = new HashMap<>();
        final ArrayList<TLRPC.Dialog> adopted = new ArrayList<>();
        for (int a = 0, N = dialogs.size(); a < N; a++) {
            final TLRPC.Dialog dialog = dialogs.get(a);
            if (skip(dialog)) {
                continue;
            }
            if (known.contains(dialog.id)) {
                byId.put(dialog.id, dialog);
            } else if (dialog.pinned) {
                byId.put(dialog.id, dialog);
                adopted.add(dialog);
            }
        }
        Collections.sort(adopted, (dialog1, dialog2) -> Integer.compare(dialog2.pinnedNum, dialog1.pinnedNum));
        for (int a = 0, N = adopted.size(); a < N; a++) {
            order.add(a, adopted.get(a).id);
        }
        for (int a = 0, N = order.size(); a < N; a++) {
            final TLRPC.Dialog dialog = byId.get(order.get(a));
            if (dialog == null) {
                continue;
            }
            dialog.pinned = true;
            dialog.pinnedNum = N - a;
        }
        return !adopted.isEmpty();
    }

    public static void set(int currentAccount, TLRPC.Dialog dialog, boolean pinned) {
        if (skip(dialog)) {
            return;
        }
        final UserConfig userConfig = UserConfig.getInstance(currentAccount);
        final int serverLimit = serverMaxPinned(currentAccount);
        int localBefore = Math.max(0, userConfig.mg.mainPins.size() - serverLimit);
        userConfig.mg.mainPins.remove((Long) dialog.id);
        if (pinned) {
            userConfig.mg.mainPins.add(0, dialog.id);
            HanakoTelemetry.count(HanakoTelemetry.LOCAL_PIN);
            if (userConfig.mg.mainPins.size() > serverLimit) {
                AndroidUtilities.runOnUIThread(() -> Toast.makeText(
                        ApplicationLoader.applicationContext,
                        LocaleController.getString(R.string.HnkLocalPinOverflowToast),
                        Toast.LENGTH_SHORT).show());
            }
        } else if (localBefore > 0 && userConfig.mg.mainPins.size() >= serverLimit) {
            AndroidUtilities.runOnUIThread(() -> Toast.makeText(
                    ApplicationLoader.applicationContext,
                    LocaleController.getString(R.string.HnkLocalPinPromotedToast),
                    Toast.LENGTH_SHORT).show());
        }
        userConfig.saveConfig(false);
    }

    public static void swap(int currentAccount, TLRPC.Dialog fromDialog, TLRPC.Dialog toDialog) {
        if (skip(fromDialog) || skip(toDialog)) {
            return;
        }
        final ArrayList<Long> mainPins = UserConfig.getInstance(currentAccount).mg.mainPins;
        final int from = mainPins.indexOf(fromDialog.id);
        final int to = mainPins.indexOf(toDialog.id);
        if (from < 0 || to < 0) {
            return;
        }
        Collections.swap(mainPins, from, to);
    }

    public static void saveOrder(int currentAccount) {
        UserConfig.getInstance(currentAccount).saveConfig(false);
    }
}
