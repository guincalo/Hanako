package it.belloworld.mercurygram;

import org.junit.Test;

import static org.junit.Assert.*;

public class HanakoArchiveKeyTest {
    @Test public void keysNeverClaimOldSlots() {
        assertTrue(PlusUtil.archiveKey(1, false) < 0);
        assertEquals(PlusUtil.NO_OWNER, PlusUtil.archiveKey(0, false));
        assertEquals(PlusUtil.NO_OWNER, PlusUtil.archiveKey(-1, true));
        assertEquals(PlusUtil.NO_OWNER, PlusUtil.archiveKey(Long.MAX_VALUE, true));
    }

    @Test public void sameIdOnTestAndProductionIsNotTheSameAccount() {
        long uid = (1L << 52) - 1;
        long production = PlusUtil.archiveKey(uid, false);
        long test = PlusUtil.archiveKey(uid, true);
        assertNotEquals(production, test);
        assertNotEquals(test, PlusUtil.NO_OWNER);
        assertNotEquals(production, PlusUtil.archiveKey(uid - 1, true));
    }

    @Test public void storedKeysStayCompatible() {
        // Changing this encoding needs a migration in both databases and the media directory.
        assertEquals(-84, PlusUtil.archiveKey(42, false));
        assertEquals(-85, PlusUtil.archiveKey(42, true));
    }
}
