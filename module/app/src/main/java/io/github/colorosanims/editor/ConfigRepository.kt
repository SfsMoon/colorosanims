package io.github.colorosanims.editor

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.Defaults
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import org.json.JSONObject

/**
 * The editor's config: what the screens show and edit. Every change is written (debounced) to LSPosed remote
 * preferences, where the hooked launcher picks it up live, and to a local copy used while LSPosed is not connected.
 */
object ConfigRepository {

    /** Must match the hook side (ConfigStore). */
    private const val GROUP = "anim"
    private const val KEY = "config"
    private const val WRITE_DELAY_MS = 120L

    var config by mutableStateOf(Defaults.colorOs())
        private set

    /** Connection to LSPosed: null while not bound. */
    var service by mutableStateOf<XposedService?>(null)
        private set

    var lastError by mutableStateOf<String?>(null)
        private set

    private val main = Handler(Looper.getMainLooper())
    private lateinit var local: SharedPreferences
    private var remote: SharedPreferences? = null
    private var started = false

    fun init(context: Context) {
        if (started) return
        started = true
        local = context.getSharedPreferences("editor", Context.MODE_PRIVATE)
        local.getString(KEY, null)?.let { parse(it)?.let { c -> config = c } }
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(s: XposedService) {
                main.post { bind(s) }
            }

            override fun onServiceDied(s: XposedService) {
                main.post {
                    if (service === s) {
                        service = null
                        remote = null
                    }
                }
            }
        })
    }

    private fun bind(s: XposedService) {
        try {
            val prefs = s.getRemotePreferences(GROUP)
            remote = prefs
            service = s
            lastError = null
            val json = prefs.getString(KEY, null)
            if (json != null) {
                // LSPosed holds what the launcher runs: show that.
                parse(json)?.let { config = it }
                local.edit().putString(KEY, json).apply()
            } else {
                write()
            }
        } catch (t: Throwable) {
            lastError = t.toString()
        }
    }

    fun update(c: AnimConfig) {
        config = c
        main.removeCallbacks(writer)
        main.postDelayed(writer, WRITE_DELAY_MS)
    }

    private val writer = Runnable { write() }

    private fun write() {
        val json = config.toJson().toString()
        local.edit().putString(KEY, json).apply()
        try {
            remote?.edit()?.putString(KEY, json)?.apply()
        } catch (t: Throwable) {
            lastError = t.toString()
        }
    }

    /** JSON of the current config for sharing. */
    fun export(): String = config.toJson().toString(2)

    /** @return false if the text is not a config */
    fun import(json: String): Boolean {
        val c = parse(json) ?: return false
        update(c)
        return true
    }

    private fun parse(json: String): AnimConfig? = try {
        val profile = JSONObject(json).optString("profile", Defaults.COLOROS)
        AnimConfig.fromJson(json, Defaults.byProfile(profile))
    } catch (t: Throwable) {
        null
    }
}
