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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class DataStorePreferenceStore(
    context: Context,
    name: String,
) {
    private val dataStore = DataStorePreferenceRegistry.store(context, name)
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

    /** Reads an object that is stored one key for each property. An absent key leaves the default. */
    fun <T> decode(serializer: KSerializer<T>): T {
        val stored = all()
        val fields = serializer.descriptor.elementNames.mapNotNull { key ->
            when (val value = stored[key]) {
                null -> null
                is Boolean -> key to JsonPrimitive(value)
                is String -> key to JsonPrimitive(value)
                else -> error("Unsupported preference type.")
            }
        }
        return Json.decodeFromJsonElement(serializer, JsonObject(fields.toMap()))
    }

    /** Writes the properties that are not the same in [to] as in [from], in one edit. */
    fun <T> putChanges(serializer: KSerializer<T>, from: T, to: T) {
        val json = Json { encodeDefaults = true }
        val before = json.encodeToJsonElement(serializer, from).jsonObject
        val changes = json.encodeToJsonElement(serializer, to).jsonObject.filter { (key, value) -> before[key] != value }
        if (changes.isEmpty()) return
        edit { preferences ->
            changes.forEach { (key, value) ->
                if (value.jsonPrimitive.isString) preferences[stringPreferencesKey(key)] = value.jsonPrimitive.content
                else preferences[booleanPreferencesKey(key)] = value.jsonPrimitive.boolean
            }
        }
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
        readSnapshot.get() ?: runBlocking(Dispatchers.IO) { dataStore.data.first() }

    private fun edit(block: (MutablePreferences) -> Unit) {
        runBlocking(Dispatchers.IO) { dataStore.edit(block) }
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

private object DataStorePreferenceRegistry {
    private val stores = mutableMapOf<String, DataStore<Preferences>>()

    @Synchronized
    fun store(context: Context, name: String): DataStore<Preferences> {
        val appContext = context.applicationContext
        val file = appContext.preferencesDataStoreFile(name)
        return stores.getOrPut(file.absolutePath) {
            PreferenceDataStoreFactory.create(
                migrations = listOf(SharedPreferencesMigration(appContext, name)),
                produceFile = { file },
            )
        }
    }
}
