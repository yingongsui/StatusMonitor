import 'package:flutter/material.dart';
import 'package:fl_chart/fl_chart.dart';
import 'package:shared_preferences/shared_preferences.dart';

class AppState extends ChangeNotifier {
  static const int maxDataPoints = 25;

  // --- Configuration ---
  ThemeMode _themeMode = ThemeMode.dark;
  ThemeMode get themeMode => _themeMode;

  bool _isCpuEnabled = true;
  bool _isMemEnabled = true;
  bool _isNetEnabled = true;

  bool get isCpuEnabled => _isCpuEnabled;
  bool get isMemEnabled => _isMemEnabled;
  bool get isNetEnabled => _isNetEnabled;

  double _cpuInterval = 1500;
  double _memInterval = 1500;
  double _netInterval = 1000;

  double get cpuInterval => _cpuInterval;
  double get memInterval => _memInterval;
  double get resourceInterval => _cpuInterval;
  double get netInterval => _netInterval;

  // --- Status Bar Notification Settings ---
  bool _isStatusBarEnabled = true;
  String _statusBarMode = "usage"; // "usage", "speed", "both"
  String _statusBarCpuMetric = "time"; // "time" (Time-Occupied) or "freq" (Frequency-Weighted)

  bool get isStatusBarEnabled => _isStatusBarEnabled;
  String get statusBarMode => _statusBarMode;
  String get statusBarCpuMetric => _statusBarCpuMetric;

  // --- Floating Window Settings ---
  bool _isFloatingEnabled = false;
  String _floatingMode = "usage"; // "usage", "speed", "both"
  double _floatingScale = 0.10; // 0.05, 0.075, 0.10, 0.125, 0.15 (5% - 15% of screen width)
  double _floatingOpacity = 0.80; // 0.3 - 1.0 (7 steps: 30% - 100%)
  bool _isFloatingTapEnabled = false;

  bool get isFloatingEnabled => _isFloatingEnabled;
  String get floatingMode => _floatingMode;
  double get floatingScale => _floatingScale;
  double get floatingOpacity => _floatingOpacity;
  bool get isFloatingTapEnabled => _isFloatingTapEnabled;

  // --- Link Opener Settings ---
  bool _isLinkOpenerEnabled = false;
  bool get isLinkOpenerEnabled => _isLinkOpenerEnabled;

  // --- Total Memory Capacity (GB) ---
  double _totalMemGb = 8.0;
  double get totalMemGb => _totalMemGb;
  double get usedMemGb => (_totalMemGb * (currentMemUsage / 100.0)).clamp(0.0, _totalMemGb);

  void setTotalMemory(double totalGb) {
    if (totalGb > 0 && totalGb != _totalMemGb) {
      _totalMemGb = totalGb;
      notifyListeners();
    }
  }

  // --- Persistence Keys ---
  static const String _keyThemeMode = "settings_theme_mode";
  static const String _keyCpuEnabled = "settings_cpu_enabled";
  static const String _keyMemEnabled = "settings_mem_enabled";
  static const String _keyNetEnabled = "settings_net_enabled";
  static const String _keyCpuInterval = "settings_cpu_interval";
  static const String _keyMemInterval = "settings_mem_interval";
  static const String _keyNetInterval = "settings_net_interval";
  static const String _keyStatusBarEnabled = "settings_statusbar_enabled";
  static const String _keyStatusBarMode = "settings_statusbar_mode";
  static const String _keyStatusBarCpuMetric = "settings_statusbar_cpu_metric";
  static const String _keyFloatingEnabled = "settings_floating_enabled";
  static const String _keyFloatingMode = "settings_floating_mode";
  static const String _keyFloatingScale = "settings_floating_scale";
  static const String _keyFloatingOpacity = "settings_floating_opacity";
  static const String _keyFloatingTapEnabled = "settings_floating_tap_enabled";
  static const String _keyLinkOpenerEnabled = "settings_link_opener_enabled";

  AppState();

