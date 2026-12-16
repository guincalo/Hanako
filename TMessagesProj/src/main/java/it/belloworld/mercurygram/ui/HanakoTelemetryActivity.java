package it.belloworld.mercurygram.ui;

import android.app.Activity;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.utils.TextWatcherImpl;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

import it.belloworld.mercurygram.HanakoTelemetry;

public class HanakoTelemetryActivity extends UniversalFragment {

    private static final int ID_ENABLED = 1;
    private static final int ID_FEEDBACK = 2;
    private static final int ID_SEND_NOW = 3;
    private static final int ID_VIEW = 4;
    private static final int ID_ENDPOINT = 5;
    private static final int ID_KEY = 6;
    private static final int ID_RESET_ID = 7;
    private static final int ID_CLEAR = 8;

    private static boolean devOptions;
    private final String defaultScreen;

    public HanakoTelemetryActivity() {
        this("telemetry");
    }

    public HanakoTelemetryActivity(String screen) {
        this.defaultScreen = TextUtils.isEmpty(screen) ? "telemetry" : screen;
    }

    @Override
    protected CharSequence getTitle() {
        return LocaleController.getString(R.string.HanakoTelemetryTitle);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        boolean on = HanakoTelemetry.isEnabled();
        String endpoint = HanakoTelemetry.getEndpoint();
        items.add(UItem.asCheck(ID_ENABLED, LocaleController.getString(R.string.HanakoTelemetryEnable)).setChecked(on));
        items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoTelemetryInfo)));

        items.add(UItem.asButton(ID_FEEDBACK, R.drawable.msg_edit, LocaleController.getString(R.string.HanakoTelemetryFeedbackBtn)));
        if (!TextUtils.isEmpty(endpoint)) {
            items.add(UItem.asButton(ID_SEND_NOW, R.drawable.msg_send, LocaleController.getString(R.string.HanakoTelemetrySendNow)));
        }
        items.add(UItem.asButton(ID_VIEW, R.drawable.msg_info, LocaleController.getString(R.string.HanakoTelemetryView)));
        String last = HanakoTelemetry.lastResult;
        items.add(UItem.asShadow(TextUtils.isEmpty(last) ? null
                : LocaleController.formatString(R.string.HanakoTelemetryLastResult, resultText(last))));

        if (!devOptions) return;
        items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoTelemetryDevHeader)));
        items.add(UItem.asButton(ID_ENDPOINT, LocaleController.getString(R.string.HanakoTelemetryEndpoint),
                TextUtils.isEmpty(endpoint) ? LocaleController.getString(R.string.HanakoTelemetryEndpointNone) : shortHost(endpoint)));
        items.add(UItem.asButton(ID_KEY, LocaleController.getString(R.string.HanakoTelemetryKey),
                LocaleController.getString(HanakoTelemetry.hasUploadKey() ? R.string.HanakoTelemetryKeySet : R.string.HanakoTelemetryKeyNotSet)));
        items.add(UItem.asButton(ID_CLEAR, LocaleController.getString(R.string.HanakoTelemetryClear)));
        items.add(UItem.asButton(ID_RESET_ID, LocaleController.getString(R.string.HanakoTelemetryResetId)));
        items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoTelemetryEndpointInfo)));
    }

    private static String shortHost(String url) {
        String s = url.replaceFirst("^https://", "");
        int slash = s.indexOf('/');
        return slash > 0 ? s.substring(0, slash) : s;
    }

    private static String resultText(String r) {
        if ("ok".equals(r)) return LocaleController.getString(R.string.HanakoTelemetryResultOk);
        if ("proxy".equals(r)) return LocaleController.getString(R.string.HanakoTelemetryResultProxy);
        if ("feedback unconfirmed".equals(r)) return LocaleController.getString(R.string.HanakoTelemetryFeedbackUnconfirmed);
        return r;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_ENABLED:
                HanakoTelemetry.setEnabled(!HanakoTelemetry.isEnabled());
                refresh();
                break;
            case ID_FEEDBACK:
                askFeedback(this, defaultScreen, this::refresh);
                break;
            case ID_SEND_NOW:
                toast(LocaleController.getString(R.string.HanakoTelemetrySending));
                HanakoTelemetry.uploadNow(this::refresh);
                break;
            case ID_ENDPOINT:
                askText(R.string.HanakoTelemetryEndpoint, R.string.HanakoTelemetryEndpointHint, HanakoTelemetry.getEndpoint(), false, value -> {
                    if (!HanakoTelemetry.setEndpoint(value)) toast(LocaleController.getString(R.string.HanakoTelemetryEndpointBad));
                    refresh();
                });
                break;
            case ID_KEY:
                askText(R.string.HanakoTelemetryKey, R.string.HanakoTelemetryKeyHint, "", true, value -> {
                    HanakoTelemetry.setUploadKey(value);
                    refresh();
                });
                break;
            case ID_VIEW:
                showPreview();
                break;
            case ID_CLEAR:
                HanakoTelemetry.clearPending();
                toast(LocaleController.getString(R.string.HanakoTelemetryCleared));
                break;
            case ID_RESET_ID:
                HanakoTelemetry.resetInstallId();
                toast(LocaleController.getString(R.string.HanakoTelemetryIdReset));
                break;
            default:
                break;
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (item.id != ID_ENABLED) return false;
        devOptions = !devOptions;
        toast(LocaleController.getString(devOptions ? R.string.HanakoTelemetryDevShown : R.string.HanakoTelemetryDevHidden));
        refresh();
        return true;
    }

    public static void askFeedback(org.telegram.ui.ActionBar.BaseFragment fragment, String screen, Runnable onResult) {
        Activity activity = fragment != null ? fragment.getParentActivity() : null;
        if (activity == null) return;
        Theme.ResourcesProvider rp = fragment.getResourceProvider();
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);

        final EditText screenField = new EditText(activity);
        screenField.setSingleLine(true);
        screenField.setHint(LocaleController.getString(R.string.HanakoTelemetryFeedbackArea));
        screenField.setText(TextUtils.isEmpty(screen) ? "general" : screen);
        screenField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        screenField.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        screenField.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, rp));
        layout.addView(screenField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 8));

        final EditText noteField = new EditText(activity);
        noteField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        noteField.setMinLines(3);
        noteField.setMaxLines(7);
        noteField.setGravity(Gravity.TOP | Gravity.START);
        noteField.setHint(LocaleController.getString(R.string.HanakoTelemetryFeedbackHint));
        noteField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        noteField.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        noteField.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, rp));
        layout.addView(noteField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 0));

        TextView noteLength = new TextView(activity);
        noteLength.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        layout.addView(noteLength, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 0));

        AlertDialog.Builder b = new AlertDialog.Builder(activity, rp);
        b.setTitle(LocaleController.getString(R.string.HanakoTelemetryFeedbackBtn));
        b.setView(layout);
        b.setPositiveButton(LocaleController.getString(R.string.Send), (d, w) -> {
            String note = HanakoTelemetry.feedbackDraft(noteField.getText());
            if (!noteField.isEnabled() || note.isEmpty() || note.length() > HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH) return;
            String area = screenField.getText() != null ? screenField.getText().toString().trim() : "general";
            View send = ((AlertDialog) d).getButton(DialogInterface.BUTTON_POSITIVE);
            noteField.setEnabled(false);
            screenField.setEnabled(false);
            if (send != null) send.setEnabled(false);
            HanakoTelemetry.addFeedback(area, note, status -> {
                if (status == HanakoTelemetry.FeedbackStatus.STORED || status == HanakoTelemetry.FeedbackStatus.QUEUED
                        || status == HanakoTelemetry.FeedbackStatus.UNCONFIRMED) {
                    d.dismiss();
                } else {
                    noteField.setEnabled(true);
                    screenField.setEnabled(true);
                    if (send != null) send.setEnabled(true);
                }
                Activity current = fragment.getParentActivity();
                if (current == null || current.isFinishing()) return;
                int message;
                switch (status) {
                    case STORED: message = R.string.HanakoTelemetryFeedbackStored; break;
                    case QUEUED: message = R.string.HanakoTelemetryFeedbackQueued; break;
                    case UNCONFIRMED: message = R.string.HanakoTelemetryFeedbackUnconfirmed; break;
                    case QUEUE_FULL: message = R.string.HanakoTelemetryFeedbackFull; break;
                    case CLEARED: message = R.string.HanakoTelemetryFeedbackCleared; break;
                    default: message = R.string.HanakoTelemetryFeedbackNotSaved; break;
                }
                Toast.makeText(current, LocaleController.getString(message), Toast.LENGTH_LONG).show();
                if (onResult != null) onResult.run();
            });
        });
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), (d, w) -> d.cancel());
        AlertDialog dialog = b.create();
        dialog.setDismissDialogByButtons(false);

        Runnable updateNoteLength = () -> {
            int length = HanakoTelemetry.feedbackDraft(noteField.getText()).length();
            boolean tooLong = length > HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH;
            noteLength.setText(LocaleController.formatString(tooLong ? R.string.HanakoTelemetryFeedbackTooLong
                    : R.string.HanakoTelemetryFeedbackLength, length, HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH));
            noteLength.setTextColor(Theme.getColor(tooLong ? Theme.key_text_RedRegular : Theme.key_dialogTextGray3, rp));
            View send = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (send != null) send.setEnabled(noteField.isEnabled() && length > 0 && !tooLong);
        };
        noteField.addTextChangedListener(new TextWatcherImpl() {
            @Override
            public void afterTextChanged(Editable s) {
                updateNoteLength.run();
            }
        });
        fragment.showDialog(dialog);
        updateNoteLength.run();
    }

    private void refresh() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    private void toast(String text) {
        Activity a = getParentActivity();
        if (a != null) Toast.makeText(a, text, Toast.LENGTH_SHORT).show();
    }

    private interface TextCallback {
        void run(String value);
    }

    private void askText(int titleRes, int hintRes, String current, boolean secret, TextCallback callback) {
        Activity activity = getParentActivity();
        if (activity == null) return;
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_URI));
        field.setHint(LocaleController.getString(hintRes));
        field.setText(current);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        field.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        field.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, getResourceProvider()));
        LinearLayout layout = new LinearLayout(activity);
        layout.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 0));
        AlertDialog.Builder b = new AlertDialog.Builder(activity, getResourceProvider());
        b.setTitle(LocaleController.getString(titleRes));
        b.setView(layout);
        b.setPositiveButton(LocaleController.getString(R.string.OK), (d, w) ->
                callback.run(field.getText() != null ? field.getText().toString() : ""));
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        showDialog(b.create());
    }

    private void showPreview() {
        Activity activity = getParentActivity();
        if (activity == null) return;
        JSONObject payload = HanakoTelemetry.buildPayload(true);
        String text;
        try {
            text = payload != null ? payload.toString(2) : "";
        } catch (Exception e) {
            text = "";
        }
        TextView tv = new TextView(activity);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        tv.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        tv.setTextIsSelectable(true);
        tv.setText(text);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(tv);
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        TextView note = new TextView(activity);
        note.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        note.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, getResourceProvider()));
        note.setText(LocaleController.getString(R.string.HanakoTelemetryViewInfo));
        layout.addView(note, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 8));
        layout.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 360, 24, 0, 24, 0));
        AlertDialog.Builder b = new AlertDialog.Builder(activity, getResourceProvider());
        b.setTitle(LocaleController.getString(R.string.HanakoTelemetryView));
        b.setView(layout);
        b.setPositiveButton(LocaleController.getString(R.string.OK), null);
        showDialog(b.create());
    }
}
