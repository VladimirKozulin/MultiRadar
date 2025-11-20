import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:sensors_plus/sensors_plus.dart';
import 'package:flutter/services.dart';
import 'wifi_radar_service.dart' show WiFiRadarData, WiFiMeasurement;

/// Сервис объединения данных от всех датчиков для создания карты помещения.
/// 
/// Объединяет:
/// - Wi-Fi радар (RTT + RSSI) → детекция стен
/// - Акустический радар (Doppler) → детекция объектов  
/// - IMU датчики (акселерометр, гироскоп, магнетометр) → позиционирование
/// 
/// Использует алгоритмы:
/// - Dead Reckoning для отслеживания позиции
/// - Kalman Filter для fusion данных
/// - SLAM для построения карты
class SensorFusionService {
  // Подписки на потоки датчиков
  StreamSubscription<AccelerometerEvent>? _accelSubscription;
  StreamSubscription<GyroscopeEvent>? _gyroSubscription;
  StreamSubscription<MagnetometerEvent>? _magnetSubscription;
  
  // Состояние устройства
  DeviceState _deviceState = DeviceState();
  
  // Данные от радаров
  WiFiRadarData? _latestWiFiData;
  AcousticRadarData? _latestAcousticData;
  
  // Callback для отправки fusion данных
  Function(FusionData data)? onFusionData;
  
  // Состояние сервиса
  bool _isActive = false;
  Timer? _fusionTimer;
  
  // Калибровка
  bool _isCalibrated = false;
  final List<AccelerometerEvent> _accelCalibration = [];
  final List<GyroscopeEvent> _gyroCalibration = [];
  
  // ZUPT (Zero Velocity Update) - детектор покоя
  int _stationaryCount = 0;
  static const int STATIONARY_THRESHOLD = 100; // 1 секунда (100 сэмплов @ 100Гц)
  static const double ACCEL_STATIONARY_THRESHOLD = 0.05; // м/с²
  static const double GYRO_STATIONARY_THRESHOLD = 0.01;  // рад/с
  
  /// Запускает сервис объединения датчиков
  Future<void> start() async {
    if (_isActive) {
      print('⚠️ Sensor Fusion уже запущен');
      return;
    }
    
    try {
      print('🔧 Запуск Sensor Fusion Service...');
      
      // Калибруем датчики (устройство должно лежать неподвижно)
      await _calibrateSensors();
      
      // Подписываемся на IMU датчики
      _accelSubscription = accelerometerEvents.listen(_onAccelerometerEvent);
      _gyroSubscription = gyroscopeEvents.listen(_onGyroscopeEvent);
      _magnetSubscription = magnetometerEvents.listen(_onMagnetometerEvent);
      
      // Запускаем периодическую отправку fusion данных (10 Гц)
      _fusionTimer = Timer.periodic(const Duration(milliseconds: 100), (timer) {
        _processFusionData();
      });
      
      _isActive = true;
      print('✅ Sensor Fusion Service запущен');
      print('   Частота fusion: 10 Гц');
      print('   IMU датчики: акселерометр, гироскоп, магнетометр');
      
    } catch (e) {
      print('❌ Ошибка запуска Sensor Fusion: $e');
      rethrow;
    }
  }
  
  /// Калибрует датчики (собирает baseline для компенсации дрейфа)
  Future<void> _calibrateSensors() async {
    print('🎯 Калибровка датчиков...');
    print('   Положите устройство на ровную поверхность');
    
    _accelCalibration.clear();
    _gyroCalibration.clear();
    
    // Собираем 100 сэмплов за 1 секунду
    final accelCompleter = Completer<void>();
    final gyroCompleter = Completer<void>();
    
    int accelCount = 0;
    int gyroCount = 0;
    
    final accelSub = accelerometerEvents.listen((event) {
      if (accelCount < 100) {
        _accelCalibration.add(event);
        accelCount++;
      } else if (!accelCompleter.isCompleted) {
        accelCompleter.complete();
      }
    });
    
    final gyroSub = gyroscopeEvents.listen((event) {
      if (gyroCount < 100) {
        _gyroCalibration.add(event);
        gyroCount++;
      } else if (!gyroCompleter.isCompleted) {
        gyroCompleter.complete();
      }
    });
    
    await Future.wait([accelCompleter.future, gyroCompleter.future]);
    
    await accelSub.cancel();
    await gyroSub.cancel();
    
    // Вычисляем средние значения (bias)
    _deviceState.accelBias = Vector3(
      _accelCalibration.map((e) => e.x).reduce((a, b) => a + b) / _accelCalibration.length,
      _accelCalibration.map((e) => e.y).reduce((a, b) => a + b) / _accelCalibration.length,
      _accelCalibration.map((e) => e.z).reduce((a, b) => a + b) / _accelCalibration.length - 9.81, // Вычитаем гравитацию
    );
    
    _deviceState.gyroBias = Vector3(
      _gyroCalibration.map((e) => e.x).reduce((a, b) => a + b) / _gyroCalibration.length,
      _gyroCalibration.map((e) => e.y).reduce((a, b) => a + b) / _gyroCalibration.length,
      _gyroCalibration.map((e) => e.z).reduce((a, b) => a + b) / _gyroCalibration.length,
    );
    
    _isCalibrated = true;
    print('✅ Калибровка завершена');
    print('   Accel bias: ${_deviceState.accelBias}');
    print('   Gyro bias: ${_deviceState.gyroBias}');
  }
  
