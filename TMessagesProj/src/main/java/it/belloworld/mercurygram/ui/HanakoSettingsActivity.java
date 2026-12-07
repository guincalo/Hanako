package it.belloworld.mercurygram.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.RadioColorCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

import it.belloworld.mercurygram.HanakoTelemetry;
import it.belloworld.mercurygram.HnkFloodLog;
import it.belloworld.mercurygram.HnkLastSeen;
import it.belloworld.mercurygram.MgDeletedRetention;
import it.belloworld.mercurygram.MgHistoryMedia;
import it.belloworld.mercurygram.MgMessageHistory;
import it.belloworld.mercurygram.PlusDeletedDialogs;
import it.belloworld.mercurygram.PlusDeletedReactions;
import it.belloworld.mercurygram.PlusGhost;
import it.belloworld.mercurygram.PlusGhostExceptions;
import it.belloworld.mercurygram.PlusGhostSilent;
import it.belloworld.mercurygram.PlusMessageFilters;
import it.belloworld.mercurygram.PlusMessageShot;
import it.belloworld.mercurygram.PlusProfileInfo;
import it.belloworld.mercurygram.PlusSendPrompts;
import it.belloworld.mercurygram.PlusStoryGuard;

public class HanakoSettingsActivity extends UniversalFragment {

    public static final int PAGE_HUB = 0;
    public static final int PAGE_GHOST = 1;
    public static final int PAGE_DELETED = 2;
    public static final int PAGE_PRIVACY = 3;
    public static final int PAGE_APPEARANCE = 4;

    private static final int ID_NAV_BASE = 100;
    private static final int ID_BACKUP = 110;
    private static final int ID_TELEMETRY = 111;
    private static final int ID_FEEDBACK = 112;
    private static final int ID_FLOOD_LOG = 113;
    private static final int ID_API = 114;

    // Ghost
    private static final int ID_GHOST_ON = 200;
    private static final int ID_GHOST_OPT = 210; // + 0..5
    private static final int ID_GHOST_SILENT = 220;
    private static final int ID_GHOST_EXCEPTIONS = 221;

    // Deleted
    private static final int ID_SAVED_HISTORY = 300;
    private static final int ID_KEEP_TYPE = 310; // + 0..2
    private static final int ID_MEDIA_MAX = 320;
    private static final int ID_MEDIA_CAP = 321;
    private static final int ID_DELETED_MEDIA = 322;
    private static final int ID_RULE_ADD = 323;
    private static final int ID_RULE = 400; // + idx
    private static final int ID_KEEP_REACTIONS = 324;
    private static final int ID_LOG_DIALOGS = 325;
    private static final int ID_OPEN_VANISHED = 326;
    private static final int ID_CLEAR_HISTORY = 327;

    // Privacy & Prompts
    private static final int ID_SEND_PROMPT = 500; // + 0..5
    private static final int ID_FILTERS = 520;
    private static final int ID_LAST_SEEN_ON = 521;
    private static final int ID_LAST_SEEN_CLEAR = 522;
    private static final int ID_SHOW_DC = 523;
    private static final int ID_SHOW_REG = 524;
    private static final int ID_DETAILS_MENU = 525;
    private static final int ID_DELETE_ALL_DEFAULT = 526;
    private static final int ID_PREFER_SECRET = 527;

    // Appearance & Chats
    private static final int ID_APPLY_RIN = 600;
    private static final int ID_APPLY_HANAKO = 601;
    private static final int ID_PITCH_BLACK = 602;
    private static final int ID_PITCH_BLACK_WP = 603;
    private static final int ID_MESSAGE_SHOT = 604;
    private static final int ID_CHAR_COUNTER = 605;
    private static final int ID_REAR_ROUND = 606;
    private static final int ID_NO_LIVE_PHOTOS = 607;
    private static final int ID_HIDE_CHAT_KB = 608;
    private static final int ID_PROXIMITY_OFF = 609;

