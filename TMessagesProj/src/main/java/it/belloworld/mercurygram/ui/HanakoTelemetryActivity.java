package it.belloworld.mercurygram.ui;

import android.app.Activity;
import android.content.DialogInterface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.utils.TextWatcherImpl;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.net.URI;
import java.util.ArrayList;

import it.belloworld.mercurygram.HanakoTelemetry;

public class HanakoTelemetryActivity extends UniversalFragment {

    private static final int ID_ENABLED = 1;
    private static final int ID_COMPOSE = 2;
    private static final int ID_SEND_NOW = 3;
    private static final int ID_RETRY = 4;
    private static final int ID_ENDPOINT = 5;
    private static final int ID_KEY = 6;
    private static final int ID_RESET_ID = 7;
    private static final int ID_CLEAR = 8;
    private static final int ID_DISCARD = 9;
    private static final int ID_ADVANCED = 10;

    // A non-null source means this is the feedback screen, not the diagnostics screen.
    private final String feedbackSource;
    private final Runnable onResult;
    private boolean advanced;
    private boolean busy;
    private String draft = "";
    private int feedbackStatus;

    public HanakoTelemetryActivity() {
        this(null, null);
    }

    private HanakoTelemetryActivity(String feedbackSource, Runnable onResult) {
        this.feedbackSource = feedbackSource;
        this.onResult = onResult;
    }

    public static void askFeedback(BaseFragment fragment, String source, Runnable onResult) {
        fragment.presentFragment(new HanakoTelemetryActivity(TextUtils.isEmpty(source) ? "general" : source, onResult));
    }

    @Override
    protected CharSequence getTitle() {
        return str(feedbackSource == null ? R.string.HanakoTelemetryTitle : R.string.HanakoTelemetryFeedbackBtn);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        String endpoint = HanakoTelemetry.getEndpoint();
        boolean canSend = !TextUtils.isEmpty(host(endpoint));
        if (feedbackSource == null) {
            fillDiagnostics(items, canSend);
        } else {
            fillFeedback(items, canSend);
        }
        items.add(UItem.asHeader(str(R.string.HanakoTelemetryDestination)));
        items.add(UItem.asButton(ID_ENDPOINT, str(R.string.HanakoTelemetryEndpoint), canSend
                ? host(endpoint) : str(R.string.HanakoTelemetryEndpointNone)));
        items.add(UItem.asShadow(str(R.string.HanakoTelemetryEndpointInfo)));
        items.add(UItem.asButton(ID_ADVANCED, str(R.string.HanakoTelemetryDevHeader)));
        if (advanced) {
            items.add(UItem.asButton(ID_KEY, str(R.string.HanakoTelemetryKey), str(HanakoTelemetry.hasUploadKey()
                    ? R.string.HanakoTelemetryKeySet : R.string.HanakoTelemetryKeyNotSet)));
            if (feedbackSource == null) {
                items.add(UItem.asButton(ID_RESET_ID, str(R.string.HanakoTelemetryResetId)));
            }
        }
    }

    private void fillDiagnostics(ArrayList<UItem> items, boolean canSend) {
        boolean enabled = HanakoTelemetry.isEnabled();
        items.add(UItem.asCheck(ID_ENABLED, str(R.string.HanakoTelemetryEnable)).setChecked(enabled));
        items.add(UItem.asShadow(str(R.string.HanakoTelemetryInfo)));
        if (enabled) {
            items.add(UItem.asHeader(str(R.string.HanakoTelemetryWaitingTitle)));
            HanakoTelemetry.UsageSummary summary = HanakoTelemetry.pendingUsageSummary();
            boolean waiting = summary.days != 0 || summary.events != 0 || summary.errors != 0;
            items.add(UItem.asShadow(waiting
                    ? LocaleController.formatString(R.string.HanakoTelemetryWaitingCounts, summary.days, summary.events, summary.errors)
                    : str(R.string.HanakoTelemetryNoUsagePending)));
            if (waiting && canSend && !busy) {
                items.add(UItem.asButton(ID_SEND_NOW, R.drawable.msg_send, str(R.string.HanakoTelemetrySendNow)));
            }
        }
        items.add(UItem.asButton(ID_CLEAR, str(R.string.HanakoTelemetryClear)));
        if (busy) {
            items.add(UItem.asShadow(str(R.string.HanakoTelemetrySending)));
        } else if (enabled && !TextUtils.isEmpty(HanakoTelemetry.lastResult)) {
            String result = HanakoTelemetry.lastResult;
            int message = "ok".equals(result) ? R.string.HanakoTelemetryResultOk
                    : "proxy".equals(result) ? R.string.HanakoTelemetryResultProxy
                    : "nothing pending".equals(result) ? R.string.HanakoTelemetryNoUsagePending
                    : R.string.HanakoTelemetryResultFailed;
            items.add(UItem.asShadow(LocaleController.formatString(R.string.HanakoTelemetryLastResult, str(message))));
        }
    }

