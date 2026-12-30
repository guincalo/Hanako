package it.belloworld.mercurygram.ui;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FlagSecureReason;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import it.belloworld.mercurygram.HanakoLegacyArchive;
import it.belloworld.mercurygram.HanakoLegacyArchive.Kind;

public final class HanakoLegacyArchiveActivity extends BaseFragment {
    private static final AtomicInteger NEXT_REQUEST = new AtomicInteger(26601);

    private LinearLayout items;
    private FlagSecureReason secureWindow;
    private Kind kind = Kind.DELETED;
    private final ArrayList<Long> previous = new ArrayList<>();
    private boolean unlocked;
    private boolean closed;
    private int generation;
    private int unlockRequest;
    private int copyRequest;
    private String pendingFile;

    @Override public View createView(Context context) {
        forgetView();
        actionBar.setTitle(text(R.string.HanakoLegacyTitle));
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        items = new LinearLayout(context);
        items.setOrientation(LinearLayout.VERTICAL);
        int pad = AndroidUtilities.dp(16);
        items.setPadding(pad, pad, pad, pad);
        scroll.addView(items);
        fragmentView = scroll;
        showLocked();
        return fragmentView;
    }

    @Override public void onPause() {
        super.onPause();
        unlocked = false;
        generation++;
        showLocked();
    }

    @Override public void onFragmentDestroy() {
        closed = true;
        forgetView();
        super.onFragmentDestroy();
    }

    private void forgetView() {
        unlocked = false;
        generation++;
        unlockRequest = copyRequest = 0;
        pendingFile = null;
        if (items != null) items.removeAllViews();
        if (secureWindow != null) {
            secureWindow.detach();
            secureWindow = null;
        }
    }

    private static int requestCode() {
        return NEXT_REQUEST.getAndUpdate(next -> next == 28671 ? 26601 : next + 1);
    }

    private static String text(int id) {
        return LocaleController.getString(id);
    }

