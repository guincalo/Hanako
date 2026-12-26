/*
 * hanako: which Telegram app identity (api_id / api_hash) the client connects as. Global, not
 * per account: tgnet runs one identity per process. Read once at process start by
 * ApplicationLoader (before the native ConnectionsManager inits), written into BuildVars.APP_ID /
 * APP_HASH, which every caller already reads (ConnectionsManager.init -> initConnection.api_id,
 * auth.sendCode, auth.exportLoginToken, passkeys). A change therefore applies at the next start.
 */
package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.util.Locale;
import java.util.regex.Pattern;

public final class HanakoApiConfig {

    /** Global prefs file (deliberately not "mainconfig" + account). */
    public static final String PREFS = "hanako_api";
    private static final String KEY_PRESET = "preset";
    private static final String KEY_CUSTOM_ID = "custom_id";
    private static final String KEY_CUSTOM_HASH = "custom_hash";

    /*
     * Preset numbers are what the prefs store, so they never change; new presets get new numbers
     * at the end. UI_ORDER sets the order on screen.
     */
    public static final int PRESET_BUILD = 0;
    public static final int PRESET_GOREGRAM = 1;
    public static final int PRESET_MERCURYGRAM = 2;
    public static final int PRESET_OFFICIAL = 3;
    public static final int PRESET_CUSTOM = 4;
    public static final int PRESET_IOS = 5;
    public static final int PRESET_MACOS = 6;
    public static final int PRESET_DESKTOP_SNAP = 7;
    public static final int PRESET_TELEGRAM_X = 8;
    public static final int PRESET_WEB_K = 9;
    public static final int PRESET_WEB_LEGACY = 10;
    public static final int PRESET_OCTOGRAM = 11;
    public static final int PRESET_OWLGRAM = 12;

    /** On-screen order: build default, official Telegram clients, forks, custom. */
    public static final int[] UI_ORDER = {
            PRESET_BUILD,
            // Telegram Android, iOS and Telegram X are left out: tested 2026-12-07, Android's pair is
            // API_ID_PUBLISHED_FLOOD and the other two answer RECAPTCHA_CHECK at sign-in.
            PRESET_MACOS, PRESET_DESKTOP_SNAP,
            PRESET_WEB_K, PRESET_WEB_LEGACY,
            PRESET_GOREGRAM, PRESET_MERCURYGRAM, PRESET_OCTOGRAM, PRESET_OWLGRAM,
            PRESET_CUSTOM};

    /*
     * Preset sources (each pair copied from the public source named here):
     *  Goregram 105810: the pair Hanako's CI builds with (.github/workflows/hanako.yml, build step).
     *  Mercurygram 575730: upstream Mercurygram's F-Droid recipe (.github/fdroid/recipe-overlay.yml).
     *  Telegram Android 4: https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java
     *  Telegram iOS 8: https://github.com/TelegramMessenger/Telegram-iOS/blob/master/build-system/appstore-configuration.json
     *  Telegram macOS 9: https://github.com/overtake/TelegramSwift/blob/master/packages/ApiCredentials/Sources/ApiCredentials/Config.swift
     *  Telegram Desktop (Snap) 611335: https://github.com/telegramdesktop/tdesktop/blob/dev/snap/snapcraft.yaml
     *  Telegram X 21724: TGX_APP_ID/TGX_APP_HASH in https://github.com/NextAlone/Nagram/blob/main/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java
     *  Telegram Web K 1025907: https://github.com/morethanwords/tweb/blob/master/.env
     *  Telegram Web legacy (Webogram) 2496: https://github.com/zhukov/webogram/blob/master/app/js/lib/config.js
     *  OctoGram 14565251: https://github.com/OctoGramApp/OctoGram/blob/main/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java
     *  OwlGram 10029733: https://github.com/OwlGramDev/OwlGram/blob/master/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java
     * Indexed by preset number; build and custom have no fixed pair.
     */
    private static final int[] PRESET_IDS = {0, 105810, 575730, 4, 0,
            8, 9, 611335, 21724, 1025907, 2496, 14565251, 10029733};
    private static final String[] PRESET_HASHES = {null,
            "3e7a52498eec003c5896a330e5d29397",
            "723c7927097f8487d229438af766e329",
            "014b35b6184100b085b0d0572f9b5103",
            null,
            "7245de8e747a0d6fbe11f7cc14fcc0bb",
            "3975f648bb682ee889f35483bc618d1c",
            "d524b414d21f4d37f08684c1df41ac9c",
            "3e0cb5efcd52300aec5994fdfc5bdc16",
            "452b0359b988148995f22ff0f4229750",
            "8da85b0d5bfe62527e5b244c209159c3",
            "9952ccf3124c8fa7835d9b8e091dfb4a",
            "d0d81009d46e774f78c0e0e622f5fa21"};

