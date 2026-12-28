package it.belloworld.mercurygram;

import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.SharedConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;

/**
 * Mercurygram per-account settings. Lives in the same per-account
 * userconfig / userconfig&lt;N&gt; SharedPreferences file as the rest of
 * {@link org.telegram.messenger.UserConfig} (pref keys unchanged, no
 * migration); UserConfig owns one instance and calls save/load/reset.
 */
public class MgAccountConfig {

    private static final boolean HIDE_SPONSORED_ADS_DEFAULT = true;

    public boolean hideChatKeyboard = false;
    public boolean messageDetailsMenu = true;
    public boolean savedMessagesHistory = true;
    public boolean hidePremiumPromo = true;
    public boolean hideSponsoredAds = HIDE_SPONSORED_ADS_DEFAULT;
    public boolean disableGlobalSearch = false;
    public boolean preferSecretChats = false;
    public boolean deleteForAllByDefault = false;
    public boolean stripTrackingParams = false;
    public boolean disableCloudDrafts = false;
    public boolean ghostScheduledSend = false;
    public boolean hideChoosingSticker = false;
    public boolean hideEmojiInteractions = false;
    public boolean confirmInternalLinks = false;
    public boolean showCharCounter = false;
    /** "updated" of the last Mercurygram folders blob applied to or pushed from this device (see MgFolderSync). */
    public int folderSyncUpdated = 0;
    /** Folder id to icon, as JSON: read from the blob and written back unchanged (see MgFolderSync). */
    public String folderEmoticons = "";
    /** Pinned chats of the All chats list, top first (see MgPins). */
    public final ArrayList<Long> mainPins = new ArrayList<>();

    /**
     * Whether {@code draftMessage} may go to the server. An empty draft carries no
     * content, so let the clear reach the server even with cloud drafts off:
     * otherwise a draft stored before the toggle was enabled stays on the server
     * forever and gets pushed back into the composer on the next sync.
     *
     * <p>The emptiness test enumerates TL fields that change on every layer bump, so
     * it lives here rather than inline in MediaDataController.
     */
    public boolean allowsCloudSync(TLRPC.DraftMessage draftMessage) {
        if (!disableCloudDrafts) {
            return true;
        }
        return TextUtils.isEmpty(draftMessage.message)
            && (draftMessage.reply_to == null || draftMessage.reply_to.reply_to_msg_id == 0)
            && draftMessage.effect == 0
            && draftMessage.rich_message == null
            && draftMessage.suggested_post == null;
    }

    // MG: the reduced temp-key TTL ladder (1h→6h→24h) exhausted on this
    // account — server kept rejecting bindTempAuthKey, so native reduced
    // mode was force-disabled here while the global SharedConfig toggle
    // stays on (other accounts may still be running reduced mode). Surfaced
    // as a footer under Settings → Mercurygram → Privacy so the user is
    // not silently downgraded. Reset when the user re-enables the global
    // toggle (off→on cycle).
    public boolean mgReducedTrackingExhausted = false;

    public void save(SharedPreferences.Editor editor) {
        editor.putBoolean("hideChatKeyboard", hideChatKeyboard);
        editor.putBoolean("messageDetailsMenu", messageDetailsMenu);
        editor.putBoolean("savedMessagesHistory", savedMessagesHistory);
        editor.putBoolean("hidePremiumPromo", hidePremiumPromo);
        editor.putBoolean("hideSponsoredAds", hideSponsoredAds);
        editor.putBoolean("disableGlobalSearch", disableGlobalSearch);
        editor.putBoolean("preferSecretChats", preferSecretChats);
        editor.putBoolean("deleteForAllByDefault", deleteForAllByDefault);
        editor.putBoolean("stripTrackingParams", stripTrackingParams);
        editor.putBoolean("disableCloudDrafts", disableCloudDrafts);
        editor.putBoolean("ghostScheduledSend", ghostScheduledSend);
        editor.putBoolean("hideChoosingSticker", hideChoosingSticker);
        editor.putBoolean("hideEmojiInteractions", hideEmojiInteractions);
        editor.putBoolean("confirmInternalLinks", confirmInternalLinks);
        editor.putBoolean("showCharCounter", showCharCounter);
        editor.putInt("folderSyncUpdated", folderSyncUpdated);
        editor.putString("folderEmoticons", folderEmoticons);
        editor.putString("mainPins", TextUtils.join(",", mainPins));
        editor.putBoolean("mgReducedTrackingExhausted", mgReducedTrackingExhausted);
    }

    public void load(SharedPreferences preferences) {
        hideChatKeyboard = preferences.getBoolean("hideChatKeyboard", false);
        messageDetailsMenu = preferences.getBoolean("messageDetailsMenu", true);
        savedMessagesHistory = preferences.getBoolean("savedMessagesHistory", true);
        hidePremiumPromo = preferences.getBoolean("hidePremiumPromo", true);
        hideSponsoredAds = preferences.getBoolean("hideSponsoredAds", HIDE_SPONSORED_ADS_DEFAULT);
        disableGlobalSearch = preferences.getBoolean("disableGlobalSearch", false);
        preferSecretChats = preferences.getBoolean("preferSecretChats", false);
        deleteForAllByDefault = preferences.getBoolean("deleteForAllByDefault", false);
        stripTrackingParams = preferences.getBoolean("stripTrackingParams", false);
        disableCloudDrafts = preferences.getBoolean("disableCloudDrafts", false);
        ghostScheduledSend = preferences.getBoolean("ghostScheduledSend", false);
        hideChoosingSticker = preferences.getBoolean("hideChoosingSticker", false);
        hideEmojiInteractions = preferences.getBoolean("hideEmojiInteractions", false);
        confirmInternalLinks = preferences.getBoolean("confirmInternalLinks", false);
        showCharCounter = preferences.getBoolean("showCharCounter", false);
        folderSyncUpdated = preferences.getInt("folderSyncUpdated", 0);
        folderEmoticons = preferences.getString("folderEmoticons", "");
        mainPins.clear();
        for (String pin : TextUtils.split(preferences.getString("mainPins", ""), ",")) {
            try {
                mainPins.add(Long.parseLong(pin));
            } catch (NumberFormatException ignore) {
            }
        }
        mgReducedTrackingExhausted = preferences.getBoolean("mgReducedTrackingExhausted", false);
    }

    public void reset() {
        hideChatKeyboard = false;
        messageDetailsMenu = true;
        savedMessagesHistory = true;
        hidePremiumPromo = true;
        hideSponsoredAds = HIDE_SPONSORED_ADS_DEFAULT;
        disableGlobalSearch = false;
        preferSecretChats = false;
        deleteForAllByDefault = false;
        stripTrackingParams = false;
        disableCloudDrafts = false;
        ghostScheduledSend = false;
        hideChoosingSticker = false;
        hideEmojiInteractions = false;
        confirmInternalLinks = false;
        showCharCounter = false;
        folderSyncUpdated = 0;
        folderEmoticons = "";
        mainPins.clear();
        mgReducedTrackingExhausted = false;
    }
}
