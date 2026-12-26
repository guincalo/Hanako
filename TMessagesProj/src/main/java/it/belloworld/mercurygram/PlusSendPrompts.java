package it.belloworld.mercurygram;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;

/**
 * plus f16: ask before sending a voice message, round video, sticker or GIF, and before starting
 * a voice or video call. Every kind has its own switch (device-wide, default off), like Nagram's
 * confirmAVMessage / askBeforeCall and Octogram's promptBefore*.
 *
 * Purely local: a dialog in front of an action the user started anyway. No network requests.
 *
 * Skipped on purpose: scheduled sends (the date picker already is a confirmation) and paid
 * sends for which Telegram already asks. A saved price cap may skip that native dialog.
 */
public final class PlusSendPrompts {

    public static final int KIND_VOICE = 0;
    public static final int KIND_ROUND = 1;
    public static final int KIND_STICKER = 2;
    public static final int KIND_GIF = 3;
    public static final int KIND_VOICE_CALL = 4;
    public static final int KIND_VIDEO_CALL = 5;
    public static final int KIND_COUNT = 6;

    private static final String[] KEYS = {"voice", "round", "sticker", "gif", "voice_call", "video_call"};

    private PlusSendPrompts() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("plus_f16", Context.MODE_PRIVATE);
    }

    private static boolean validKind(int kind) {
        return kind >= 0 && kind < KIND_COUNT;
    }

    public static boolean isEnabled(int kind) {
        return validKind(kind) && prefs().getBoolean(KEYS[kind], false);
    }

    public static void setEnabled(int kind, boolean value) {
        if (validKind(kind)) {
            prefs().edit().putBoolean(KEYS[kind], value).apply();
        }
    }

    /** Settings row label for a kind. */
    public static String label(int kind) {
        switch (kind) {
            case KIND_VOICE: return LocaleController.getString(R.string.PlusPromptVoiceRow);
            case KIND_ROUND: return LocaleController.getString(R.string.PlusPromptRoundRow);
            case KIND_STICKER: return LocaleController.getString(R.string.PlusPromptStickerRow);
            case KIND_GIF: return LocaleController.getString(R.string.PlusPromptGifRow);
            case KIND_VOICE_CALL: return LocaleController.getString(R.string.PlusPromptVoiceCallRow);
            case KIND_VIDEO_CALL: return LocaleController.getString(R.string.PlusPromptVideoCallRow);
            default: return "";
        }
    }

    /** Sticker picker documents can be GIFs (secret chats, saved GIFs sent as documents). */
    public static int stickerKind(TLRPC.Document document) {
        return document != null && MessageObject.isGifDocument(document) ? KIND_GIF : KIND_STICKER;
    }

    /**
     * Shows the "Send ...?" dialog for {@code kind} and runs {@code onConfirm} on Send.
     * Cancel or back just closes the dialog. Callers check {@link #isEnabled} first.
     */
    public static void confirm(Context context, int kind, Theme.ResourcesProvider resourcesProvider, Runnable onConfirm) {
        if (context == null) {
            return;
        }
        HanakoTelemetry.count(HanakoTelemetry.SEND_PROMPT_SHOWN); // hanako: usage statistics (off by default)
        final String title;
        switch (kind) {
            case KIND_VOICE: title = LocaleController.getString(R.string.PlusPromptVoiceTitle); break;
            case KIND_ROUND: title = LocaleController.getString(R.string.PlusPromptRoundTitle); break;
            case KIND_GIF: title = LocaleController.getString(R.string.PlusPromptGifTitle); break;
            default: title = LocaleController.getString(R.string.PlusPromptStickerTitle); break;
        }
        show(new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(title)
                .setMessage(LocaleController.getString(R.string.PlusPromptSendMessage))
                .setPositiveButton(LocaleController.getString(R.string.Send), (d, w) -> onConfirm.run())
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null));
    }

    /**
     * Hook for sticker / GIF sends that already sit behind the paid-message check: runs
     * {@code send} now, or after the dialog when the kind is switched on.
     * {@code scheduleDate != 0} or {@code nativePaidPrompt} send straight away (already confirmed).
     * Forkgram’s combined sticker/GIF confirmation switch also applies to either media kind.
     */
    public static void runSend(Context context, int kind, int scheduleDate, boolean nativePaidPrompt, Theme.ResourcesProvider resourcesProvider, Runnable send) {
        if (scheduleDate != 0 || nativePaidPrompt || !(isEnabled(kind) || (kind == KIND_STICKER || kind == KIND_GIF) && MessagesController.getGlobalMainSettings().getBoolean("confirmGifStickerSend", false))) {
            send.run();
            return;
        }
        confirm(context, kind, resourcesProvider, send);
    }

    /**
     * Hook for a new private call after native permission and service-state checks.
     * {@code retry} re-enters the checked entry for this confirmed attempt only.
     */
    public static boolean interceptCall(Context context, TLRPC.User user, boolean videoCall, Runnable retry) {
        if (context == null || user == null || !isEnabled(videoCall ? KIND_VIDEO_CALL : KIND_VOICE_CALL)) {
            return false;
        }
        final String name = UserObject.getUserName(user);
        final boolean[] consumed = {false};
        show(new AlertDialog.Builder(context)
                .setTitle(LocaleController.getString(videoCall ? R.string.VideoCall : R.string.Call))
                .setMessage(LocaleController.formatString(videoCall ? R.string.PlusPromptVideoCallMessage : R.string.PlusPromptVoiceCallMessage, name))
                .setPositiveButton(LocaleController.getString(videoCall ? R.string.VideoCall : R.string.Call), (d, w) -> {
                    if (consumed[0]) return;
                    consumed[0] = true;
                    retry.run();
                })
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null));
        return true;
    }

    /** If the window is gone the dialog fails and nothing is sent: an unconfirmed send is what the switch is for. */
    private static void show(AlertDialog.Builder builder) {
        try {
            if (builder.show().isShowing()) return;
        } catch (Exception e) {
            FileLog.e(e);
        }
        Activity activity = AndroidUtilities.findActivity(builder.getContext());
        if (AndroidUtilities.isActivityRunning(activity)) {
            try {
                Toast.makeText(activity, LocaleController.getString(R.string.ErrorOccurred), Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }
}
