package com.cashu.me.Core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

internal class DataStorePreferenceStore(
    context: Context,
    name: String,
) {
    private val entry = DataStorePreferenceRegistry.entry(context, name)
    private val readSnapshot = ThreadLocal<Preferences?>()

    fun <T> withReadSnapshot(block: () -> T): T {
        if (readSnapshot.get() != null) return block()
        readSnapshot.set(read())
        return try { block() } finally { readSnapshot.remove() }
    }

    fun string(key: String): String? = read()[stringPreferencesKey(key)]

    fun putString(key: String, value: String?) {
        if (value == null) {
            remove(key)
        } else {
            edit { preferences -> preferences[stringPreferencesKey(key)] = value }
        }
    }

    fun boolean(key: String, defaultValue: Boolean): Boolean =
        read()[booleanPreferencesKey(key)] ?: defaultValue

    fun putBoolean(key: String, value: Boolean) {
        edit { preferences -> preferences[booleanPreferencesKey(key)] = value }
    }

    fun long(key: String, defaultValue: Long): Long =
        read()[longPreferencesKey(key)] ?: defaultValue

    fun putLong(key: String, value: Long) {
        edit { preferences -> preferences[longPreferencesKey(key)] = value }
    }

    fun keys(): Set<String> = all().keys

    fun all(): Map<String, Any> =
        read().asMap().mapKeys { it.key.name }.mapValues { it.value.snapshotPreferenceValue() }

    fun remove(key: String) {
        edit { preferences -> removeDynamicPreference(preferences, key) }
    }

    fun removeKeys(keys: Iterable<String>) {
        edit { preferences ->
            keys.forEach { key -> removeDynamicPreference(preferences, key) }
        }
    }

    fun removePrefix(prefixes: Iterable<String>) {
        val matched = keys().filter { key -> prefixes.any(key::startsWith) }
        if (matched.isEmpty()) return
        removeKeys(matched)
    }

    fun snapshot(keys: Set<String>): PreferenceSnapshot {
        val currentValues = all()
        val values = keys.mapNotNull { key ->
            currentValues[key]?.let { value -> key to value.snapshotPreferenceValue() }
        }.toMap()
        return PreferenceSnapshot(keys = keys, values = values)
    }

    fun restore(snapshot: PreferenceSnapshot) {
        edit { preferences ->
            snapshot.keys.forEach { key ->
                when (val value = snapshot.values[key]) {
                    is String -> preferences[stringPreferencesKey(key)] = value
                    is Set<*> -> preferences[stringSetPreferencesKey(key)] = value.filterIsInstance<String>().toSet()
                    is Int -> preferences[intPreferencesKey(key)] = value
                    is Long -> preferences[longPreferencesKey(key)] = value
                    is Float -> preferences[floatPreferencesKey(key)] = value
                    is Boolean -> preferences[booleanPreferencesKey(key)] = value
                    null -> removeDynamicPreference(preferences, key)
                    else -> removeDynamicPreference(preferences, key)
                }
            }
        }
    }

    private fun read(): Preferences =
        readSnapshot.get() ?: entry.readCached()

    private fun edit(block: (MutablePreferences) -> Unit) {
        entry.editCached(block)
    }

    private fun removeDynamicPreference(preferences: MutablePreferences, key: String) {
        preferences.remove(stringPreferencesKey(key))
        preferences.remove(booleanPreferencesKey(key))
        preferences.remove(longPreferencesKey(key))
        preferences.remove(intPreferencesKey(key))
        preferences.remove(floatPreferencesKey(key))
        preferences.remove(stringSetPreferencesKey(key))
    }
}

internal class CachedDataStoreEntry(
    private val dataStore: DataStore<Preferences>,
) {
    private val stateLock = Any()

    @Volatile
    private var cached: Preferences? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val writeScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )

    fun readCached(): Preferences {
        cached?.let { return it }
        synchronized(stateLock) {
            cached?.let { return it }
            val loaded = runBlocking(Dispatchers.IO) { dataStore.data.first() }
            cached = loaded
            return loaded
        }
    }

    fun editCached(block: (MutablePreferences) -> Unit) {
        val changed = synchronized(stateLock) {
            val current = cached ?: runBlocking(Dispatchers.IO) { dataStore.data.first() }
            val mutable = current.toMutablePreferences()
            block(mutable)
            val updated = mutable.toPreferences()
            if (updated == current) {
                cached = current
                false
            } else {
                cached = updated
                true
            }
        }
        if (!changed) return
        // Persist off the calling thread in strict FIFO order so UI taps and
        // background ticks never block Dispatchers.Main on protobuf fsync().
        writeScope.launch {
            runCatching { dataStore.edit(block) }
        }
    }
}

private object DataStorePreferenceRegistry {
    private val entries = mutableMapOf<String, CachedDataStoreEntry>()

    @Synchronized
    fun entry(context: Context, name: String): CachedDataStoreEntry {
        val appContext = context.applicationContext
        val file = appContext.preferencesDataStoreFile(name)
        return entries.getOrPut(file.absolutePath) {
            val dataStore = PreferenceDataStoreFactory.create(
                migrations = listOf(SharedPreferencesMigration(appContext, name)),
                produceFile = { file },
            )
            CachedDataStoreEntry(dataStore)
        }
    }
}
