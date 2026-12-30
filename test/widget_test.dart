import 'package:flutter_test/flutter_test.dart';
import 'package:status_monitor/app_state.dart';

void main() {
  group('AppState telemetry helpers', () {
    test('formatSpeed and formatFixedSpeed format bandwidth correctly', () {
      expect(AppState.formatSpeed(0), '0 B/s');
      expect(AppState.formatSpeed(512), '512 B/s');
      expect(AppState.formatSpeed(2048), '2.0 KB/s');
      expect(AppState.formatSpeed(15 * 1024), '15 KB/s');
      expect(AppState.formatSpeed(2 * 1024 * 1024), '2.0 MB/s');
      expect(AppState.formatFixedSpeed(0).length, 10);
      expect(AppState.formatFixedSpeed(1024 * 5).length, 10);
      expect(AppState.formatFixedSpeed(1024 * 1024 * 3).length, 10);
    });

    test('addCpuData, addMemData and addNetData update sliding windows and stats', () {
      final state = AppState();
      state.addCpuData(40.0, 20.0);
      state.addCpuData(80.0, 60.0);
      expect(state.currentCpuTimeUsage, 80.0);
      expect(state.currentCpuFreqUsage, 60.0);
      expect(state.maxCpuTimeUsage, 80.0);
      expect(state.maxCpuFreqUsage, 60.0);

      state.addMemData(55.5);
      expect(state.currentMemUsage, 55.5);
      expect(state.maxMemUsage, 55.5);

      state.addNetData(2048.0, 1024.0);
      expect(state.currentDownSpeedKb, 2.0);
      expect(state.currentUpSpeedKb, 1.0);
      expect(state.maxDownSpeedKb, 2.0);
      expect(state.maxUpSpeedKb, 1.0);
    });
  });
}
