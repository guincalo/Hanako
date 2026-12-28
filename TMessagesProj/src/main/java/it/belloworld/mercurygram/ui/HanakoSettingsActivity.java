package it.belloworld.mercurygram.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EmojiThemes;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.RadioColorCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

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
import it.belloworld.mercurygram.PlusUtil;
import it.belloworld.mercurygram.ui.HanakoSettingsSearch.Row;

public class HanakoSettingsActivity extends UniversalFragment {

    public static final int PAGE_HUB = 0;
    public static final int PAGE_GHOST = 1;
    public static final int PAGE_DELETED = 2;
    public static final int PAGE_PRIVACY = 3;
    public static final int PAGE_APPEARANCE = 4;
    private static final int SEARCH_PAGE_FILTERS = 5;

    private static final int ID_NAV_BASE = 100;
    private static final int ID_BACKUP = 110;
    private static final int ID_TELEMETRY = 111;
    private static final int ID_FEEDBACK = 112;
    private static final int ID_FLOOD_LOG = 113;
    private static final int ID_API = 114;
    private static final int ID_LEGACY_ARCHIVE = 115;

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
    private static final int ID_PREFER_SECRET = 527;
    private static final int ID_PEEK_ROW = 535;
    private static final int ID_DOWNLOAD_MODE = 536;
    private static final int ID_UPLOAD_MODE = 537;
    private static final int ID_COPY_PROTECTED = 528;
    private static final int ID_CAPTURE = 529;
    private static final int ID_IGNORE_NOTICES = 530;
    private static final int ID_LOCAL_DRAFTS = 531;
    private static final int ID_EMOJI_ACTIVITY = 532;
    private static final int ID_STICKER_ACTIVITY = 533;
    private static final int ID_GHOST_SCHEDULE = 534;

    // Appearance & Chats
    private static final int ID_APPLY_RIN = 600;
    private static final int ID_APPLY_HANAKO = 601;
    private static final int ID_PITCH_BLACK = 602;
    private static final int ID_PITCH_BLACK_WP = 603;
    private static final int ID_MESSAGE_SHOT = 604;
    private static final int ID_CHAR_COUNTER = 605;
    private static final int ID_HIDE_CHAT_KB = 608;
    private static final int ID_PROXIMITY_OFF = 609;
    private static final int ID_HIDE_PREMIUM_PROMO = 610;
    private static final int ID_HIDE_SPONSORED_ADS = 611;

    private final int page;
    private String deletedMediaSize = "";
    private int[] savedCounts;
    private String vanishedCount = "";
    private boolean countsRequested;
    private boolean sizeRequested;

    public HanakoSettingsActivity() {
        this(PAGE_HUB);
    }

    public HanakoSettingsActivity(int page) {
        this.page = page;
    }

    public static void open(BaseFragment from, int page) {
        if (from != null) presentForAccount(from, new HanakoSettingsActivity(page));
    }

    public interface UiSearchSink {
        void add(int guid, String title, String path, Runnable open, java.util.function.Predicate<String> match);
    }

    /** Feed native Classic settings search from ordinary Hanako menu metadata. */
    public static void appendUiSearchResults(BaseFragment from, UiSearchSink sink) {
        HanakoSettingsActivity source = new HanakoSettingsActivity(PAGE_APPEARANCE);
        source.setCurrentAccount(from.getCurrentAccount());
        ArrayList<Row> rows = new ArrayList<>();
        ArrayList<Row> hub = new ArrayList<>();
        source.fillDiagnostics(source.new Rows(PAGE_HUB, null, hub));
        source.fillAdvanced(source.new Rows(PAGE_HUB, null, hub));
        for (Row row : hub) {
            if (row.id == ID_FEEDBACK || row.id == ID_FLOOD_LOG) rows.add(row);
        }
        source.fillAppearance(source.new Rows(PAGE_APPEARANCE, null, rows));
        Rows privacy = source.new Rows(PAGE_PRIVACY, null, rows);
        source.fillContentSettings(privacy);
        source.fillMessageDetails(privacy);
        privacy.footer(0);
        source.fillFiltersLink(privacy);
        source.fillSendPrompts(privacy);
        PlusMessageFiltersActivity.appendSearchRows(SEARCH_PAGE_FILTERS, rows);
        for (Row row : rows) {
            int guid = row.id == ID_HIDE_PREMIUM_PROMO ? 2007 : row.id == ID_HIDE_SPONSORED_ADS ? 2008 : 3000 + row.id;
            sink.add(guid, row.title, row.path, () -> openUiSearchRow(from, row),
                    query -> row.matches(HanakoSettingsSearch.tokens(query)));
        }
    }

