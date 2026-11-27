package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
/*
 * DEBUG-ONLY subtitle-OCR experimental arm: adb commands, configuration and the JSON-lines encoder. Pure, JVM-tested.
 *
 *   adb -s <emulator> shell am broadcast -a app.unbubble.debug.SUBTITLE_ARM -p app.unbubble --es cmd start \
 *       --es arm N|A|0|D --es run <id> [--ei interval_ms 1000|2000] [--es engine <Engine.wire>]
 *       [--es detect node|heuristic]   (arm D = detection cues only, no OCR)
 *       [--ei timescale 1..10]   (slow-motion comparison: the testbed must play with the same --ei slow factor)
 *   … --es cmd mark --es id <screen> --es phase start|end
 *   … --es cmd stop          (finishes lines and segments, writes the last metrics)
 *   … --es cmd wipe          (deletes the log directory; only while stopped)
 *   … --es cmd bench [--es engine <Engine.wire>] [--ei repeats 3]   (ms + CPU deltas, synthetic bitmaps; while stopped)
 * The receiver is registered with the DUMP permission: only the adb shell (or the system) can send these.
 */

/**
 * Default: every arm that recognizes OCRs the WHOLE video
 * area and keeps every line (TextLineTracker); none learns a subtitle region. Explicit *-rec engine experiments only
 * recognize fixed bottom-40% line strips to compare the no-detector cost; they must meet the same recall floor.
 */
enum class Arm(val wire: String, val ocr: Boolean, val skipUnchanged: Boolean) {
    /** No screenshots, no OCR: CPU and memory baseline of the same screens. */
    BASELINE("0", ocr = false, skipUnchanged = false),

    /** DEFAULT: whole video area, OCR only when a cheap downscaled frame diff of the video area shows a change. */
    N("N", ocr = true, skipUnchanged = true),

    /** Whole video area OCR on every tick (no frame-diff skip): the cost reference. */
    A("A", ocr = true, skipUnchanged = false),

    /** No OCR: logs the video-detection cues and verdict every tick (one cheap thumbnail screenshot per tick). */
    DETECT("D", ocr = false, skipUnchanged = false),
    ;

    companion object {
        fun of(wire: String?): Arm? = entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) }
    }
}

enum class Detect(val wire: String) {
    NODE("node"),
    HEURISTIC("heuristic"),
}


data class ArmConfig(
    val run: String,
    val arm: Arm,
    val intervalMs: Long,
    val engine: Engine = Engine.V6_TINY,
    val packageName: String,
    /**
     * Slow-motion factor for the emulator (1 = real time): the testbed stretches its timeline by the same factor
     * (`--ei slow S`), and every arm timing (interval, tracker / segment time constants) is
     * multiplied by it, so a slow OCR engine is compared as if it were S times faster. Wall-clock costs per minute must
     * then be read per VIDEO minute (= S real minutes).
     */
    val timeScale: Int = 1,
    /** When no video node is in the tree: NODE = no video; HEURISTIC = VideoHeuristic decides (cheap screenshots). */
    val detect: Detect = Detect.NODE,
) {
    val tickMs: Long get() = intervalMs * timeScale
}

sealed interface ArmCommand {
    data class Start(val config: ArmConfig) : ArmCommand

    data class Mark(val id: String, val start: Boolean) : ArmCommand

    /** Resume guarded warm-up capture for a new screen, without starting its scoring window. */
    data class Warmup(val id: String) : ArmCommand

    data object Stop : ArmCommand

    data object Wipe : ArmCommand

    data object Status : ArmCommand

    /** Selected engine cost by image size on SYNTHETIC bitmaps (no screen is read); only while no run is active. */
    data class Bench(val engine: Engine, val repeats: Int) : ArmCommand

    data class Invalid(val why: String) : ArmCommand

