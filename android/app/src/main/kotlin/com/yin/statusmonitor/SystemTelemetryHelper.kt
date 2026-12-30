package com.yin.statusmonitor

import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import android.os.SystemClock
import java.io.File
import java.util.TreeMap
import kotlin.math.max

object SystemTelemetryHelper {

    fun getCoreCount(): Int {
        val cpuDir = File("/sys/devices/system/cpu/")
        val cpuFiles = cpuDir.listFiles { file -> file.name.matches("cpu\\d+".toRegex()) }
        return if (cpuFiles != null && cpuFiles.isNotEmpty()) {
            cpuFiles.size
        } else {
            max(1, Runtime.getRuntime().availableProcessors())
        }
    }

    fun readFirstLine(path: String): String {
        return try {
            File(path).bufferedReader().use { it.readLine()?.trim() ?: "" }
        } catch (_: Exception) {
            ""
        }
    }

    fun isCoreOnline(cpuIndex: Int): Boolean {
        val onlineFile = File("/sys/devices/system/cpu/cpu$cpuIndex/online")
        if (!onlineFile.exists()) return true // cpu0 typically has no online file
        return try {
            onlineFile.bufferedReader().use { it.readLine()?.trim() } != "0"
        } catch (_: Exception) {
            true
        }
    }

    // Returns Pair(usedGb, totalGb)
    fun getMemoryUsageGb(context: Context): Pair<Double, Double> {
        return try {
            val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager.getMemoryInfo(memInfo)
            val bytesPerGb = 1024.0 * 1024.0 * 1024.0
            val totalGb = memInfo.totalMem.toDouble() / bytesPerGb
            val usedGb = (memInfo.totalMem - memInfo.availMem).coerceAtLeast(0L).toDouble() / bytesPerGb
            Pair(usedGb, totalGb)
        } catch (_: Exception) {
            Pair(0.0, 8.0)
        }
    }

    // Returns [totalMb, availMb]
    fun getMemoryInfoMb(context: Context): List<Int> {
        return try {
            val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager.getMemoryInfo(memInfo)
            val totalMb = (memInfo.totalMem / (1024L * 1024L)).toInt()
            val availMb = (memInfo.availMem / (1024L * 1024L)).toInt()
            listOf(totalMb, availMb)
        } catch (_: Exception) {
            listOf(0, 0)
        }
    }
}

class NetworkTelemetrySampler(private val emaAlpha: Double = 0.40) {

    private var prevRxBytes = -1L
    private var prevTxBytes = -1L
    private var prevTimestampMs = -1L
    private var prevSmoothedDown = 0.0
    private var prevSmoothedUp = 0.0

    @Synchronized
    fun reset() {
        prevRxBytes = -1L
        prevTxBytes = -1L
        prevTimestampMs = -1L
        prevSmoothedDown = 0.0
        prevSmoothedUp = 0.0
    }

    @Synchronized
    fun sample(): Pair<Double, Double> {
        val curRx = TrafficStats.getTotalRxBytes()
        val curTx = TrafficStats.getTotalTxBytes()
        if (curRx < 0L || curTx < 0L) {
            return Pair(0.0, 0.0)
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (prevRxBytes < 0L || prevTxBytes < 0L || prevTimestampMs < 0L) {
            prevRxBytes = curRx
            prevTxBytes = curTx
            prevTimestampMs = nowMs
            return Pair(0.0, 0.0)
        }

        val deltaSec = (nowMs - prevTimestampMs) / 1000.0
        if (deltaSec <= 0.1) {
            return Pair(prevSmoothedDown, prevSmoothedUp)
        }

        if (curRx < prevRxBytes || curTx < prevTxBytes) {
            prevRxBytes = curRx
            prevTxBytes = curTx
            prevTimestampMs = nowMs
            return Pair(prevSmoothedDown, prevSmoothedUp)
        }

        val deltaRx = curRx - prevRxBytes
        val deltaTx = curTx - prevTxBytes

        prevRxBytes = curRx
        prevTxBytes = curTx
        prevTimestampMs = nowMs

        val instantDown = deltaRx.toDouble() / deltaSec
        val instantUp = deltaTx.toDouble() / deltaSec

        prevSmoothedDown = if (prevSmoothedDown == 0.0) {
            instantDown
        } else {
            (emaAlpha * instantDown) + ((1.0 - emaAlpha) * prevSmoothedDown)
        }
        prevSmoothedUp = if (prevSmoothedUp == 0.0) {
            instantUp
        } else {
            (emaAlpha * instantUp) + ((1.0 - emaAlpha) * prevSmoothedUp)
        }

        return Pair(prevSmoothedDown, prevSmoothedUp)
    }
}

class CpuTelemetrySampler {