  /// Обработка данных акселерометра
  void _onAccelerometerEvent(AccelerometerEvent event) {
    if (!_isCalibrated) return;
    
    // Компенсируем bias
    final accel = Vector3(
      event.x - _deviceState.accelBias.x,
      event.y - _deviceState.accelBias.y,
      event.z - _deviceState.accelBias.z,
    );
    
    // Порог движения - игнорируем малые ускорения (дрейф)
    const threshold = 0.1; // м/с²
    final filteredAccel = Vector3(
      accel.x.abs() > threshold ? accel.x : 0.0,
      accel.y.abs() > threshold ? accel.y : 0.0,
      accel.z.abs() > threshold ? accel.z : 0.0,
    );
    
    _deviceState.acceleration = filteredAccel;
    
    // === ZUPT: Zero Velocity Update ===
    // Детектируем покой по магнитуде ускорения и угловой скорости
    final accelMag = filteredAccel.length;
    final gyroMag = _deviceState.angularVelocity.length;
    
    if (accelMag < ACCEL_STATIONARY_THRESHOLD && gyroMag < GYRO_STATIONARY_THRESHOLD) {
      _stationaryCount++;
      
      // Если неподвижны достаточно долго (1 секунда)
      if (_stationaryCount >= STATIONARY_THRESHOLD) {
        // Обнуляем скорость (ZUPT)
        _deviceState.velocity = Vector3.zero();
        
        // Адаптивная калибровка bias (медленная коррекция)
        const alpha = 0.01; // Коэффициент обучения
        _deviceState.accelBias = _deviceState.accelBias + 
          Vector3(event.x, event.y, event.z - 9.81) * alpha;
        
        // Ограничиваем счетчик
        _stationaryCount = STATIONARY_THRESHOLD;
        
        // Логируем только при первом обнаружении покоя
        if (_stationaryCount == STATIONARY_THRESHOLD) {
          print('🛑 ZUPT: Устройство неподвижно, скорость обнулена');
        }
      }
    } else {
      // Устройство движется - сбрасываем счетчик
      if (_stationaryCount >= STATIONARY_THRESHOLD) {
        print('🚀 ZUPT: Устройство начало движение');
      }
      _stationaryCount = 0;
    }
    
    // Интегрируем ускорение для получения скорости
    final dt = 0.01; // ~100 Гц
    _deviceState.velocity = _deviceState.velocity + filteredAccel * dt;
    
    // Затухание скорости (компенсация дрейфа) - только если не в покое
    if (_stationaryCount < STATIONARY_THRESHOLD) {
      _deviceState.velocity = _deviceState.velocity * 0.98;
    }
    
    // Интегрируем скорость для получения позиции
    _deviceState.position = _deviceState.position + _deviceState.velocity * dt;
  }
  
  /// Обработка данных гироскопа
  void _onGyroscopeEvent(GyroscopeEvent event) {
    if (!_isCalibrated) return;
    
    // Компенсируем bias
    final gyro = Vector3(
      event.x - _deviceState.gyroBias.x,
      event.y - _deviceState.gyroBias.y,
      event.z - _deviceState.gyroBias.z,
    );
    
    // Порог вращения - игнорируем малые угловые скорости
    const threshold = 0.01; // рад/с
    final filteredGyro = Vector3(
      gyro.x.abs() > threshold ? gyro.x : 0.0,
      gyro.y.abs() > threshold ? gyro.y : 0.0,
      gyro.z.abs() > threshold ? gyro.z : 0.0,
    );
    
    _deviceState.angularVelocity = filteredGyro;
    
    // Интегрируем угловую скорость для получения ориентации
    final dt = 0.01; // ~100 Гц
    _deviceState.orientation = _deviceState.orientation + filteredGyro.z * dt; // Только yaw (поворот вокруг Z)
    
    // Нормализуем угол в диапазон [0, 2π]
    while (_deviceState.orientation > 2 * 3.14159) {
      _deviceState.orientation -= 2 * 3.14159;
    }
    while (_deviceState.orientation < 0) {
      _deviceState.orientation += 2 * 3.14159;
    }
  }
  