    private static void openUiSearchRow(BaseFragment from, Row row) {
        if (row.page == SEARCH_PAGE_FILTERS || (row.page == PAGE_PRIVACY && row.id == ID_FILTERS)) {
            int highlight = row.page == SEARCH_PAGE_FILTERS ? row.id : 0;
            from.presentFragment(new PlusMessageFiltersActivity(from.getCurrentAccount(), highlight));
        } else {
            openRow(from, row);
        }
    }

    private static void openRow(BaseFragment from, Row row) {
        HanakoSettingsActivity target = new HanakoSettingsActivity(row.page);
        target.pendingRow = row;
        presentForAccount(from, target);
    }

    // BaseFragment defaults to the globally selected account, not the presenting screen's.
    static void presentForAccount(BaseFragment from, BaseFragment target) {
        target.setCurrentAccount(from.getCurrentAccount());
        from.presentFragment(target);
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
        searchRows = null;
        refresh();
    }

    private static String pageTitle(int page) {
        switch (page) {
            case PAGE_GHOST: return LocaleController.getString(R.string.PlusGhostMode);
            case PAGE_DELETED: return LocaleController.getString(R.string.HanakoPageDeleted);
            case PAGE_PRIVACY: return LocaleController.getString(R.string.HanakoPagePrivacy);
            case PAGE_APPEARANCE: return LocaleController.getString(R.string.HanakoPageAppearance);
            default: return LocaleController.getString(R.string.HanakoSettingsTitle);
        }
    }

    @Override
    protected CharSequence getTitle() {
        return pageTitle(page);
    }

    private String[] terms = new String[0];
    private ArrayList<Row> searchRows;
    private Row pendingRow;