    private data class CoreSnapshot(
        val isOnline: Boolean,
        val idleMs: Long,
        val hasIdleSource: Boolean,
        val hasIdleData: Boolean,
        val freqTimeMap: TreeMap<Long, Long>,
        val hasFreqData: Boolean
    )

    private var coreCount = 0
    private var cachedMaxFreqs = LongArray(0)
    private var coreHasIdleSource = BooleanArray(0)

    private var prevIdleMs = LongArray(0)
    private var prevIdleElapsedMs = LongArray(0)

    private var prevFreqTimeMaps: Array<Map<Long, Long>?> = emptyArray()
    private var prevFreqElapsedMs = LongArray(0)

    private var lastCoreTimeUsage = DoubleArray(0)
    private var lastCoreFreqUsage = DoubleArray(0)

    private var lastTimeBasedAvg = 0.0
    private var lastFreqWeightedAvg = 0.0

    // /proc/stat fallback baselines
    private var prevTotalJiffies = -1L
    private var prevWorkJiffies = -1L

    @Synchronized
    fun reset() {
        prevIdleElapsedMs.fill(-1L)
        prevFreqElapsedMs.fill(-1L)
        prevFreqTimeMaps.fill(null)
        lastCoreTimeUsage.fill(0.0)
        lastCoreFreqUsage.fill(0.0)
        prevTotalJiffies = -1L
        prevWorkJiffies = -1L
    }

    private fun ensureCapacity(count: Int) {
        if (count == coreCount) return
        coreCount = count
        cachedMaxFreqs = LongArray(count) { 1L }
        coreHasIdleSource = BooleanArray(count)
        prevIdleMs = LongArray(count)
        prevIdleElapsedMs = LongArray(count) { -1L }
        prevFreqTimeMaps = arrayOfNulls(count)
        prevFreqElapsedMs = LongArray(count) { -1L }
        lastCoreTimeUsage = DoubleArray(count)
        lastCoreFreqUsage = DoubleArray(count)
    }

