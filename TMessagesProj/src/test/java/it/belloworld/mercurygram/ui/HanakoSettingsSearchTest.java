package it.belloworld.mercurygram.ui;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.Locale;

public class HanakoSettingsSearchTest {
    private static HanakoSettingsSearch.Row row(String title) {
        return new HanakoSettingsSearch.Row(1, 200, "Ghost mode", title, null, s -> s);
    }

    @Test public void metadataAndLabelDriveIndexWithoutARegistry() {
        HanakoSettingsSearch.Row extra = row("Lighthouse");
        assertTrue(extra.matches(HanakoSettingsSearch.tokens("gho LIGHT")));
        assertFalse(extra.matches(HanakoSettingsSearch.tokens("beacon")));
        HanakoSettingsSearch.Row renamed = row("Beacon");
        assertTrue(renamed.matches(HanakoSettingsSearch.tokens("beacon")));
        assertFalse(renamed.matches(HanakoSettingsSearch.tokens("LIGHT")));
    }

    @Test public void matchesAllWordsAcrossTitleAndSectionIgnoringOrder() {
        HanakoSettingsSearch.Row reads = row("Read receipts");
        assertTrue(reads.matches(HanakoSettingsSearch.tokens("  RECEIPT  ghOSt ")));
        assertFalse(reads.matches(HanakoSettingsSearch.tokens("read battery")));
        assertEquals(0, HanakoSettingsSearch.tokens("   ").length);
    }

    @Test public void foldsCasePunctuationAndCyrillicWithoutTheDeviceLocale() {
        Locale save = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertTrue(row("Pitch black (OLED)").matches(HanakoSettingsSearch.tokens("PITCH/OLED")));
            assertTrue(row("Удалённые и изменённые сообщения")
                    .matches(HanakoSettingsSearch.tokens("УДАЛЕННЫЕ сообщ")));
            assertTrue(row("счётчик").matches(HanakoSettingsSearch.tokens("СЧЕТЧИК")));
        } finally {
            Locale.setDefault(save);
        }
    }

    @Test public void transliterationAndAliasesAreNotExtraDestinations() {
        HanakoSettingsSearch.Row ru = new HanakoSettingsSearch.Row(4, 611, "Внешний вид",
                "Скрыть рекламу Telegram", null, s -> s.replace("рекламу", "reklamu"));
        assertTrue(ru.matches(HanakoSettingsSearch.tokens("reklam")));
        assertTrue(ru.matches(HanakoSettingsSearch.tokens("ads")));
        assertTrue(row("Hide sponsored ads").matches(HanakoSettingsSearch.tokens("реклама")));
        assertFalse(row("Hide Premium offers").matches(HanakoSettingsSearch.tokens("ads")));
    }

    @Test public void usesClassicTextFilterWithHelpButNotShortSuffixes() {
        HanakoSettingsSearch.Row extra = new HanakoSettingsSearch.Row(4, 611, "Appearance",
                "Hide sponsored ads", "Videos in channels", null, s -> s);
        assertTrue(extra.matches(HanakoSettingsSearch.tokens("ideos onsor")));
        assertFalse(extra.matches(HanakoSettingsSearch.tokens("videos battery")));
        assertFalse(row("Downloads and reads").matches(HanakoSettingsSearch.tokens("ads")));
    }

    @Test public void promotesTheTitleWithItsGroupWithoutReorderingTheMenu() {
        HanakoSettingsSearch.Row appearance = row("Apply theme");
        HanakoSettingsSearch.Row other = row("App shortcuts");
        HanakoSettingsSearch.Row exact = new HanakoSettingsSearch.Row(0, 114, "Connection", "App", null, s -> s);
        HanakoSettingsSearch.Row sibling = new HanakoSettingsSearch.Row(0, 115, "Connection", "Other apps", null, s -> s);
        var menu = Arrays.asList(appearance, other, sibling, exact);
        assertEquals(Arrays.asList(exact, sibling, appearance, other),
                HanakoSettingsSearch.results(menu, HanakoSettingsSearch.tokens("app")));
        assertEquals(Arrays.asList(appearance, other, sibling, exact), menu);
    }

    @Test public void hiddenResultResolvesToNearestVisibleControlWithoutInvokingIt() {
        HanakoSettingsSearch.Row master = row("Ghost mode");
        HanakoSettingsSearch.Row reads = new HanakoSettingsSearch.Row(1, 210, "", "Read receipts", master, s -> s);
        HanakoSettingsSearch.Row reply = new HanakoSettingsSearch.Row(1, 214, "", "Read on reply", reads, s -> s);
        assertSame(reply, reply.visible(id -> true));
        assertSame(reads, reply.visible(id -> id != 214));
        assertSame(master, reply.visible(id -> id == 200));
        assertNull(reply.visible(id -> false));
    }
}