  Future<void> loadPreferences() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      final isDark = prefs.getBool(_keyThemeMode) ?? true;
      _themeMode = isDark ? ThemeMode.dark : ThemeMode.light;

      _isCpuEnabled = prefs.getBool(_keyCpuEnabled) ?? true;
      _isMemEnabled = prefs.getBool(_keyMemEnabled) ?? true;
      _isNetEnabled = prefs.getBool(_keyNetEnabled) ?? true;

      _cpuInterval = prefs.getDouble(_keyCpuInterval) ?? 1500;
      _memInterval = prefs.getDouble(_keyMemInterval) ?? 1500;
      _netInterval = prefs.getDouble(_keyNetInterval) ?? 1000;

      _isStatusBarEnabled = prefs.getBool(_keyStatusBarEnabled) ?? true;
      _statusBarMode = prefs.getString(_keyStatusBarMode) ?? "usage";
      _statusBarCpuMetric = prefs.getString(_keyStatusBarCpuMetric) ?? "time";

      _isFloatingEnabled = prefs.getBool(_keyFloatingEnabled) ?? false;
      _floatingMode = prefs.getString(_keyFloatingMode) ?? "usage";
      _floatingScale = prefs.getDouble(_keyFloatingScale) ?? 0.10;
      _floatingOpacity = prefs.getDouble(_keyFloatingOpacity) ?? 0.80;
      _isFloatingTapEnabled = prefs.getBool(_keyFloatingTapEnabled) ?? false;
      _isLinkOpenerEnabled = prefs.getBool(_keyLinkOpenerEnabled) ?? false;