    /** True for a preset with a fixed id/hash pair (not build default, not custom). */
    public static boolean isFixedPreset(int preset) {
        return preset > PRESET_BUILD && preset < PRESET_IDS.length && preset != PRESET_CUSTOM;
    }

    private static final Pattern HASH = Pattern.compile("^[0-9a-fA-F]{32}$");

    private static boolean applied;
    private static int activePreset = PRESET_BUILD;
    private static int activeId = BuildConfig.APP_ID;

    private HanakoApiConfig() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context c = ctx != null ? ctx : ApplicationLoader.applicationContext;
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Called once per process from ApplicationLoader.onCreate, before tgnet starts. */
    public static synchronized void applyAtStartup(Context ctx) {
        if (applied) return;
        applied = true;
        int preset = PRESET_BUILD;
        int id = BuildConfig.APP_ID;
        String hash = BuildConfig.APP_HASH;
        try {
            SharedPreferences p = prefs(ctx);
            preset = p.getInt(KEY_PRESET, PRESET_BUILD);
            if (isFixedPreset(preset)) {
                id = PRESET_IDS[preset];
                hash = PRESET_HASHES[preset];
            } else if (preset == PRESET_CUSTOM) {
                int cid = p.getInt(KEY_CUSTOM_ID, 0);
                String ch = p.getString(KEY_CUSTOM_HASH, null);
                if (isValidId(cid) && isValidHash(ch)) {
                    id = cid;
                    hash = ch.toLowerCase(Locale.US);
                } else {
                    preset = PRESET_BUILD;
                }
            } else {
                preset = PRESET_BUILD;
            }
        } catch (Throwable t) {
            preset = PRESET_BUILD;
            id = BuildConfig.APP_ID;
            hash = BuildConfig.APP_HASH;
            FileLog.e(t);
        }
        BuildVars.APP_ID = id;
        BuildVars.APP_HASH = hash;
        activePreset = preset;
        activeId = id;
    }