    private final int page;
    private final ArrayList<MgDeletedRetention.Rule> shownRules = new ArrayList<>();
    private String deletedMediaSize = "";
    private int[] savedCounts;
    private boolean countsRequested;
    private boolean sizeRequested;

    public HanakoSettingsActivity() {
        this(PAGE_HUB);
    }

    public HanakoSettingsActivity(int page) {
        this.page = page;
    }

    public static void open(BaseFragment from, int page) {
        if (from != null) {
            from.presentFragment(new HanakoSettingsActivity(page));
        }
    }

    @Override
    public boolean onFragmentCreate() {
        final String[] names = {"hub", "ghost", "deleted", "privacy", "appearance"};
        HanakoTelemetry.countPage(page >= 0 && page < names.length ? names[page] : "hub");
        return super.onFragmentCreate();
    }

    @Override
    public void onResume() {
        super.onResume();
        countsRequested = false;
        sizeRequested = false;
        refresh();
    }

    @Override
    protected CharSequence getTitle() {
        switch (page) {
            case PAGE_GHOST: return LocaleController.getString(R.string.PlusGhostMode);
            case PAGE_DELETED: return LocaleController.getString(R.string.HanakoPageDeleted);
            case PAGE_PRIVACY: return LocaleController.getString(R.string.HanakoPagePrivacy);
            case PAGE_APPEARANCE: return LocaleController.getString(R.string.HanakoPageAppearance);
            default: return LocaleController.getString(R.string.HanakoSettingsTitle);
        }
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        final int acc = getCurrentAccount();
        switch (page) {
            case PAGE_GHOST: fillGhost(items, acc); break;
            case PAGE_DELETED: fillDeleted(items, acc); break;
            case PAGE_PRIVACY: fillPrivacy(items, acc); break;
            case PAGE_APPEARANCE: fillAppearance(items); break;
            default: fillHub(items, acc); break;
        }
    }

