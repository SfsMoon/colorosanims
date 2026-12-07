package io.github.colorosanims.editor

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.Defaults
import io.github.colorosanims.config.Presets
import org.json.JSONObject

/** Built-in presets (config.Presets) plus the user's own, saved in the editor app. */
object PresetRepository {

    private const val PREFS = "presets"
    private const val KEY = "user"

    /** User preset names, in saving order. */
    val userNames = mutableStateListOf<String>()

    private lateinit var prefs: SharedPreferences
    private val user = LinkedHashMap<String, String>()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val o = try {
            JSONObject(prefs.getString(KEY, "{}") ?: "{}")
        } catch (t: Throwable) {
            JSONObject()
        }
        for (k in o.keys()) user[k] = o.getString(k)
        userNames.clear()
        userNames.addAll(user.keys)
    }

    fun isUser(name: String) = user.containsKey(name)

    /** The preset as saved: what "reset" returns to and what the preview compares with. */
    fun reference(name: String): AnimConfig {
        Presets.byName(name)?.let { return it }
        user[name]?.let { json -> parse(json)?.let { return it } }
        return Defaults.colorOs()
    }

    /** Saves [config] under [name] (a built-in name gets a suffix) and returns the stored config. */
    fun save(name: String, config: AnimConfig): AnimConfig {
        var n = name.trim().ifEmpty { "Мой пресет" }
        if (Presets.isBuiltIn(n)) n = "$n (мой)"
        val c = config.withProfile(n)
        user[n] = c.toJson().toString()
        persist()
        return c
    }

    fun delete(name: String) {
        if (user.remove(name) != null) persist()
    }

    /** A free name for an imported preset. */
    fun uniqueName(base: String): String {
        var n = base.trim().ifEmpty { "Импорт" }
        if (Presets.isBuiltIn(n)) n = "$n (импорт)"
        var i = 2
        val root = n
        while (user.containsKey(n)) n = "$root ${i++}"
        return n
    }

    private fun persist() {
        val o = JSONObject()
        for ((k, v) in user) o.put(k, v)
        prefs.edit().putString(KEY, o.toString()).apply()
        userNames.clear()
        userNames.addAll(user.keys)
    }

    private fun parse(json: String): AnimConfig? = try {
        val profile = JSONObject(json).optString("profile", Defaults.COLOROS)
        AnimConfig.fromJson(json, Defaults.byProfile(profile))
    } catch (t: Throwable) {
        null
    }
}
