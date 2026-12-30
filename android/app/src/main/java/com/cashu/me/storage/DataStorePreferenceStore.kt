package com.cashu.me.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.cashu.me.diagnostics.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One preference file, for code that cannot suspend.
 *
 * Reads come from memory. A write changes memory at once and is then saved in
 * the background, whatever happens to its caller. A save writes everything that
 * changed until then, so the file never has a write without the earlier ones.
 * Work that must not go on before its writes are on disk waits in [awaitSaved],
 * or writes with [commit].
 *
 * Only opening a file for the first time reads it, and that blocks: the first
 * screen depends on what it says. `CashuWalletApplication` therefore opens the
 * files away from the main thread, and shows no screen before it has.
 */
internal class DataStorePreferenceStore(
    context: Context,
    name: String,
) {
    private val file = PreferenceFiles.open(context, name)
    private val readSnapshot = ThreadLocal<Preferences?>()

    fun <T> withReadSnapshot(block: () -> T): T {
        if (readSnapshot.get() != null) return block()
        readSnapshot.set(read())
        return try { block() } finally { readSnapshot.remove() }
    }

    /** Returns once every write until now is on disk, and throws when that fails. Not cut short by its caller. */
    suspend fun awaitSaved() = withContext(NonCancellable) { file.save() }

    /**
     * Writes that are on disk before this returns. If that fails, nothing has
     * changed. Blocks, so it is not for the main thread.
     */
    fun commit(change: Editor.() -> Unit) = runBlocking(Dispatchers.IO) { file.commit { Editor(it).change() } }

    class Editor(private val preferences: MutablePreferences) {
        fun putString(key: String, value: String) { preferences[stringPreferencesKey(key)] = value }
        fun remove(key: String) = preferences.removeKey(key)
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
                // An optional setting set back to nothing is not stored.
                if (value is JsonNull) preferences.removeKey(key)
                else if (value.jsonPrimitive.isString) preferences[stringPreferencesKey(key)] = value.jsonPrimitive.content
                else preferences[booleanPreferencesKey(key)] = value.jsonPrimitive.boolean
            }
        }
    }

    fun keys(): Set<String> = all().keys

    fun all(): Map<String, Any> =
        read().asMap().mapKeys { it.key.name }.mapValues { it.value.snapshotPreferenceValue() }

    fun remove(key: String) {
        edit { preferences -> preferences.removeKey(key) }
    }

    fun removeKeys(keys: Iterable<String>) {
        edit { preferences ->
            keys.forEach(preferences::removeKey)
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
                    null -> preferences.removeKey(key)
                    else -> preferences.removeKey(key)
                }
            }
        }
    }

    private fun read(): Preferences = readSnapshot.get() ?: file.current

    private fun edit(block: (MutablePreferences) -> Unit) = file.edit(block)
}

private fun MutablePreferences.removeKey(key: String) {
    remove(stringPreferencesKey(key))
    remove(booleanPreferencesKey(key))
    remove(longPreferencesKey(key))
    remove(intPreferencesKey(key))
    remove(floatPreferencesKey(key))
    remove(stringSetPreferencesKey(key))
}

private fun Preferences.with(change: (MutablePreferences) -> Unit): Preferences =
    toMutablePreferences().also(change).toPreferences()

/** What a preference file holds, in memory and on disk. */
private class PreferenceFile(private val dataStore: DataStore<Preferences>) {
    @Volatile
    var current: Preferences = runBlocking(Dispatchers.IO) { dataStore.data.first() }
        private set

    private val saving = Mutex()

    /** The last of [current] that is on disk. Belongs to [saving]. */
    private var saved = current

    fun edit(change: (MutablePreferences) -> Unit) {
        synchronized(this) {
            val changed = current.with(change)
            if (changed == current) return
            current = changed
        }
        PreferenceFiles.saves.launch {
            // Stays in memory, and is saved with the next write.
            runCatching { save() }.onFailure { AppLogger.wallet.error("Saving preferences failed", it) }
        }
    }

    suspend fun save() = saving.withLock {
        val latest = current
        if (latest === saved) return@withLock
        dataStore.updateData { latest }
        saved = latest
    }

    suspend fun commit(change: (MutablePreferences) -> Unit) = saving.withLock {
        val base = current
        val committed = base.with(change)
        dataStore.updateData { committed }
        saved = committed
        synchronized(this) {
            // A write that came in meanwhile stays, and is saved next.
            current = if (current === base) committed else current.with(change)
        }
    }
}

private object PreferenceFiles {
    /** Lives as long as the process, so that a save outlives the screen that made the change. */
    val saves = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val files = mutableMapOf<String, PreferenceFile>()

    /** Everything that uses a file shares one [PreferenceFile], so nobody reads an old value. */
    @Synchronized
    fun open(context: Context, name: String): PreferenceFile {
        val appContext = context.applicationContext
        val file = appContext.preferencesDataStoreFile(name)
        return files.getOrPut(file.absolutePath) {
            PreferenceFile(
                PreferenceDataStoreFactory.create(
                    migrations = listOf(SharedPreferencesMigration(appContext, name)),
                    produceFile = { file },
                ),
            )
        }
    }
}
