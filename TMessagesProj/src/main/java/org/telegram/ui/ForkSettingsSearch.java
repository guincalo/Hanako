package org.telegram.ui;

import java.util.function.UnaryOperator;

/** Classic's text filter, shared by flat settings and Hanako's nested menu. */
public final class ForkSettingsSearch {
    private final String haystack, translit;

    public ForkSettingsSearch(CharSequence label, CharSequence help, CharSequence value,
                              UnaryOperator<String> transliterate) {
        final StringBuilder sb = new StringBuilder();
        if (label != null) sb.append(label).append(' ');
        if (help != null) sb.append(help).append(' ');
        if (value != null) sb.append(value);

        haystack = sb.toString().toLowerCase();
        translit = transliterate.apply(haystack);
    }

    public boolean matches(String[] tokens) {
        for (String token : tokens) {
            if (token.isEmpty()) continue;
            if (haystack.contains(token)) continue;
            if (translit != null && translit.contains(token)) continue;
            return false;
        }
        return true;
    }
}
