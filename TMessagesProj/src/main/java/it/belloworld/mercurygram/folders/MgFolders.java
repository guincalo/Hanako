package it.belloworld.mercurygram.folders;

import android.widget.Toast;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesController.DialogFilter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import it.belloworld.mercurygram.HanakoTelemetry;

public final class MgFolders {

    private MgFolders() {}

    public static boolean isMercurygram(DialogFilter filter) {
        return filter != null && filter.id < 0;
    }

    public static int maxPinned(MessagesController mc, boolean premium, DialogFilter filter, int pinnedCount) {
        if (isMercurygram(filter)) {
            return premium ? mc.maxFolderPinnedDialogsCountPremium : mc.maxFolderPinnedDialogsCountDefault;
        }
        final int chatsLimit = premium ? mc.config.dialogFiltersChatsLimitPremium.get() : mc.config.dialogFiltersChatsLimitDefault.get();
        return chatsLimit - filter.alwaysShow.size() + pinnedCount;
    }

    public static boolean keepOnTrim(DialogFilter filter, List<DialogFilter> all) {
        return isMercurygram(filter) || filter.isDefault() && hasMercurygram(all);
    }

    public static boolean hasMercurygram(List<DialogFilter> filters) {
        for (int a = 0, N = filters.size(); a < N; a++) {
            if (isMercurygram(filters.get(a))) {
                return true;
            }
        }
        return false;
    }

    public static void ensureDefaultFilter(AccountInstance accountInstance) {
        final MessagesController messagesController = accountInstance.getMessagesController();
        if (messagesController.dialogFiltersById.get(0) != null) {
            return;
        }
        final DialogFilter filter = new DialogFilter();
        filter.id = 0;
        filter.name = "ALL_CHATS";
        filter.color = -1;
        messagesController.dialogFilters.add(0, filter);
        messagesController.dialogFiltersById.put(0, filter);
        accountInstance.getMessagesStorage().saveDialogFilter(filter, false, false);
        accountInstance.getMessagesStorage().saveDialogFiltersOrder();
    }

    public static int newId(MessagesController messagesController, boolean mercurygram) {
        if (!mercurygram) {
            int id = 2;
            while (messagesController.dialogFiltersById.get(id) != null) {
                id++;
            }
            return id;
        }
        int id;
        do {
            id = -2 - Utilities.random.nextInt(Integer.MAX_VALUE - 1);
        } while (messagesController.dialogFiltersById.get(id) != null);
        return id;
    }

    public static void move(AccountInstance accountInstance, DialogFilter filter, boolean mercurygram) {
        final MessagesController messagesController = accountInstance.getMessagesController();
        final int oldId = filter.id;
        filter.id = newId(messagesController, mercurygram);
        messagesController.dialogFiltersById.remove(oldId);
        messagesController.dialogFiltersById.put(filter.id, filter);
        final DialogFilter stale = new DialogFilter();
        stale.id = oldId;
        accountInstance.getMessagesStorage().deleteDialogFilter(stale);
        if (oldId > 0) {
            final TLRPC.TL_messages_updateDialogFilter req = new TLRPC.TL_messages_updateDialogFilter();
            req.id = oldId;
            accountInstance.getConnectionsManager().sendRequest(req, null);
        }
        if (mercurygram) {
            ensureDefaultFilter(accountInstance);
            HanakoTelemetry.count(HanakoTelemetry.LOCAL_FOLDER);
            AndroidUtilities.runOnUIThread(() -> Toast.makeText(
                    ApplicationLoader.applicationContext,
                    LocaleController.getString(R.string.HnkLocalFolderCreatedToast),
                    Toast.LENGTH_SHORT).show());
        }
        accountInstance.getMessagesStorage().saveDialogFiltersOrder();
        messagesController.lockFiltersInternal();
    }

