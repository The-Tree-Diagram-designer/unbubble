package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.model.StudentModel

/** One student layer as the analyzer uses it: its encoder (tokenizer + layout), model and decoder (spec + law program). */
class StudentLayer(val name: String, val encoder: SentenceEncoder, val model: StudentModel, val decoder: MultiClaimDecoder) {
    override fun toString(): String = "StudentLayer($name, ${model.id}, fake=${model.fake})"
}

/** Layer 2 on demand: [acquire] loads it (or says why not, null), [release] after the unit (the layers are not resident together). */
interface Layer2Source {
    fun acquire(): StudentLayer?
    fun release()
    val status: LayerStatus
}

/**
 * FWD-1, the layer-1 -> layer-2 forward rule (provisional; to be confirmed on the dev set):
 *   score = max( max over the predicted claims of p4 (the calibrated F6a probability mass on options of level >= 4, the same
 *                probabilities the F6a threshold rule reads), 1 - P(F5 = none) (a scam signal) );
 *   forward = layer 1's verdict is not quiet (nudge / needs_trace / scam_warning / scam_verify: layer 2 confirms every reminder)
 *             OR score >= tau.
 * tau = the layer-1 manifest's app.forward.tau, calibrated on POOL05 dev so that the forwarded share is app.forward.share_target
 * (15%; 30% only after the phone measurement); [PROVISIONAL_TAU] until then.
 * When layer 2 runs, ITS verdict (decode + law) replaces layer 1's; when it cannot run (low-memory mode, no model, load failure,
 * memory short at that moment), layer 1's verdict stands. Order inside each layer: F6a thresholds, then the doubt rule
 * (decideUnsure), as MultiClaimDecoder does.
 */
class ForwardRule(val tau: Double = PROVISIONAL_TAU) {
    fun score(j: MultiClaimDecoder.Judged, decoder: MultiClaimDecoder): Double {
        var s = 0.0
        for (c in j.decoded.claims) {
            val r = c.readings.firstOrNull { it.fact == "F6a" } ?: continue
            val h = decoder.spec.claimHeads.first { it.fact == "F6a" }
            var p4 = 0.0
            for (i in r.probs.indices) if (decoder.levelOfImpact(h.classes[i]) >= 4) p4 += r.probs[i]
            s = maxOf(s, p4)
        }
        j.decoded.postReadings.firstOrNull { it.fact == "F5" }?.let { r ->
            val h = decoder.spec.postHeads.first { it.fact == "F5" }
            val none = h.classes.indexOf("none")
            if (none >= 0) s = maxOf(s, 1.0 - r.probs[none])
        }
        return s
    }

    fun wants(j: MultiClaimDecoder.Judged, decoder: MultiClaimDecoder): Boolean =
        j.verdict in NOT_QUIET || score(j, decoder) >= tau

    companion object {
        const val PROVISIONAL_TAU = 0.5
        val NOT_QUIET = setOf("nudge", "needs_trace", "scam_warning", "scam_verify")
        fun of(m: StudentManifest2?): ForwardRule = ForwardRule(m?.app?.forward?.tau ?: PROVISIONAL_TAU)
    }
}

/**
 * Layer 2 loaded per unit and released after it ([keepAliveMs] 0, the default: load on demand, release after use), behind the memory rule:
 * the device mode ([LayerPolicy.deviceStatus], once) and the per-load check ([LayerPolicy.mayLoadNow]). [loader] builds the layer
 * (ORT session on the model file); it may throw (counted, layer 1 stands, the next unit tries again).
 */
class OnDemandLayer2(
    private val policy: LayerPolicy,
    private val memory: DeviceMemoryProbe,
    private val peakBytes: Long,
    private val loader: () -> StudentLayer,
    private val stats: ModelRunStats? = null,
    private val keepAliveMs: Long = 0,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nanoClock: () -> Long = System::nanoTime,
) : Layer2Source, AutoCloseable {
    private val device: LayerStatus = policy.deviceStatus(memory.read(), layer2Installed = true)
    @Volatile private var lastFailure: LayerReason? = null
    private var current: StudentLayer? = null
    private var lastUse = 0L

    override val status: LayerStatus
        get() = if (device.mode == LayerMode.TWO_LAYERS && lastFailure != null) device.copy(reason = lastFailure!!) else device

    @Synchronized
    override fun acquire(): StudentLayer? {
        if (device.mode != LayerMode.TWO_LAYERS) { stats?.add(ModelRunStats.K.L2_MODE_OFF); return null }
        current?.let { return it }
        if (!policy.mayLoadNow(memory.read(), peakBytes)) { stats?.add(ModelRunStats.K.L2_SKIPPED_MEMORY); return null }
        stats?.sampleMemory(ModelRunStats.K.RSS_BEFORE_L2_LOAD_MAX_BYTES)
        val t0 = nanoClock()
        val l = try { loader() } catch (e: RuntimeException) { null } catch (e: OutOfMemoryError) { null }
        stats?.time(ModelRunStats.K.L2_LOAD_NS, nanoClock() - t0, ModelRunStats.K.L2_LOAD_NS_MAX)
        if (l == null) { lastFailure = LayerReason.LAYER2_LOAD_FAILED; stats?.add(ModelRunStats.K.L2_LOAD_FAILED); return null }
        lastFailure = null
        stats?.add(ModelRunStats.K.L2_LOADS); stats?.sampleMemory(ModelRunStats.K.RSS_AFTER_L2_LOAD_MAX_BYTES)
        current = l
        return l
    }

    @Synchronized
    override fun release() {
        if (current == null) return
        if (keepAliveMs <= 0) unload() else lastUse = clock()
    }

    /** Unloads a kept-alive layer 2 after [keepAliveMs] without use (the host calls it, e.g. from its idle timer). */
    @Synchronized
    fun trim() { if (current != null && clock() - lastUse >= keepAliveMs) unload() }

    @Synchronized
    override fun close() = unload()

    private fun unload() {
        val l = current ?: return
        current = null
        (l.model as? AutoCloseable)?.close()
        stats?.add(ModelRunStats.K.L2_RELEASES)
    }

    val loaded: Boolean @Synchronized get() = current != null
}

/** No layer 2 at all (no model installed): layer 1 only, status says why. */
class NoLayer2(policy: LayerPolicy = LayerPolicy(), memory: DeviceMemory? = null) : Layer2Source {
    override val status: LayerStatus = policy.deviceStatus(memory, layer2Installed = false)
    override fun acquire(): StudentLayer? = null
    override fun release() {}
}