  /// Обработка данных магнетометра
  void _onMagnetometerEvent(MagnetometerEvent event) {
    _deviceState.magneticField = Vector3(event.x, event.y, event.z);
    
    // Вычисляем азимут (направление на север)
    final azimuth = atan2(event.y, event.x);
    _deviceState.azimuth = azimuth;
  }
  
  /// Обновляет данные Wi-Fi радара
  void updateWiFiData(WiFiRadarData data) {
    _latestWiFiData = data;
  }
  
  /// Обновляет данные акустического радара
  void updateAcousticData(AcousticRadarData data) {
    _latestAcousticData = data;
  }
  
  /// Обрабатывает и отправляет fusion данные
  void _processFusionData() {
    if (!_isActive || !_isCalibrated) return;
    
    // Ограничиваем количество Wi-Fi измерений (максимум 3 на пакет)
    // чтобы не превысить размер UDP пакета (1400 байт)
    WiFiRadarData? limitedWiFiData;
    if (_latestWiFiData != null && _latestWiFiData!.measurements.isNotEmpty) {
      final limitedMeasurements = _latestWiFiData!.measurements.take(3).toList();
      limitedWiFiData = WiFiRadarData(
        motionDetected: false,
        motionIntensity: 0.0,
        direction: 'UNKNOWN',
        affectedAPs: [],
        measurements: limitedMeasurements,
      );
    }
    
    // Создаем fusion пакет
    final fusionData = FusionData(
      timestamp: DateTime.now().millisecondsSinceEpoch,
      devicePosition: Position(
        x: _deviceState.position.x,
        y: _deviceState.position.y,
        orientation: _deviceState.orientation * 180 / 3.14159, // Радианы → градусы
      ),
      wifiData: limitedWiFiData, // Ограниченные данные
      acousticData: _latestAcousticData,
      imuData: IMUData(
        acceleration: _deviceState.acceleration,
        gyroscope: _deviceState.angularVelocity,
        magnetometer: _deviceState.magneticField,
        orientation: Orientation(
          azimuth: _deviceState.azimuth * 180 / 3.14159,
          pitch: 0.0, // TODO: вычислить из акселерометра
          roll: 0.0,  // TODO: вычислить из акселерометра
        ),
      ),
    );
    
    // Отправляем через callback
    if (onFusionData != null) {
      onFusionData!(fusionData);
    }
  }
  
  /// Останавливает сервис
  Future<void> stop() async {
    if (!_isActive) return;
    
    _fusionTimer?.cancel();
    _fusionTimer = null;
    
    await _accelSubscription?.cancel();
    await _gyroSubscription?.cancel();
    await _magnetSubscription?.cancel();
    
    _accelSubscription = null;
    _gyroSubscription = null;
    _magnetSubscription = null;
    
    _isActive = false;
    print('🛑 Sensor Fusion Service остановлен');
  }
  
  /// Сбрасывает позицию устройства (начало новой карты)
  void resetPosition() {
    _deviceState.position = Vector3.zero();
    _deviceState.velocity = Vector3.zero();
    _deviceState.orientation = 0.0;
    print('🔄 Позиция устройства сброшена');
  }
  
  /// Проверяет, активен ли сервис
  bool get isActive => _isActive;
  
  /// Возвращает текущую позицию устройства
  Position get currentPosition => Position(
    x: _deviceState.position.x,
    y: _deviceState.position.y,
    orientation: _deviceState.orientation * 180 / 3.14159,
  );
  
  /// Освобождает ресурсы
  void dispose() {
    stop();
  }
}

/// Состояние устройства (позиция, ориентация, скорость)
class DeviceState {
  Vector3 position = Vector3.zero();
  Vector3 velocity = Vector3.zero();
  Vector3 acceleration = Vector3.zero();
  
  double orientation = 0.0; // Радианы
  Vector3 angularVelocity = Vector3.zero();
  
  Vector3 magneticField = Vector3.zero();
  double azimuth = 0.0;
  
  // Калибровка
  Vector3 accelBias = Vector3.zero();
  Vector3 gyroBias = Vector3.zero();
}

/// 3D вектор
class Vector3 {
  final double x;
  final double y;
  final double z;
  
  const Vector3(this.x, this.y, this.z);
  
  Vector3 operator +(Vector3 other) => Vector3(x + other.x, y + other.y, z + other.z);
  Vector3 operator -(Vector3 other) => Vector3(x - other.x, y - other.y, z - other.z);
  Vector3 operator *(double scalar) => Vector3(x * scalar, y * scalar, z * scalar);
  
  double get length => sqrt(x * x + y * y + z * z);
  
  static Vector3 zero() => const Vector3(0, 0, 0);
  
