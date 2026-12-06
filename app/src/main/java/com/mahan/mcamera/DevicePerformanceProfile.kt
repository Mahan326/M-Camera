package com.mahan.mcamera

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlin.math.min

/**
 * Conservative, runtime device profiling. It never assumes the POCO C71's
 * memory or CPU limits and keeps processing tile sizes bounded on low-RAM phones.
 */
data class DevicePerformanceProfile(
    val tier: String,
    val tileCore: Int,
    val overlap: Int,
    val lumaDenoise: Float,
    val chromaDenoise: Float,
    val sharpenRadius: Double,
    val detailAmount: Double
) {
    companion object {
        fun detect(context: Context): DevicePerformanceProfile {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            val totalRamGb = memory.totalMem / (1024.0 * 1024.0 * 1024.0)
            val appHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val constrained = manager.isLowRamDevice || totalRamGb < 3.5 || appHeapMb < 192L

            return when {
                constrained || totalRamGb < 5.5 || appHeapMb < 256L ->
                    DevicePerformanceProfile("ECO", 320, 64, 2.8f, 2.4f, 0.95, 1.10)
                totalRamGb < 8.5 || appHeapMb < 384L || cores <= 4 ->
                    DevicePerformanceProfile("BALANCED", 512, 80, 3.6f, 3.2f, 1.05, 1.14)
                else ->
                    DevicePerformanceProfile("HIGH", 640, 112, 4.5f, 4.0f, 1.15, 1.18)
            }.let { profile ->
                // Keep the selected profile conservative when Android reports little free RAM.
                if (memory.availMem < 700L * 1024L * 1024L && profile.tier != "ECO") {
                    profile.copy(
                        tier = "ECO",
                        tileCore = min(profile.tileCore, 320),
                        overlap = 64,
                        lumaDenoise = 2.8f,
                        chromaDenoise = 2.4f,
                        sharpenRadius = 0.95,
                        detailAmount = 1.10
                    )
                } else profile
            }
        }
    }
}