    companion object {
        private val ID = Regex("[A-Za-z0-9_.-]{1,40}")
        val INTERVALS: Set<Long> = setOf(1_000L, 2_000L)

        /**
         * [extras] = the broadcast's string / int extras. [allowedPackages] = the packages the arm may ever read: the
         * testbed only (testbed content only); widening it needs a code change.
         */
        fun parse(extras: Map<String, Any?>, allowedPackages: Set<String>): ArmCommand {
            fun str(k: String): String? = extras[k] as? String

            fun long(k: String): Long? = when (val v = extras[k]) {
                is Int -> v.toLong()
                is Long -> v
                is String -> v.toLongOrNull()
                else -> null
            }
            return when (str("cmd")) {
                "start" -> {
                    val arm = Arm.of(str("arm")) ?: return Invalid("arm")
                    val run = str("run")?.takeIf { ID.matches(it) } ?: return Invalid("run")
                    val interval = long("interval_ms") ?: 1_000L
                    if (interval !in INTERVALS) return Invalid("interval_ms")
                    val engine = if (str("engine") == null) Engine.V6_TINY else Engine.of(str("engine")) ?: return Invalid("engine")
                    val pkg = str("pkg") ?: allowedPackages.singleOrNull() ?: return Invalid("pkg")
                    if (pkg !in allowedPackages) return Invalid("pkg")
                    val scale = long("timescale") ?: 1L
                    if (scale !in 1L..10L) return Invalid("timescale")
                    val detect = when (str("detect")) {
                        null, "node" -> Detect.NODE
                        "heuristic" -> Detect.HEURISTIC
                        else -> return Invalid("detect")
                    }
                    Start(ArmConfig(run, arm, interval, engine = engine, packageName = pkg, timeScale = scale.toInt(), detect = detect))
                }
                "warmup" -> {
                    val id = str("id")?.takeIf { ID.matches(it) } ?: return Invalid("id")
                    Warmup(id)
                }
                "mark" -> {
                    val id = str("id")?.takeIf { ID.matches(it) } ?: return Invalid("id")
                    when (str("phase")) {
                        "start" -> Mark(id, true)
                        "end" -> Mark(id, false)
                        else -> Invalid("phase")
                    }
                }
                "stop" -> Stop
                "wipe" -> Wipe
                "status" -> Status
                "bench" -> {
                    val engine = if (str("engine") == null) Engine.V6_TINY else Engine.of(str("engine")) ?: return Invalid("engine")
                    Bench(engine, (long("repeats") ?: 3L).coerceIn(1, 10).toInt())
                }
                else -> Invalid("cmd")
            }
        }
    }
}

/** Minimal JSON-lines encoder (org.json is a stub in JVM tests). Strings are escaped per RFC 8259. */
class Jsonl {
    private val sb = StringBuilder("{")
    private var first = true

    private fun key(k: String) {
        if (!first) sb.append(',')
        first = false
        quote(k)
        sb.append(':')
    }

    fun put(k: String, v: String?): Jsonl = apply {
        key(k)
        if (v == null) sb.append("null") else quote(v)
    }

    fun put(k: String, v: Long): Jsonl = apply {
        key(k)
        sb.append(v)
    }

    fun put(k: String, v: Int): Jsonl = put(k, v.toLong())

    fun put(k: String, v: Double): Jsonl = apply {
        key(k)
        sb.append(if (v.isFinite()) String.format(java.util.Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.') else "null")
    }

    fun put(k: String, v: Boolean): Jsonl = apply {
        key(k)
        sb.append(v)
    }

    fun putStrings(k: String, v: List<String>): Jsonl = apply {
        key(k)
        sb.append('[')
        v.forEachIndexed { i, s ->
            if (i > 0) sb.append(',')
            quote(s)
        }
        sb.append(']')
    }

    fun putInts(k: String, v: IntArray): Jsonl = apply {
        key(k)
        sb.append(v.joinToString(",", "[", "]"))
    }

    fun putRaw(k: String, json: String): Jsonl = apply {
        key(k)
        sb.append(json)
    }

    fun build(): String = sb.toString() + "}"

    private fun quote(s: String) {
        sb.append('"')
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code < 0x20 || ch == ' ' || ch == ' ' -> sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        sb.append('"')
    }

    companion object {
        fun rect(r: com.cognitivefirewall.android.platform.capture.IntRect?): String =
            if (r == null) "null" else "[${r.left},${r.top},${r.right},${r.bottom}]"
    }
}
