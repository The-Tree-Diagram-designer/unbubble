package com.cognitivefirewall.android.debug.ocr

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.platform.capture.BitmapFrame
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Shell-only (DUMP permission) probe of the app's ONE on-device OCR engine (AppGraph.ocr), debug builds only:
 *   am broadcast -n app.unbubble/com.cognitivefirewall.android.debug.ocr.OcrProbeReceiver -a app.unbubble.debug.OCR_PROBE --es cmd probe --es file probe.png
 *   ... --es cmd status | --es cmd unload
 * `probe` decodes files/ocr-probe/<file> (a FIXTURE the developer copied in with run-as; never user content) and runs it
 * through the same port as a manual image or a recording frame (BitmapFrame -> SharedOcr.recognize), on a background thread.
 * The recognized fixture text goes to files/ocr-probe/result.json (app-private); logcat and the broadcast result carry numbers
 * only. `unload` frees the models (the next probe loads them again); `status` reports availability and whether they are loaded.
 */
class OcrProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BuildConfig.APPLICATION_ID + ".debug.OCR_PROBE") return
        val ocr = (context.applicationContext as CfApplication).graph.ocr
        val dir = File(context.filesDir, "ocr-probe")
        when (intent.getStringExtra("cmd")) {
            "status" -> resultData = "ocr_probe available=${ocr.available} loaded=${ocr.loaded}"
            "unload" -> { ocr.unload(); resultData = "ocr_probe unloaded loaded=${ocr.loaded}" }
            "probe" -> {
                val name = intent.getStringExtra("file")?.takeIf { NAME.matches(it) } ?: run { resultData = "ocr_probe invalid file"; return }
                thread(name = "cf-ocr-probe") {
                    val summary = try { probe(ocr, File(dir, name), dir) } catch (e: Exception) { "failed ${e.javaClass.simpleName}" }
                    Log.i(TAG, "OCR_PROBE $summary")
                }
                resultData = "ocr_probe started"
            }
            else -> resultData = "ocr_probe: cmd probe|status|unload"
        }
    }

    private fun probe(ocr: com.cognitivefirewall.android.platform.ocr.SharedOcr, file: File, dir: File): String {
        val bitmap = BitmapFactory.decodeFile(file.path) ?: return "unreadable"
        val frame = BitmapFrame("ocr-probe", bitmap)
        val loadedBefore = ocr.loaded
        val t0 = SystemClock.elapsedRealtime()
        val result = try { runBlocking { ocr.recognize(frame) } } finally { frame.release() }
        val ms = SystemClock.elapsedRealtime() - t0
        val lines = result?.text?.lines()?.count { it.isNotBlank() } ?: -1
        val json = buildJsonObject {
            put("engine", "PP-OCRv6_tiny"); put("available", ocr.available); put("loaded_before", loadedBefore); put("loaded_after", ocr.loaded)
            put("ok", result != null); put("ms", ms); put("rows", lines); put("chars", result?.text?.length ?: -1)
            put("quality", result?.quality ?: -1.0); put("text", result?.text)
        }
        File(dir, "result.json").writeText(json.toString())
        return "ok=${result != null} ms=$ms rows=$lines chars=${result?.text?.length ?: -1} quality=${"%.3f".format(result?.quality ?: -1.0)} loadedBefore=$loadedBefore"
    }

    private companion object {
        const val TAG = "CfOcrProbe"
        val NAME = Regex("[A-Za-z0-9._-]{1,64}")
    }
}
