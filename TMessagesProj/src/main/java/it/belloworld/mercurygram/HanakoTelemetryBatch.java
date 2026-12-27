package it.belloworld.mercurygram;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Snapshot/ack operations run under the telemetry lock; no batch bookkeeping goes on the wire. */
final class HanakoTelemetryBatch {
    final JSONObject data = new JSONObject();
    private final JSONObject queue;
    private final boolean passive;
    private final Map<String, JSONObject> states = new HashMap<>();
    private final Map<JSONObject, Integer> errors = new IdentityHashMap<>();
    private final ArrayList<JSONObject> errorOrder = new ArrayList<>();
    private final Map<JSONObject, Boolean> feedback = new IdentityHashMap<>();

    HanakoTelemetryBatch(JSONObject queue, boolean passive, boolean includeToday, boolean includeFeedback,
                         String today, int maxDays)
            throws JSONException {
        this(queue, passive, includeToday, includeFeedback, null, today, maxDays);
    }

    HanakoTelemetryBatch(JSONObject queue, boolean passive, boolean includeToday, boolean includeFeedback,
                         JSONObject onlyNote, String today, int maxDays) throws JSONException {
        this.queue = queue;
        this.passive = passive;
        JSONArray outDays = new JSONArray();
        JSONArray outErrors = new JSONArray();
        JSONArray outFeedback = new JSONArray();
        data.put("days", outDays).put("errors", outErrors).put("feedback", outFeedback);
        if (passive) {
            JSONObject days = queue.getJSONObject("days");
            JSONObject liveStates = queue.optJSONObject("state");
            Iterator<String> dates = days.keys();
            while (dates.hasNext() && outDays.length() < maxDays) {
                String date = dates.next();
                if (!includeToday && date.compareTo(today) >= 0) continue;
                JSONObject sent = new JSONObject().put("date", date)
                        .put("counts", copy(days.getJSONObject(date)));
                JSONObject state = liveStates == null ? null : liveStates.optJSONObject(date);
                if (state != null) {
                    sent.put("state", copy(state));
                    states.put(date, state);
                }
                outDays.put(sent);
            }
            JSONArray liveErrors = queue.getJSONArray("errors");
            for (int i = 0; i < liveErrors.length(); i++) {
                JSONObject error = liveErrors.getJSONObject(i);
                outErrors.put(errorWithoutProse(error));
                errors.put(error, error.optInt("count", 1));
                errorOrder.add(error);
            }
        }
        if (includeFeedback) {
            JSONArray liveFeedback = queue.getJSONArray("feedback");
            for (int i = 0; i < liveFeedback.length(); i++) {
                JSONObject note = liveFeedback.getJSONObject(i);
                if (onlyNote != null && note != onlyNote) continue;
                outFeedback.put(copy(note));
                feedback.put(note, true);
            }
        }
    }

    private static final Pattern FRAME = Pattern.compile("([A-Za-z0-9_.$<>-]{1,250})\\([^()]{0,255}:(-?\\d{1,10})\\)");
    private static final Pattern CAUSE = Pattern.compile("Caused by: ([A-Za-z0-9_.$]{1,250})(?::.*)?");

    /** Keep only structured locations and types, even for reports queued by older builds. */
    static JSONObject errorWithoutProse(JSONObject error) throws JSONException {
        JSONObject clean = copy(error).put("message", "");
        JSONArray old = error.optJSONArray("stack");
        JSONArray stack = new JSONArray();
        if (old != null) {
            for (int i = 0; i < old.length() && stack.length() < 25; ++i) {
                String value = old.optString(i);
                Matcher frame = FRAME.matcher(value);
                if (frame.matches()) {
                    stack.put(frame.group(1) + "(?:" + frame.group(2) + ")");
                } else {
                    Matcher cause = CAUSE.matcher(value);
                    if (cause.matches()) stack.put("Caused by: " + cause.group(1));
                }
            }
        }
        return clean.put("stack", stack);
    }

    private static JSONObject copy(JSONObject value) throws JSONException {
        return new JSONObject(value.toString());
    }

    boolean canSend(JSONObject current, boolean telemetryEnabled) {
        return current == queue && (!passive || telemetryEnabled);
    }

    boolean includesFeedback(JSONObject note) {
        return feedback.containsKey(note);
    }

    /** Reduce an oversized request without acknowledging omitted entries. */
    boolean reduceErrors() {
        int size = errorOrder.size();
        if (size == 0) return false;
        JSONArray out = data.optJSONArray("errors");
        for (int i = size - 1; i >= size / 2; --i) {
            out.remove(i);
            errors.remove(errorOrder.remove(i));
        }
        return true;
    }

    void acknowledge(JSONObject current, boolean feedbackStored) throws JSONException {
        if (current != queue) return; // Clearing/opt-out replaced this queue during upload.
        JSONObject days = current.getJSONObject("days");
        JSONObject liveStates = current.optJSONObject("state");
        JSONArray sentDays = data.getJSONArray("days");
        for (int i = 0; i < sentDays.length(); i++) {
            JSONObject sent = sentDays.getJSONObject(i);
            String date = sent.getString("date");
            JSONObject counts = days.optJSONObject(date);
            if (counts == null) continue;
            JSONObject sentCounts = sent.getJSONObject("counts");
            Iterator<String> keys = sentCounts.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                int remaining = counts.optInt(key, 0) - sentCounts.getInt(key);
                if (remaining > 0) counts.put(key, remaining);
                else counts.remove(key);
            }
            if (liveStates != null && states.get(date) == liveStates.optJSONObject(date)) {
                liveStates.remove(date);
            }
            if (counts.length() == 0 && (liveStates == null || !liveStates.has(date))) {
                days.remove(date);
            }
        }

        if (passive) {
            JSONArray liveErrors = current.getJSONArray("errors");
            JSONArray remainingErrors = new JSONArray();
            for (int i = 0; i < liveErrors.length(); i++) {
                JSONObject error = liveErrors.getJSONObject(i);
                Integer sent = errors.get(error);
                if (sent == null) {
                    remainingErrors.put(error);
                } else if (error.optInt("count", 1) > sent) {
                    error.put("count", error.optInt("count", 1) - sent);
                    remainingErrors.put(error);
                }
            }
            current.put("errors", remainingErrors);
        }

        if (feedbackStored) {
            JSONArray liveFeedback = current.getJSONArray("feedback");
            JSONArray remainingFeedback = new JSONArray();
            for (int i = 0; i < liveFeedback.length(); i++) {
                JSONObject note = liveFeedback.getJSONObject(i);
                if (!includesFeedback(note)) remainingFeedback.put(note);
            }
            current.put("feedback", remainingFeedback);
        }
    }
}
