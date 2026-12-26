package it.belloworld.mercurygram.ui;

import org.telegram.ui.ForkSettingsSearch;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
        if (cleaned.isEmpty()) return new String[0];
        String[] parts = cleaned.split(" ");
        // Short fragments stay word prefixes: "ads" should not find "reads" or "downloads".
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].length() <= 3) parts[i] = " " + parts[i];
        }
        return parts;
    }

    static List<Row> results(List<Row> rows, String[] terms) {
        ArrayList<Row> hits = new ArrayList<>();
        StringBuilder query = new StringBuilder();
        for (String term : terms) query.append(term.trim()).append(' ');
        String prefix = query.toString();
        Row first = null;
        for (Row row : rows) {
            if (!row.matches(terms)) continue;
            hits.add(row);
            String title = normalize(row.title) + " ";
            if (title.equals(prefix) || (first == null && title.startsWith(prefix))) first = row;
        }
        // "App" should surface App API ID before "Appearance" or "apply" in help.
        // Move its section with it so the same header never appears twice.
        if (first != null && first != hits.get(0)) {
            Row top = first;
            hits.sort(Comparator.comparingInt(row -> row == top ? 0 : row.path.equals(top.path) ? 1 : 2));
        }
        return hits;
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
        private final ForkSettingsSearch search;

        Row(int page, int id, String path, String title, Row parent, UnaryOperator<String> transliterate) {
            this(page, id, path, title, "", parent, transliterate);
        }

        Row(int page, int id, String path, String title, String detail, Row parent, UnaryOperator<String> transliterate) {
            this.page = page;
            this.id = id;
            this.path = path;
            this.title = title;
            this.parent = parent;
            String text = normalize(title + " " + path);
            StringBuilder keys = new StringBuilder(" ").append(text);
            for (String[] family : SYNONYMS) {
                for (String term : family) {
                    if (keys.indexOf(" " + term) >= 0) {
                        for (String other : family) keys.append(' ').append(other);
                        break;
                    }
                }
            }
            // Search static help, never the value of a private setting.
            search = new ForkSettingsSearch(keys, normalize(detail), null, transliterate);
        }

        boolean matches(String[] tokens) {
            return tokens.length > 0 && search.matches(tokens);
        }

        Row visible(IntPredicate present) {
            Row candidate = this;
            while (candidate != null && !present.test(candidate.id)) candidate = candidate.parent;
            return candidate;
        }
    }

    private HanakoSettingsSearch() {}
}
