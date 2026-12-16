package it.belloworld.mercurygram.ui;

import java.util.Locale;
import java.util.function.IntPredicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** Only labels and navigation. Never holds account data, control values or callbacks. */
final class HanakoSettingsSearch {
    private static final Pattern BREAKS = Pattern.compile("[^\\p{L}\\p{N}]+");

    private static String normalize(String s) {
        return BREAKS.matcher(s.toLowerCase(Locale.ROOT).replace('ё', 'е')).replaceAll(" ").trim();
    }

    static String[] tokens(String query) {
        String cleaned = normalize(query);
        return cleaned.isEmpty() ? new String[0] : cleaned.split(" ");
    }

    // Common alternate words, not a second list of settings. A new row needs none.
    private static final String[][] SYNONYMS = {
        {"ads", "advert", "реклам", "реклама", "sponsor", "спонсор"},
        {"ghost", "призрак", "невидим"},
        {"premium", "премиум"},
        {"backup", "резерв", "бэкап", "бекап"},
        {"deleted", "удален"},
        {"read", "прочтен", "прочит"},
        {"typing", "печата"},
        {"oled", "amoled"},
        {"feedback", "отзыв", "заметк"},
        {"statistics", "статистик", "telemetry", "телеметр"}
    };

    static final class Row {
        final int page, id;
        final String path, title;
        private final Row parent;
        private final String words;

        Row(int page, int id, String path, String title, Row parent, UnaryOperator<String> transliterate) {
            this.page = page;
            this.id = id;
            this.path = path;
            this.title = title;
            this.parent = parent;
            String text = normalize(title + " " + path);
            StringBuilder keys = new StringBuilder(" ").append(text);
            String latin = transliterate.apply(text);
            if (latin != null && !text.equals(latin)) keys.append(' ').append(normalize(latin));
            for (String[] family : SYNONYMS) {
                for (String term : family) {
                    if (keys.indexOf(" " + term) >= 0) {
                        for (String other : family) keys.append(' ').append(other);
                        break;
                    }
                }
            }
            words = keys.toString();
        }

        boolean matches(String[] tokens) {
            for (String token : tokens) {
                // Word prefixes: "ads" should not find "reads" or "downloads".
                if (!words.contains(" " + token)) return false;
            }
            return tokens.length > 0;
        }

        Row visible(IntPredicate present) {
            Row candidate = this;
            while (candidate != null && !present.test(candidate.id)) candidate = candidate.parent;
            return candidate;
        }
    }

    private HanakoSettingsSearch() {}
}
