package com.cognitivefirewall.android.platform.ondevice

import android.app.ActivityManager
import android.content.Context
import com.cognitivefirewall.android.freetier.runtime.DeviceMemory
import com.cognitivefirewall.android.freetier.runtime.DeviceMemoryProbe
import com.cognitivefirewall.android.freetier.runtime.MemorySampler
import java.io.File

/**
 * ActivityManager's memory numbers for the layer rule (freetier/runtime/LayerPolicy): MemoryInfo totalMem / availMem /
 * threshold / lowMemory, isLowRamDevice(), getMemoryClass(). Read when the runtime is built and before each layer-2 load. Numbers
 * only; nothing leaves the phone.
 */
class AndroidDeviceMemory(context: Context) : DeviceMemoryProbe {
    private val am: ActivityManager? = context.applicationContext.getSystemService(ActivityManager::class.java)

    override fun read(): DeviceMemory? = try {
        val a = am ?: return null
        val mi = ActivityManager.MemoryInfo().also { a.getMemoryInfo(it) }
        DeviceMemory(mi.totalMem, mi.availMem, mi.threshold, mi.lowMemory, a.isLowRamDevice, a.memoryClass)
    } catch (e: RuntimeException) { null }
}

/**
 * This process's resident memory from /proc/self/status (VmRSS = now, VmHWM = high-water mark; kB in the file). Cheap (one small
 * file read); used by the model chain's stage counters (ModelRunStats) after each model run and around layer-2 loads.
 */
object ProcessMemory : MemorySampler {
    override fun residentBytes(): Long = field("VmRSS")
    override fun peakBytes(): Long = field("VmHWM")

    private fun field(name: String): Long = try {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()?.times(1024) ?: -1L
        }
    } catch (e: Exception) { -1L }
}