  @override
  String toString() => '($x, $y, $z)';
}

/// Позиция устройства в 2D
class Position {
  final double x;
  final double y;
  final double orientation; // Градусы
  
  Position({required this.x, required this.y, required this.orientation});
  
  Map<String, dynamic> toJson() => {
    'x': x,
    'y': y,
    'orientation': orientation,
  };
}

/// Данные IMU датчиков
class IMUData {
  final Vector3 acceleration;
  final Vector3 gyroscope;
  final Vector3 magnetometer;
  final Orientation orientation;
  
  IMUData({
    required this.acceleration,
    required this.gyroscope,
    required this.magnetometer,
    required this.orientation,
  });
  
  Map<String, dynamic> toJson() => {
    'acceleration': {
      'x': acceleration.x,
      'y': acceleration.y,
      'z': acceleration.z,
    },
    'gyroscope': {
      'x': gyroscope.x,
      'y': gyroscope.y,
      'z': gyroscope.z,
    },
    'magnetometer': {
      'x': magnetometer.x,
      'y': magnetometer.y,
      'z': magnetometer.z,
    },
    'orientation': {
      'azimuth': orientation.azimuth,
      'pitch': orientation.pitch,
      'roll': orientation.roll,
    },
  };
}

/// Ориентация устройства (Euler angles)
class Orientation {
  final double azimuth; // Градусы (0-360)
  final double pitch;   // Градусы (-180 до 180)
  final double roll;    // Градусы (-90 до 90)
  
  Orientation({required this.azimuth, required this.pitch, required this.roll});
}

/// Данные акустического радара
class AcousticRadarData {
  final double carrierMagnitude;
  final double dopplerShift;
  final String direction;
  final double distanceCm;
  final double angle;
  
  AcousticRadarData({
    required this.carrierMagnitude,
    required this.dopplerShift,
    required this.direction,
    required this.distanceCm,
    required this.angle,
  });
  
  Map<String, dynamic> toJson() => {
    'carrier_magnitude': carrierMagnitude,
    'doppler_shift': dopplerShift,
    'direction': direction,
    'distance_cm': distanceCm,
    'angle': angle,
  };
}

// WiFiRadarData и WiFiMeasurement импортированы из wifi_radar_service.dart

/// Extension для WiFiRadarData чтобы добавить метод toJson
extension WiFiRadarDataExtension on WiFiRadarData {
  Map<String, dynamic> toJson() => {
    'measurements': measurements.map((m) => {
      'ssid': m.ssid,
      'mac': m.macAddress,
      'distance_mm': m.distanceMm,
      'rssi': m.rssi,
      'frequency': m.frequency,
      'angle': 0.0, // TODO: вычислить угол из ориентации устройства
    }).toList(),
  };
}

/// Объединенные данные от всех датчиков
class FusionData {
  final int timestamp;
  final Position devicePosition;
  final WiFiRadarData? wifiData;
  final AcousticRadarData? acousticData;
  final IMUData imuData;
  
  FusionData({
    required this.timestamp,
    required this.devicePosition,
    this.wifiData,
    this.acousticData,
    required this.imuData,
  });
  
  /// Конвертирует в JSON для отправки на сервер
  String toJson() {
    final map = {
      'type': 'fusion_data',
      'timestamp': timestamp,
      'device_position': devicePosition.toJson(),
      'imu_data': imuData.toJson(),
    };
    
    if (wifiData != null) {
      map['wifi_data'] = wifiData!.toJson();
    }
    
    if (acousticData != null) {
      map['acoustic_data'] = acousticData!.toJson();
    }
    
    return jsonEncode(map);
  }
}

// Математические функции
double sqrt(double x) => x < 0 ? 0 : _sqrt(x);
double _sqrt(double x) {
  if (x == 0) return 0;
  double guess = x / 2;
  for (int i = 0; i < 10; i++) {
    guess = (guess + x / guess) / 2;
  }
  return guess;
}

double atan2(double y, double x) {
  if (x > 0) return _atan(y / x);
  if (x < 0 && y >= 0) return _atan(y / x) + 3.14159;
  if (x < 0 && y < 0) return _atan(y / x) - 3.14159;
  if (x == 0 && y > 0) return 3.14159 / 2;
  if (x == 0 && y < 0) return -3.14159 / 2;
  return 0;
}

double _atan(double x) {
  // Приближение через ряд Тейлора
  if (x.abs() > 1) {
    return (3.14159 / 2) * (x > 0 ? 1 : -1) - _atan(1 / x);
  }
  double result = 0;
  double term = x;
  for (int i = 0; i < 20; i++) {
    result += term / (2 * i + 1) * (i % 2 == 0 ? 1 : -1);
    term *= x * x;
  }
  return result;
}
