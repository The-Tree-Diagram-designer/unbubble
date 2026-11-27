package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.VideoResultEntry
import com.cognitivefirewall.android.core.pipeline.VideoResultMemory
import com.cognitivefirewall.android.core.scoring.withTemplateReasons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer

object VideoResultCodec {
    const val TTL_MS = 24 * 60 * 60 * 1000L
    const val STORE_KEY = "video_result_fingerprints_v1"
    private val serializer = ListSerializer(VideoResultEntry.serializer())
    private val tag = Regex("[A-Za-z0-9_.:-]{1,128}")
    private val fingerprint = Regex("[A-Za-z0-9_-]{${com.cognitivefirewall.android.core.text.CONTENT_ID_LENGTH}}")

    private fun bounded(entries: List<VideoResultEntry>, now: Long) = entries.filter {
        fingerprint.matches(it.key) && tag.matches(it.risk.modelId) && tag.matches(it.risk.rubricVersion) && it.at in (now - TTL_MS)..now && !it.risk.abstained && it.risk.validate().isEmpty()
    }.takeLast(128).map { it.copy(risk = withTemplateReasons(it.risk, UiLocale.EN_US).copy(levelProbabilities = null)) }

    fun encode(entries: List<VideoResultEntry>, now: Long): String =
        ContractJson.json.encodeToString(serializer, bounded(entries, now))

    fun decode(value: String?, now: Long): List<VideoResultEntry> = try {
        if (value == null || value.length > 512_000) emptyList()
        else bounded(ContractJson.json.decodeFromString(serializer, value), now)
    } catch (_: IllegalArgumentException) { emptyList() }
}

/** Existing app-private, backup-excluded DataStore. No network; writes coalesce and serialize. */
class VideoResultStore(private val context: Context, scope: CoroutineScope) : VideoResultMemory {
    private val key = stringPreferencesKey(VideoResultCodec.STORE_KEY)
    private val writes = MutableStateFlow<List<VideoResultEntry>?>(null)
    @Volatile private var entries: List<VideoResultEntry> = emptyList()
    init {
        scope.launch(Dispatchers.IO) {
            writes.filterNotNull().collect { next ->
                try {
                    val encoded = VideoResultCodec.encode(next, System.currentTimeMillis())
                    context.protectionPrefs.edit { it[key] = encoded }
                } catch (e: Exception) { if (e is CancellationException) throw e }
            }
        }
    }
    suspend fun restore() {
        entries = withContext(Dispatchers.IO) {
            try {
                val raw = context.protectionPrefs.current()[key]
                val now = System.currentTimeMillis()
                val restored = VideoResultCodec.decode(raw, now)
                val cleaned = VideoResultCodec.encode(restored, now)
                if (raw != null && raw != cleaned) context.protectionPrefs.edit {
                    if (it[key] == raw) it[key] = cleaned // never restore data cleared concurrently by a delete
                }
                restored
            }
            catch (e: Exception) { if (e is CancellationException) throw e else emptyList() }
        }
    }
    override fun snapshot(): List<VideoResultEntry> = entries
    override fun save(entries: List<VideoResultEntry>) { this.entries = entries.toList(); writes.value = this.entries }
}

/**
 * "Delete all local data" before the pipeline (and so the [VideoResultStore]) exists: removes the stored video results directly
 * (AppGraph.deleteAllLocalData). Once the pipeline runs, its coordinator clears them instead.
 */
suspend fun clearStoredVideoResults(context: Context) {
    withContext(Dispatchers.IO) {
        try {
            context.protectionPrefs.edit { it.remove(stringPreferencesKey(VideoResultCodec.STORE_KEY)) }
        } catch (e: Exception) { if (e is CancellationException) throw e }
    }
}