    @Synchronized
    fun sample(useFallbackOnInit: Boolean): Pair<Double, Double> {
        val count = SystemTelemetryHelper.getCoreCount()
        ensureCapacity(count)

        val nowMs = SystemClock.elapsedRealtime()
        var anyTimeComputed = false
        var anyFreqComputed = false
        var anyIdleCapable = false
        var anyFreqCapable = false
        var anyCoreOnline = false

        for (i in 0 until count) {
            if (cachedMaxFreqs[i] <= 1L) {
                val maxF = SystemTelemetryHelper
                    .readFirstLine("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                    .toLongOrNull() ?: 0L
                if (maxF > 1L) {
                    cachedMaxFreqs[i] = maxF
                }
            }

            val snap = readCoreSnapshot(i, cachedMaxFreqs[i])

            if (!snap.isOnline) {
                // Explicitly offline core: reset usage to 0 and clear baselines to avoid post-wake spikes
                lastCoreTimeUsage[i] = 0.0
                lastCoreFreqUsage[i] = 0.0
                prevIdleElapsedMs[i] = -1L
                prevFreqElapsedMs[i] = -1L
                prevFreqTimeMaps[i] = null
                continue
            }
            anyCoreOnline = true

            if (snap.hasIdleSource) {
                coreHasIdleSource[i] = true
                anyIdleCapable = true
            }

            // 1. Time-occupied calculation using monotonic wall-clock elapsed time as denominator
            var coreIdleDeltaMs = -1L
            var coreActiveMs = -1L
            var coreWallDeltaMs = -1L

            if (snap.hasIdleData) {
                val prevT = prevIdleElapsedMs[i]
                if (prevT >= 0L) {
                    val wallDeltaMs = nowMs - prevT
                    if (wallDeltaMs > 0L && snap.idleMs >= prevIdleMs[i]) {
                        val idleDeltaMs = (snap.idleMs - prevIdleMs[i]).coerceIn(0L, wallDeltaMs)
                        val activeMs = (wallDeltaMs - idleDeltaMs).coerceAtLeast(0L)
                        lastCoreTimeUsage[i] = ((activeMs.toDouble() * 100.0) / wallDeltaMs.toDouble())
                            .coerceIn(0.0, 100.0)
                        coreIdleDeltaMs = idleDeltaMs
                        coreActiveMs = activeMs
                        coreWallDeltaMs = wallDeltaMs
                        prevIdleMs[i] = snap.idleMs
                        prevIdleElapsedMs[i] = nowMs
                        anyTimeComputed = true
                    } else if (snap.idleMs < prevIdleMs[i]) {
                        // Counter wrapped or reset: re-anchor cleanly
                        prevIdleMs[i] = snap.idleMs
                        prevIdleElapsedMs[i] = nowMs
                    }
                } else {
                    prevIdleMs[i] = snap.idleMs
                    prevIdleElapsedMs[i] = nowMs
                }
            }

            // 2. Frequency-weighted (DVFS) calculation with bottom-up idle peeling
            if (snap.hasFreqData) {
                anyFreqCapable = true
                val maxFreq = cachedMaxFreqs[i]
                val prevT = prevFreqElapsedMs[i]
                val prevMap = prevFreqTimeMaps[i]

                if (prevT >= 0L && prevMap != null) {
                    // Keep idle and freq intervals aligned if this core has cpuidle but idle read failed this frame
                    val waitForIdle = coreHasIdleSource[i] && coreIdleDeltaMs < 0L
                    if (!waitForIdle) {
                        val freqWallDeltaMs = nowMs - prevT
                        if (freqWallDeltaMs > 0L) {
                            var counterReset = false
                            var freqTimeDeltaMs = 0L
                            val deltas = TreeMap<Long, Long>()

                            for ((freq, currMs) in snap.freqTimeMap) {
                                val prevMs = prevMap[freq] ?: 0L
                                if (currMs < prevMs) {
                                    counterReset = true
                                    break
                                }
                                val deltaMs = currMs - prevMs
                                if (deltaMs > 0L) {
                                    deltas[freq] = deltaMs
                                    freqTimeDeltaMs += deltaMs
                                }
                            }

                            if (counterReset) {
                                prevFreqTimeMaps[i] = snap.freqTimeMap
                                prevFreqElapsedMs[i] = nowMs
                            } else {
                                val frozenInDeepSleep = coreHasIdleSource[i] &&
                                    coreIdleDeltaMs == 0L &&
                                    isFrozenAtMinFreq(snap.freqTimeMap, deltas, freqTimeDeltaMs)

                                if (frozenInDeepSleep) {
                                    // cpuidle only settles on C-state exit; zero exit delta while stuck at
                                    // the effective lowest frequency indicates continuous deep sleep, not 100% load.
                                    lastCoreTimeUsage[i] = 0.0
                                    lastCoreFreqUsage[i] = 0.0
                                } else if (freqTimeDeltaMs <= 0L) {
                                    lastCoreFreqUsage[i] = 0.0
                                } else if (coreHasIdleSource[i] && coreIdleDeltaMs >= 0L && coreActiveMs >= 0L) {
                                    // Subtract idle time accounted in time_in_state from lowest frequency upward
                                    val denomMs = max(freqTimeDeltaMs, max(coreWallDeltaMs, freqWallDeltaMs))
                                    var remainingIdleMs = (freqTimeDeltaMs - coreActiveMs).coerceIn(0L, coreIdleDeltaMs)
                                    var weightedActiveWork = 0.0

                                    for ((freq, deltaMs) in deltas) {
                                        val idleAtFreq = minOf(deltaMs, remainingIdleMs)
                                        val activeAtFreq = deltaMs - idleAtFreq
                                        remainingIdleMs -= idleAtFreq
                                        if (activeAtFreq > 0L) {
                                            weightedActiveWork += freq.toDouble() * activeAtFreq.toDouble()
                                        }
                                    }

                                    val maxPossibleWork = maxFreq.toDouble() * coreActiveMs.toDouble()
                                    val clampedWork = weightedActiveWork.coerceIn(0.0, maxPossibleWork)
                                    lastCoreFreqUsage[i] = ((clampedWork * 100.0) / (maxFreq.toDouble() * denomMs.toDouble()))
                                        .coerceIn(0.0, 100.0)
                                } else {
                                    // Fallback when device exposes time_in_state without cpuidle
                                    val denomMs = max(freqTimeDeltaMs, freqWallDeltaMs)
                                    var weightedWork = 0.0
                                    for ((freq, deltaMs) in deltas) {
                                        weightedWork += freq.toDouble() * deltaMs.toDouble()
                                    }
                                    lastCoreFreqUsage[i] = ((weightedWork * 100.0) / (maxFreq.toDouble() * denomMs.toDouble()))
                                        .coerceIn(0.0, 100.0)
                                }

                                prevFreqTimeMaps[i] = snap.freqTimeMap
                                prevFreqElapsedMs[i] = nowMs
                                anyFreqComputed = true
                            }
                        }
                    }
                } else {
                    prevFreqTimeMaps[i] = snap.freqTimeMap
                    prevFreqElapsedMs[i] = nowMs
                }
            }
        }

        if (!anyCoreOnline) {
            anyTimeComputed = true
            anyFreqComputed = true
        }

        val timeResult = if (anyTimeComputed) {
            lastTimeBasedAvg = lastCoreTimeUsage.average().coerceIn(0.0, 100.0)
            lastTimeBasedAvg
        } else if (!anyIdleCapable || useFallbackOnInit) {
            val statFallback = calculateTimeBasedFromStat()
            if (statFallback >= 0.0) {
                lastTimeBasedAvg = statFallback
                statFallback
            } else if (useFallbackOnInit) {
                val freqFallback = calculateSysfsFreqRatio(count)
                (freqFallback * 1.35 + 4.0).coerceIn(0.0, 100.0)
            } else {
                lastTimeBasedAvg
            }
        } else {
            lastTimeBasedAvg
        }

        val freqResult = if (anyFreqComputed) {
            var weightedSum = 0.0
            var sumMaxFreq = 0.0
            for (i in 0 until count) {
                val maxF = cachedMaxFreqs[i]
                if (maxF > 1L) {
                    weightedSum += lastCoreFreqUsage[i] * maxF.toDouble()
                    sumMaxFreq += maxF.toDouble()
                }
            }
            lastFreqWeightedAvg = if (sumMaxFreq > 0.0) {
                (weightedSum / sumMaxFreq).coerceIn(0.0, 100.0)
            } else {
                lastCoreFreqUsage.average().coerceIn(0.0, 100.0)
            }
            lastFreqWeightedAvg
        } else if (!anyFreqCapable || useFallbackOnInit) {
            val freqFallback = calculateSysfsFreqRatio(count)
            lastFreqWeightedAvg = freqFallback
            freqFallback
        } else {
            lastFreqWeightedAvg
        }

        return Pair(timeResult, freqResult)
    }

    // Detects cores stuck in an unsettled C-state where cpuidle shows 0 exit delta
    // while time_in_state either stops advancing or accumulates at the effective lowest frequency.
    private fun isFrozenAtMinFreq(
        currFreqMap: TreeMap<Long, Long>,
        deltas: TreeMap<Long, Long>,
        freqTimeDeltaMs: Long
    ): Boolean {
        if (freqTimeDeltaMs <= 0L) return true
        val effectiveMinFreq = currFreqMap.entries.firstOrNull { it.value > 0L }?.key ?: return false
        var nonMinFreqMs = 0L
        for ((freq, deltaMs) in deltas) {
            if (freq > effectiveMinFreq) {
                nonMinFreqMs += deltaMs
            }
        }
        return (nonMinFreqMs.toDouble() / freqTimeDeltaMs.toDouble()) <= 0.05
    }

    private fun readCoreSnapshot(cpuIndex: Int, maxFreq: Long): CoreSnapshot {
        val online = SystemTelemetryHelper.isCoreOnline(cpuIndex)
        if (!online) {
            return CoreSnapshot(
                isOnline = false,
                idleMs = 0L,
                hasIdleSource = coreHasIdleSource.getOrNull(cpuIndex) ?: false,
                hasIdleData = false,
                freqTimeMap = TreeMap(),
                hasFreqData = false
            )
        }

        val root = "/sys/devices/system/cpu/cpu$cpuIndex"

        // Guard 1: If any cpuidle state fails to read or parse, invalidate the whole idle snapshot for this frame
        var totalIdleUs = 0L
        var idleStatesRead = 0
        var idleReadFailed = false
        var hasIdleSource = File("$root/cpuidle").exists()
        var stateIdx = 0
        while (true) {
            val file = File("$root/cpuidle/state$stateIdx/time")
            if (!file.exists()) break
            hasIdleSource = true
            val valUs = try {
                file.readText().trim().toLongOrNull()
            } catch (_: Exception) {
                null
            }
            if (valUs == null || valUs < 0L) {
                idleReadFailed = true
                break
            }
            totalIdleUs += valUs
            idleStatesRead++
            stateIdx++
        }
        val hasIdleData = !idleReadFailed && idleStatesRead > 0

        // Guard 2: Do not parse/normalize time_in_state while maxFreq is still the placeholder (<= 1L)
        val freqMap = TreeMap<Long, Long>()
        var freqReadFailed = false
        if (maxFreq > 1L) {
            try {
                val allTimeFile = File("$root/cpufreq/stats/time_in_state")
                if (allTimeFile.exists() && allTimeFile.canRead()) {
                    allTimeFile.useLines { lines ->
                        lines.forEach { line ->
                            val trimmed = line.trim()
                            if (trimmed.isNotEmpty()) {
                                val parts = trimmed.split(Regex("\\s+"))
                                if (parts.size >= 2) {
                                    val freq = parts[0].toLongOrNull()
                                    val ticks = parts[1].toLongOrNull()
                                    if (freq != null && freq > 0L && ticks != null && ticks >= 0L) {
                                        freqMap[freq] = ticks * 10L
                                    } else {
                                        freqReadFailed = true
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                freqReadFailed = true
            }
        }
        val hasFreqData = maxFreq > 1L && !freqReadFailed && freqMap.isNotEmpty()

        return CoreSnapshot(
            isOnline = true,
            idleMs = totalIdleUs / 1000L,
            hasIdleSource = hasIdleSource,
            hasIdleData = hasIdleData,
            freqTimeMap = freqMap,
            hasFreqData = hasFreqData
        )
    }

    private fun calculateSysfsFreqRatio(count: Int): Double {
        var totalCurFreq = 0.0
        var totalMaxFreq = 0.0

        for (i in 0 until count) {
            if (!SystemTelemetryHelper.isCoreOnline(i)) continue
            val root = "/sys/devices/system/cpu/cpu$i/cpufreq"
            val curFreq = SystemTelemetryHelper.readFirstLine("$root/scaling_cur_freq").toDoubleOrNull()
                ?: SystemTelemetryHelper.readFirstLine("$root/cpuinfo_cur_freq").toDoubleOrNull()
                ?: 0.0
            val maxFreq = SystemTelemetryHelper.readFirstLine("$root/cpuinfo_max_freq").toDoubleOrNull()
                ?: cachedMaxFreqs.getOrNull(i)?.takeIf { it > 1L }?.toDouble()
                ?: 0.0

            if (maxFreq > 0.0) {
                totalCurFreq += curFreq
                totalMaxFreq += maxFreq
            }
        }

        return if (totalMaxFreq > 0.0) {
            ((totalCurFreq / totalMaxFreq) * 100.0).coerceIn(0.0, 100.0)
        } else {
            24.0
        }
    }

    private fun calculateTimeBasedFromStat(): Double {
        return try {
            val statFile = File("/proc/stat")
            if (!statFile.canRead()) {
                return calculateLoadAvgUsage()
            }
            val line = statFile.bufferedReader().use { it.readLine() } ?: return calculateLoadAvgUsage()
            val tokens = line.trim().split("\\s+".toRegex())
            if (tokens.size < 5 || tokens[0] != "cpu") return calculateLoadAvgUsage()

            val user = tokens[1].toLong()
            val nice = tokens[2].toLong()
            val system = tokens[3].toLong()
            val idle = tokens[4].toLong()
            val iowait = if (tokens.size > 5) tokens[5].toLong() else 0L
            val irq = if (tokens.size > 6) tokens[6].toLong() else 0L
            val softirq = if (tokens.size > 7) tokens[7].toLong() else 0L
            val steal = if (tokens.size > 8) tokens[8].toLong() else 0L

            val work = user + nice + system + irq + softirq + steal
            val total = work + idle + iowait

            if (prevTotalJiffies < 0L || total < prevTotalJiffies || work < prevWorkJiffies) {
                prevTotalJiffies = total
                prevWorkJiffies = work
                return -1.0
            }

            val deltaTotal = total - prevTotalJiffies
            val deltaWork = work - prevWorkJiffies

            prevTotalJiffies = total
            prevWorkJiffies = work

            if (deltaTotal <= 0L) return -1.0
            ((deltaWork.toDouble() / deltaTotal.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        } catch (_: Exception) {
            calculateLoadAvgUsage()
        }
    }

    private fun calculateLoadAvgUsage(): Double {
        return try {
            val loadAvgFile = File("/proc/loadavg")
            if (!loadAvgFile.canRead()) return -1.0
            val content = loadAvgFile.readText().trim()
            val parts = content.split("\\s+".toRegex())
            val oneMinLoad = parts[0].toDouble()
            val cores = max(1, Runtime.getRuntime().availableProcessors())
            ((oneMinLoad / cores) * 100.0).coerceIn(0.0, 100.0)
        } catch (_: Exception) {
            -1.0
        }
    }
}