    /** Promotes the oldest local folder to the server when a server folder slot opens up. */
    public static void maybePromoteOldestLocal(AccountInstance accountInstance) {
        if (accountInstance == null || serverFull(accountInstance)) {
            return;
        }
        MessagesController mc = accountInstance.getMessagesController();
        boolean premium = accountInstance.getUserConfig().isPremium();
        int chatsLimit = premium ? mc.config.dialogFiltersChatsLimitPremium.get() : mc.config.dialogFiltersChatsLimitDefault.get();
        ArrayList<DialogFilter> local = mercurygram(mc.getDialogFilters());
        for (int i = 0; i < local.size(); i++) {
            DialogFilter candidate = local.get(i);
            if (candidate.alwaysShow.size() <= chatsLimit) {
                move(accountInstance, candidate, false);
                org.telegram.ui.FilterCreateActivity.saveFilterToServer(
                        candidate, candidate.flags, candidate.name, candidate.entities,
                        candidate.title_noanimate, candidate.color, candidate.alwaysShow, candidate.neverShow,
                        candidate.pinnedDialogs, false, false, false, true, false,
                        accountInstance, null, null);
                AndroidUtilities.runOnUIThread(() -> Toast.makeText(
                        ApplicationLoader.applicationContext,
                        LocaleController.formatString(R.string.HnkLocalFolderPromotedToast, candidate.name),
                        Toast.LENGTH_SHORT).show());
                break;
            }
        }
    }

    public static boolean serverFull(AccountInstance accountInstance) {
        final MessagesController messagesController = accountInstance.getMessagesController();
        final int count = remoteCount(messagesController.getDialogFilters());
        return count - 1 >= messagesController.config.dialogFiltersLimitDefault.get() && !accountInstance.getUserConfig().isPremium() ||
            count >= messagesController.config.dialogFiltersLimitPremium.get();
    }

    public static int remoteCount(List<DialogFilter> filters) {
        int count = 0;
        for (int a = 0, N = filters.size(); a < N; a++) {
            if (!isMercurygram(filters.get(a))) {
                count++;
            }
        }
        return count;
    }

    public static ArrayList<DialogFilter> remote(List<DialogFilter> filters) {
        return partition(filters, false);
    }

    public static ArrayList<DialogFilter> mercurygram(List<DialogFilter> filters) {
        return partition(filters, true);
    }

    private static ArrayList<DialogFilter> partition(List<DialogFilter> filters, boolean mercurygram) {
        final ArrayList<DialogFilter> out = new ArrayList<>(filters.size());
        for (int a = 0, N = filters.size(); a < N; a++) {
            if (isMercurygram(filters.get(a)) == mercurygram) {
                out.add(filters.get(a));
            }
        }
        return out;
    }

    public static boolean dropIfMercurygram(TLObject request, RequestDelegate callback) {
        if (request instanceof TLRPC.TL_messages_updateDialogFiltersOrder) {
            ((TLRPC.TL_messages_updateDialogFiltersOrder) request).order.removeIf(id -> id < 0);
            return false;
        }
        if (!(request instanceof TLRPC.TL_messages_updateDialogFilter) || ((TLRPC.TL_messages_updateDialogFilter) request).id >= 0) {
            return false;
        }
        if (callback != null) {
            callback.run(null, null);
        }
        return true;
    }

    public static boolean mergeRemoteOrder(ArrayList<DialogFilter> filters, ArrayList<Integer> serverOrder) {
        final HashMap<Integer, Integer> position = new HashMap<>();
        for (int a = 0, N = serverOrder.size(); a < N; a++) {
            position.put(serverOrder.get(a), a);
        }
        final DialogFilter[] ordered = new DialogFilter[serverOrder.size()];
        for (int a = 0, N = filters.size(); a < N; a++) {
            final Integer slot = position.get(filters.get(a).id);
            if (slot != null) {
                ordered[slot] = filters.get(a);
            }
        }
        int next = 0;
        for (int a = 0, N = filters.size(); a < N; a++) {
            if (position.containsKey(filters.get(a).id)) {
                while (ordered[next] == null) {
                    next++;
                }
                filters.set(a, ordered[next++]);
            }
        }
        boolean changed = false;
        for (int a = 0, N = filters.size(); a < N; a++) {
            if (filters.get(a).order != a) {
                filters.get(a).order = a;
                changed = true;
            }
        }
        return changed;
    }
}
