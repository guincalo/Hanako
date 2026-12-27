package it.belloworld.mercurygram;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class HanakoTelemetryBatchTest {
    private static final String TODAY = "2026-12-07";
    private static final String YESTERDAY = "2026-12-06";

    private static JSONObject queue() throws Exception {
        return new JSONObject().put("days", new JSONObject()).put("state", new JSONObject())
                .put("errors", new JSONArray()).put("feedback", new JSONArray());
    }

    private static HanakoTelemetryBatch batch(JSONObject queue, boolean enabled, boolean includeToday)
            throws Exception {
        return new HanakoTelemetryBatch(queue, enabled, includeToday, true, TODAY, 30);
    }

    @Test
    public void countsAddedAfterSnapshotAreNotAcknowledged() throws Exception {
        JSONObject root = queue();
        JSONObject days = root.getJSONObject("days");
        JSONObject counts = new JSONObject().put("open", 2).put("send", 1);
        days.put(TODAY, counts);
        HanakoTelemetryBatch sent = batch(root, true, true);

        counts.put("open", 3).put("edit", 1);
        days.put("2026-12-08", new JSONObject().put("open", 1));
        JSONObject onWire = sent.data.getJSONArray("days").getJSONObject(0).getJSONObject("counts");
        assertEquals(2, onWire.getInt("open"));
        assertFalse(onWire.has("edit"));

        sent.acknowledge(root, true);
        assertEquals(1, counts.getInt("open"));
        assertEquals(1, counts.getInt("edit"));
        assertFalse(counts.has("send"));
        assertEquals(1, days.getJSONObject("2026-12-08").getInt("open"));
    }

    @Test
    public void stateReplacementSurvivesButSentStateDoesNot() throws Exception {
        JSONObject root = queue();
        JSONObject days = root.getJSONObject("days");
        JSONObject states = root.getJSONObject("state");
        days.put(TODAY, new JSONObject()).put(YESTERDAY, new JSONObject());
        states.put(TODAY, new JSONObject().put("enabled", false));
        states.put(YESTERDAY, new JSONObject().put("enabled", false));
        HanakoTelemetryBatch sent = batch(root, true, true);

        states.put(TODAY, new JSONObject().put("enabled", true));
        sent.acknowledge(root, true);
        assertTrue(states.getJSONObject(TODAY).getBoolean("enabled"));
        assertTrue(days.has(TODAY));
        assertFalse(days.has(YESTERDAY));
        assertFalse(states.has(YESTERDAY));
    }

    @Test
    public void deduplicatedErrorIncrementAndNewErrorSurviveAcknowledgement() throws Exception {
        JSONObject root = queue();
        JSONArray errors = root.getJSONArray("errors");
        JSONObject first = new JSONObject().put("count", 2);
        errors.put(first).put(new JSONObject().put("count", 1));
        HanakoTelemetryBatch sent = batch(root, true, true);

        first.put("count", 3);
        JSONObject newError = new JSONObject().put("count", 5);
        errors.put(newError);
        sent.acknowledge(root, true);
        errors = root.getJSONArray("errors");
        assertEquals(2, errors.length());
        assertEquals(1, errors.getJSONObject(0).getInt("count"));
        assertSame(newError, errors.getJSONObject(1));
    }

    @Test
    public void feedbackSurvivesQueueTrimAndIdenticalText() throws Exception {
        JSONObject root = queue();
        JSONObject first = new JSONObject().put("note", "fixture");
        JSONObject second = new JSONObject().put("note", "fixture");
        root.getJSONArray("feedback").put(first).put(second);
        HanakoTelemetryBatch sent = batch(root, true, true);

        JSONObject third = new JSONObject().put("note", "fixture");
        root.put("feedback", new JSONArray().put(second).put(third));
        sent.acknowledge(root, true);
        assertEquals(1, root.getJSONArray("feedback").length());
        assertSame(third, root.getJSONArray("feedback").getJSONObject(0));
        assertTrue(sent.includesFeedback(second));
        assertFalse(sent.includesFeedback(third));
    }

    @Test
    public void passiveOptOutDoesNotSendOrRemovePassiveData() throws Exception {
        JSONObject root = queue();
        root.getJSONObject("days").put(YESTERDAY, new JSONObject().put("open", 1));
        root.getJSONArray("errors").put(new JSONObject().put("count", 1));
        root.getJSONArray("feedback").put(new JSONObject().put("note", "fixture"));
        HanakoTelemetryBatch feedbackOnly = batch(root, false, true);
        assertTrue(feedbackOnly.canSend(root, false));
        assertEquals(0, feedbackOnly.data.getJSONArray("days").length());
        assertEquals(0, feedbackOnly.data.getJSONArray("errors").length());
        assertEquals(1, feedbackOnly.data.getJSONArray("feedback").length());
        feedbackOnly.acknowledge(root, true);
        assertEquals(1, root.getJSONObject("days").length());
        assertEquals(1, root.getJSONArray("errors").length());
        assertEquals(0, root.getJSONArray("feedback").length());
    }

    @Test
    public void clearInvalidatesAnInflightBatchEvenAfterReOptIn() throws Exception {
        JSONObject root = queue();
        root.getJSONArray("feedback").put(new JSONObject().put("note", "fixture"));
        HanakoTelemetryBatch sent = batch(root, true, true);
        assertFalse(sent.canSend(root, false));

        JSONObject replacement = queue();
        JSONObject newNote = new JSONObject().put("note", "fixture");
        replacement.getJSONArray("feedback").put(newNote);
        assertFalse(sent.canSend(replacement, true));
        sent.acknowledge(replacement, true);
        assertSame(newNote, replacement.getJSONArray("feedback").getJSONObject(0));
    }

    @Test
    public void regularBatchLeavesTodayAndOversizeReductionOnlyAcksIncludedErrors() throws Exception {
        JSONObject root = queue();
        root.getJSONObject("days").put(TODAY, new JSONObject().put("open", 1));
        root.getJSONObject("days").put(YESTERDAY, new JSONObject().put("open", 2));
        JSONObject omitted = new JSONObject().put("count", 2);
        root.getJSONArray("errors").put(new JSONObject().put("count", 1)).put(omitted);
        HanakoTelemetryBatch sent = batch(root, true, false);
        assertTrue(sent.reduceErrors());
        assertEquals(1, sent.data.getJSONArray("errors").length());
        sent.acknowledge(root, true);
        assertTrue(root.getJSONObject("days").has(TODAY));
        assertFalse(root.getJSONObject("days").has(YESTERDAY));
        assertSame(omitted, root.getJSONArray("errors").getJSONObject(0));
    }

    @Test
    public void legacySuccessDoesNotForgetNoteOrIncludeItInLaterPassiveUpload() throws Exception {
        JSONObject root = queue();
        root.getJSONObject("days").put(YESTERDAY, new JSONObject().put("open", 2));
        JSONObject note = new JSONObject().put("note", "fixture");
        root.getJSONArray("feedback").put(note);
        HanakoTelemetryBatch sent = batch(root, true, true);
        sent.acknowledge(root, false);
        assertSame(note, root.getJSONArray("feedback").getJSONObject(0));
        assertEquals(0, root.getJSONObject("days").length());
        HanakoTelemetryBatch passive = new HanakoTelemetryBatch(root, true, true, false, TODAY, 30);
        assertEquals(0, passive.data.getJSONArray("feedback").length());
    }

    @Test
    public void onlyExplicitlyRequestedNoteIsSentAndAcknowledged() throws Exception {
        JSONObject root = queue();
        JSONObject first = new JSONObject().put("note", "older");
        JSONObject second = new JSONObject().put("note", "new");
        root.getJSONObject("days").put(YESTERDAY, new JSONObject().put("open", 2));
        root.getJSONArray("feedback").put(first).put(second);
        HanakoTelemetryBatch sent = new HanakoTelemetryBatch(root, false, true, true, second, TODAY, 30);

        assertEquals(0, sent.data.getJSONArray("days").length());
        assertEquals(1, sent.data.getJSONArray("feedback").length());
        assertEquals("new", sent.data.getJSONArray("feedback").getJSONObject(0).getString("note"));
        sent.acknowledge(root, true);
        assertEquals(1, root.getJSONArray("feedback").length());
        assertSame(first, root.getJSONArray("feedback").getJSONObject(0));
        assertEquals(2, root.getJSONObject("days").getJSONObject(YESTERDAY).getInt("open"));
    }

    @Test
    public void legacyErrorProseIsNotSentButLocationsRemain() throws Exception {
        JSONObject root = queue();
        JSONObject legacy = new JSONObject().put("message", "private synthetic data")
                .put("stack", new JSONArray().put("org.telegram.Example.open(Example.java:7)")
                        .put("Caused by: java.io.IOException: private synthetic cause")
                        .put("private synthetic stack entry"))
                .put("kind", "caught").put("class", "java.io.IOException");
        root.getJSONArray("errors").put(legacy);
        JSONObject sent = batch(root, true, true).data.getJSONArray("errors").getJSONObject(0);
        assertEquals("", sent.getString("message"));
        assertEquals("org.telegram.Example.open(?:7)", sent.getJSONArray("stack").getString(0));
        assertEquals("Caused by: java.io.IOException", sent.getJSONArray("stack").getString(1));
        assertEquals(2, sent.getJSONArray("stack").length());
        assertFalse(sent.toString().contains("private synthetic"));
    }
}
