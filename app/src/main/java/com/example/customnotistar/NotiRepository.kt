package com.example.customnotistar

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object NotiRepository {
    private val lock = Any()
    private val entries = mutableMapOf<String, NotificationEntry>()
    private val mutableStacks = MutableStateFlow<List<AppNotiStack>>(emptyList())
    val stacks: StateFlow<List<AppNotiStack>> = mutableStacks.asStateFlow()

    fun put(entry: NotificationEntry) {
        synchronized(lock) {
            entries[entry.key] = entry
            publishStacks()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            if (entries.remove(key) != null) publishStacks()
        }
    }

    private fun publishStacks() {
        mutableStacks.value = entries.values
            .groupBy { it.packageName }
            .map { (packageName, notifications) ->
                val sorted = notifications.sortedBy { it.postedAt }
                AppNotiStack(
                    packageName = packageName,
                    appName = sorted.first().appName,
                    notifications = sorted
                )
            }
            .sortedBy { it.notifications.last().postedAt }
    }
}
