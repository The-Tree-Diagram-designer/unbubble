package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.StoredAppGrant
import com.cognitivefirewall.android.core.gating.applyGrantAction
import com.cognitivefirewall.android.core.gating.decodeGrantMapLenient
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.core.gating.recordPromptShown as appendPromptRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Storage seam for [GrantStore] (DataStore on device, in-memory in tests). */
interface GrantPersistence {
    suspend fun load(): Pair<GrantMap, List<PromptRecord>>

    suspend fun save(grants: GrantMap, history: List<PromptRecord>)
}

/** JSON codec for grants (lenient per row) and prompt history. */
object GrantCodec {
    private val mapSerializer = MapSerializer(String.serializer(), StoredAppGrant.serializer())
    private val historySerializer = ListSerializer(PromptRecord.serializer())

    fun encodeGrants(grants: GrantMap): String = ContractJson.json.encodeToString(mapSerializer, grants)

    /** Corrupted rows are dropped (they could never widen access); a corrupted file reads as empty. */
    fun decodeGrants(text: String?): GrantMap {
        if (text.isNullOrEmpty()) return emptyMap()
        return try {
            decodeGrantMapLenient(ContractJson.json.parseToJsonElement(text))
        } catch (_: IllegalArgumentException) {
            emptyMap() // SerializationException is an IllegalArgumentException
        }
    }

    fun encodeHistory(history: List<PromptRecord>): String = ContractJson.json.encodeToString(historySerializer, history)

    fun decodeHistory(text: String?): List<PromptRecord> {
        if (text.isNullOrEmpty()) return emptyList()
        return try {
            ContractJson.json.decodeFromString(historySerializer, text).filter { isWellFormedPackageName(it.appId) }
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }
}

class DataStoreGrantPersistence(private val context: Context) : GrantPersistence {
    private val grantsKey = stringPreferencesKey("grants_v1")
    private val historyKey = stringPreferencesKey("prompt_history_v1")

    override suspend fun load(): Pair<GrantMap, List<PromptRecord>> {
        val p = context.grantPrefs.current()
        return GrantCodec.decodeGrants(p[grantsKey]) to GrantCodec.decodeHistory(p[historyKey])
    }

    override suspend fun save(grants: GrantMap, history: List<PromptRecord>) {
        val g = GrantCodec.encodeGrants(grants)
        val h = GrantCodec.encodeHistory(history)
        context.grantPrefs.edit {
            it[grantsKey] = g
            it[historyKey] = h
        }
    }
}

/**
 * Selective Apps grants + prompt history (local app-usage metadata only). Mutations go through the
 * pure core functions ([applyGrantAction], [recordPromptShown]); persistence is asynchronous and
 * ordered (latest value wins). Until [load] completes [loaded] is false and callers must not decide.
 */
class GrantStore(
    private val persistence: GrantPersistence,
    private val scope: CoroutineScope,
    private val config: () -> SelectiveAppsConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
) {
    private val lock = Any()
    private val _grants = MutableStateFlow<GrantMap>(emptyMap())
    private val _history = MutableStateFlow<List<PromptRecord>>(emptyList())
    private val _loaded = MutableStateFlow(false)
    private val pendingWrites = MutableStateFlow<Pair<GrantMap, List<PromptRecord>>?>(null)

    val grants: StateFlow<GrantMap> = _grants.asStateFlow()
    val promptHistory: StateFlow<List<PromptRecord>> = _history.asStateFlow()
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        scope.launch {
            pendingWrites.filterNotNull().collect { (g, h) ->
                try {
                    persistence.save(g, h)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Persisting failed: the in-memory state stays authoritative for this process.
                }
            }
        }
    }

    suspend fun load() {
        val (g, h) = try {
            persistence.load()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyMap<String, StoredAppGrant>() to emptyList()
        }
        synchronized(lock) {
            _grants.value = g
            _history.value = h
            _loaded.value = true
        }
    }

    /**
     * Applies a grant action immutably. On error nothing changes. Returns null
     * (and changes nothing) before [load] completed, so a cold-started receiver can never overwrite the
     * stored grants with a near-empty map.
     */
    fun applyAction(request: GrantActionRequest, now: String): GrantActionResult? = synchronized(lock) {
        if (!_loaded.value) return null
        val result = applyGrantAction(_grants.value, request, now, config())
        if (result is GrantActionResult.Ok) {
            _grants.value = result.grants
            pendingWrites.value = result.grants to _history.value
        }
        result
    }

    /** Record a prompt that was ACTUALLY displayed. */
    fun recordPromptShown(appId: String, now: String) {
        synchronized(lock) {
            if (!_loaded.value) return
            val next = appendPromptRecord(_history.value, appId, now, config())
            _history.value = next
            pendingWrites.value = _grants.value to next
        }
    }
}