    private void fillHub(ArrayList<UItem> items, int acc) {
        requestDeletedMediaSize();
        boolean ghostOn = PlusGhost.isEnabled(acc);
        String ghostVal = onOff(ghostOn);
        int exc = PlusGhostExceptions.count(acc);
        if (ghostOn && exc > 0) {
            ghostVal += " · " + LocaleController.formatPluralString("ExceptionShort", exc);
        }
        items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoSettingsTitle) + " " + BuildConfig.HANAKO_VERSION));
        items.add(UItem.asButton(ID_NAV_BASE + PAGE_GHOST, R.drawable.plus_ghost,
                LocaleController.getString(R.string.PlusGhostMode), ghostVal));
        String delVal = onOff(getUserConfig().mg.savedMessagesHistory);
        if (!TextUtils.isEmpty(deletedMediaSize)) {
            delVal += " · " + deletedMediaSize;
        }
        items.add(UItem.asButton(ID_NAV_BASE + PAGE_DELETED, R.drawable.msg_delete,
                LocaleController.getString(R.string.HanakoPageDeleted), delVal));
        items.add(UItem.asButton(ID_NAV_BASE + PAGE_PRIVACY, R.drawable.msg2_secret,
                LocaleController.getString(R.string.HanakoPagePrivacy)));
        items.add(UItem.asButton(ID_NAV_BASE + PAGE_APPEARANCE, R.drawable.msg_theme,
                LocaleController.getString(R.string.HanakoPageAppearance)));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoHubAdvanced)));
        items.add(UItem.asButton(ID_BACKUP, R.drawable.msg_download,
                LocaleController.getString(R.string.HanakoBackupTitle)));
        items.add(UItem.asButton(ID_API, R.drawable.msg_link,
                LocaleController.getString(R.string.HanakoApiTitle), it.belloworld.mercurygram.HanakoApiConfig.summary()));
        items.add(UItem.asButton(ID_TELEMETRY, R.drawable.msg_stats,
                LocaleController.getString(R.string.HanakoTelemetryTitle), onOff(HanakoTelemetry.isEnabled())));
        items.add(UItem.asButton(ID_FEEDBACK, R.drawable.msg_edit,
                LocaleController.getString(R.string.HanakoTelemetryFeedbackBtn)));
        items.add(UItem.asButton(ID_FLOOD_LOG, R.drawable.msg_retry,
                LocaleController.getString(R.string.HnkFloodWaitLogTitle),
                HnkFloodLog.count() > 0 ? Integer.toString(HnkFloodLog.count()) : ""));
        items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoHubSearchInfo)));
    }

    private void fillGhost(ArrayList<UItem> items, int acc) {
        final boolean ghostOn = PlusGhost.isEnabled(acc);
        items.add(UItem.asCheck(ID_GHOST_ON, LocaleController.getString(R.string.PlusGhostMode)).setChecked(ghostOn));
        if (ghostOn) {
            final int[] labels = {
                    R.string.PlusGhostExcSendReads, R.string.PlusGhostExcSendTyping,
                    R.string.HanakoGhostOnline, R.string.HanakoGhostStories,
                    R.string.PlusGhostOptReadOnReply, R.string.PlusGhostOptForceOffline
            };
            items.add(UItem.asShadow(null));
            items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoGhostHides)));
            for (int i = 0; i < labels.length; i++) {
                if (i == 4) {
                    items.add(UItem.asShadow(null));
                    items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoGhostBehaviour)));
                }
                items.add(UItem.asCheck(ID_GHOST_OPT + i, LocaleController.getString(labels[i]))
                        .setChecked(PlusGhost.isHidden(acc, i)));
            }
            items.add(UItem.asCheck(ID_GHOST_SILENT, LocaleController.getString(R.string.PlusGhostSendSilent))
                    .setChecked(PlusGhostSilent.isEnabled(acc)));
            int exc = PlusGhostExceptions.count(acc);
            items.add(UItem.asButton(ID_GHOST_EXCEPTIONS, R.drawable.plus_ghost,
                    LocaleController.getString(R.string.PlusGhostExcTitle),
                    exc > 0 ? Integer.toString(exc) : LocaleController.getString(R.string.PlusGhostExcNone)));
        }
        items.add(UItem.asShadow(LocaleController.getString(R.string.PlusGhostSettingsInfo)));
        PlusStoryGuard.addSettingsItems(items, acc);
    }

    private void fillDeleted(ArrayList<UItem> items, int acc) {
        requestDeletedMediaSize();
        boolean on = getUserConfig().mg.savedMessagesHistory;
        items.add(UItem.asCheck(ID_SAVED_HISTORY, LocaleController.getString(R.string.MercurygramSavedMessagesHistory))
                .setChecked(on));
        items.add(UItem.asShadow(LocaleController.getString(R.string.MercurygramSavedMessagesHistoryAbout)));
        if (on) {
            items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoKeepDeletedHeader)));
            for (int t = 0; t < MgDeletedRetention.TYPE_COUNT; t++) {
                items.add(HanakoKeepDeletedActivity.TypeRow.of(ID_KEEP_TYPE + t, t, keepValue(acc, t)));
            }
            items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoKeepDeletedInfo)));

            items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoDeletedMediaHeader)));
            items.add(UItem.asButton(ID_MEDIA_MAX, LocaleController.getString(R.string.HanakoDeletedMediaMax),
                    MgDeletedRetention.mediaMaxLabel(MgDeletedRetention.getMediaMax())));
            items.add(UItem.asButton(ID_MEDIA_CAP, LocaleController.getString(R.string.HanakoDeletedMediaCap),
                    MgDeletedRetention.mediaCapLabel(MgDeletedRetention.getMediaCap())));
            items.add(UItem.asButton(ID_DELETED_MEDIA, R.drawable.msg_media,
                    LocaleController.getString(R.string.PlusF20Title), deletedMediaSize));
            items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoDeletedMediaInfo)));

            items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoRulesHeader)));
            ArrayList<MgDeletedRetention.Rule> rules = MgDeletedRetention.rules(acc);
            shownRules.clear();
            for (int i = 0; i < rules.size() && i < 200; i++) {
                MgDeletedRetention.Rule r = rules.get(i);
                shownRules.add(r);
                String who = r.user == 0 ? HanakoKeepRuleActivity.chatName(acc, r.chat)
                        : HanakoKeepRuleActivity.userName(acc, r.user) + " · " + HanakoKeepRuleActivity.chatName(acc, r.chat);
                items.add(UItem.asButton(ID_RULE + i, who, MgDeletedRetention.keepLabel(r.keep)));
            }
            items.add(UItem.asButton(ID_RULE_ADD, R.drawable.msg_add, LocaleController.getString(R.string.HanakoRuleAdd)));
            items.add(UItem.asShadow(LocaleController.getString(R.string.HanakoRulesInfo)));

            items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoDeletedInChatsHeader)));
            items.add(UItem.asCheck(ID_KEEP_REACTIONS, LocaleController.getString(R.string.PlusF07KeepReactions))
                    .setChecked(PlusDeletedReactions.isKeepEnabled()));
            items.add(UItem.asCheck(ID_LOG_DIALOGS, LocaleController.getString(R.string.PlusF07LogDialogs))
                    .setChecked(PlusDeletedDialogs.isEnabled(acc)));
            items.add(UItem.asButton(ID_OPEN_VANISHED, R.drawable.msg_archive,
                    LocaleController.getString(R.string.PlusF07DeletedDialogsTitle),
                    Integer.toString(PlusDeletedDialogs.count(acc))));
            items.add(UItem.asShadow(LocaleController.getString(R.string.PlusF07SettingsAbout)));
        }
        requestSavedCounts();
        UItem clear = UItem.asButton(ID_CLEAR_HISTORY, R.drawable.msg_clear,
                LocaleController.getString(R.string.MercurygramClearSavedHistory));
        clear.red = true;
        items.add(clear);
        items.add(UItem.asShadow(savedCounts != null ? savedCountsText(savedCounts)
                : LocaleController.getString(R.string.HanakoDeletedStorageInfo)));
    }

    private void fillPrivacy(ArrayList<UItem> items, int acc) {
        items.add(UItem.asHeader(LocaleController.getString(R.string.PlusPromptHeader)));
        for (int k = 0; k < PlusSendPrompts.KIND_COUNT; k++) {
            items.add(UItem.asCheck(ID_SEND_PROMPT + k, PlusSendPrompts.label(k))
                    .setChecked(PlusSendPrompts.isEnabled(k)));
        }
        items.add(UItem.asShadow(LocaleController.getString(R.string.PlusPromptAbout)));

        items.add(UItem.asHeader(LocaleController.getString(R.string.PlusF04Title)));
        items.add(UItem.asButton(ID_FILTERS, R.drawable.msg_archive_hide,
                LocaleController.getString(R.string.PlusF04Title), filtersSummary()));
        items.add(UItem.asCheck(ID_LAST_SEEN_ON, LocaleController.getString(R.string.HnkLastSeenHintsTitle))
                .setChecked(HnkLastSeen.isEnabled(acc)));
        if (HnkLastSeen.isEnabled(acc)) {
            items.add(UItem.asButton(ID_LAST_SEEN_CLEAR, LocaleController.getString(R.string.HnkLastSeenHintsClear)));
        }
        items.add(UItem.asShadow(LocaleController.getString(R.string.HnkLastSeenHintsAbout)));

        items.add(UItem.asHeader(LocaleController.getString(R.string.PlusF14Header)));
        items.add(UItem.asCheck(ID_SHOW_DC, LocaleController.getString(R.string.PlusF14ShowDc))
                .setChecked(PlusProfileInfo.isShowDc()));
        items.add(UItem.asCheck(ID_SHOW_REG, LocaleController.getString(R.string.PlusF14ShowRegDate))
                .setChecked(PlusProfileInfo.isShowRegDate()));
        items.add(UItem.asCheck(ID_DETAILS_MENU, LocaleController.getString(R.string.MercurygramMessageDetailsMenu))
                .setChecked(getUserConfig().mg.messageDetailsMenu));
        items.add(UItem.asCheck(ID_DELETE_ALL_DEFAULT, LocaleController.getString(R.string.MercurygramDeleteForAllByDefault))
                .setChecked(getUserConfig().mg.deleteForAllByDefault));
        items.add(UItem.asCheck(ID_PREFER_SECRET, LocaleController.getString(R.string.MercurygramPreferSecretChats))
                .setChecked(getUserConfig().mg.preferSecretChats));
        items.add(UItem.asShadow(LocaleController.getString(R.string.PlusF14About)));
    }

    private void fillAppearance(ArrayList<UItem> items) {
        items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoPageAppearance)));
        items.add(UItem.asButton(ID_APPLY_RIN, R.drawable.msg_theme, LocaleController.getString(R.string.HanakoApplyRinTheme)));
        items.add(UItem.asButton(ID_APPLY_HANAKO, R.drawable.msg_theme, LocaleController.getString(R.string.HanakoApplyHanakoTheme)));
        items.add(UItem.asButtonCheck(ID_PITCH_BLACK, LocaleController.getString(R.string.HanakoPitchBlack),
                LocaleController.getString(R.string.HanakoPitchBlackInfo)).setChecked(Theme.isPitchBlackEnabled()).setMultiline(true));
        if (Theme.isPitchBlackEnabled()) {
            items.add(UItem.asCheck(ID_PITCH_BLACK_WP, LocaleController.getString(R.string.HanakoPitchBlackWallpaper))
                    .setChecked(Theme.isPitchBlackWallpaperEnabled()));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(LocaleController.getString(R.string.HanakoPageChatsMessages)));
        items.add(UItem.asCheck(ID_MESSAGE_SHOT, LocaleController.getString(R.string.PlusMessageShotSetting))
                .setChecked(PlusMessageShot.isEnabled()));
        items.add(UItem.asCheck(ID_CHAR_COUNTER, LocaleController.getString(R.string.MercurygramShowCharCounter))
                .setChecked(getUserConfig().mg.showCharCounter));
        items.add(UItem.asCheck(ID_REAR_ROUND, LocaleController.getString(R.string.MercurygramRearRoundCamera))
                .setChecked(getUserConfig().mg.rearRoundCamera));
        items.add(UItem.asCheck(ID_NO_LIVE_PHOTOS, LocaleController.getString(R.string.MercurygramDisableLivePhotosByDefault))
                .setChecked(getUserConfig().mg.disableLivePhotosByDefault));
        items.add(UItem.asCheck(ID_HIDE_CHAT_KB, LocaleController.getString(R.string.HideChatKeyboard))
                .setChecked(getUserConfig().mg.hideChatKeyboard));
        items.add(UItem.asCheck(ID_PROXIMITY_OFF, LocaleController.getString(R.string.MercurygramDisableProximitySensor))
                .setChecked(SharedConfig.mg_disableProximitySensor));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        final int acc = getCurrentAccount();
        if (item.id >= ID_NAV_BASE && item.id <= ID_NAV_BASE + PAGE_APPEARANCE) {
            open(this, item.id - ID_NAV_BASE);
            return;
        }
        if (item.id >= ID_GHOST_OPT && item.id < ID_GHOST_OPT + PlusGhost.OPT_COUNT) {
            int opt = item.id - ID_GHOST_OPT;
            PlusGhost.setHidden(acc, opt, !PlusGhost.isHidden(acc, opt));
            refresh();
            return;
        }
        if (PlusStoryGuard.onSettingsClick(getParentActivity(), acc, item.id, this::refresh)) {
            return;
        }
        if (item.id >= ID_KEEP_TYPE && item.id < ID_KEEP_TYPE + MgDeletedRetention.TYPE_COUNT) {
            HanakoKeepDeletedActivity.showTypeMenu(this, view, acc, item.id - ID_KEEP_TYPE, () -> {
                refresh();
                AndroidUtilities.runOnUIThread(() -> {
                    countsRequested = false;
                    sizeRequested = false;
                    refresh();
                }, 700);
            });
            return;
        }
        if (item.id >= ID_RULE && item.id < ID_RULE + shownRules.size()) {
            MgDeletedRetention.Rule r = shownRules.get(item.id - ID_RULE);
            presentFragment(new HanakoKeepRuleActivity(r.chat, r.user));
            return;
        }
        if (item.id >= ID_SEND_PROMPT && item.id < ID_SEND_PROMPT + PlusSendPrompts.KIND_COUNT) {
            int k = item.id - ID_SEND_PROMPT;
            PlusSendPrompts.setEnabled(k, !PlusSendPrompts.isEnabled(k));
            refresh();
            return;
        }
        switch (item.id) {
            case ID_BACKUP: presentFragment(new HanakoBackupActivity()); break;
            case ID_API: presentFragment(new HanakoApiActivity()); break;
            case ID_TELEMETRY: presentFragment(new HanakoTelemetryActivity()); break;
            case ID_FEEDBACK: HanakoTelemetryActivity.askFeedback(this, "hanako_settings", () -> Toast.makeText(getParentActivity(), LocaleController.getString(R.string.HanakoTelemetrySending), Toast.LENGTH_SHORT).show()); break;
            case ID_FLOOD_LOG: showFloodLog(); break;
            case ID_GHOST_ON:
                PlusGhost.setEnabled(acc, !PlusGhost.isEnabled(acc));
                refresh();
                break;
            case ID_GHOST_SILENT:
                PlusGhostSilent.setEnabled(acc, !PlusGhostSilent.isEnabled(acc));
                refresh();
                break;
            case ID_GHOST_EXCEPTIONS: presentFragment(new PlusGhostExceptionsActivity()); break;
            case ID_SAVED_HISTORY:
                getUserConfig().mg.savedMessagesHistory = !getUserConfig().mg.savedMessagesHistory;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_MEDIA_MAX:
            case ID_MEDIA_CAP:
                showMediaPicker(item.id == ID_MEDIA_CAP);
                break;
            case ID_DELETED_MEDIA: presentFragment(new PlusDeletedMediaActivity(0)); break;
            case ID_RULE_ADD: presentFragment(new HanakoKeepRuleActivity(0, 0)); break;
            case ID_KEEP_REACTIONS:
                PlusDeletedReactions.setKeepEnabled(!PlusDeletedReactions.isKeepEnabled());
                refresh();
                break;
            case ID_LOG_DIALOGS:
                PlusDeletedDialogs.setEnabled(acc, !PlusDeletedDialogs.isEnabled(acc));
                refresh();
                break;
            case ID_OPEN_VANISHED: presentFragment(new PlusDeletedDialogsActivity()); break;
            case ID_CLEAR_HISTORY: confirmClearSavedHistory(); break;
            case ID_FILTERS: presentFragment(new PlusMessageFiltersActivity()); break;
            case ID_LAST_SEEN_ON:
                HnkLastSeen.setEnabled(acc, !HnkLastSeen.isEnabled(acc));
                refresh();
                break;
            case ID_LAST_SEEN_CLEAR:
                HnkLastSeen.clearAccount(acc);
                Toast.makeText(getParentActivity(), LocaleController.getString(R.string.Done), Toast.LENGTH_SHORT).show();
                break;
            case ID_SHOW_DC:
                PlusProfileInfo.setShowDc(!PlusProfileInfo.isShowDc());
                refresh();
                break;
            case ID_SHOW_REG:
                PlusProfileInfo.setShowRegDate(!PlusProfileInfo.isShowRegDate());
                refresh();
                break;
            case ID_DETAILS_MENU:
                getUserConfig().mg.messageDetailsMenu = !getUserConfig().mg.messageDetailsMenu;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_DELETE_ALL_DEFAULT:
                getUserConfig().mg.deleteForAllByDefault = !getUserConfig().mg.deleteForAllByDefault;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_PREFER_SECRET:
                getUserConfig().mg.preferSecretChats = !getUserConfig().mg.preferSecretChats;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_APPLY_RIN:
                Theme.ThemeInfo rin = Theme.getTheme("Rin");
                if (rin != null) Theme.applyTheme(rin, true);
                break;
            case ID_APPLY_HANAKO:
                Theme.ThemeInfo hanako = Theme.getTheme("Hanako");
                if (hanako != null) Theme.applyTheme(hanako, false);
                break;
            case ID_PITCH_BLACK:
                Theme.setPitchBlack(!Theme.isPitchBlackEnabled());
                refresh();
                break;
            case ID_PITCH_BLACK_WP:
                Theme.setPitchBlackWallpaper(!Theme.isPitchBlackWallpaperEnabled());
                refresh();
                break;
            case ID_MESSAGE_SHOT:
                PlusMessageShot.setEnabled(!PlusMessageShot.isEnabled());
                refresh();
                break;
            case ID_CHAR_COUNTER:
                getUserConfig().mg.showCharCounter = !getUserConfig().mg.showCharCounter;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_REAR_ROUND:
                getUserConfig().mg.rearRoundCamera = !getUserConfig().mg.rearRoundCamera;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_NO_LIVE_PHOTOS:
                getUserConfig().mg.disableLivePhotosByDefault = !getUserConfig().mg.disableLivePhotosByDefault;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_HIDE_CHAT_KB:
                getUserConfig().mg.hideChatKeyboard = !getUserConfig().mg.hideChatKeyboard;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_PROXIMITY_OFF:
                SharedConfig.toggleMgDisableProximitySensor();
                refresh();
                break;
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void refresh() {
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    private static String onOff(boolean v) {
        return LocaleController.getString(v ? R.string.PasswordOn : R.string.PasswordOff);
    }

    private static CharSequence keepValue(int acc, int type) {
        String v = MgDeletedRetention.periodLabel(MgDeletedRetention.getTypePeriod(acc, type));
        int n = MgDeletedRetention.exceptionsOf(acc, type).size();
        return n == 0 ? v : v + " · " + LocaleController.formatPluralString("ExceptionShort", n);
    }

    private static String filtersSummary() {
        if (!PlusMessageFilters.isEnabled()) return LocaleController.getString(R.string.PlusF04Off);
        int filters = PlusMessageFilters.getFilters().size();
        int users = PlusMessageFilters.getBanned().size();
        if (filters == 0 && users == 0) return LocaleController.getString(R.string.HanakoNone);
        if (users == 0) return LocaleController.formatPluralString("HanakoFilters", filters);
        return LocaleController.formatPluralString("HanakoFilters", filters) + " · " + LocaleController.formatPluralString("HanakoHiddenUsers", users);
    }

    private static String savedCountsText(int[] c) {
        if (c[0] == 0 && c[1] == 0) return LocaleController.getString(R.string.HanakoDeletedStorageEmpty);
        return LocaleController.formatString(R.string.HanakoDeletedStorageCounts,
                LocaleController.formatPluralString("HanakoDeletedCount", c[0]),
                LocaleController.formatPluralString("HanakoEditedCount", c[1]));
    }

    private void requestSavedCounts() {
        if (countsRequested) return;
        countsRequested = true;
        final int acc = getCurrentAccount();
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            int[] c = MgMessageHistory.getInstance().counts(acc, 0);
            AndroidUtilities.runOnUIThread(() -> {
                savedCounts = c;
                refresh();
            });
        });
    }

    private void requestDeletedMediaSize() {
        if (sizeRequested) return;
        sizeRequested = true;
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            long total = 0;
            try {
                total = dirSize(MgHistoryMedia.getDir(), 0);
            } catch (Throwable ignore) {
            }
            final long sz = total;
            AndroidUtilities.runOnUIThread(() -> {
                deletedMediaSize = sz > 0 ? AndroidUtilities.formatFileSize(sz) : "";
                refresh();
            });
        });
    }

    private static long dirSize(File f, int depth) {
        if (f == null || !f.exists() || depth > 4) return 0;
        if (f.isFile()) return f.length();
        long n = 0;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) n += dirSize(c, depth + 1);
        return n;
    }

    private void showMediaPicker(boolean cap) {
        Context context = getParentActivity();
        if (context == null) return;
        long[] values = cap ? MgDeletedRetention.MEDIA_CAP : MgDeletedRetention.MEDIA_MAX;
        long current = cap ? MgDeletedRetention.getMediaCap() : MgDeletedRetention.getMediaMax();
        AtomicReference<Dialog> dialogRef = new AtomicReference<>();
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        for (long value : values) {
            RadioColorCell cell = new RadioColorCell(context);
            cell.setPadding(AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4), 0);
            cell.setCheckColor(Theme.getColor(Theme.key_radioBackground), Theme.getColor(Theme.key_dialogRadioBackgroundChecked));
            cell.setTextAndValue(cap ? MgDeletedRetention.mediaCapLabel(value) : MgDeletedRetention.mediaMaxLabel(value), value == current);
            cell.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
            layout.addView(cell);
            cell.setOnClickListener(v -> {
                if (cap) MgDeletedRetention.setMediaCap(value); else MgDeletedRetention.setMediaMax(value);
                if (dialogRef.get() != null) dialogRef.get().dismiss();
                sizeRequested = false;
                AndroidUtilities.runOnUIThread(this::refresh, 500);
                refresh();
            });
        }
        Dialog d = new AlertDialog.Builder(context)
                .setTitle(LocaleController.getString(cap ? R.string.HanakoDeletedMediaCap : R.string.HanakoDeletedMediaMax))
                .setView(layout)
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create();
        dialogRef.set(d);
        showDialog(d);
    }

    private void showFloodLog() {
        Context context = getParentActivity();
        if (context == null) return;
        TextView tv = new TextView(context);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        tv.setTextIsSelectable(true);
        tv.setText(HnkFloodLog.formatReport());
        ScrollView scroll = new ScrollView(context);
        scroll.addView(tv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 20, 8, 20, 8));
        showDialog(new AlertDialog.Builder(context)
                .setTitle(LocaleController.getString(R.string.HnkFloodWaitLogTitle))
                .setView(scroll)
                .setPositiveButton(LocaleController.getString(R.string.OK), null)
                .create());
    }

    private void confirmClearSavedHistory() {
        Context context = getParentActivity();
        if (context == null) return;
        new AlertDialog.Builder(context)
                .setTitle(LocaleController.getString(R.string.MercurygramClearSavedHistory))
                .setMessage(LocaleController.getString(R.string.MercurygramClearSavedHistoryConfirm))
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .setPositiveButton(LocaleController.getString(R.string.Delete), (dialog, which) -> org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
                    MgMessageHistory.getInstance().clearAll();
                    AndroidUtilities.runOnUIThread(() -> {
                        savedCounts = null;
                        countsRequested = false;
                        sizeRequested = false;
                        deletedMediaSize = "";
                        refresh();
                    }, 300);
                }))
                .show();
    }
}
