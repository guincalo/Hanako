package it.belloworld.mercurygram;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HnkLastSeenKeyTest {
    @Test public void onlyExactOwnerAndKnownFieldsMatch() {
        for (String key : new String[]{"e_41_u12_ts", "h_41_u12_ts", "h_41_u12_k"}) {
            assertTrue(HnkLastSeen.isSavedTimeKey(key, 12));
            assertFalse(HnkLastSeen.isSavedTimeKey(key, 1));
            assertFalse(HnkLastSeen.isSavedTimeKey(key, 123));
        }
        assertFalse(HnkLastSeen.isSavedTimeKey("e_41_u123_ts", 12));
        assertTrue(HnkLastSeen.isSavedTimeKey("e_9123456789_u12000000000_ts", 12000000000L));
    }

    @Test public void switchesLegacyAndMalformedKeysSurvive() {
        for (String key : new String[]{
                null, "", "on_u12", "e_41_0_ts", "e_41_u12_k", "h_41_u12", "h_41_u12_tag", "h_41_u12_k_more",
                "x_41_u12_ts", "e_41_old_u12_ts", "h_41_u012_ts", "e_41_u12_ts\n", "h_99999999999999999999_u12_k",
                "h_+1_u12_ts", "e_01_u12_ts", "e_0_u12_ts", "e_-1_u12_ts", "h__u12_ts", "h_bad_u12_k"}) {
            assertFalse(key, HnkLastSeen.isSavedTimeKey(key, 12));
        }
        assertFalse(HnkLastSeen.isSavedTimeKey("e_41_u0_ts", 0));
        assertFalse(HnkLastSeen.isSavedTimeKey("h_41_u-1_k", -1));
    }
}
