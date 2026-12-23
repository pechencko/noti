package com.pechencko.notistar

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object NotiStore {
    private const val TAG = "NotiStore"
    private const val HISTORY_KEY = "history"
    private const val MAX_HISTORY = 500
    private val items = LinkedHashMap<String, NotiItem>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var preferences: SharedPreferences? = null

    @Synchronized
    fun initialize(context: Context) {
        if (preferences != null) return

        preferences = context.applicationContext.getSharedPreferences(
            "notification_history",
            Context.MODE_PRIVATE
        )
        val store = checkNotNull(preferences)
        val saved = store.getString(HISTORY_KEY, null) ?: return
        val history = try {
            JSONArray(saved)
        } catch (e: JSONException) {
            Log.e(TAG, "Failed to read notification history", e)
            store.edit().remove(HISTORY_KEY).apply()
            return
        }
        for (index in 0 until history.length()) {
            val item = decode(history.optJSONObject(index) ?: continue) ?: continue
            items[item.key] = item
        }
        trimHistory()
        persistHistory()
    }

    @Synchronized
    fun snapshot(): List<NotiItem> = items.values.sortedByDescending { it.time }

    @Synchronized
    fun put(item: NotiItem) {
        items[item.key] = item
        persistHistory()
        fire()
    }

    @Synchronized
    fun replaceAll(list: List<NotiItem>) {
        items.replaceAll { _, item ->
            if (item.active) archived(item) else item
        }
        for (n in list) items[n.key] = n
        trimHistory()
        persistHistory()
        fire()
    }

    @Synchronized
    fun archive(key: String) {
        val item = items[key] ?: return
        items[key] = archived(item)
        persistHistory()
        fire()
    }

    @Synchronized
    fun removeAll(keys: Collection<String>) {
        var changed = false
        for (k in keys) if (items.remove(k) != null) changed = true
        if (changed) {
            persistHistory()
            fire()
        }
    }

    @Synchronized
    fun removeClearable() {
        val before = items.size
        items.values.removeAll { it.clearable }
        if (items.size != before) {
            persistHistory()
            fire()
        }
    }

    @Synchronized
    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    @Synchronized
    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun fire() {
        main.post {
            val copy = synchronized(this) { listeners.toList() }
            copy.forEach { it() }
        }
    }

    private fun archived(item: NotiItem) = item.copy(
        smallIcon = null,
        picture = null,
        pictureIcon = null,
        contentIntent = null,
        clearable = true,
        autoCancel = false,
        active = false
    )

    private fun trimHistory() {
        val keep = items.values
            .sortedByDescending { it.time }
            .take(MAX_HISTORY)
            .mapTo(HashSet()) { it.key }
        items.keys.retainAll(keep)
    }

    private fun persistHistory() {
        val store = checkNotNull(preferences) { "Notification history is not initialized" }
        val history = JSONArray()
        items.values.sortedByDescending { it.time }.forEach { item ->
            history.put(
                JSONObject()
                    .put("key", item.key)
                    .put("package", item.pkg)
                    .put("app", item.appName)
                    .put("title", item.title)
                    .put("text", item.text)
                    .put("time", item.time)
                    .put("color", item.color)
            )
        }
        store.edit().putString(HISTORY_KEY, history.toString()).apply()
    }

    private fun decode(json: JSONObject): NotiItem? {
        val key = json.optString("key")
        val pkg = json.optString("package")
        if (key.isBlank() || pkg.isBlank()) return null
        return NotiItem(
            key = key,
            pkg = pkg,
            appName = json.optString("app", pkg),
            title = json.optString("title"),
            text = json.optString("text"),
            time = json.optLong("time"),
            smallIcon = null,
            color = json.optInt("color"),
            picture = null,
            pictureIcon = null,
            contentIntent = null,
            clearable = true,
            autoCancel = false,
            active = false
        )
    }
}
