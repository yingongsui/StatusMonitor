package com.yin.statusmonitor

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File

class MainActivity: FlutterActivity() {
    private val HARDWARE_CHANNEL = "com.example.app/hardware"
    private val SYSINFO_CHANNEL = "com.example.statusbarshow/sysinfo"
    private val REQUEST_CODE_BROWSER_ROLE = 2001

    private var pendingBrowserRoleResult: MethodChannel.Result? = null

    private val cpuSampler = CpuTelemetrySampler()
    private val netSampler = NetworkTelemetrySampler()
    private var wasUsingServiceCpu = false
    private var wasUsingServiceNet = false
    private val hardwareMaxFreqMhzCache = mutableMapOf<Int, Long>()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // Hardware details channel
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, HARDWARE_CHANNEL).setMethodCallHandler { call, result ->
            if (call.method == "getHardwareInfo") {
                result.success(getHardwareData())
            } else {
                result.notImplemented()
            }
        }

        // Real-time telemetry channel
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, SYSINFO_CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "getMemInfo" -> {
                    result.success(SystemTelemetryHelper.getMemoryInfoMb(this))
                }
                "getCpuUsage" -> {
                    val useService = MonitorForegroundService.isServiceActive &&
                        (MonitorForegroundService.latestCpuTime > 0.0 || MonitorForegroundService.latestCpuFreq > 0.0)
                    if (useService) {
                        wasUsingServiceCpu = true
                        result.success(
                            mapOf(
                                "timeBased" to MonitorForegroundService.latestCpuTime,
                                "freqWeighted" to MonitorForegroundService.latestCpuFreq
                            )
                        )
                    } else {
                        if (wasUsingServiceCpu) {
                            wasUsingServiceCpu = false
                            cpuSampler.reset()
                        }
                        val (timeBased, freqWeighted) = cpuSampler.sample(useFallbackOnInit = true)
                        result.success(
                            mapOf(
                                "timeBased" to timeBased,
                                "freqWeighted" to freqWeighted
                            )
                        )
                    }
                }
                "getNetworkSpeed" -> {
                    val useService = MonitorForegroundService.isServiceActive &&
                        (MonitorForegroundService.latestDownSpeed > 0.0 || MonitorForegroundService.latestUpSpeed > 0.0)
                    if (useService) {
                        wasUsingServiceNet = true
                        result.success(
                            mapOf(
                                "downSpeed" to MonitorForegroundService.latestDownSpeed,
                                "upSpeed" to MonitorForegroundService.latestUpSpeed
                            )
                        )
                    } else {
                        if (wasUsingServiceNet) {
                            wasUsingServiceNet = false
                            netSampler.reset()
                        }
                        val (downSpeed, upSpeed) = netSampler.sample()
                        result.success(
                            mapOf(
                                "downSpeed" to downSpeed,
                                "upSpeed" to upSpeed
                            )
                        )
                    }
                }
                "updateStatusBar" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    val mode = call.argument<String>("mode") ?: "usage"
                    val cpuMetric = call.argument<String>("cpuMetric") ?: "time"
                    val intervalMs = (call.argument<Int>("intervalMs") ?: 1000).toLong()
                    val cpuEnabled = call.argument<Boolean>("cpuEnabled") ?: true
                    val memEnabled = call.argument<Boolean>("memEnabled") ?: true
                    val netEnabled = call.argument<Boolean>("netEnabled") ?: true
                    val floatingEnabled = call.argument<Boolean>("floatingEnabled") ?: false
                    val floatingMode = call.argument<String>("floatingMode") ?: "usage"
                    val floatingScale = call.argument<Double>("floatingScale") ?: 0.10
                    val floatingOpacity = call.argument<Double>("floatingOpacity") ?: 0.80
                    val floatingTapEnabled = call.argument<Boolean>("floatingTapEnabled") ?: false

                    // Request notification permission if needed on Android 13+
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
                        }
                    }

                    // Delegate persistent background telemetry loop to Foreground Service
                    MonitorForegroundService.startOrUpdate(
                        this@MainActivity,
                        statusBarEnabled = enabled,
                        mode = mode,
                        cpuMetric = cpuMetric,
                        intervalMs = intervalMs,
                        cpuEnabled = cpuEnabled,
                        memEnabled = memEnabled,
                        netEnabled = netEnabled,
                        floatingEnabled = floatingEnabled,
                        floatingMode = floatingMode,
                        floatingScale = floatingScale,
                        floatingOpacity = floatingOpacity,
                        floatingTapEnabled = floatingTapEnabled
                    )
                    result.success(true)
                }
                "checkOverlayPermission" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        result.success(Settings.canDrawOverlays(this))
                    } else {
                        result.success(true)
                    }
                }
                "requestOverlayPermission" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                            startActivity(intent)
                            result.success(true)
                        } catch (_: Exception) {
                            try {
                                val fallbackIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                                startActivity(fallbackIntent)
                                result.success(true)
                            } catch (_: Exception) {
                                result.success(false)
                            }
                        }
                    } else {
                        result.success(true)
                    }
                }
                "openUrl" -> {
                    val url = call.argument<String>("url")
                    if (!url.isNullOrEmpty()) {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                            result.success(true)
                        } catch (_: Exception) {
                            result.success(false)
                        }
                    } else {
                        result.success(false)
                    }
                }
                "setLinkOpenerEnabled" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    setLinkOpenerComponentEnabled(enabled)
                    result.success(true)
                }
                "isDefaultBrowser" -> {
                    result.success(isAppDefaultBrowser())
                }
                "requestDefaultBrowser" -> {
                    setLinkOpenerComponentEnabled(true)
                    requestDefaultBrowserRole(result)
                }
                "openDefaultAppsSettings" -> {
                    result.success(openSystemDefaultAppsSettings())
                }
                else -> {
                    result.notImplemented()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_BROWSER_ROLE) {
            pendingBrowserRoleResult?.success(isAppDefaultBrowser())
            pendingBrowserRoleResult = null
        }
    }

    private fun linkOpenerComponent(): ComponentName {
        return ComponentName(this, LinkOpenerActivity::class.java)
    }

    private fun isLinkOpenerComponentEnabled(): Boolean {
        return packageManager.getComponentEnabledSetting(linkOpenerComponent()) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    private fun setLinkOpenerComponentEnabled(enabled: Boolean) {
        val targetState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val currentState = packageManager.getComponentEnabledSetting(linkOpenerComponent())
        if (currentState != targetState) {
            packageManager.setComponentEnabledSetting(
                linkOpenerComponent(),
                targetState,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    private fun isAppDefaultBrowser(): Boolean {
        if (!isLinkOpenerComponentEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            roleManager != null &&
                roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) &&
                roleManager.isRoleHeld(RoleManager.ROLE_BROWSER)
        } else {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            @Suppress("DEPRECATION")
            val resolveInfo = packageManager.resolveActivity(browserIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolveInfo?.activityInfo?.packageName == packageName
        }
    }

    private fun requestDefaultBrowserRole(result: MethodChannel.Result) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                if (!roleManager.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    try {
                        pendingBrowserRoleResult?.success(false)
                        pendingBrowserRoleResult = result
                        val roleIntent = roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
                        @Suppress("DEPRECATION")
                        startActivityForResult(roleIntent, REQUEST_CODE_BROWSER_ROLE)
                        return
                    } catch (_: Exception) {
                        pendingBrowserRoleResult = null
                    }
                }
            }
        }
        openSystemDefaultAppsSettings()
        result.success(isAppDefaultBrowser())
    }

    private fun openSystemDefaultAppsSettings(): Boolean {
        return try {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            true
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun getCPUArch(info: String): String {
        return when {
            // --- Common ARM Cores ---
            info.contains("0xd44", ignoreCase = true) -> "Cortex-X1 ARMv8.2-A"
            info.contains("0xd82", ignoreCase = true) -> "Cortex-X4 ARMv9.2-A"
            info.contains("0xd84", ignoreCase = true) -> "Cortex-A725 ARMv9.2-A"
            info.contains("0xd85", ignoreCase = true) -> "Cortex-X925 ARMv9.4-A"
            info.contains("0xc05", ignoreCase = true) -> "Cortex-A5 ARMv7-A"
            info.contains("0xc07", ignoreCase = true) -> "Cortex-A7 ARMv7-A"
            info.contains("0xc08", ignoreCase = true) -> "Cortex-A8 ARMv7-A"
            info.contains("0xc09", ignoreCase = true) -> "Cortex-A9 ARMv7-A"
            info.contains("0xc0d", ignoreCase = true) -> "Cortex-A12 ARMv7-A"
            info.contains("0xc0e", ignoreCase = true) -> "Cortex-A17 ARMv7-A"
            info.contains("0xc0f", ignoreCase = true) -> "Cortex-A15 ARMv7-A"
            info.contains("0xd01", ignoreCase = true) -> "Cortex-A32 ARMv8-A (32-bit)"
            info.contains("0xd02", ignoreCase = true) -> "Cortex-A34 ARMv8-A"
            info.contains("0xd03", ignoreCase = true) -> "Cortex-A53 ARMv8-A"
            info.contains("0xd04", ignoreCase = true) -> "Cortex-A35 ARMv8-A"
            info.contains("0xd05", ignoreCase = true) -> "Cortex-A55 ARMv8.2-A"
            info.contains("0xd06", ignoreCase = true) -> "Cortex-A65 ARMv8.2-A"
            info.contains("0xd07", ignoreCase = true) -> "Cortex-A57 ARMv8-A"
            info.contains("0xd08", ignoreCase = true) -> "Cortex-A72 ARMv8-A"
            info.contains("0xd09", ignoreCase = true) -> "Cortex-A73 ARMv8-A"
            info.contains("0xd0a", ignoreCase = true) -> "Cortex-A75 ARMv8.2-A"
            info.contains("0xd0b", ignoreCase = true) -> "Cortex-A76 ARMv8.2-A"
            info.contains("0xd0d", ignoreCase = true) -> "Cortex-A77 ARMv8.2-A"
            info.contains("0xd0e", ignoreCase = true) -> "Cortex-A76AE ARMv8.2-A"
            info.contains("0xd41", ignoreCase = true) -> "Cortex-A78 ARMv8.2-A"
            info.contains("0xd43", ignoreCase = true) -> "Cortex-A65AE ARMv8.2-A"
            info.contains("0xd46", ignoreCase = true) -> "Cortex-A510 ARMv9-A"
            info.contains("0xd47", ignoreCase = true) -> "Cortex-A710 ARMv9-A"
            info.contains("0xd48", ignoreCase = true) -> "Cortex-X2 ARMv9-A"
            info.contains("0xd4d", ignoreCase = true) -> "Cortex-A715 ARMv9.2-A"
            info.contains("0xd4e", ignoreCase = true) -> "Cortex-X3 ARMv9-A"

            // --- Qualcomm Oryon V2 (Snapdragon 8 Gen 5 etc.) ---
            info.contains("0x002", ignoreCase = true) -> {
                when {
                    info.contains("0x3", ignoreCase = true) -> "Qualcomm Oryon V2 (Performance)"
                    info.contains("0x2", ignoreCase = true) -> "Qualcomm Oryon V2 (Efficiency)"
                    else -> "Qualcomm Oryon V2"
                }
            }

            // --- Qualcomm Oryon V1 (Snapdragon 8 Elite / 8 Gen 4) ---
            info.contains("0x001", ignoreCase = true) -> {
                val parts = info.split(";").map { it.trim() }
                when {
                    parts.contains("0x2") || parts.contains("0x3") -> "Qualcomm Oryon V1 (Performance)"
                    parts.contains("0x4") || parts.contains("0x5") -> "Qualcomm Oryon V1 (Efficiency)"
                    else -> "Qualcomm Oryon V1"
                }
            }

            // --- Fallback handling ---
            info.contains("kB", ignoreCase = true) -> Regex("\\d+").find(info)?.value ?: info
            else -> info.trim().ifEmpty { "ARMv8/v9 Architecture" }
        }
    }

    private fun getHardwareData(): Map<String, Any> {
        val data = mutableMapOf<String, Any>()

        // Read CPU part / implementer info from /proc/cpuinfo per core
        val cpuPartMap = mutableMapOf<Int, String>()
        try {
            val lines = File("/proc/cpuinfo").readLines()
            var currentProcessor = -1
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("processor", ignoreCase = true)) {
                    val parts = trimmed.split(":")
                    if (parts.size >= 2) {
                        currentProcessor = parts[1].trim().toIntOrNull() ?: -1
                    }
                } else if (trimmed.startsWith("CPU part", ignoreCase = true) && currentProcessor >= 0) {
                    val parts = trimmed.split(":")
                    if (parts.size >= 2) {
                        val partHex = parts[1].trim()
                        cpuPartMap[currentProcessor] = partHex
                    }
                }
            }
        } catch (_: Exception) {}

        val coreList = mutableListOf<Map<String, String>>()
        val cpuDir = File("/sys/devices/system/cpu/")
        val cpuFiles = cpuDir.listFiles { file -> file.name.matches("cpu\\d+".toRegex()) }

        cpuFiles
            ?.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: Int.MAX_VALUE }
            ?.forEach { dir ->
                val coreId = dir.name.removePrefix("cpu")
                val coreIndex = coreId.toIntOrNull() ?: -1
                val isOnline = if (coreIndex >= 0) SystemTelemetryHelper.isCoreOnline(coreIndex) else true

                val readMaxFreqMhz = try {
                    File("${dir.path}/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000L
                } catch (_: Exception) {
                    0L
                }
                if (readMaxFreqMhz > 0L && coreIndex >= 0) {
                    hardwareMaxFreqMhzCache[coreIndex] = readMaxFreqMhz
                }
                val maxFreq = if (readMaxFreqMhz > 0L) {
                    readMaxFreqMhz
                } else {
                    hardwareMaxFreqMhzCache[coreIndex] ?: 0L
                }

                val curFreq = if (!isOnline) {
                    0L
                } else {
                    try {
                        val f1 = File("${dir.path}/cpufreq/scaling_cur_freq")
                        val text = if (f1.exists() && f1.canRead()) {
                            f1.readText().trim()
                        } else {
                            File("${dir.path}/cpufreq/cpuinfo_cur_freq").readText().trim()
                        }
                        text.toLong() / 1000L
                    } catch (_: Exception) {
                        0L
                    }
                }

                val rawPart = cpuPartMap[coreIndex] ?: ""
                val archName = getCPUArch(rawPart)

                coreList.add(
                    mapOf(
                        "id" to "Core $coreId",
                        "freq" to "$curFreq MHz / $maxFreq MHz",
                        "curFreqMhz" to "$curFreq",
                        "maxFreqMhz" to "$maxFreq",
                        "arch" to archName,
                        "online" to if (isOnline) "1" else "0"
                    )
                )
            }
        data["cores"] = coreList

        val memInfo = try {
            File("/proc/meminfo").readLines().find { it.startsWith("MemTotal") }?.split(":")?.get(1)?.trim() ?: "Unknown"
        } catch (_: Exception) { "Unknown" }
        data["memory"] = memInfo

        return data
    }
}