    @Override
    public View createView(Context context) {
        searchRows = null;
        terms = new String[0];
        View view = super.createView(context);
        ActionBarMenuItem search = actionBar.createMenu().addItem(1, R.drawable.outline_header_search)
                .setIsSearchField(true)
                .setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                    @Override
                    public void onTextChanged(EditText input) {
                        setQuery(input.getText().toString());
                    }

                    @Override
                    public void onSearchCollapse() {
                        searchRows = null;
                        setQuery("");
                    }
                });
        String hint = LocaleController.getString(R.string.HanakoSearchHint);
        search.setSearchFieldHint(hint);
        search.setContentDescription(hint);
        return view;
    }

    private void setQuery(String text) {
        terms = HanakoSettingsSearch.tokens(text);
        if (listView == null || listView.adapter == null) return;
        listView.adapter.update(false);
        listView.layoutManager.scrollToPositionWithOffset(0, 0);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (terms.length == 0) {
            fillPage(new Rows(page, items, null));
            return;
        }
        if (searchRows == null) {
            searchRows = new ArrayList<>();
            fillPage(new Rows(PAGE_HUB, null, searchRows));
        }
        String group = null;
        for (Row row : HanakoSettingsSearch.results(searchRows, terms)) {
            if (!row.path.equals(group)) {
                if (group != null) items.add(UItem.asShadow(null));
                items.add(UItem.asHeader(group = row.path));
            }
            UItem result = UItem.asButton(-row.id, row.title);
            result.object = row;
            items.add(result);
        }
        items.add(UItem.asShadow(group == null ? LocaleController.getString(R.string.HanakoSearchEmpty) : null));
    }

    private void showResult(Row result) {
        if (page == result.page) {
            actionBar.closeSearchField();
            highlight(result);
        } else {
            openRow(this, result);
        }
    }

    @Override
    public void onBecomeFullyVisible() {
        super.onBecomeFullyVisible();
        if (pendingRow != null) {
            highlight(pendingRow);
            pendingRow = null;
        }
    }

    private void highlight(Row result) {
        final UniversalRecyclerView list = listView;
        if (list == null) return;
        list.post(() -> {
            if (list != listView || terms.length != 0 || isPaused()) return;
            Row visible = result.visible(id -> list.findPositionByItemId(id) >= 0);
            if (visible == null) return;
            if (visible != result) {
                Toast.makeText(list.getContext(), LocaleController.formatString(
                        R.string.HanakoSearchRequires, visible.title), Toast.LENGTH_SHORT).show();
            }
            list.highlightRow(() -> {
                int position = list.findPositionByItemId(visible.id);
                if (position >= 0) list.layoutManager.scrollToPositionWithOffset(position, AndroidUtilities.dp(60));
                return position;
            });
        });
    }

    private interface Cell {
        UItem create(int id, String label);
    }

    // One menu definition. Search follows the same links, but never builds cells,
    // reads values, loads private data or evaluates visibility predicates.
    private final class Rows {
        final int page;
        final ArrayList<UItem> items;
        final ArrayList<Row> index;
        final String title;
        final boolean showScope;
        String path;
        Row parent;

        Rows(int page, ArrayList<UItem> items, ArrayList<Row> index) {
            this.page = page;
            this.items = items;
            this.index = index;
            title = path = pageTitle(page);
            // Do not imply that another account is hidden, or read account state for search.
            showScope = items != null && UserConfig.getVisibleAccountsCount() > 1;
        }

        void link(int destination, int icon, Supplier<String> value) {
            if (items == null) {
                fillPage(new Rows(destination, null, index));
            } else {
                items.add(UItem.asButton(ID_NAV_BASE + destination, icon, pageTitle(destination),
                        value == null ? null : value.get()));
            }
        }

        void header(int label) {
            String name = LocaleController.getString(label);
            if (items != null) items.add(UItem.asHeader(name));
            path = title.equals(name) ? title : title + " › " + name;
        }

        void footer(int label) {
            footer(label, false);
        }

        void sharedFooter(int label) {
            footer(label, showScope);
        }

        private void footer(int label, boolean withScope) {
            if (items != null) {
                String text = label == 0 ? null : LocaleController.getString(label);
                if (withScope) {
                    text = (text == null ? "" : text + "\n") + LocaleController.getString(R.string.MercurygramScopeAllAccountsFooter);
                }
                items.add(UItem.asShadow(text));
            }
            path = title;
        }

        Row row(int id, String label, Cell cell) {
            return row(id, label, "", cell);
        }

        Row row(int id, String label, String detail, Cell cell) {
            if (items != null) {
                items.add(cell.create(id, label));
                return null;
            }
            Row row = new Row(page, id, path, label, detail, parent, LocaleController.getInstance()::getTranslitString);
            index.add(row);
            return row;
        }

        Row check(int id, int label, BooleanSupplier value) {
            return row(id, LocaleController.getString(label), (key, name) -> UItem.asCheck(key, name).setChecked(value.getAsBoolean()));
        }

        Row check(int id, int label, int detail, BooleanSupplier value) {
            String help = LocaleController.getString(detail);
            return row(id, LocaleController.getString(label), help, (key, name) ->
                    UItem.asButtonCheck(key, name, help).setChecked(value.getAsBoolean()).setMultiline(true));
        }

        void sharedCheck(int id, int label, BooleanSupplier value) {
            if (showScope) check(id, label, R.string.MercurygramScopeAllAccounts, value);
            else check(id, label, value);
        }

        void button(int id, int icon, int label, Supplier<String> value) {
            row(id, LocaleController.getString(label), (key, name) -> UItem.asButton(key, icon, name,
                    value == null ? null : value.get()));
        }

        void when(Row prerequisite, BooleanSupplier enabled, Runnable children) {
            if (items != null && !enabled.getAsBoolean()) return;
            Row previous = parent;
            parent = prerequisite;
            children.run();
            parent = previous;
        }
    }

    private void fillPage(Rows rows) {
        final int acc = getCurrentAccount();
        switch (rows.page) {
            case PAGE_GHOST: fillGhost(rows, acc); break;
            case PAGE_DELETED: fillDeleted(rows, acc); break;
            case PAGE_PRIVACY: fillPrivacy(rows, acc); break;
            case PAGE_APPEARANCE: fillAppearance(rows); break;
            default: fillHub(rows, acc); break;
        }
    }

    private void fillHub(Rows rows, int acc) {
        if (rows.items != null) requestDeletedMediaSize();
        rows.link(PAGE_GHOST, R.drawable.plus_ghost, () -> {
            boolean on = PlusGhost.isEnabled(acc);
            int count = on ? PlusGhostExceptions.count(acc) : 0;
            return count > 0 ? onOff(true) + " · " + LocaleController.formatPluralString("ExceptionShort", count) : onOff(on);
        });
        rows.link(PAGE_DELETED, R.drawable.msg_delete, () -> onOff(getUserConfig().mg.savedMessagesHistory)
                + (TextUtils.isEmpty(deletedMediaSize) ? "" : " · " + deletedMediaSize));
        rows.link(PAGE_PRIVACY, R.drawable.msg2_secret, null);
        rows.link(PAGE_APPEARANCE, R.drawable.msg_theme, null);
        rows.button(ID_BACKUP, R.drawable.msg_download, R.string.HanakoBackupTitle, null);
        rows.button(ID_LEGACY_ARCHIVE, R.drawable.msg_archive, R.string.HanakoLegacyTitle, null);
        rows.footer(0);

        fillDiagnostics(rows);
        fillAdvanced(rows);
    }

    private void fillDiagnostics(Rows rows) {
        rows.header(R.string.HanakoDiagnostics);
        rows.button(ID_FEEDBACK, R.drawable.msg_edit, R.string.HanakoTelemetryFeedbackBtn, () -> BuildConfig.HANAKO_VERSION);
        rows.button(ID_TELEMETRY, R.drawable.msg_stats, R.string.HanakoTelemetryTitle, () -> onOff(HanakoTelemetry.isEnabled()));
        rows.footer(0);
    }

    private void fillAdvanced(Rows rows) {
        rows.header(R.string.HanakoHubAdvanced);
        rows.button(ID_API, R.drawable.msg_link, R.string.HanakoApiTitle, () -> it.belloworld.mercurygram.HanakoApiConfig.summary());
        rows.button(ID_FLOOD_LOG, R.drawable.msg_retry, R.string.HnkFloodWaitLogTitle, () -> {
            int n = HnkFloodLog.count();
            return n > 0 ? Integer.toString(n) : "";
        });
        rows.footer(0);
    }

    private void fillGhost(Rows rows, int acc) {
        Row ghost = rows.check(ID_GHOST_ON, R.string.PlusGhostMode, () -> PlusGhost.isEnabled(acc));
        rows.when(ghost, () -> PlusGhost.isEnabled(acc), () -> {
            rows.footer(0);
            rows.header(R.string.HanakoGhostHides);
            Row reads = rows.check(ID_GHOST_OPT + PlusGhost.OPT_READS, R.string.HanakoGhostReads,
                    () -> PlusGhost.isHidden(acc, PlusGhost.OPT_READS));
            rows.check(ID_GHOST_OPT + PlusGhost.OPT_TYPING, R.string.HanakoGhostTyping,
                    () -> PlusGhost.isHidden(acc, PlusGhost.OPT_TYPING));
            Row online = rows.check(ID_GHOST_OPT + PlusGhost.OPT_ONLINE, R.string.HanakoGhostOnline,
                    () -> PlusGhost.isHidden(acc, PlusGhost.OPT_ONLINE));
            rows.check(ID_GHOST_OPT + PlusGhost.OPT_STORIES, R.string.HanakoGhostStories,
                    () -> PlusGhost.isHidden(acc, PlusGhost.OPT_STORIES));
            rows.footer(0);
            rows.header(R.string.HanakoGhostBehaviour);
            rows.when(reads, () -> PlusGhost.isHidden(acc, PlusGhost.OPT_READS), () ->
                    rows.check(ID_GHOST_OPT + PlusGhost.OPT_READ_ON_SEND, R.string.PlusGhostOptReadOnReply,
                            R.string.HanakoGhostReadInfo, () -> PlusGhost.isHidden(acc, PlusGhost.OPT_READ_ON_SEND)));
            rows.when(online, () -> PlusGhost.isHidden(acc, PlusGhost.OPT_ONLINE), () ->
                    rows.check(ID_GHOST_OPT + PlusGhost.OPT_FORCE_OFFLINE, R.string.PlusGhostOptForceOffline,
                            () -> PlusGhost.isHidden(acc, PlusGhost.OPT_FORCE_OFFLINE)));
            rows.when(online, () -> PlusGhost.isHidden(acc, PlusGhost.OPT_ONLINE), () ->
                    rows.check(ID_GHOST_SCHEDULE, R.string.HanakoGhostSchedule, R.string.HanakoGhostScheduleInfo,
                            () -> getUserConfig().mg.ghostScheduledSend));
            rows.check(ID_GHOST_SILENT, R.string.PlusGhostSendSilent, () -> PlusGhostSilent.isEnabled(acc));
            rows.button(ID_GHOST_EXCEPTIONS, R.drawable.plus_ghost, R.string.PlusGhostExcTitle, () -> {
                int n = PlusGhostExceptions.count(acc);
                return n > 0 ? Integer.toString(n) : LocaleController.getString(R.string.PlusGhostExcNone);
            });
        });
        rows.footer(R.string.PlusGhostSettingsInfo);
        rows.header(R.string.PlusF06Header);
        rows.button(PlusStoryGuard.ID_OPEN_MODE, 0, R.string.PlusF06OpenMode, () -> PlusStoryGuard.openModeLabel(PlusStoryGuard.getOpenMode(acc)));
        rows.check(PlusStoryGuard.ID_CONFIRM_INTERACT, R.string.PlusF06ConfirmInteract, () -> PlusStoryGuard.isConfirmInteract(acc));
        rows.footer(R.string.PlusF06About);
    }

    private void fillDeleted(Rows rows, int acc) {
        if (rows.items != null) requestDeletedMediaSize();
        BooleanSupplier saving = () -> getUserConfig().mg.savedMessagesHistory;
        Row history = rows.check(ID_SAVED_HISTORY, R.string.MercurygramSavedMessagesHistory, saving);
        rows.footer(R.string.MercurygramSavedMessagesHistoryAbout);

        rows.header(R.string.HanakoDeletedInChatsHeader);
        rows.when(history, saving, () -> {
            rows.button(ID_DELETED_MEDIA, R.drawable.msg_media, R.string.PlusF20Title, () -> deletedMediaSize);
            rows.sharedCheck(ID_KEEP_REACTIONS, R.string.PlusF07KeepReactions, PlusDeletedReactions::isKeepEnabled);
            rows.check(ID_LOG_DIALOGS, R.string.PlusF07LogDialogs, () -> PlusDeletedDialogs.isEnabled(acc));
        });
        rows.button(ID_OPEN_VANISHED, R.drawable.msg_archive, R.string.PlusF07DeletedDialogsTitle, () -> vanishedCount);
        rows.footer(rows.items != null && saving.getAsBoolean() ? R.string.PlusF07SettingsAbout : 0);

        rows.when(history, saving, () -> {
            rows.header(R.string.HanakoKeepDeletedHeader);
            for (int t = 0; t < MgDeletedRetention.TYPE_COUNT; t++) {
                final int type = t;
                rows.row(ID_KEEP_TYPE + type, MgDeletedRetention.typeLabel(type),
                        (id, label) -> HanakoKeepDeletedActivity.TypeRow.of(id, type, keepValue(acc, type)));
            }
            if (rows.items != null) {
                rows.footer(MgDeletedRetention.needsPeriodReview(acc) ? R.string.HanakoReviewRetention : R.string.HanakoKeepDeletedInfo);
            }
            rows.header(R.string.HanakoDeletedMediaHeader);
            rows.button(ID_MEDIA_MAX, 0, R.string.HanakoDeletedMediaMax, () -> MgDeletedRetention.mediaMaxLabel(MgDeletedRetention.getMediaMax()));
            rows.button(ID_MEDIA_CAP, 0, R.string.HanakoDeletedMediaCap, () -> MgDeletedRetention.mediaCapLabel(MgDeletedRetention.getMediaCap()));
            rows.sharedFooter(R.string.HanakoDeletedMediaInfo);

            rows.header(R.string.HanakoRulesHeader);
            rows.button(ID_RULE_ADD, R.drawable.msg_add, R.string.HanakoRuleAdd, null);
            if (rows.items != null) {
                ArrayList<MgDeletedRetention.Rule> rules = MgDeletedRetention.rules(acc);
                for (int i = 0; i < rules.size() && i < 200; i++) {
                    MgDeletedRetention.Rule r = rules.get(i);
                    String who = r.user == 0 ? HanakoKeepRuleActivity.chatName(acc, r.chat)
                            : HanakoKeepRuleActivity.userName(acc, r.user) + " · " + HanakoKeepRuleActivity.chatName(acc, r.chat);
                    UItem item = UItem.asButton(ID_RULE + i, who, MgDeletedRetention.keepLabel(r.keep));
                    item.object = r;
                    rows.items.add(item);
                }
            }
            rows.footer(R.string.HanakoRulesInfo);
        });
        if (rows.items != null) requestSavedCounts();
        rows.row(ID_CLEAR_HISTORY, LocaleController.getString(R.string.MercurygramClearSavedHistory),
                (id, title) -> UItem.asButton(id, R.drawable.msg_clear, title).red());
        if (rows.items != null) {
            String summary = savedCounts != null ? savedCountsText(savedCounts)
                    : LocaleController.getString(R.string.HanakoDeletedStorageInfo);
            rows.items.add(UItem.asShadow(summary + "\n" + LocaleController.getString(R.string.HanakoArchiveScope)));
        }
    }

    private void fillContentSettings(Rows rows) {
        rows.header(R.string.HanakoContent);
        rows.check(ID_COPY_PROTECTED, R.string.HanakoCopyProtected, R.string.HanakoCopyProtectedInfo, () -> SharedConfig.allowProtectedContent);
        rows.check(ID_CAPTURE, R.string.HanakoCapture, R.string.HanakoCaptureInfo, () -> SharedConfig.disableSecureFlags);
        rows.check(ID_IGNORE_NOTICES, R.string.HanakoIgnoreNotices, R.string.HanakoIgnoreNoticesInfo, () -> SharedConfig.ignoreContentRestrictions);
        rows.sharedFooter(0);
        rows.header(R.string.HanakoHubChats);
        rows.check(ID_LOCAL_DRAFTS, R.string.HanakoLocalDrafts, () -> getUserConfig().mg.disableCloudDrafts);
        rows.check(ID_EMOJI_ACTIVITY, R.string.HanakoEmojiActivity, () -> getUserConfig().mg.hideEmojiInteractions);
        rows.check(ID_STICKER_ACTIVITY, R.string.HanakoStickerActivity, () -> getUserConfig().mg.hideChoosingSticker);
    }

    private void fillPrivacy(Rows rows, int acc) {
        fillContentSettings(rows);
        rows.check(ID_PREFER_SECRET, R.string.MercurygramPreferSecretChats, R.string.MercurygramPreferSecretChatsAbout,
                () -> getUserConfig().mg.preferSecretChats);
        fillMessageDetails(rows);
        rows.footer(0);

        fillFiltersLink(rows);

        rows.header(R.string.HanakoActivityHints);
        Row hints = rows.check(ID_LAST_SEEN_ON, R.string.HnkLastSeenHintsTitle, () -> HnkLastSeen.isEnabled(acc));
        rows.when(hints, () -> HnkLastSeen.isEnabled(acc), () ->
                rows.button(ID_LAST_SEEN_CLEAR, 0, R.string.HnkLastSeenHintsClear, null));
        rows.footer(R.string.HnkLastSeenHintsAbout);

        rows.header(R.string.PlusF14Header);
        rows.check(ID_SHOW_DC, R.string.PlusF14ShowDc, () -> PlusProfileInfo.isShowDc());
        rows.check(ID_SHOW_REG, R.string.PlusF14ShowRegDate, () -> PlusProfileInfo.isShowRegDate());
        rows.sharedFooter(R.string.PlusF14About);

        fillSendPrompts(rows);
    }

    private void fillMessageDetails(Rows rows) {
        rows.check(ID_DETAILS_MENU, R.string.MercurygramMessageDetailsMenu, () -> getUserConfig().mg.messageDetailsMenu);
    }

    private void fillFiltersLink(Rows rows) {
        rows.button(ID_FILTERS, R.drawable.msg_archive_hide, R.string.PlusF04Title, HanakoSettingsActivity::filtersSummary);
        rows.sharedFooter(0);
    }

    private void fillSendPrompts(Rows rows) {
        rows.header(R.string.PlusPromptHeader);
        for (int k = 0; k < PlusSendPrompts.KIND_COUNT; k++) {
            final int kind = k;
            rows.row(ID_SEND_PROMPT + kind, PlusSendPrompts.label(kind),
                    (id, title) -> UItem.asCheck(id, title).setChecked(PlusSendPrompts.isEnabled(kind)));
        }
        rows.sharedFooter(R.string.PlusPromptAbout);
    }

    private void fillAppearance(Rows rows) {
        rows.header(R.string.HanakoPromotions);
        rows.check(ID_HIDE_SPONSORED_ADS, R.string.HanakoHideSponsoredAds, R.string.HanakoHideSponsoredAdsInfo,
                () -> getUserConfig().mg.hideSponsoredAds);
        rows.check(ID_HIDE_PREMIUM_PROMO, R.string.HanakoHidePremium, R.string.HanakoHidePremiumInfo,
                () -> getUserConfig().mg.hidePremiumPromo);
        rows.footer(0);

        rows.header(R.string.HanakoThemes);
        rows.button(ID_APPLY_RIN, R.drawable.msg_theme, R.string.HanakoApplyRinTheme, null);
        rows.button(ID_APPLY_HANAKO, R.drawable.msg_theme, R.string.HanakoApplyHanakoTheme, null);
        Row black = rows.check(ID_PITCH_BLACK, R.string.HanakoPitchBlack, R.string.HanakoPitchBlackInfo, Theme::isPitchBlackEnabled);
        rows.when(black, Theme::isPitchBlackEnabled, () ->
                rows.check(ID_PITCH_BLACK_WP, R.string.HanakoPitchBlackWallpaper, Theme::isPitchBlackWallpaperEnabled));
        rows.sharedFooter(0);

        rows.header(R.string.HanakoPageChatsMessages);
        rows.check(ID_CHAR_COUNTER, R.string.MercurygramShowCharCounter, () -> getUserConfig().mg.showCharCounter);
        rows.check(ID_HIDE_CHAT_KB, R.string.HideChatKeyboard, () -> getUserConfig().mg.hideChatKeyboard);
        rows.sharedCheck(ID_MESSAGE_SHOT, R.string.PlusMessageShotSetting, PlusMessageShot::isEnabled);
        rows.sharedCheck(ID_PEEK_ROW, R.string.HanakoPeekRow, () -> SharedConfig.getPreferences().getBoolean("hanako_peekRow", false));
        rows.button(ID_DOWNLOAD_MODE, 0, R.string.HanakoDownloadMode, () -> transferModes()[SharedConfig.transferMode(false)]);
        rows.button(ID_UPLOAD_MODE, 0, R.string.HanakoUploadMode, () -> transferModes()[SharedConfig.transferMode(true)]);
        rows.sharedCheck(ID_PROXIMITY_OFF, R.string.MercurygramDisableProximitySensor, SharedConfig::isMgProximitySensorDisabled);
        rows.footer(0);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        final int acc = getCurrentAccount();
        if (item.object instanceof Row) {
            showResult((Row) item.object);
            return;
        }
        if (terms.length != 0) return;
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
                countsRequested = false;
                sizeRequested = false;
                refresh();
            });
            return;
        }
        if (item.object instanceof MgDeletedRetention.Rule) {
            MgDeletedRetention.Rule r = (MgDeletedRetention.Rule) item.object;
            presentForAccount(this, new HanakoKeepRuleActivity(r.chat, r.user));
            return;
        }
        if (item.id >= ID_SEND_PROMPT && item.id < ID_SEND_PROMPT + PlusSendPrompts.KIND_COUNT) {
            int k = item.id - ID_SEND_PROMPT;
            PlusSendPrompts.setEnabled(k, !PlusSendPrompts.isEnabled(k));
            refresh();
            return;
        }
        switch (item.id) {
            case ID_BACKUP: presentFragment(new HanakoBackupActivity(currentAccount)); break;
            case ID_LEGACY_ARCHIVE: presentFragment(new HanakoLegacyArchiveActivity()); break;
            case ID_API: presentFragment(new HanakoApiActivity()); break;
            case ID_TELEMETRY: presentFragment(new HanakoTelemetryActivity()); break;
            case ID_FEEDBACK: HanakoTelemetryActivity.askFeedback(this, "hanako_settings", null); break;
            case ID_FLOOD_LOG: showFloodLog(); break;
            case ID_GHOST_ON:
                PlusGhost.setEnabled(acc, !PlusGhost.isEnabled(acc));
                refresh();
                break;
            case ID_GHOST_SILENT:
                PlusGhostSilent.setEnabled(acc, !PlusGhostSilent.isEnabled(acc));
                refresh();
                break;
            case ID_GHOST_EXCEPTIONS: presentForAccount(this, new PlusGhostExceptionsActivity()); break;
            case ID_SAVED_HISTORY:
                getUserConfig().mg.savedMessagesHistory = !getUserConfig().mg.savedMessagesHistory;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_MEDIA_MAX:
            case ID_MEDIA_CAP:
                showMediaPicker(item.id == ID_MEDIA_CAP);
                break;
            case ID_DELETED_MEDIA: presentForAccount(this, new PlusDeletedMediaActivity(0)); break;
            case ID_RULE_ADD: presentForAccount(this, new HanakoKeepRuleActivity(0, 0)); break;
            case ID_KEEP_REACTIONS:
                PlusDeletedReactions.setKeepEnabled(!PlusDeletedReactions.isKeepEnabled());
                refresh();
                break;
            case ID_LOG_DIALOGS:
                PlusDeletedDialogs.setEnabled(acc, !PlusDeletedDialogs.isEnabled(acc));
                refresh();
                break;
            case ID_OPEN_VANISHED: presentForAccount(this, new PlusDeletedDialogsActivity()); break;
            case ID_CLEAR_HISTORY: confirmClearSavedHistory(); break;
            case ID_FILTERS: presentFragment(new PlusMessageFiltersActivity(acc)); break;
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
            case ID_COPY_PROTECTED:
                SharedConfig.allowProtectedContent = !SharedConfig.allowProtectedContent;
                SharedConfig.getPreferences().edit().putBoolean("hanako_allowProtectedContent", SharedConfig.allowProtectedContent).apply();
                refresh();
                break;
            case ID_CAPTURE:
                SharedConfig.disableSecureFlags = !SharedConfig.disableSecureFlags;
                SharedConfig.getPreferences().edit().putBoolean("mg_disableSecureFlags", SharedConfig.disableSecureFlags).apply();
                refresh();
                break;
            case ID_IGNORE_NOTICES:
                SharedConfig.ignoreContentRestrictions = !SharedConfig.ignoreContentRestrictions;
                SharedConfig.getPreferences().edit().putBoolean("hanako_ignoreContentRestrictions", SharedConfig.ignoreContentRestrictions).apply();
                refresh();
                break;
            case ID_LOCAL_DRAFTS:
                getUserConfig().mg.disableCloudDrafts = !getUserConfig().mg.disableCloudDrafts;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_EMOJI_ACTIVITY:
                getUserConfig().mg.hideEmojiInteractions = !getUserConfig().mg.hideEmojiInteractions;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_STICKER_ACTIVITY:
                getUserConfig().mg.hideChoosingSticker = !getUserConfig().mg.hideChoosingSticker;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_GHOST_SCHEDULE:
                getUserConfig().mg.ghostScheduledSend = !getUserConfig().mg.ghostScheduledSend;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_PREFER_SECRET:
                getUserConfig().mg.preferSecretChats = !getUserConfig().mg.preferSecretChats;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_APPLY_RIN:
            case ID_APPLY_HANAKO:
                Theme.ThemeInfo theme = Theme.getTheme(item.id == ID_APPLY_RIN ? "Rin" : "Hanako");
                if (theme != null) {
                    ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Context.MODE_PRIVATE)
                            .edit().putString(theme.isDark() ? "lastDarkTheme" : "lastDayTheme", theme.getKey()).commit();
                    if (theme == Theme.getCurrentTheme()) return;
                    // A manual dark palette is not the automatic night-theme slot.
                    Theme.switchThemeWithReveal(theme, false, -1, view);
                    EmojiThemes.saveCustomTheme(theme, theme.currentAccentId);
                    Theme.turnOffAutoNight(this);
                }
                break;
            case ID_HIDE_PREMIUM_PROMO:
                getUserConfig().mg.hidePremiumPromo = !getUserConfig().mg.hidePremiumPromo;
                getUserConfig().saveConfig(false);
                getNotificationCenter().postNotificationName(NotificationCenter.premiumPromoUpdated);
                refresh();
                break;
            case ID_HIDE_SPONSORED_ADS:
                getUserConfig().mg.hideSponsoredAds = !getUserConfig().mg.hideSponsoredAds;
                getUserConfig().saveConfig(false);
                getNotificationCenter().postNotificationName(NotificationCenter.hanakoSponsoredAdsChanged);
                refresh();
                break;
            case ID_PITCH_BLACK:
            case ID_PITCH_BLACK_WP:
                Theme.togglePitchBlack(item.id == ID_PITCH_BLACK_WP);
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
            case ID_HIDE_CHAT_KB:
                getUserConfig().mg.hideChatKeyboard = !getUserConfig().mg.hideChatKeyboard;
                getUserConfig().saveConfig(false);
                refresh();
                break;
            case ID_PEEK_ROW:
                SharedConfig.getPreferences().edit().putBoolean("hanako_peekRow", !SharedConfig.getPreferences().getBoolean("hanako_peekRow", false)).apply();
                refresh();
                break;
            case ID_DOWNLOAD_MODE:
            case ID_UPLOAD_MODE:
                boolean upload = item.id == ID_UPLOAD_MODE;
                showDialog(new AlertDialog.Builder(getParentActivity())
                        .setTitle(LocaleController.getString(upload ? R.string.HanakoUploadMode : R.string.HanakoDownloadMode))
                        .setItems(transferModes(), (dialog, mode) -> {
                            SharedConfig.setTransferMode(upload, mode);
                            refresh();
                        }).create());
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
        if (isPaused() || listView == null || listView.adapter == null) return;
        // Rebuilt search rows have new identities. Diffing them animates old and new copies together.
        listView.adapter.update(false);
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
        final long owner = PlusUtil.archiveOwner(acc);
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            int[] c = MgMessageHistory.getInstance().counts(acc, 0);
            int vanished = PlusDeletedDialogs.count(acc);
            AndroidUtilities.runOnUIThread(() -> {
                if (acc != getCurrentAccount() || !PlusUtil.ownsArchive(acc, owner)) return;
                vanishedCount = Integer.toString(vanished);
                savedCounts = c;
                refresh();
            });
        });
    }

    private void requestDeletedMediaSize() {
        if (sizeRequested) return;
        sizeRequested = true;
        final int acc = getCurrentAccount();
        final long owner = PlusUtil.archiveOwner(acc);
        MgHistoryMedia.measureAsync(owner, sz -> AndroidUtilities.runOnUIThread(() -> {
            if (acc != getCurrentAccount() || !PlusUtil.ownsArchive(acc, owner)) return;
            deletedMediaSize = sz > 0 ? AndroidUtilities.formatFileSize(sz) : "";
            refresh();
        }));
    }

    private static String[] transferModes() {
        return new String[]{LocaleController.getString(R.string.HanakoNormal), LocaleController.getString(R.string.HanakoFast),
                LocaleController.getString(R.string.HanakoExtreme)};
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
                if (cap) {
                    MgDeletedRetention.setMediaCap(value);
                    sizeRequested = false;
                } else {
                    MgDeletedRetention.setMediaMax(value);
                }
                if (dialogRef.get() != null) dialogRef.get().dismiss();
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
        final int account = getCurrentAccount();
        final long owner = PlusUtil.archiveOwner(account);
        Context context = getParentActivity();
        if (context == null) return;
        new AlertDialog.Builder(context)
                .setTitle(LocaleController.getString(R.string.MercurygramClearSavedHistory))
                .setMessage(LocaleController.getString(R.string.MercurygramClearSavedHistoryConfirm))
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .setPositiveButton(LocaleController.getString(R.string.Delete), (dialog, which) ->
                        MgMessageHistory.getInstance().clearAccount(account, owner, () -> AndroidUtilities.runOnUIThread(() -> {
                            if (getCurrentAccount() != account || !PlusUtil.ownsArchive(account, owner)) return;
                            savedCounts = null;
                            countsRequested = false;
                            sizeRequested = false;
                            deletedMediaSize = "";
                            refresh();
                        })))
                .show();
    }
}
