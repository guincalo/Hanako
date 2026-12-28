package it.belloworld.mercurygram;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HanakoSettingsDefaultsTest {
    @Test public void optionalSendingPreferencesStayWithTheAccount() {
        MgAccountConfig account = new MgAccountConfig();
        account.ghostScheduledSend = account.hideChoosingSticker = account.hideEmojiInteractions = account.disableCloudDrafts = true;
        assertSendingDefaults(new MgAccountConfig());
        account.reset();
        assertSendingDefaults(account);
    }

    private static void assertSendingDefaults(MgAccountConfig account) {
        assertFalse(account.ghostScheduledSend);
        assertFalse(account.hideChoosingSticker);
        assertFalse(account.hideEmojiInteractions);
        assertFalse(account.disableCloudDrafts);
    }

    @Test public void newAndResetAccountsShowMessageDetailsButNotAnAlwaysOnCounter() {
        MgAccountConfig account = new MgAccountConfig();
        assertTrue(account.messageDetailsMenu);
        assertFalse(account.showCharCounter);
        account.messageDetailsMenu = false;
        account.showCharCounter = true;
        assertTrue(new MgAccountConfig().messageDetailsMenu);
        assertFalse(account.messageDetailsMenu);
        account.reset();
        assertTrue(account.messageDetailsMenu);
        assertFalse(account.showCharCounter);
    }
}
