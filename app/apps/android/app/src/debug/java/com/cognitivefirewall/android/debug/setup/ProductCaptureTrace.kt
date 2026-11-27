package com.cognitivefirewall.android.debug.setup

import android.content.Context
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

object ProductCaptureTrace {
    private var file: File? = null
    private var screen = ""
    private var cpuStart = 0L
    private var shots = 0L
    private var ocr = 0L
    private var skips = 0L
    @Synchronized fun start(context: Context, run: String) {
        require(Regex("[A-Za-z0-9_-]{1,40}").matches(run))
        file = File(context.noBackupFilesDir, "subtitle-product-$run.jsonl")
        check(!file!!.exists()) { "export previous evidence first" }
        cpuStart = Process.getElapsedCpuTime(); shots = 0; ocr = 0; skips = 0
        write(mapOf("r" to "run", "t" to now(), "run" to run, "arm" to "N", "engine" to "v6-tiny", "interval" to 1000,
            "timescale" to 1, "method" to "product", "recognitionOnly" to false))
    }
    @Synchronized fun mark(id: String, phase: String) {
        require(Regex("V[1-6]").matches(id) && phase in setOf("start", "end"))
        screen = id
        write(mapOf("r" to "metrics", "t" to now(), "procCpuMs" to Process.getElapsedCpuTime() - cpuStart,
            "shots" to shots, "ocr" to ocr, "changeSkips" to skips))
        write(mapOf("r" to "mark", "t" to now(), "id" to id, "phase" to phase))
    }
    @Synchronized fun stop() { write(mapOf("r" to "stop", "t" to now())); file = null }
    @Synchronized fun record(app: String, record: Map<String, Any?>) {
        if (file == null || app != SubtitleTestSettings.TESTBED) return
        when (record["r"]) {
            "frame" -> shots++
            "pass" -> if (record["ocr"] == true) ocr++ else skips++
        }
        runCatching { write(record + ("screen" to screen)) }
    }
    private fun write(record: Map<String, Any?>) { file?.appendText(JSONObject(record).toString() + "\n", Charsets.UTF_8) }
    private fun now() = SystemClock.elapsedRealtime()
}
