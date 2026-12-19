package it.belloworld.mercurygram.ui;

import android.util.SparseArray;

import org.telegram.messenger.MessageObject;
import org.telegram.ui.ChatActivity;

import java.util.ArrayList;
import java.util.HashSet;

import it.belloworld.mercurygram.MgMessageHistory;

/**
 * Live-delete & edit-history coordinator for one ChatActivity.
 * Initial/paginated archived deleted messages are merged synchronously inline inside
 * {@code MessagesController.processLoadedMessages} before paint to prevent flicker.
 */
public final class MgChatGhostController {

    private final ChatActivity host;
    private ArrayList<MessageObject> divertedGhosts;

    public MgChatGhostController(ChatActivity host) {
        this.host = host;
    }

    /**
     * Live-delete diversion: flags messages that must survive as ghosts and returns the
     * delete list with those ids filtered out.
     */
    public ArrayList<Integer> divertDeletes(ArrayList<Integer> markAsDeletedMessages, ArrayList<MessageObject> resolved, long channelId, boolean movedToScheduled) {
        divertedGhosts = null;
        ArrayList<MessageObject> mgGhosts = null;
        ArrayList<Integer> mgDeleteList = markAsDeletedMessages;
        if (host.getUserConfig().mg.savedMessagesHistory && host.getChatMode() == ChatActivity.MODE_DEFAULT && !movedToScheduled) {
            final int account = host.getCurrentAccount();
            if (!(markAsDeletedMessages instanceof MgMessageHistory.RemoteDeletes)
                    || !((MgMessageHistory.RemoteDeletes) markAsDeletedMessages).belongsTo(account)) return mgDeleteList;
            long now = System.currentTimeMillis();
            for (int i = 0; i < resolved.size(); i++) {
                MessageObject mo = resolved.get(i);
                long dialogId = mo.getDialogId();
                if (!mo.scheduled && mo.getId() > 0 && mo.getChannelId() == channelId
                        && MgMessageHistory.keepMaskForArchive(account, dialogId, mo.messageOwner) != 0) {
                    mo.mgDeletedGhost = true;
                    mo.mgDeletedWhenMs = now;
                    it.belloworld.mercurygram.PlusDeletedReactions.onGhost(mo);
                    MgMessageHistory.getInstance().addLiveGhost(account, dialogId, mo.messageOwner, now);
                    if (mgGhosts == null) {
                        mgGhosts = new ArrayList<>();
                    }
                    mgGhosts.add(mo);
                }
            }
            if (mgGhosts != null) {
                HashSet<Integer> ghostIds = new HashSet<>(mgGhosts.size());
                for (int i = 0; i < mgGhosts.size(); i++) {
                    ghostIds.add(mgGhosts.get(i).getId());
                }
                mgDeleteList = new ArrayList<>(markAsDeletedMessages.size());
                for (int i = 0; i < markAsDeletedMessages.size(); i++) {
                    int mid = markAsDeletedMessages.get(i);
                    if (!ghostIds.contains(mid)) {
                        mgDeleteList.add(mid);
                    }
                }
            }
        }
        divertedGhosts = mgGhosts;
        return mgDeleteList;
    }

    public boolean deleteGhosts(MessageObject single, MessageObject.GroupedMessages group, SparseArray<MessageObject>[] selected) {
        ArrayList<MessageObject> candidates = new ArrayList<>();
        if (single != null) {
            if (group != null) {
                candidates.addAll(group.messages);
            } else {
                candidates.add(single);
            }
        } else {
            for (int i = 0; i < selected[0].size(); i++) {
                candidates.add(selected[0].valueAt(i));
            }
        }
        ArrayList<Integer> ghostIds = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            MessageObject mo = candidates.get(i);
            if (mo != null && mo.mgDeletedGhost) {
                ghostIds.add(mo.getId());
            }
        }
        if (ghostIds.isEmpty()) {
            return false;
        }
        MgMessageHistory.getInstance().forgetDeleted(host.getCurrentAccount(), host.getDialogId(), ghostIds);
        host.mgProcessDeletedMessages(ghostIds);
        return ghostIds.size() == candidates.size() && (single != null || selected[1].size() == 0);
    }

    public void clearChat() {
        ArrayList<Integer> ghostIds = new ArrayList<>();
        for (int i = 0; i < host.messages.size(); i++) {
            MessageObject mo = host.messages.get(i);
            if (mo != null && mo.mgDeletedGhost) {
                ghostIds.add(mo.getId());
            }
        }
        MgMessageHistory.getInstance().clearDialog(host.getCurrentAccount(), host.getDialogId(), null);
        if (!ghostIds.isEmpty()) {
            host.mgProcessDeletedMessages(ghostIds);
        }
    }

    public void updateDivertedRows() {
        if (divertedGhosts == null) {
            return;
        }
        for (int i = 0; i < divertedGhosts.size(); i++) {
            host.mgUpdateRow(divertedGhosts.get(i));
        }
        divertedGhosts = null;
    }

    public boolean isEditHistoryCandidate(MessageObject selectedObject) {
        return host.getUserConfig().mg.savedMessagesHistory
                && selectedObject != null
                && selectedObject.messageOwner != null
                && MgMessageHistory.getInstance().isEditedCached(host.getCurrentAccount(), selectedObject.getDialogId(), selectedObject.getId());
    }
}