    private void label(CharSequence value, boolean selectable) {
        TextView view = new TextView(items.getContext());
        view.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        view.setTextSize(15);
        view.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(6));
        view.setText(value);
        view.setTextIsSelectable(selectable);
        items.addView(view);
    }

    private void button(int id, Runnable click) {
        Button view = new Button(items.getContext());
        view.setAllCaps(false);
        view.setText(text(id));
        view.setOnClickListener(v -> click.run());
        items.addView(view);
    }

    private void showLocked() {
        if (items == null) return;
        items.removeAllViews();
        label(text(R.string.HanakoLegacyInfo), false);
        button(R.string.HanakoLegacyUnlock, this::unlock);
    }

    private void unlock() {
        Activity activity = getParentActivity();
        if (activity == null || unlockRequest != 0) return;
        KeyguardManager manager = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
        Intent confirm = manager == null || !manager.isDeviceSecure() ? null
                : manager.createConfirmDeviceCredentialIntent(text(R.string.HanakoLegacyTitle), text(R.string.HanakoLegacyInfo));
        if (confirm == null) {
            label(text(R.string.HanakoLegacySetLock), false);
            return;
        }
        try {
            unlockRequest = requestCode();
            startActivityForResult(confirm, unlockRequest);
        } catch (Exception e) {
            unlockRequest = 0;
            label(text(R.string.HanakoLegacySetLock), false);
        }
    }

    private void choose(Kind next) {
        kind = next;
        previous.clear();
        load(null);
    }

    private void load(Long before) {
        if (!unlocked || items == null) return;
        int request = ++generation;
        Kind selected = kind;
        Context context = items.getContext().getApplicationContext();
        items.removeAllViews();
        button(R.string.HanakoLegacyDeleted, () -> choose(Kind.DELETED));
        button(R.string.HanakoLegacyEdits, () -> choose(Kind.EDITS));
        button(R.string.HanakoLegacyVanished, () -> choose(Kind.VANISHED));
        int count = items.getChildCount();
        label(text(R.string.Loading), false);
        Utilities.globalQueue.postRunnable(() -> {
            HanakoLegacyArchive.Page loaded;
            try {
                loaded = HanakoLegacyArchive.read(context, selected, before);
            } catch (Exception e) {
                loaded = null;
            }
            HanakoLegacyArchive.Page page = loaded;
            AndroidUtilities.runOnUIThread(() -> {
                if (closed || !unlocked || request != generation) return;
                items.removeViews(count, items.getChildCount() - count);
                if (page == null) {
                    label(text(R.string.HanakoLegacyUnreadable), false);
                    button(R.string.HanakoLegacyRetry, () -> load(before));
                    return;
                }
                if (page.items.isEmpty()) label(text(R.string.HanakoLegacyEmpty), false);
                for (HanakoLegacyArchive.Item entry : page.items) {
                    if (entry.savedAt > 0) label(LocaleController.formatString(R.string.HanakoLegacySavedAt,
                            DateFormat.getDateTimeInstance().format(new Date(entry.savedAt))), false);
                    if (entry.title != null && !entry.title.isEmpty()) label(entry.title, true);
                    if (entry.text != null && !entry.text.isEmpty()) label(entry.text, true);
                    else if (entry.unreadable) label(text(R.string.HanakoLegacyMessageUnreadable), false);
                    else if (entry.media == null && entry.thumb == null) label(text(R.string.HanakoLegacyNoText), false);
                    if (entry.media != null) button(R.string.HanakoLegacySaveMedia, () -> pickCopy(entry.media));
                    if (entry.thumb != null) button(R.string.HanakoLegacySaveThumb, () -> pickCopy(entry.thumb));
                    View divider = new View(items.getContext());
                    divider.setBackgroundColor(getThemedColor(Theme.key_divider));
                    items.addView(divider, -1, AndroidUtilities.dp(1));
                }
                if (!previous.isEmpty()) button(R.string.HanakoLegacyNewer, () -> load(previous.remove(previous.size() - 1)));
                if (page.more != null) button(R.string.HanakoLegacyOlder, () -> {
                    previous.add(before);
                    load(page.more);
                });
                ((ScrollView) fragmentView).scrollTo(0, 0);
            });
        });
    }

    private void pickCopy(String path) {
        if (!unlocked || pendingFile != null) return;
        Activity activity = getParentActivity();
        if (activity == null) return;
        try {
            File source = HanakoLegacyArchive.mediaFile(activity, path);
            if (source == null) {
                label(text(R.string.HanakoLegacyMissingMedia), false);
                return;
            }
            Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("application/octet-stream");
            picker.putExtra(Intent.EXTRA_TITLE, source.getName());
            pendingFile = path;
            copyRequest = requestCode();
            startActivityForResult(picker, copyRequest);
        } catch (Exception e) {
            copyRequest = 0;
            pendingFile = null;
            label(text(R.string.HanakoLegacyCopyFailed), false);
        }
    }

    @Override public void onActivityResultFragment(int request, int result, Intent data) {
        if (closed) return;
        if (unlockRequest != 0 && request == unlockRequest) {
            unlockRequest = 0;
            Activity activity = getParentActivity();
            if (result == Activity.RESULT_OK && activity != null && activity.getWindow() != null) {
                if (secureWindow == null) {
                    // Hold through pause as well, so switching apps cannot capture the last archive frame.
                    secureWindow = new FlagSecureReason(activity.getWindow(), () -> true);
                    secureWindow.attach();
                }
                unlocked = true;
                choose(kind);
            }
        } else if (copyRequest != 0 && request == copyRequest) {
            copyRequest = 0;
            String path = pendingFile;
            pendingFile = null;
            Uri uri = result == Activity.RESULT_OK && data != null ? data.getData() : null;
            if (path == null || uri == null || !"content".equals(uri.getScheme()) || items == null) return;
            LinearLayout targetView = items;
            Context context = targetView.getContext().getApplicationContext();
            Utilities.globalQueue.postRunnable(() -> {
                boolean copied = false;
                try {
                    try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException("cannot open selected copy destination");
                        HanakoLegacyArchive.copyMedia(context, path, out);
                    }
                    copied = true;
                } catch (Exception ignored) {
                    // The picker owns any partial destination; do not delete the document.
                }
                int status = copied ? R.string.HanakoLegacyCopyDone : R.string.HanakoLegacyCopyFailed;
                AndroidUtilities.runOnUIThread(() -> {
                    if (!closed && items == targetView) label(text(status), false);
                });
            });
        }
    }
}
