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
import java.util.HashSet;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.List;

import it.belloworld.mercurygram.HanakoTelemetry;

public final class MgFolders {

    private MgFolders() {}

    // Accessed only from the UI thread; reserve both IDs until the operation completes.
    private static final HashMap<Integer, HashSet<Integer>> moving = new HashMap<>();

    public static boolean isMercurygram(DialogFilter filter) {
        return filter != null && filter.id < 0;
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

    public static boolean isMoving(AccountInstance account, DialogFilter filter) {
        HashSet<Integer> ids = moving.get(account.getCurrentAccount());
        return ids != null && ids.contains(filter.id);
    }

    private static DialogFilter copyDefinition(DialogFilter source, int id) {
        DialogFilter copy = new DialogFilter();
        copy.id = id;
        copy.name = source.name;
        copy.flags = source.flags;
        copy.order = source.order;
        copy.unreadCount = source.unreadCount;
        copy.pendingUnreadCount = source.pendingUnreadCount;
        copy.color = source.color;
        copy.emoticon = source.emoticon;
        copy.title_noanimate = source.title_noanimate;
        copy.entities = new ArrayList<>(source.entities);
        copy.alwaysShow = new ArrayList<>(source.alwaysShow);
        copy.neverShow = new ArrayList<>(source.neverShow);
        for (int i = 0; i < source.pinnedDialogs.size(); i++) {
            copy.pinnedDialogs.put(source.pinnedDialogs.keyAt(i), source.pinnedDialogs.valueAt(i));
        }
        return copy;
    }

    private static boolean sameDefinition(DialogFilter a, DialogFilter b) {
        if (!Objects.equals(a.name, b.name) || a.flags != b.flags || a.color != b.color
                || !Objects.equals(a.emoticon, b.emoticon) || a.title_noanimate != b.title_noanimate
                || !a.entities.equals(b.entities) || !a.alwaysShow.equals(b.alwaysShow)
                || !a.neverShow.equals(b.neverShow) || a.pinnedDialogs.size() != b.pinnedDialogs.size()) return false;
        for (int i = 0; i < a.pinnedDialogs.size(); i++) {
            long key = a.pinnedDialogs.keyAt(i);
            if (b.pinnedDialogs.indexOfKey(key) < 0 || a.pinnedDialogs.valueAt(i) != b.pinnedDialogs.get(key)) return false;
        }
        return true;
    }

    public static void move(AccountInstance account, DialogFilter filter, boolean local, Consumer<Boolean> done) {
        MessagesController controller = account.getMessagesController();
        if (filter == null || filter.isChatlist() || local == isMercurygram(filter)
                || controller.dialogFiltersById.get(filter.id) != filter
                || (!local && serverFull(account)) || isMoving(account, filter)) {
            if (done != null) done.accept(false);
            return;
        }
        int accountId = account.getCurrentAccount();
        long owner = account.getUserConfig().getClientUserId();
        if (owner == 0) {
            if (done != null) done.accept(false);
            return;
        }
        int oldId = filter.id;
        HashSet<Integer> ids = moving.computeIfAbsent(accountId, ignored -> new HashSet<>());
        int destination = newId(controller, local);
        while (ids.contains(destination) || controller.dialogFiltersById.get(destination) != null) destination = local ? newId(controller, true) : destination + 1;
        final int newId = destination;
        DialogFilter snapshot = copyDefinition(filter, newId);
        ids.add(oldId);
        ids.add(newId);
        Consumer<Boolean> finish = success -> {
            ids.remove(oldId);
            ids.remove(newId);
            if (ids.isEmpty()) moving.remove(accountId);
            if (!success) {
                Toast.makeText(ApplicationLoader.applicationContext,
                        LocaleController.getString(R.string.HnkFolderMoveFailed), Toast.LENGTH_LONG).show();
            }
            if (done != null) done.accept(success);
        };
        Runnable persist = () -> {
            if (account.getUserConfig().getClientUserId() != owner || filter.id != oldId
                    || controller.dialogFiltersById.get(oldId) != filter || !sameDefinition(filter, snapshot)) {
                finish.accept(false);
                return;
            }
            account.getMessagesStorage().moveDialogFilter(oldId, snapshot, owner, saved -> {
                if (!saved || account.getUserConfig().getClientUserId() != owner
                        || filter.id != oldId || controller.dialogFiltersById.get(oldId) != filter) {
                    finish.accept(false);
                    return;
                }
                // The destination is complete on disk before publishing its new UI identity.
                controller.dialogFiltersById.remove(oldId);
                filter.id = newId;
                controller.dialogFiltersById.put(newId, filter);
                if (local) ensureDefaultFilter(account);
                account.getMessagesStorage().saveDialogFiltersOrder();
                controller.lockFiltersInternal();
                account.getNotificationCenter().postNotificationName(org.telegram.messenger.NotificationCenter.dialogFiltersUpdated);
                if (!local) {
                    finish.accept(true);
                    return;
                }
                TLRPC.TL_messages_updateDialogFilter remove = new TLRPC.TL_messages_updateDialogFilter();
                remove.id = oldId;
                account.getConnectionsManager().sendRequest(remove, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                    boolean accepted = error == null && response instanceof TLRPC.TL_boolTrue;
                    if (!accepted) {
                        // The complete local folder remains; an unconfirmed remote copy is not deleted again.
                        Toast.makeText(ApplicationLoader.applicationContext,
                                LocaleController.getString(R.string.HnkFolderLocalCopyKept), Toast.LENGTH_LONG).show();
                    }
                    finish.accept(true);
                }));
            });
        };
        if (local) {
            persist.run();
        } else {
            org.telegram.ui.FilterCreateActivity.saveMovedFilterToServer(snapshot, account, accepted -> {
                if (accepted) persist.run();
                else finish.accept(false);
            });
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
