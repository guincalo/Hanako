package it.belloworld.mercurygram;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FeedReports;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;

public final class HanakoQuick {

    private static final String UI_PREFS = "hanako_ui";
    private static final String KEY_INTRO_PREFIX = "privacy_intro_";

    private HanakoQuick() {
    }

    private static SharedPreferences ui() {
        return ApplicationLoader.applicationContext.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE);
    }

    public static void onDialogsResume(BaseFragment f) {
        if (f == null) return;
        AndroidUtilities.runOnUIThread(() -> {
            // Chats is normally a page of MainTabsActivity, not the top fragment itself.
            Activity activity = f.getParentActivity();
            if (!AndroidUtilities.isActivityRunning(activity) || !activity.hasWindowFocus()
                    || f.isPaused() || f.isRemovingFromStack()
                    || BaseFragment.hasSheets(f) || !FeedReports.isOnView(f)) {
                return;
            }
            HanakoBackup.showPendingResult(f);
            if (!FeedReports.hasDialog(f)) {
                maybeShowPrivacyIntro(f);
            }
        }, 900);
    }

    private static void maybeShowPrivacyIntro(BaseFragment f) {
        final int account = f.getCurrentAccount();
        UserConfig uc = UserConfig.getInstance(account);
        if (!uc.isClientActivated()) return;
        final String key = KEY_INTRO_PREFIX + uc.getClientUserId();
        if (ui().getBoolean(key, false)) return;
        final boolean ghost = PlusGhost.isEnabled(account);
        StringBuilder msg = new StringBuilder();
        if (ghost) {
            msg.append(LocaleController.getString(R.string.HanakoIntroGhost));
        } else {
            msg.append(LocaleController.getString(R.string.HanakoIntroGhostOff));
        }
        if (uc.mg.savedMessagesHistory) {
            msg.append("\n\n").append(LocaleController.getString(MgDeletedRetention.needsPeriodReview(account)
                    ? R.string.HanakoReviewRetention : R.string.HanakoIntroDeleted));
        }
        if (uc.mg.hidePremiumPromo) {
            msg.append("\n\n").append(LocaleController.getString(R.string.HanakoIntroPromo));
        }
        try {
            AlertDialog.Builder b = new AlertDialog.Builder(f.getParentActivity(), f.getResourceProvider());
            b.setTitle(LocaleController.getString(ghost ? R.string.HanakoIntroTitle : R.string.HanakoIntroTitleOff));
            b.setMessage(msg.toString());
            if (ghost) {
                b.setPositiveButton(LocaleController.getString(R.string.HanakoIntroKeep), null);
                b.setNegativeButton(LocaleController.getString(R.string.HanakoIntroTurnOff), (d, w) -> {
                    PlusGhost.setEnabled(account, false);
                    try {
                        BulletinFactory.of(f).createSimpleBulletin(R.raw.contact_check, LocaleController.getString(R.string.PlusGhostModeOff)).show();
                    } catch (Exception e) {
                        FileLog.e(e);
                    }
                });
            } else {
                b.setPositiveButton(LocaleController.getString(R.string.OK), null);
            }
            b.setNeutralButton(LocaleController.getString(R.string.PlusGhostSettings), (d, w) -> PlusGhost.openGhostSettings(f));
            if (f.showDialog(b.create()) != null) {
                ui().edit().putBoolean(key, true).apply();
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }
}
