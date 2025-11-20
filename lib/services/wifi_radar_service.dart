import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/services.dart';

/// Фильтр для WiFi RTT измерений (Median Filter)
class WiFiRTTFilter {
  final Map<String, List<int>> _history = {};
  static const int WINDOW_SIZE = 5;
  
  /// Фильтрует расстояние с помощью медианного фильтра
  int filterDistance(String mac, int rawDistance, int stdDev) {
    // Отбрасываем выбросы (stdDev > 500мм = ненадежно)
    if (stdDev > 500) {
      return _history[mac]?.isNotEmpty == true ? _history[mac]!.last : rawDistance;
    }
    
    // Добавляем в историю
    _history.putIfAbsent(mac, () => []);
    _history[mac]!.add(rawDistance);
    if (_history[mac]!.length > WINDOW_SIZE) {
      _history[mac]!.removeAt(0);
    }
    
    // Медианный фильтр (устойчив к выбросам)
    List<int> sorted = List.from(_history[mac]!)..sort();
    return sorted[sorted.length ~/ 2];
  }
  
  /// Очищает историю для конкретного MAC
  void clearMac(String mac) {
    _history.remove(mac);
  }
  
  /// Очищает всю историю
  void clearAll() {
    _history.clear();
  }
}

/// Сервис Wi-Fi радара для детекции движения через радиоволны.
/// 
/// Использует Wi-Fi RTT (Round-Trip Time) для измерения расстояния
/// до точек доступа и детекции движения через изменение сигнала.
/// 
/// Преимущества перед акустическим радаром:
/// - Проникает сквозь стены
/// - Большая дальность (до 100 м)
/// - Не зависит от акустического шума
/// - Работает в любых условиях освещения
class WiFiRadarService {
  static const platform = MethodChannel('com.example.mobile_sonar/wifi_radar');
  
  // Состояние сервиса
  bool _isScanning = false;
  Timer? _scanTimer;
  
  // Callback для обработки данных
  Function(WiFiRadarData data)? onRadarData;
  
  // История измерений для анализа движения
  final List<WiFiMeasurement> _measurementHistory = [];
  static const int maxHistorySize = 100;
  
  // Median Filter для фильтрации выбросов RTT
  final WiFiRTTFilter _rttFilter = WiFiRTTFilter();
  
  /// Проверяет доступность Wi-Fi RTT на устройстве
  Future<bool> isAvailable() async {
    try {
      final bool available = await platform.invokeMethod('isRTTAvailable');
      if (available) {
        print('✅ Wi-Fi RTT доступен на этом устройстве');
      } else {
        print('❌ Wi-Fi RTT не поддерживается');
        print('   Требуется Android 9+ и поддержка 802.11mc');
      }
      return available;
    } catch (e) {
      print('❌ Ошибка проверки Wi-Fi RTT: $e');
      return false;
    }
  }
  
  /// Запускает сканирование Wi-Fi радара
  Future<void> startScanning() async {
    if (_isScanning) {
      print('⚠️ Сканирование уже запущено');
      return;
    }
    
    try {
      // Проверяем доступность
      final available = await isAvailable();
      if (!available) {
        throw Exception('Wi-Fi RTT недоступен на этом устройстве');
      }
      
      // Проверяем разрешения
      final bool permissionGranted = await platform.invokeMethod('requestPermissions');
      if (!permissionGranted) {
        throw Exception(
          'Не получены разрешения для Wi-Fi сканирования.\n'
          'Необходимо:\n'
          '1. Разрешение на местоположение (ACCESS_FINE_LOCATION)\n'
          '2. Разрешение на Wi-Fi (CHANGE_WIFI_STATE)\n'
          'Перезапустите приложение и предоставьте разрешения.'
        );
      }
      
      _isScanning = true;
      print('📡 Wi-Fi радар запущен');
      print('   Частота сканирования: 2 Гц');
      print('   Режим: RTT + RSSI мониторинг');
      
      // Запускаем периодическое сканирование (2 раза в секунду)
      // Уменьшено с 10 Гц чтобы не перегружать сеть
      _scanTimer = Timer.periodic(const Duration(milliseconds: 500), (timer) {
        _performScan();
      });
      
    } catch (e) {
      print('❌ Ошибка запуска Wi-Fi радара: $e');
      _isScanning = false;
      rethrow;
    }
  }
  
