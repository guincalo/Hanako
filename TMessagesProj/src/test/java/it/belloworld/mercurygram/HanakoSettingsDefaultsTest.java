package it.belloworld.mercurygram;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HanakoSettingsDefaultsTest {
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
