package com.cognitivefirewall.android.freetier.runtime

/**
 * What the platform reports about memory (platform/ondevice/AndroidDeviceMemory.kt reads ActivityManager): MemoryInfo.totalMem /
 * availMem / threshold / lowMemory, isLowRamDevice, getMemoryClass (MB). Numbers only.
 */
data class DeviceMemory(
    val totalBytes: Long,
    val availBytes: Long,
    val thresholdBytes: Long,
    val lowMemory: Boolean,
    val lowRamDevice: Boolean,
    val memoryClassMb: Int,
)

fun interface DeviceMemoryProbe {
    /** null when it cannot be read. */
    fun read(): DeviceMemory?
}

enum class LayerMode { TWO_LAYERS, LAYER1_ONLY }

/** Why the phone runs what it runs (for the settings screen; the copy is the UI's, these are keys). */
enum class LayerReason {
    /** Both layers available. */
    OK,
    /** ActivityManager.isLowRamDevice(): the OS itself says the phone is low on RAM. */
    LOW_RAM_DEVICE,
    /** totalMem below [LayerPolicy.minTotalBytes] (the 4 GB class and below). */
    TOTAL_MEMORY_BELOW,
    /** No layer-2 model / manifest installed (or it failed its checks). */
    NO_LAYER2,
    /** Layer 2 failed to load (the session could not be created); the next item tries again. */
    LAYER2_LOAD_FAILED,
    /** Memory could not be read: layer 1 only (safe side). */
    MEMORY_UNKNOWN,
    /**
     * The lite edition (AppEdition.LITE): layer 1 only by design, on every phone. Not a problem and not a memory
     * reason: the UI shows no warning and no memory message for it.
     */
    LITE_EDITION,
}

/**
 * The device's layer mode (phones that cannot hold both layers run layer 1 only, automatically, and the settings screen
 * says so) and the per-item check before layer 2 is loaded. [mode] / [reason] / [totalBytes] / [minTotalBytes] are what the UI
 * shows; [skippedNow] counts items whose layer 2 was skipped because free memory was short at that moment (the mode stays).
 */
data class LayerStatus(val mode: LayerMode, val reason: LayerReason, val totalBytes: Long?, val minTotalBytes: Long, val memoryClassMb: Int?)

/**
 * The low-memory rule, decided before any phone measurement and to be re-checked on the Pixel 8a:
 *
 * STATIC (once per process): layer 2 only when NOT ActivityManager.isLowRamDevice() AND MemoryInfo.totalMem >= [minTotalBytes]
 * = 4.5 GiB. Basis: the layer-2 int8 model is ~0.6 GB (the A3 BidirLM-0.6B int8 kit: 597 MB on disk) and its peak resident memory
 * on the desktop CPU was 1.34 GB above the bare process at 1,250 tokens (kit.json peak_ram_mb.int8; activations grow with the
 * input, 2,048 tokens is the cap), on top of layer 1 (~0.15-0.3 GB) and the app (~0.2 GB): ~2 GB at the peak. totalMem is what the
 * kernel manages after firmware carve-outs: 4 GB phones report at most ~3.9 GB (4 GiB = 4.29e9 bytes before carve-outs), 6 GB
 * phones ~5.3-5.9 GB, 8 GB phones (Pixel 8a) ~7.4-7.7 GB; 4.5 GiB (4.83e9 bytes) sits between the 4 GB and 6 GB classes, so a 4 GB
 * phone (where ~2 GB at the peak would push the low-memory killer onto our own service) runs layer 1 only.
 * getMemoryClass() is recorded but does not gate: it is the Java heap limit, and ORT allocates natively.
 *
 * DYNAMIC (before every layer-2 load): skip layer 2 for this item (layer 1's verdict stands, counted) when MemoryInfo.lowMemory, or
 * availMem - the layer-2 peak estimate < MemoryInfo.threshold + [marginBytes] (loading would push the system into its low-memory
 * state, where it starts killing processes). Peak estimate = the manifest's app.peak_bytes_estimate, else 2.5 x the model bytes
 * (1.34 GB / 0.597 GB = 2.25 measured, rounded up for 2,048 tokens).
 * Not known yet: the Android 17 per-app memory cap is not readable here; the Pixel 8a run must confirm the numbers.
 */
class LayerPolicy(
    val minTotalBytes: Long = MIN_TOTAL_BYTES,
    val marginBytes: Long = MARGIN_BYTES,
    /** The lite edition (AppEdition.LITE): layer 1 only whatever the phone, reason [LayerReason.LITE_EDITION]. */
    val liteEdition: Boolean = false,
) {
    fun deviceStatus(mem: DeviceMemory?, layer2Installed: Boolean): LayerStatus {
        fun s(mode: LayerMode, r: LayerReason) = LayerStatus(mode, r, mem?.totalBytes, minTotalBytes, mem?.memoryClassMb)
        return when {
            // The edition first: in the lite edition layer 2 is absent by design, so no memory or "not installed" reason applies.
            liteEdition -> s(LayerMode.LAYER1_ONLY, LayerReason.LITE_EDITION)
            // Memory reasons first: on a low-memory phone layer 2 is never copied out of the APK, so "not installed" would hide the
            // real reason.
            mem != null && mem.lowRamDevice -> s(LayerMode.LAYER1_ONLY, LayerReason.LOW_RAM_DEVICE)
            mem != null && mem.totalBytes < minTotalBytes -> s(LayerMode.LAYER1_ONLY, LayerReason.TOTAL_MEMORY_BELOW)
            !layer2Installed -> s(LayerMode.LAYER1_ONLY, LayerReason.NO_LAYER2)
            mem == null -> s(LayerMode.LAYER1_ONLY, LayerReason.MEMORY_UNKNOWN)
            else -> s(LayerMode.TWO_LAYERS, LayerReason.OK)
        }
    }

    /** May layer 2 (peak [peakBytes]) be loaded right now? */
    fun mayLoadNow(mem: DeviceMemory?, peakBytes: Long): Boolean =
        mem != null && !mem.lowMemory && mem.availBytes - peakBytes >= mem.thresholdBytes + marginBytes

    companion object {
        const val MIN_TOTAL_BYTES: Long = 4_831_838_208L // 4.5 GiB
        const val MARGIN_BYTES: Long = 256L shl 20
        /** Peak resident estimate of a layer-2 model of [modelBytes] when the manifest gives none. */
        fun defaultPeak(modelBytes: Long): Long = modelBytes * 5 / 2
    }
}