  /// Выполняет одно сканирование
  Future<void> _performScan() async {
    try {
      // Вызываем нативный метод для RTT измерения
      final Map<dynamic, dynamic> result = await platform.invokeMethod('performRTTScan');
      
      // Парсим результаты
      final List<dynamic> measurements = result['measurements'] ?? [];
      final int timestamp = result['timestamp'] ?? DateTime.now().millisecondsSinceEpoch;
      
      if (measurements.isEmpty) {
        // Нет доступных точек с RTT - используем RSSI
        await _performRSSIScan();
        return;
      }
      
      // Обрабатываем каждое измерение
      List<WiFiMeasurement> currentMeasurements = [];
      
      for (var m in measurements) {
        // Применяем Median Filter для фильтрации выбросов
        int rawDistance = m['distanceMm'] ?? 0;
        int stdDev = m['distanceStdDevMm'] ?? 0;
        String mac = m['macAddress'] ?? '';
        
        int filteredDistance = _rttFilter.filterDistance(mac, rawDistance, stdDev);
        
        // Логируем фильтрацию (только если есть значительное отличие)
        if ((rawDistance - filteredDistance).abs() > 200) {
          print('🔧 WiFi RTT фильтр: $mac: $rawDistance мм → $filteredDistance мм (выброс отфильтрован)');
        }
        
        final measurement = WiFiMeasurement(
          macAddress: mac,
          ssid: m['ssid'] ?? 'Unknown',
          distanceMm: filteredDistance, // ← Используем отфильтрованное значение
          distanceStdDevMm: stdDev,
          rssi: m['rssi'] ?? -100,
          frequency: m['frequency'] ?? 2400,
          timestamp: timestamp,
        );
        
        currentMeasurements.add(measurement);
        _measurementHistory.add(measurement);
      }
      
      // Ограничиваем размер истории
      while (_measurementHistory.length > maxHistorySize) {
        _measurementHistory.removeAt(0);
      }
      
      // Просто отправляем сырые данные (анализ на сервере)
      final radarData = WiFiRadarData(
        motionDetected: false, // Не анализируем локально
        motionIntensity: 0.0,
        direction: 'UNKNOWN',
        affectedAPs: [],
        measurements: currentMeasurements,
      );
      
      // Отправляем данные через callback
      if (onRadarData != null) {
        onRadarData!(radarData);
      }
      
    } catch (e) {
      print('⚠️ Ошибка сканирования: $e');
    }
  }
  
  /// Сканирование через RSSI (запасной вариант)
  Future<void> _performRSSIScan() async {
    try {
      final Map<dynamic, dynamic> result = await platform.invokeMethod('performRSSIScan');
      
      final List<dynamic> networks = result['networks'] ?? [];
      final int timestamp = result['timestamp'] ?? DateTime.now().millisecondsSinceEpoch;
      
      List<WiFiMeasurement> currentMeasurements = [];
      
      for (var n in networks) {
        // Оцениваем расстояние по RSSI (приблизительно)
        int rssi = n['rssi'] ?? -100;
        int frequency = n['frequency'] ?? 2400;
        double estimatedDistance = _estimateDistanceFromRSSI(rssi, frequency);
        
        final measurement = WiFiMeasurement(
          macAddress: n['macAddress'] ?? '',
          ssid: n['ssid'] ?? 'Unknown',
          distanceMm: (estimatedDistance * 1000).toInt(),
          distanceStdDevMm: 500, // Большая погрешность для RSSI
          rssi: rssi,
          frequency: frequency,
          timestamp: timestamp,
        );
        
        currentMeasurements.add(measurement);
        _measurementHistory.add(measurement);
      }
      
      while (_measurementHistory.length > maxHistorySize) {
        _measurementHistory.removeAt(0);
      }
      
      // Просто отправляем сырые данные
      final radarData = WiFiRadarData(
        motionDetected: false,
        motionIntensity: 0.0,
        direction: 'UNKNOWN',
        affectedAPs: [],
        measurements: currentMeasurements,
      );
      
      if (onRadarData != null) {
        onRadarData!(radarData);
      }
      
    } catch (e) {
      print('⚠️ Ошибка RSSI сканирования: $e');
    }
  }
  
