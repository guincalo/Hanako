package it.belloworld.mercurygram;

import org.json.JSONObject;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.forkgram.HiddenAccountHelper;
import org.telegram.ui.ActionBar.Theme;

final class HanakoFeatureSnapshot {

    private interface Val {
        Object get() throws Throwable;
    }

    private HanakoFeatureSnapshot() {
    }

    private static void put(JSONObject s, String key, Val v) {
        try {
            Object o = v.get();
            if (o instanceof Boolean) {
                s.put(key, ((Boolean) o) ? 1 : 0);
            } else if (o instanceof Integer || o instanceof Long) {
                s.put(key, ((Number) o).longValue());
            } else if (o instanceof String && HanakoTelemetry.isSafeEnum((String) o)) {
                s.put(key, o);
            }
        } catch (Throwable ignore) {
        }
    }

    static JSONObject collect() {
        final JSONObject s = new JSONObject();
        final int a = UserConfig.selectedAccount;

        put(s, "accounts", () -> {
            int n = 0;
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                if (UserConfig.getInstance(i).isClientActivated()) n++;
            }
            return n;
        });
        put(s, "hidden_accounts", () -> {
            int n = 0;
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                if (HiddenAccountHelper.isAccountHidden(i)) n++;
            }
            return n;
        });

        put(s, "ghost_on", () -> PlusGhost.isEnabled(a));
        final String[] ghostOpts = {"reads", "typing", "online", "stories", "read_on_send", "force_offline"};
        for (int i = 0; i < ghostOpts.length && i < PlusGhost.OPT_COUNT; i++) {
            final int opt = i;
            put(s, "ghost_" + ghostOpts[i], () -> PlusGhost.isHidden(a, opt));
        }
        put(s, "ghost_silent", () -> PlusGhostSilent.isEnabled(a));
        put(s, "ghost_exceptions", () -> PlusGhostExceptions.count(a));
        put(s, "story_open_mode", () -> PlusStoryGuard.getOpenMode(a));
        put(s, "story_confirm_interact", () -> PlusStoryGuard.isConfirmInteract(a));

        final String[] prompts = {"voice", "round", "sticker", "gif", "voice_call", "video_call"};
        for (int i = 0; i < prompts.length && i < PlusSendPrompts.KIND_COUNT; i++) {
            final int kind = i;
            put(s, "ask_before_" + prompts[i], () -> PlusSendPrompts.isEnabled(kind));
        }

        put(s, "last_seen_hints_on", () -> HnkLastSeen.isEnabled(a));
        put(s, "history_on", () -> UserConfig.getInstance(a).mg.savedMessagesHistory);
        final String[] types = {"private", "group", "channel"};
        for (int t = 0; t < types.length && t < MgDeletedRetention.TYPE_COUNT; t++) {
            final int type = t;
            put(s, "history_keep_" + types[t], () -> MgDeletedRetention.getTypePeriod(a, type));
        }
        put(s, "history_keep_reactions", PlusDeletedReactions::isKeepEnabled);
        put(s, "deleted_keep_rules", () -> MgDeletedRetention.rules(a).size());
        put(s, "vanished_chats_log", () -> PlusDeletedDialogs.isEnabled(a));

        put(s, "filters_on", PlusMessageFilters::isEnabled);
        put(s, "filters_count", () -> PlusMessageFilters.getFilters().size());
        put(s, "filters_hidden_users", () -> PlusMessageFilters.getBanned().size());
        put(s, "filters_hide_blocked", PlusMessageFilters::isHideBlocked);

        put(s, "proxy_on", SharedConfig::isProxyEnabled);
        put(s, "hide_sensitive", SharedConfig::hideSensitiveData);
        put(s, "pitch_black", Theme::isPitchBlackEnabled);
        put(s, "theme_rin", () -> {
            Theme.ThemeInfo t = Theme.getActiveTheme();
            return t != null && "Rin".equals(t.name) && t.assetName != null;
        });
        put(s, "theme_hanako", () -> {
            Theme.ThemeInfo t = Theme.getActiveTheme();
            return t != null && "Hanako".equals(t.name) && t.assetName != null;
        });
        put(s, "theme_dark", () -> {
            Theme.ThemeInfo t = Theme.getActiveTheme();
            return t != null && t.isDark();
        });

        put(s, "message_shot_button", PlusMessageShot::isEnabled);
        put(s, "profile_show_dc", PlusProfileInfo::isShowDc);
        put(s, "profile_show_reg_date", PlusProfileInfo::isShowRegDate);
        put(s, "flood_waits_logged", HnkFloodLog::count);
        put(s, "local_pins", () -> UserConfig.getInstance(a).mg.mainPins.size());
        return s;
    }
}