      notifyListeners();
    } catch (_) {}
  }

  // --- CPU Calculation Mode 1: Time-Occupied (Jiffies) ---
  List<FlSpot> cpuTimeSpots = List.generate(
    maxDataPoints,
    (i) => FlSpot(i.toDouble(), 0),
  );

  // --- CPU Calculation Mode 2: Frequency-Weighted Average ---
  List<FlSpot> cpuFreqSpots = List.generate(
    maxDataPoints,
    (i) => FlSpot(i.toDouble(), 0),
  );

  // --- Memory Telemetry ---
  List<FlSpot> memSpots = List.generate(
    maxDataPoints,
    (i) => FlSpot(i.toDouble(), 0),
  );

  // --- Network Telemetry ---
  List<FlSpot> netDownSpots = List.generate(
    maxDataPoints,
    (i) => FlSpot(i.toDouble(), 0),
  );

  List<FlSpot> netUpSpots = List.generate(
    maxDataPoints,
    (i) => FlSpot(i.toDouble(), 0),
  );

  double currentDownSpeedBytes = 0.0;
  double currentUpSpeedBytes = 0.0;

  static double _minOf(List<FlSpot> spots) {
    if (spots.isEmpty) return 0.0;
    var minVal = spots.first.y;
    for (var i = 1; i < spots.length; i++) {
      if (spots[i].y < minVal) minVal = spots[i].y;
    }
    return minVal;
  }

  static double _maxOf(List<FlSpot> spots) {
    if (spots.isEmpty) return 0.0;
    var maxVal = spots.first.y;
    for (var i = 1; i < spots.length; i++) {
      if (spots[i].y > maxVal) maxVal = spots[i].y;
    }
    return maxVal;
  }

  static double _avgOf(List<FlSpot> spots) {
    if (spots.isEmpty) return 0.0;
    var sum = 0.0;
    for (final s in spots) {
      sum += s.y;
    }
    return sum / spots.length;
  }

  static List<FlSpot> _shiftWindow(List<FlSpot> spots, double nextValue) {
    return List<FlSpot>.generate(maxDataPoints, (i) {
      if (i < maxDataPoints - 1) {
        return FlSpot(i.toDouble(), spots[i + 1].y);
      }
      return FlSpot(i.toDouble(), nextValue);
    });
  }

  // --- Statistics for Time-Occupied CPU Usage ---
  double get currentCpuTimeUsage => cpuTimeSpots.isNotEmpty ? cpuTimeSpots.last.y : 0.0;
  double get minCpuTimeUsage => _minOf(cpuTimeSpots);
  double get maxCpuTimeUsage => _maxOf(cpuTimeSpots);
  double get avgCpuTimeUsage => _avgOf(cpuTimeSpots);

  // --- Statistics for Frequency-Weighted CPU Usage ---
  double get currentCpuFreqUsage => cpuFreqSpots.isNotEmpty ? cpuFreqSpots.last.y : 0.0;
  double get minCpuFreqUsage => _minOf(cpuFreqSpots);
  double get maxCpuFreqUsage => _maxOf(cpuFreqSpots);
  double get avgCpuFreqUsage => _avgOf(cpuFreqSpots);

  // --- Statistics for Memory Usage ---
  double get currentMemUsage => memSpots.isNotEmpty ? memSpots.last.y : 0.0;
  double get minMemUsage => _minOf(memSpots);
  double get maxMemUsage => _maxOf(memSpots);
  double get avgMemUsage => _avgOf(memSpots);

  // --- Statistics for Network Speed ---
  double get currentDownSpeedKb => currentDownSpeedBytes / 1024.0;
  double get currentUpSpeedKb => currentUpSpeedBytes / 1024.0;
  double get currentTotalSpeedBytes => currentDownSpeedBytes + currentUpSpeedBytes;

  String get currentDownSpeedFormatted => formatSpeed(currentDownSpeedBytes);
  String get currentUpSpeedFormatted => formatSpeed(currentUpSpeedBytes);
  String get currentTotalSpeedFormatted => formatFixedSpeed(currentTotalSpeedBytes);

  double get minDownSpeedKb => _minOf(netDownSpots);
  double get maxDownSpeedKb => _maxOf(netDownSpots);
  double get avgDownSpeedKb => _avgOf(netDownSpots);

  double get minUpSpeedKb => _minOf(netUpSpots);
  double get maxUpSpeedKb => _maxOf(netUpSpots);
  double get avgUpSpeedKb => _avgOf(netUpSpots);

  // Robust speed formatter preventing erratic fractional digit flickering
  static String formatSpeed(double bytesPerSec) {
    if (bytesPerSec <= 0) return "0 B/s";
    if (bytesPerSec >= 1024 * 1024 * 1024) {
      return "${(bytesPerSec / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB/s";
    }
    if (bytesPerSec >= 1024 * 1024) {
      return "${(bytesPerSec / (1024 * 1024)).toStringAsFixed(1)} MB/s";
    }
    if (bytesPerSec >= 10 * 1024) {
      return "${(bytesPerSec / 1024).toInt()} KB/s";
    }
    if (bytesPerSec >= 1024) {
      return "${(bytesPerSec / 1024).toStringAsFixed(1)} KB/s";
    }
    return "${bytesPerSec.toInt()} B/s";
  }

  // Fixed-width speed formatter ensuring strictly constant string length (10 characters)
  static String formatFixedSpeed(double bytesPerSec) {
    if (bytesPerSec <= 0) {
      return "  0.0 KB/s";
    }
    final kb = bytesPerSec / 1024.0;
    if (kb >= 999.95 * 1024.0) {
      final gb = kb / (1024.0 * 1024.0);
      return "${gb.toStringAsFixed(1).padLeft(5)} GB/s";
    }
    if (kb >= 999.95) {
      final mb = kb / 1024.0;
      return "${mb.toStringAsFixed(1).padLeft(5)} MB/s";
    }
    return "${kb.toStringAsFixed(1).padLeft(5)} KB/s";
  }

  // --- Settings Mutators with Auto-Persistence ---

  void toggleTheme(bool isDark) {
    _themeMode = isDark ? ThemeMode.dark : ThemeMode.light;
    notifyListeners();
    SharedPreferences.getInstance().then((p) => p.setBool(_keyThemeMode, isDark));
  }

  void updateResourceInterval(double interval) {
    _cpuInterval = interval;
    _memInterval = interval;
    notifyListeners();
    SharedPreferences.getInstance().then((p) {
      p.setDouble(_keyCpuInterval, interval);
      p.setDouble(_keyMemInterval, interval);
    });
  }

  void updateCpuSettings(bool enabled) {
    _isCpuEnabled = enabled;
    notifyListeners();
    SharedPreferences.getInstance().then((p) => p.setBool(_keyCpuEnabled, enabled));
  }

  void updateMemSettings(bool enabled) {
    _isMemEnabled = enabled;
    notifyListeners();
    SharedPreferences.getInstance().then((p) => p.setBool(_keyMemEnabled, enabled));
  }

  void updateNetSettings(bool enabled, double interval) {
    _isNetEnabled = enabled;
    _netInterval = interval;
    notifyListeners();
    SharedPreferences.getInstance().then((p) {
      p.setBool(_keyNetEnabled, enabled);
      p.setDouble(_keyNetInterval, interval);
    });
  }

  void updateStatusBarSettings(bool enabled, String mode, [String? cpuMetric]) {
    _isStatusBarEnabled = enabled;
    _statusBarMode = mode;
    if (cpuMetric != null) {
      _statusBarCpuMetric = cpuMetric;
    }
    notifyListeners();
    SharedPreferences.getInstance().then((p) {
      p.setBool(_keyStatusBarEnabled, enabled);
      p.setString(_keyStatusBarMode, mode);
      if (cpuMetric != null) {
        p.setString(_keyStatusBarCpuMetric, cpuMetric);
      }
    });
  }

  void updateFloatingSettings({
    bool? enabled,
    String? mode,
    double? scale,
    double? opacity,
    bool? tapEnabled,
  }) {
    if (enabled != null) _isFloatingEnabled = enabled;
    if (mode != null) _floatingMode = mode;
    if (scale != null) _floatingScale = scale;
    if (opacity != null) _floatingOpacity = opacity;
    if (tapEnabled != null) _isFloatingTapEnabled = tapEnabled;
    notifyListeners();

    SharedPreferences.getInstance().then((prefs) {
      if (enabled != null) prefs.setBool(_keyFloatingEnabled, enabled);
      if (mode != null) prefs.setString(_keyFloatingMode, mode);
      if (scale != null) prefs.setDouble(_keyFloatingScale, scale);
      if (opacity != null) prefs.setDouble(_keyFloatingOpacity, opacity);
      if (tapEnabled != null) prefs.setBool(_keyFloatingTapEnabled, tapEnabled);
    });
  }

  void updateLinkOpenerEnabled(bool enabled) {
    _isLinkOpenerEnabled = enabled;
    notifyListeners();
    SharedPreferences.getInstance().then((p) => p.setBool(_keyLinkOpenerEnabled, enabled));
  }

  // --- Shift Windows for CPU ---
  void addCpuData(double timeUsage, [double? freqUsage]) {
    final clampedTime = timeUsage.clamp(0.0, 100.0);
    final clampedFreq = (freqUsage ?? timeUsage).clamp(0.0, 100.0);

    cpuTimeSpots = _shiftWindow(cpuTimeSpots, clampedTime);
    cpuFreqSpots = _shiftWindow(cpuFreqSpots, clampedFreq);
    notifyListeners();
  }

  // --- Shift Window for Memory ---
  void addMemData(double newValue) {
    memSpots = _shiftWindow(memSpots, newValue.clamp(0.0, 100.0));
    notifyListeners();
  }

  // --- Shift Window for Network (already EMA-smoothed in native sampler) ---
  void addNetData(double downBytes, double upBytes) {
    currentDownSpeedBytes = downBytes.clamp(0.0, double.infinity);
    currentUpSpeedBytes = upBytes.clamp(0.0, double.infinity);

    final downKb = (currentDownSpeedBytes / 1024.0).clamp(0.0, 1000000.0);
    final upKb = (currentUpSpeedBytes / 1024.0).clamp(0.0, 1000000.0);

    netDownSpots = _shiftWindow(netDownSpots, downKb);
    netUpSpots = _shiftWindow(netUpSpots, upKb);
    notifyListeners();
  }
}