  /// Оценка расстояния по RSSI (формула Free Space Path Loss)
  double _estimateDistanceFromRSSI(int rssi, int frequency) {
    // FSPL: RSSI = TxPower - 20*log10(distance) - 20*log10(frequency) - 32.44
    // Предполагаем TxPower = 20 dBm (типично для роутеров)
    const double txPower = 20.0;
    final double freqMHz = frequency.toDouble();
    
    // Решаем для distance:
    // distance = 10^((TxPower - RSSI - 20*log10(frequency) - 32.44) / 20)
    final double exponent = (txPower - rssi - 20 * (freqMHz / 1000).log10() - 32.44) / 20;
    final double distance = pow(10, exponent);
    
    return distance.clamp(0.1, 100.0); // Ограничиваем 0.1-100 метров
  }
  
  // Анализ движения теперь выполняется на сервере
  // Клиент только отправляет сырые данные
  
  /// Останавливает сканирование
  Future<void> stopScanning() async {
    if (!_isScanning) return;
    
    _scanTimer?.cancel();
    _scanTimer = null;
    _isScanning = false;
    
    print('📡 Wi-Fi радар остановлен');
  }
  
  /// Проверяет, активно ли сканирование
  bool get isScanning => _isScanning;
  
  /// Очищает историю измерений
  void clearHistory() {
    _measurementHistory.clear();
    _rttFilter.clearAll();
  }
  
  /// Освобождает ресурсы
  void dispose() {
    stopScanning();
    _measurementHistory.clear();
    _rttFilter.clearAll();
  }
}

/// Данные одного Wi-Fi измерения
class WiFiMeasurement {
  final String macAddress;
  final String ssid;
  final int distanceMm;        // Расстояние в миллиметрах
  final int distanceStdDevMm;  // Стандартное отклонение
  final int rssi;              // Мощность сигнала в dBm
  final int frequency;         // Частота в МГц
  final int timestamp;         // Временная метка
  
  WiFiMeasurement({
    required this.macAddress,
    required this.ssid,
    required this.distanceMm,
    required this.distanceStdDevMm,
    required this.rssi,
    required this.frequency,
    required this.timestamp,
  });
  
  double get distanceMeters => distanceMm / 1000.0;
}

/// Результат анализа Wi-Fi радара
class WiFiRadarData {
  final bool motionDetected;
  final double motionIntensity;  // 0.0 - 1.0
  final String direction;         // ПРИБЛИЖАЕТСЯ / УДАЛЯЕТСЯ / UNKNOWN
  final List<String> affectedAPs; // Затронутые точки доступа
  final List<WiFiMeasurement> measurements;
  
  WiFiRadarData({
    required this.motionDetected,
    required this.motionIntensity,
    required this.direction,
    required this.affectedAPs,
    required this.measurements,
  });
}

// Вспомогательные функции
extension DoubleExtension on double {
  double log10() => log(this) / ln10;
}

double pow(double base, double exponent) {
  return exp(exponent * log(base));
}

double sqrt(double value) {
  return pow(value, 0.5);
}

double exp(double x) {
  // Приближенное вычисление e^x через ряд Тейлора
  double result = 1.0;
  double term = 1.0;
  for (int i = 1; i < 20; i++) {
    term *= x / i;
    result += term;
  }
  return result;
}

double log(double x) {
  // Приближенное вычисление ln(x)
  if (x <= 0) return double.negativeInfinity;
  if (x == 1) return 0;
  
  // Используем разложение ln(1+x) для |x| < 1
  double y = (x - 1) / (x + 1);
  double y2 = y * y;
  double result = 0;
  double term = y;
  
  for (int i = 0; i < 20; i++) {
    result += term / (2 * i + 1);
    term *= y2;
  }
  
  return 2 * result;
}

const double ln10 = 2.302585092994046;
