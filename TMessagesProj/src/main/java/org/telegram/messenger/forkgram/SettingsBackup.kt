package org.telegram.messenger.forkgram

import android.content.Context
import android.content.SharedPreferences
import it.belloworld.mercurygram.PlusMessageFilters

import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.BuildVars

object SettingsBackup {

    private const val MARKER = "forkgram_settings_export"
    private const val FILTER_PREFS = "plus_f04_filters"

    private val ALLOWED_PREFS = listOf(
        "mainconfig",
        "themeconfig",
        "lastfm",
        "langconfig",
        "playback_speed",
        "camera",
        "voippipconfig"
    )

    // These files also contain unrelated data or may acquire new keys. Never export
    // or restore a whole additional preference file; only portable UI booleans.
    private val HANAKO_BOOLEAN_PREFS = mapOf(
        "plus_f13" to mapOf("enabled" to true, "background" to true),
        FILTER_PREFS to mapOf("enabled" to true, "hideBlocked" to false, "usersCollapse" to false),
        "plus_f16" to mapOf("voice" to false, "round" to false, "sticker" to false, "gif" to false,
            "voice_call" to false, "video_call" to false),
        "userconfing" to mapOf("mg_disableProximitySensor" to false)
    )

    @JvmStatic
    @Throws(Exception::class)
    fun export(context: Context): String {
        val root = JSONObject()
        root.put(MARKER, 1)
        root.put("appVersion", BuildVars.BUILD_VERSION_STRING)
        val prefsObject = JSONObject()
        for (name in ALLOWED_PREFS + HANAKO_BOOLEAN_PREFS.keys) {
            val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
            val allowed = HANAKO_BOOLEAN_PREFS[name]
            // Only untouched ordinary Hanako settings get defaults; explicit values and native sparse exports stay intact.
            val defaults = if (name == "mainconfig") mapOf("hanako_pitchBlack" to false, "hanako_pitchBlackWallpaper" to true)
                else allowed.orEmpty()
            val snapshot = if (defaults.isEmpty()) all else all + defaults.filterKeys { it !in all }
            val fileObject = JSONObject()
            for ((key, value) in snapshot) {
                if (allowed != null && (key !in allowed || value !is Boolean)) continue
                val typed = JSONObject()
                when (value) {
                    is Boolean -> {
                        typed.put("t", "b")
                        typed.put("v", value)
                    }
                    is Int -> {
                        typed.put("t", "i")
                        typed.put("v", value)
                    }
                    is Long -> {
                        typed.put("t", "l")
                        typed.put("v", value)
                    }
                    is Float -> {
                        typed.put("t", "f")
                        typed.put("v", value.toDouble())
                    }
                    is String -> {
                        typed.put("t", "s")
                        typed.put("v", value)
                    }
                    is Set<*> -> {
                        typed.put("t", "ss")
                        val array = JSONArray()
                        for (item in value) {
                            array.put(item.toString())
                        }
                        typed.put("v", array)
                    }
                    else -> continue
                }
                fileObject.put(key, typed)
            }
            if (fileObject.length() > 0) prefsObject.put(name, fileObject)
        }
        root.put("prefs", prefsObject)
        return root.toString(2)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun restore(context: Context, json: String): Boolean {
        val root = JSONObject(json)
        if (root.opt(MARKER) != 1) {
            return false
        }
        val prefsObject = root.optJSONObject("prefs") ?: return false
        val editors = ArrayList<SharedPreferences.Editor>()
        val filterOptions = HashMap<String, Boolean>()
        val fileNames = prefsObject.keys()
        while (fileNames.hasNext()) {
            val name = fileNames.next()
            val allowed = HANAKO_BOOLEAN_PREFS[name]
            if (name !in ALLOWED_PREFS && allowed == null) {
                continue
            }
            val fileObject = prefsObject.getJSONObject(name)
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            val keys = fileObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val typed = if (allowed == null) fileObject.getJSONObject(key) else {
                    if (key !in allowed) continue
                    val candidate = fileObject.optJSONObject(key) ?: continue
                    if (candidate.optString("t") != "b" || candidate.opt("v") !is Boolean) continue
                    if (name == FILTER_PREFS) filterOptions[key] = candidate.getBoolean("v")
                    candidate
                }
                when (typed.getString("t")) {
                    "b" -> editor.putBoolean(key, typed.getBoolean("v"))
                    "i" -> editor.putInt(key, typed.getInt("v"))
                    "l" -> editor.putLong(key, typed.getLong("v"))
                    "f" -> editor.putFloat(key, typed.getDouble("v").toFloat())
                    "s" -> editor.putString(key, typed.getString("v"))
                    "ss" -> {
                        val array = typed.getJSONArray("v")
                        val set = HashSet<String>()
                        for (i in 0 until array.length()) {
                            set.add(array.getString(i))
                        }
                        editor.putStringSet(key, set)
                    }
                }
            }
            editors.add(editor)
        }
        // Do not apply a valid file before detecting a malformed later file.
        editors.forEach { it.apply() }
        if (filterOptions.isNotEmpty()) PlusMessageFilters.onOptionsRestored(filterOptions)
        return true
    }
}
