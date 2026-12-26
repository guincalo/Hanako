package it.belloworld.mercurygram.search;

import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Pattern;

import it.belloworld.mercurygram.HanakoTelemetry;

public class MgSearchQuery {

    public static final MgSearchQuery EMPTY = new MgSearchQuery(null);

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,32}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public String q;
    public TLRPC.MessagesFilter filter;
    public int minDate;
    public int maxDate;
    public String fromUsername;
    public TLRPC.InputPeer fromPeer;

    private MgSearchQuery(String q) {
        this.q = q;
    }

    public static MgSearchQuery parse(String raw) {
        return parse(raw, null);
    }

    public static MgSearchQuery parse(String raw, MessagesController messagesController) {
        MgSearchQuery result = new MgSearchQuery(raw);
        if (raw == null) {
            return result;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("#") || trimmed.startsWith("$")) {
            return result;
        }
        StringBuilder rest = new StringBuilder();
        for (String token : WHITESPACE.split(trimmed)) {
            if (!parseToken(result, token, messagesController)) {
                if (rest.length() > 0) {
                    rest.append(' ');
                }
                rest.append(token);
            }
        }
        result.q = result.hasOperators() || result.fromUsername != null ? rest.toString() : raw;
        if (result.hasOperators()) {
            HanakoTelemetry.count(HanakoTelemetry.SEARCH_OPERATOR);
        }
        return result;
    }

    private static boolean parseToken(MgSearchQuery result, String token, MessagesController messagesController) {
        int colon = token.indexOf(':');
        if (colon <= 0 || colon == token.length() - 1) {
            return false;
        }
        String key = token.substring(0, colon).toLowerCase(Locale.US);
        String value = token.substring(colon + 1);
        switch (key) {
            case "from": {
                String username = value.startsWith("@") ? value.substring(1) : value;
                if (!USERNAME.matcher(username).matches()) {
                    return false;
                }
                if (messagesController != null) {
                    TLRPC.InputPeer peer = MessagesController.getInputPeer(messagesController.getUserOrChat(username));
                    if (peer == null) {
                        return false;
                    }
                    result.fromPeer = peer;
                }
                result.fromUsername = username;
                return true;
            }
            case "before":
            case "after":
            case "date": {
                LocalDate day = parseDay(value.toLowerCase(Locale.US));
                if (day == null) {
                    return false;
                }
                int start = startOfDay(day);
                int end = start > 0 ? startOfDay(day.plusDays(1)) : 0;
                if (start <= 0 || end <= 0) {
                    return false;
                }
                if ("after".equals(key)) {
                    result.minDate = start;
                } else if ("before".equals(key)) {
                    result.maxDate = start;
                } else {
                    result.minDate = start;
                    result.maxDate = end;
                }
                return true;
            }
            case "type": {
                TLRPC.MessagesFilter filter = filterFor(value.toLowerCase(Locale.US));
                if (filter == null) {
                    return false;
                }
                result.filter = filter;
                return true;
            }
            default:
                return false;
        }
    }

    private static LocalDate parseDay(String value) {
        switch (value) {
            case "today":
                return LocalDate.now();
            case "yesterday":
                return LocalDate.now().minusDays(1);
            default:
                try {
                    return LocalDate.parse(value);
                } catch (DateTimeParseException e) {
                    return null;
                }
        }
    }

    private static int startOfDay(LocalDate day) {
        long seconds = day.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
        return seconds > 0 && seconds <= Integer.MAX_VALUE ? (int) seconds : 0;
    }

    private static TLRPC.MessagesFilter filterFor(String value) {
        switch (value) {
            case "photo":
                return new TLRPC.TL_inputMessagesFilterPhotos();
            case "video":
                return new TLRPC.TL_inputMessagesFilterVideo();
            case "voice":
                return new TLRPC.TL_inputMessagesFilterVoice();
            case "round":
                return new TLRPC.TL_inputMessagesFilterRoundVideo();
            case "music":
                return new TLRPC.TL_inputMessagesFilterMusic();
            case "gif":
                return new TLRPC.TL_inputMessagesFilterGif();
            case "file":
            case "doc":
            case "document":
                return new TLRPC.TL_inputMessagesFilterDocument();
            case "link":
            case "url":
                return new TLRPC.TL_inputMessagesFilterUrl();
            case "contact":
                return new TLRPC.TL_inputMessagesFilterContacts();
            case "geo":
            case "location":
                return new TLRPC.TL_inputMessagesFilterGeo();
            case "poll":
                return new TLRPC.TL_inputMessagesFilterPoll();
            case "mention":
                return new TLRPC.TL_inputMessagesFilterMyMentions();
            case "pinned":
                return new TLRPC.TL_inputMessagesFilterPinned();
            default:
                return null;
        }
    }

    public boolean hasOperators() {
        return filter != null || minDate > 0 || maxDate > 0 || fromPeer != null;
    }

    public void applyTo(TLRPC.TL_messages_search req) {
        if (filter != null) {
            req.filter = filter;
        }
        if (minDate > 0) {
            req.min_date = minDate;
        }
        if (maxDate > 0) {
            req.max_date = maxDate;
        }
        if (fromPeer != null && (req.flags & 1) == 0) {
            req.from_id = fromPeer;
            req.flags |= 1;
        }
    }
}