    private void fillFeedback(ArrayList<UItem> items, boolean canSend) {
        items.add(UItem.asShadow(str(R.string.HanakoTelemetryFeedbackInfo)));
        if (!busy) items.add(UItem.asButton(ID_COMPOSE, R.drawable.msg_edit, str(R.string.HanakoTelemetryFeedbackCompose)));
        items.add(UItem.asHeader(str(R.string.HanakoTelemetryFeedbackOutbox)));
        int pending = HanakoTelemetry.pendingFeedbackCount();
        items.add(UItem.asShadow(pending == 0 ? str(R.string.HanakoTelemetryFeedbackEmpty)
                : LocaleController.formatString(R.string.HanakoTelemetryFeedbackPendingCount, pending)));
        if (pending > 0) {
            if (!busy && canSend) items.add(UItem.asButton(ID_RETRY, R.drawable.msg_send, str(R.string.HanakoTelemetryFeedbackRetry)));
            if (!busy) items.add(UItem.asButton(ID_DISCARD, str(R.string.HanakoTelemetryFeedbackDiscard)));
            if (!canSend) items.add(UItem.asShadow(str(R.string.HanakoTelemetryFeedbackNoDestination)));
        }
        if (busy || feedbackStatus != 0) {
            items.add(UItem.asShadow(str(busy ? R.string.HanakoTelemetrySending : feedbackStatus)));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_ENABLED:
                if (!HanakoTelemetry.setEnabled(!HanakoTelemetry.isEnabled())) {
                    toast(R.string.HanakoTelemetryClearFailed);
                }
                refresh();
                break;
            case ID_COMPOSE:
                if (!busy) compose();
                break;
            case ID_SEND_NOW:
                if (busy || !HanakoTelemetry.isEnabled()) break;
                busy = true;
                refresh();
                HanakoTelemetry.uploadNow(() -> {
                    busy = false;
                    refresh();
                });
                break;
            case ID_CLEAR:
                confirm(R.string.HanakoTelemetryClear, R.string.HanakoTelemetryClearPrompt, () -> {
                    toast(HanakoTelemetry.clearPending() ? R.string.HanakoTelemetryCleared : R.string.HanakoTelemetryClearFailed);
                    refresh();
                });
                break;
            case ID_RETRY:
                confirm(R.string.HanakoTelemetryFeedbackRetry, R.string.HanakoTelemetryFeedbackRetryPrompt, () -> {
                    if (busy) return;
                    busy = true;
                    refresh();
                    HanakoTelemetry.retryFeedback(this::feedbackResult);
                });
                break;
            case ID_DISCARD:
                confirm(R.string.HanakoTelemetryFeedbackDiscard, R.string.HanakoTelemetryFeedbackDiscardPrompt, () -> {
                    feedbackStatus = HanakoTelemetry.discardFeedback() ? R.string.HanakoTelemetryFeedbackDiscarded
                            : R.string.HanakoTelemetryFeedbackDiscardFailed;
                    refresh();
                });
                break;
            case ID_ENDPOINT:
                askText(R.string.HanakoTelemetryEndpoint, R.string.HanakoTelemetryEndpointHint, HanakoTelemetry.getEndpoint(), false, value -> {
                    String url = value.trim();
                    if ((!url.isEmpty() && host(url) == null) || !HanakoTelemetry.setEndpoint(url)) {
                        toast(R.string.HanakoTelemetryEndpointBad);
                    }
                    refresh();
                });
                break;
            case ID_KEY:
                askText(R.string.HanakoTelemetryKey, R.string.HanakoTelemetryKeyHint, "", true, value -> {
                    HanakoTelemetry.setUploadKey(value);
                    refresh();
                });
                break;
            case ID_RESET_ID:
                HanakoTelemetry.resetInstallId();
                toast(R.string.HanakoTelemetryIdReset);
                break;
            case ID_ADVANCED:
                advanced = !advanced;
                refresh();
                break;
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void compose() {
        Activity activity = getParentActivity();
        if (activity == null) return;
        Theme.ResourcesProvider rp = getResourceProvider();
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        boolean canSend = !TextUtils.isEmpty(host(HanakoTelemetry.getEndpoint()));

        EditText field = addField(layout, R.string.HanakoTelemetryFeedbackHint, draft);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setMinLines(3);
        field.setMaxLines(7);
        field.setGravity(Gravity.TOP | Gravity.START);

        TextView length = new TextView(activity);
        length.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        layout.addView(length, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 4));

        TextView status = new TextView(activity);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        status.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!canSend) status.setText(str(R.string.HanakoTelemetryFeedbackNoDestination));
        layout.addView(status, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 8));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, rp);
        builder.setTitle(str(R.string.HanakoTelemetryFeedbackCompose));
        builder.setView(layout);
        builder.setNegativeButton(str(R.string.Close), (d, w) -> d.dismiss());
        builder.setPositiveButton(str(canSend ? R.string.Send : R.string.Save), (d, w) -> {
            String note = HanakoTelemetry.feedbackDraft(field.getText());
            if (busy || !field.isEnabled() || note.isEmpty() || note.length() > HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH) return;
            View button = ((AlertDialog) d).getButton(DialogInterface.BUTTON_POSITIVE);
            busy = true;
            field.setEnabled(false);
            if (button != null) button.setEnabled(false);
            status.setText(str(R.string.HanakoTelemetrySending));
            refresh();
            HanakoTelemetry.addFeedback(feedbackSource, note, result -> {
                boolean saved = result == HanakoTelemetry.FeedbackStatus.STORED || result == HanakoTelemetry.FeedbackStatus.QUEUED
                        || result == HanakoTelemetry.FeedbackStatus.UNCONFIRMED;
                if (saved) draft = "";
                if (!saved) field.setEnabled(true);
                feedbackResult(result);
                status.setText(str(feedbackStatus));
                if (!saved && button != null) button.setEnabled(true);
                if (result == HanakoTelemetry.FeedbackStatus.STORED) d.dismiss();
            });
        });
        AlertDialog dialog = builder.create();
        dialog.setDismissDialogByButtons(false);
        Runnable update = () -> {
            int n = HanakoTelemetry.feedbackDraft(field.getText()).length();
            boolean tooLong = n > HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH;
            length.setText(LocaleController.formatString(tooLong ? R.string.HanakoTelemetryFeedbackTooLong
                    : R.string.HanakoTelemetryFeedbackLength, n, HanakoTelemetry.MAX_FEEDBACK_NOTE_LENGTH));
            length.setTextColor(Theme.getColor(tooLong ? Theme.key_text_RedRegular : Theme.key_dialogTextGray3, rp));
            View send = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (send != null) send.setEnabled(!busy && field.isEnabled() && n > 0 && !tooLong);
        };
        field.addTextChangedListener(new TextWatcherImpl() {
            @Override
            public void afterTextChanged(Editable s) {
                draft = s.toString();
                update.run();
            }
        });
        showDialog(dialog);
        update.run();
    }

    private void feedbackResult(HanakoTelemetry.FeedbackStatus status) {
        busy = false;
        switch (status) {
            case STORED: feedbackStatus = R.string.HanakoTelemetryFeedbackStored; break;
            case QUEUED: feedbackStatus = R.string.HanakoTelemetryFeedbackQueued; break;
            case UNCONFIRMED: feedbackStatus = R.string.HanakoTelemetryFeedbackUnconfirmed; break;
            case QUEUE_FULL: feedbackStatus = R.string.HanakoTelemetryFeedbackFull; break;
            case CLEARED: feedbackStatus = R.string.HanakoTelemetryFeedbackCleared; break;
            case NOTHING_PENDING: feedbackStatus = R.string.HanakoTelemetryFeedbackEmpty; break;
            default: feedbackStatus = R.string.HanakoTelemetryFeedbackNotSaved; break;
        }
        refresh();
        if (onResult != null) onResult.run();
    }

    private static String host(String url) {
        try {
            URI uri = URI.create(url);
            if (url.length() <= 300 && "https".equals(uri.getScheme()) && uri.getUserInfo() == null && uri.getFragment() == null) {
                String h = uri.getHost();
                return h == null || uri.getPort() < 0 ? h : h + ":" + uri.getPort();
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }

    private void confirm(int title, int message, Runnable action) {
        Activity a = getParentActivity();
        if (a == null) return;
        showDialog(new AlertDialog.Builder(a, getResourceProvider())
                .setTitle(str(title)).setMessage(str(message))
                .setPositiveButton(str(R.string.OK), (d, w) -> action.run())
                .setNegativeButton(str(R.string.Cancel), null).create());
    }

    private EditText addField(LinearLayout layout, int hint, String text) {
        EditText field = new EditText(layout.getContext());
        field.setHint(str(hint));
        field.setText(text);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        field.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        field.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, getResourceProvider()));
        layout.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 0));
        return field;
    }

    private interface TextCallback {
        void run(String value);
    }

    private void askText(int title, int hint, String current, boolean secret, TextCallback callback) {
        Activity a = getParentActivity();
        if (a == null) return;
        LinearLayout layout = new LinearLayout(a);
        EditText field = addField(layout, hint, current);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_URI));
        showDialog(new AlertDialog.Builder(a, getResourceProvider()).setTitle(str(title)).setView(layout)
                .setPositiveButton(str(R.string.Save), (d, w) -> callback.run(field.getText().toString()))
                .setNegativeButton(str(R.string.Cancel), null).create());
    }

    private void refresh() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    private void toast(int message) {
        Activity a = getParentActivity();
        if (a != null) Toast.makeText(a, str(message), Toast.LENGTH_SHORT).show();
    }

    private static String str(int r) {
        return LocaleController.getString(r);
    }
}
