package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.digest.DigestPersistence
import com.cognitivefirewall.android.core.digest.DigestRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer

/*
 * Persistence of the on-device reading digest: counts-only rows (timestamps floored to 15 min
 * and closed vocabularies; no text, URL, score, content id or model id), app-private DataStore, excluded from
 * backups, never uploaded, deletable (Settings › Delete reading digest, and turning the digest off).
 */

/** Codec, JVM-tested: invalid rows are dropped on load (fail closed: a malformed row never adds a number). */
object DigestRowsCodec {
    private val serializer = ListSerializer(DigestRow.serializer())

    fun encode(rows: List<DigestRow>): String = ContractJson.json.encodeToString(serializer, rows)

    fun decode(text: String?): List<DigestRow> {
        if (text == null) return emptyList()
        return try {
            ContractJson.json.decodeFromString(serializer, text).filter { it.isValid() }
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }
}

/** Writes are coalesced and performed off the caller's thread (the pipeline thread never blocks on disk). */
class DataStoreDigestPersistence(private val context: Context, scope: CoroutineScope) : DigestPersistence {
    private val key = stringPreferencesKey("digest_rows_v1")
    private val writes = MutableStateFlow<List<DigestRow>?>(null)

    init {
        scope.launch {
            writes.filterNotNull().collect { rows ->
                try {
                    val text = DigestRowsCodec.encode(rows)
                    context.digestPrefs.edit { it[key] = text }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
    }

    suspend fun load(): List<DigestRow> = try {
        DigestRowsCodec.decode(context.digestPrefs.current()[key])
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        emptyList()
    }

    override fun save(rows: List<DigestRow>) {
        writes.value = rows.toList()
    }
}