    /**
     * Called by each account's ConnectionsManager right after native init. tgnet re-sends
     * initConnection (which carries api_id) only when its persisted lastInitVersion is stale (app
     * version, system language or temp key change), so a new api_id alone would not reach the
     * server for an account that is already signed in, nor for a session restored from a backup
     * made under another api_id. When the identity this account last started with differs (or
     * is unknown), reset the init versions once so the next requests carry the active api_id.
     * This leaves both the temporary and permanent auth keys alone.
     */
    public static void afterNativeInit(org.telegram.tgnet.ConnectionsManager cm, int account, long userId) {
        if (!isActiveConfigured() || userId == 0) return;
        try {
            String signature = activeId + ":" + BuildVars.APP_HASH + ":" + userId;
            SharedPreferences p = prefs(null);
            String key = initKey(account);
            if (signature.equals(p.getString(key, null))) return;
            cm.forceInitConnection();
            p.edit().putString(key, signature).apply();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    private static String initKey(int account) {
        return "inited_" + account;
    }

    /** A restored tgnet file may predate the last API identity we recorded for this slot. */
    static boolean forgetNativeInit(Context ctx, int account) {
        return prefs(ctx).edit().remove(initKey(account)).commit();
    }

    public static boolean isActiveConfigured() {
        return isValidId(activeId) && isValidHash(BuildVars.APP_HASH);
    }

    public static boolean hasBuildCredentials() {
        return isValidId(BuildConfig.APP_ID) && isValidHash(BuildConfig.APP_HASH);
    }

    /** Shape check only: Telegram still decides whether it accepts this API pair. */
    public static boolean isConfiguredForNextStart() {
        int preset = getSavedPreset();
        return isValidId(idOf(preset)) && isValidHash(savedHash(preset));
    }

    public static boolean isValidId(int id) {
        return id > 0;
    }

    public static boolean isValidHash(String hash) {
        return hash != null && HASH.matcher(hash).matches();
    }

    /** Parses a typed api_id; 0 when not a positive int. */
    public static int parseId(String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.isEmpty() || s.length() > 10) return 0;
        try {
            long v = Long.parseLong(s);
            return v > 0 && v <= Integer.MAX_VALUE ? (int) v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static int getActiveId() {
        return activeId;
    }

    public static int getActivePreset() {
        return activePreset;
    }

    /** Preset saved for the next start (custom without a valid pair counts as build). */
    public static int getSavedPreset() {
        int preset = prefs(null).getInt(KEY_PRESET, PRESET_BUILD);
        if (preset == PRESET_CUSTOM && !hasCustom()) return PRESET_BUILD;
        return preset == PRESET_CUSTOM || isFixedPreset(preset) ? preset : PRESET_BUILD;
    }

    public static boolean hasCustom() {
        SharedPreferences p = prefs(null);
        return isValidId(p.getInt(KEY_CUSTOM_ID, 0)) && isValidHash(p.getString(KEY_CUSTOM_HASH, null));
    }

    public static int getCustomId() {
        return prefs(null).getInt(KEY_CUSTOM_ID, 0);
    }

    public static String getCustomHash() {
        String h = prefs(null).getString(KEY_CUSTOM_HASH, "");
        return h != null ? h : "";
    }

    /** api_id a preset stands for (custom: the saved custom id, 0 if none). */
    public static int idOf(int preset) {
        if (preset == PRESET_BUILD) return BuildConfig.APP_ID;
        if (preset == PRESET_CUSTOM) return getCustomId();
        return PRESET_IDS[preset];
    }

    /** The api_id the next start will use. */
    public static int getSavedId() {
        return idOf(getSavedPreset());
    }

    public static boolean restartPending() {
        int preset = getSavedPreset();
        return idOf(preset) != activeId || !TextUtils.equals(savedHash(preset), BuildVars.APP_HASH);
    }

    private static String savedHash(int preset) {
        if (preset == PRESET_BUILD) return BuildConfig.APP_HASH;
        if (preset == PRESET_CUSTOM) return getCustomHash().toLowerCase(Locale.US);
        return PRESET_HASHES[preset];
    }

    /** Saves a preset (not custom). commit(): a restart (System.exit) may follow at once. */
    public static void savePreset(int preset) {
        if (preset == PRESET_BUILD ? !hasBuildCredentials() : !isFixedPreset(preset)) return;
        prefs(null).edit().putInt(KEY_PRESET, preset).commit();
    }

    /** Saves and selects a custom pair. Returns false (nothing saved) when invalid. */
    public static boolean saveCustom(int id, String hash) {
        if (!isValidId(id) || !isValidHash(hash)) return false;
        prefs(null).edit()
                .putInt(KEY_CUSTOM_ID, id)
                .putString(KEY_CUSTOM_HASH, hash.toLowerCase(Locale.US))
                .putInt(KEY_PRESET, PRESET_CUSTOM)
                .commit();
        return true;
    }

    /** "105810", or "105810 → 4" when a different id waits for a restart. */
    public static String summary() {
        if (!isActiveConfigured()) {
            return isConfiguredForNextStart()
                    ? LocaleController.formatString(R.string.HanakoApiPending, getSavedId())
                    : LocaleController.getString(R.string.HanakoApiCustomNotSet);
        }
        if (restartPending()) {
            return LocaleController.formatString(R.string.HanakoApiSummaryPending, activeId, getSavedId());
        }
        return Integer.toString(activeId);
    }

    /** Adds "API ID: 105810" under the phone input of the login screen. Returns the height used (dp). */
    public static int addLoginButton(LinearLayout parent, BaseFragment fragment) {
        TextView button = new TextView(parent.getContext());
        button.setText(LocaleController.formatString(R.string.HanakoApiLoginButton, summary()));
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        button.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText6));
        int pad = AndroidUtilities.dp(8);
        button.setPadding(pad, pad, pad, pad);
        button.setMinHeight(AndroidUtilities.dp(48)); // touch target
        button.setGravity(Gravity.CENTER);
        button.setOnClickListener(v -> fragment.presentFragment(new it.belloworld.mercurygram.ui.HanakoApiActivity()));
        parent.addView(button, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 16, 0, 16, 0));
        return 48;
    }
}
