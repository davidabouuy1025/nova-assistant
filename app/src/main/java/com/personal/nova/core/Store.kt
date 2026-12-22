package com.personal.nova.core

import android.content.Context
import android.content.SharedPreferences
import com.personal.nova.net.ClaudeModel
import com.personal.nova.net.KeyVault
import com.personal.nova.nlu.Power
import org.json.JSONArray
import org.json.JSONObject

/** Everything Nova remembers. It lives in the app's private storage. */
class Store(context: Context) {
    data class Reminder(val id: Int, val what: String, val at: Long, val isTimer: Boolean)

    val prefs: SharedPreferences = context.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** The user's choice to have Nova listening. It survives restarts. */
    var listening: Boolean by flag("listening", false)
    var confirmsFirst: Boolean by flag("confirms_first", true)
    var allowWhenLocked: Boolean by flag("allow_when_locked", false)
    var pauseWhenScreenOff: Boolean by flag("pause_screen_off", false)

    /** Whether questions Nova can't answer go to Claude, and whether Claude may search the web for them. */
    var askClaude: Boolean by flag("ask_claude", true)
    var searchWeb: Boolean by flag("search_web", true)
    val claudeKey = KeyVault(prefs)
    var claudeModel: ClaudeModel
        get() = ClaudeModel.entries.firstOrNull { it.id == prefs.getString("claude_model", null) } ?: ClaudeModel.OPUS
        set(value) = prefs.edit().putString("claude_model", value.id).apply()

    var wakePhrase: String
        get() = prefs.getString("wake", null)?.takeIf { it in WAKE_PHRASES } ?: WAKE_PHRASES.first()
        set(value) = prefs.edit().putString("wake", value).apply()

    fun isOn(power: Power) = prefs.getBoolean("power_${power.name}", true)
    fun setOn(power: Power, on: Boolean) = prefs.edit().putBoolean("power_${power.name}", on).apply()

    var notes: List<String>
        get() = JSONArray(prefs.getString("notes", "[]")).let { a -> List(a.length()) { a.getString(it) } }
        set(value) = prefs.edit().putString("notes", JSONArray(value).toString()).apply()

    @get:Synchronized
    @set:Synchronized
    var reminders: List<Reminder>
        get() = JSONArray(prefs.getString("reminders", "[]")).let { a ->
            List(a.length()) { a.getJSONObject(it) }.map { Reminder(it.getInt("id"), it.getString("what"), it.getLong("at"), it.getBoolean("timer")) }
        }
        set(value) {
            val array = JSONArray()
            value.forEach { array.put(JSONObject().put("id", it.id).put("what", it.what).put("at", it.at).put("timer", it.isTimer)) }
            prefs.edit().putString("reminders", array.toString()).commit()
        }

    private fun flag(key: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
    }

    companion object {
        val WAKE_PHRASES = listOf("hey claude", "hey nova", "hey computer", "hey jarvis", "okay buddy")

        /** "hey claude" as shown on screen: "Hey Claude". */
        fun written(phrase: String) = phrase.split(" ").joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
    }
}
