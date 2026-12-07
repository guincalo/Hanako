package it.belloworld.mercurygram;

import java.util.ArrayList;

import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.Components.FilterTabsView;

public final class MgDefaultFolder {

    private MgDefaultFolder() {}

    public static int folderIndex(UserConfig userConfig, MessagesController messagesController) {
        return -1;
    }

    public static int stableId(UserConfig userConfig, MessagesController messagesController) {
        return -1;
    }

    public static boolean isOnBackLandingTab(UserConfig userConfig, MessagesController messagesController, FilterTabsView filterTabsView) {
        return filterTabsView == null || filterTabsView.isFirstTabSelected();
    }
}
