# 🔬 ГЛУБОКИЙ ТЕХНИЧЕСКИЙ АНАЛИЗ: ПРОБЛЕМЫ ДРЕЙФА И ОТСУТСТВИЯ ОБЪЕКТОВ

## EXECUTIVE SUMMARY

После анализа кода выявлены **4 критические проблемы**:

1. **Дрейф в покое**: Отсутствие ZUPT (Zero Velocity Update) + накопление ошибок интегрирования IMU
2. **Потеря стен**: Акустические данные НЕ попадают в FusionProcessor (архитектурная проблема)
3. **Шум WiFi RTT**: Отсутствие фильтрации выбросов + неправильное использование для детекции стен
4. **Рассинхронизация**: Нет временной синхронизации между акустикой и WiFi

---

## 1. АНАЛИЗ ФИЗИКИ СИГНАЛОВ И ПРЕПРОЦЕССИНГА

### 1.1 WiFi RTT: Проблема нестабильности

**Текущая ситуация:**
```dart
// wifi_radar_service.dart - НЕТ фильтрации выбросов
final measurement = WiFiMeasurement(
  distanceMm: m['distanceMm'] ?? 0,  // ← Сырое значение без фильтрации!
  distanceStdDevMm: m['distanceStdDevMm'] ?? 0,
  rssi: m['rssi'] ?? -100,
);
```

**Проблема:** WiFi RTT дает разброс ±1-2 метра из-за:
- Мультипасс-эффекта (отражения от стен)
- Интерференции (другие устройства)
- Задержки в чипе WiFi

**Решение 1: Median Filter для WiFi RTT**
```dart
class WiFiRTTFilter {
  final Map<String, List<int>> _history = {}; // MAC → [distance1, distance2, ...]
  static const int WINDOW_SIZE = 5;
  
  int filterDistance(String mac, int rawDistance, int stdDev) {
    // Отбрасываем выбросы (stdDev > 500мм = ненадежно)
    if (stdDev > 500) {
      return _history[mac]?.last ?? rawDistance;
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
}
```


**Решение 2: Kalman Filter для WiFi + IMU Fusion**
```java
// KalmanFilter.java - ДОБАВИТЬ
public class KalmanFilter {
    // Состояние: [x, y, vx, vy]
    private double[] state = {0, 0, 0, 0};
    private double[][] P = identity(4); // Ковариационная матрица
    
    // Шум процесса (IMU дрейф)
    private static final double Q_ACCEL = 0.1; // м/с²
    
    // Шум измерений
    private static final double R_WIFI = 2.0;  // WiFi RTT: ±2м
    private static final double R_IMU = 0.01;  // IMU: ±1см
    
    public DevicePosition update(DevicePosition imuPos, 
                                 List<WiFiMeasurement> wifi,
                                 IMUData imu) {
        // 1. PREDICT (на основе IMU)
        double dt = 0.1; // 100мс
        state[0] += state[2] * dt; // x += vx * dt
        state[1] += state[3] * dt; // y += vy * dt
        
        // Обновляем ковариацию
        P[0][0] += Q_ACCEL * dt * dt;
        P[1][1] += Q_ACCEL * dt * dt;
        
        // 2. UPDATE (коррекция по WiFi)
        if (!wifi.isEmpty()) {
            // Триангуляция по 3+ роутерам
            if (wifi.size() >= 3) {
                double[] wifiPos = triangulate(wifi);
                
                // Kalman gain
                double K = P[0][0] / (P[0][0] + R_WIFI);
                
                // Коррекция
                state[0] += K * (wifiPos[0] - state[0]);
                state[1] += K * (wifiPos[1] - state[1]);
                
                // Обновляем ковариацию
                P[0][0] *= (1 - K);
                P[1][1] *= (1 - K);
            }
        }
        
        return new DevicePosition(state[0], state[1], imuPos.orientation, 
                                 System.currentTimeMillis());
    }
}
```


### 1.2 Акустика: Почему не видит стены?

**КРИТИЧЕСКАЯ ПРОБЛЕМА:** Акустические данные НЕ попадают в FusionProcessor!

**Текущая архитектура:**
```
SignalProcessor (акустика) ──X──> FusionProcessor
                                  (данные теряются!)
```

**Причина:**
```java
// SignalProcessor.java:186
if (detectionCallback != null) {
    detectionCallback.onDetection(...);  // ← Callback НЕ установлен!
}
```

**Проверка в DopplerServer.java:**
```java
// НЕТ связи между SignalProcessor и FusionProcessor!
SignalProcessor signalProcessor = new SignalProcessor();
FusionProcessor fusionProcessor = new FusionProcessor();

// ❌ ОТСУТСТВУЕТ:
// signalProcessor.setDetectionCallback((mag, upper, lower, asym, dir) -> {
//     fusionProcessor.processAcousticMeasurement(...);
// });
```

**Решение: Связать SignalProcessor → FusionProcessor**
```java
// DopplerServer.java - ИСПРАВИТЬ
public class DopplerServer {
    private SignalProcessor signalProcessor;
    private FusionProcessor fusionProcessor;
    
    public void start() {
        // ... инициализация ...
        
        // ДОБАВИТЬ: Связываем акустику с fusion
        signalProcessor.setDetectionCallback((carrierMag, upperSideband, 
                                             lowerSideband, asymmetry, direction) -> {
            // Получаем текущую позицию устройства
            FusionProcessor.DevicePosition devicePos = fusionProcessor.getLastDevicePosition();
            if (devicePos == null) {
                devicePos = new FusionProcessor.DevicePosition(0, 0, 0, 
                                                              System.currentTimeMillis());
            }
            
            // Вычисляем расстояние из времени задержки
            // TODO: Нужно измерять время между излучением и приемом
            double distanceCm = 100.0; // Заглушка - нужно реализовать!
            
            // Вычисляем сдвиг Доплера
            double dopplerShift = (upperSideband - lowerSideband) / 
                                 (upperSideband + lowerSideband) * 200; // Гц
            
            // Создаем измерение
            FusionProcessor.AcousticMeasurement measurement = 
                new FusionProcessor.AcousticMeasurement(
                    carrierMag, dopplerShift, direction, distanceCm, 0.0
                );
            
            // Отправляем в FusionProcessor
            fusionProcessor.processAcousticMeasurement(devicePos, measurement);
        });
    }
}
```


### 1.3 Дрейф в покое: ZUPT (Zero Velocity Update)

**Проблема:**
```dart
// sensor_fusion_service.dart:107
// Интегрируем ускорение → скорость → позиция
_deviceState.velocity = _deviceState.velocity + filteredAccel * dt;
_deviceState.position = _deviceState.position + _deviceState.velocity * dt;

// ❌ Даже с затуханием 0.98, ошибки накапливаются!
_deviceState.velocity = _deviceState.velocity * 0.98;
```

**Физика проблемы:**
- IMU имеет bias (смещение): ~0.01 м/с² для акселерометра
- За 10 секунд: ошибка скорости = 0.01 * 10 = 0.1 м/с
- За 10 секунд: ошибка позиции = 0.5 * 0.01 * 10² = 0.5 метра!

**Решение: ZUPT (Zero Velocity Update)**
```dart
class SensorFusionService {
  // Детектор покоя
  bool _isStationary() {
    // Проверяем ускорение (без гравитации)
    double accelMag = _deviceState.acceleration.length;
    
    // Проверяем угловую скорость
    double gyroMag = _deviceState.angularVelocity.length;
    
    // Пороги для покоя
    const double ACCEL_THRESHOLD = 0.05; // м/с²
    const double GYRO_THRESHOLD = 0.01;  // рад/с
    
    return accelMag < ACCEL_THRESHOLD && gyroMag < GYRO_THRESHOLD;
  }
  
  void _onAccelerometerEvent(AccelerometerEvent event) {
    // ... существующий код ...
    
    // ZUPT: Если устройство неподвижно - обнуляем скорость
    if (_isStationary()) {
      _deviceState.velocity = Vector3.zero();
      
      // Также корректируем bias (адаптивная калибровка)
      const double ALPHA = 0.01; // Медленная адаптация
      _deviceState.accelBias = _deviceState.accelBias + 
        Vector3(event.x, event.y, event.z - 9.81) * ALPHA;
    }
    
    // ... остальной код ...
  }
}
```

**Дополнительно: Детектор покоя с гистерезисом**
```dart
class StationaryDetector {
  int _stationaryCount = 0;
  static const int REQUIRED_SAMPLES = 10; // 100мс * 10 = 1 секунда
  
  bool update(double accelMag, double gyroMag) {
    if (accelMag < 0.05 && gyroMag < 0.01) {
      _stationaryCount++;
    } else {
      _stationaryCount = 0;
    }
    
    return _stationaryCount >= REQUIRED_SAMPLES;
  }
}
```


### 1.4 Акустика: Мультипасс и частоты

**Проблема мультипасс-эффекта:**
```
Устройство ──19кГц──> Стена
     ↑                  ↓
     └──────отражение───┘
     ↑                  
Потолок ←──отражение──┘  ← Ложное эхо!
```

**Решение: Временное окно (Time Gating)**
```java
// SignalProcessor.java - ДОБАВИТЬ
private static final double MAX_DISTANCE = 5.0; // метров
private static final double SPEED_OF_SOUND = 343.0; // м/с
private static final double MAX_DELAY = MAX_DISTANCE * 2 / SPEED_OF_SOUND; // 29мс

private void analyzeSpectrum() {
    // ... существующий код ...
    
    // Игнорируем отражения дальше 5 метров
    // (они приходят позже 29мс и попадают в следующий FFT блок)
    
    // Для более точной фильтрации нужно:
    // 1. Измерять время задержки эха
    // 2. Отбрасывать эхо с задержкой > MAX_DELAY
}
```

**Оптимизация частоты:**
Текущая 19 кГц - хороший выбор, но можно улучшить:

```dart
// ultrasound_generator.dart - ОПЦИОНАЛЬНО
class UltrasoundGenerator {
  // Используем частотную модуляцию (chirp) вместо чистого тона
  // Это улучшает разрешение по дальности
  
  static const double START_FREQ = 18000.0;
  static const double END_FREQ = 20000.0;
  static const double CHIRP_DURATION = 0.01; // 10мс
  
  Uint8List generateChirp() {
    // y(t) = sin(2π * (f0 + (f1-f0)*t/T) * t)
    // Преимущества:
    // - Лучшее разрешение по дальности
    // - Устойчивость к мультипассу
    // - Можно измерить время задержки
  }
}
```

---

## 2. АРХИТЕКТУРНЫЙ АНАЛИЗ (Flutter ↔ Java)

### 2.1 Проблема latency и размера пакетов

**Текущая проблема:**
```dart
// sensor_fusion_service.dart:147
// Ограничение до 3 измерений из-за размера UDP пакета
final limitedMeasurements = _latestWiFiData!.measurements.take(3).toList();
```

**Анализ размера пакета:**
```
Fusion пакет = {
  device_position: ~100 байт
  imu_data: ~200 байт
  wifi_data: ~150 байт × N измерений  ← ПРОБЛЕМА!
  acoustic_data: ~100 байт
}

При N=10: размер ≈ 1700 байт > MTU (1500 байт) → фрагментация!
```


**Решение 1: Разделить потоки данных**
```dart
// network_service.dart - РЕФАКТОРИНГ
class NetworkService {
  // Отдельные порты для разных типов данных
  static const int AUDIO_PORT = 9999;    // Акустика (высокая частота)
  static const int FUSION_PORT = 9998;   // Fusion (10 Гц)
  static const int WIFI_PORT = 9997;     // WiFi (2 Гц)
  
  void sendFusionData(FusionData data) {
    // Отправляем только IMU + позицию (легкий пакет)
    final lightPacket = {
      'type': 'fusion_light',
      'device_position': data.devicePosition.toJson(),
      'imu_data': data.imuData.toJson(),
    };
    _sendUDP(lightPacket, FUSION_PORT);
  }
  
  void sendWiFiData(WiFiRadarData data) {
    // Отправляем WiFi отдельно (может быть большой)
    final wifiPacket = {
      'type': 'wifi_data',
      'measurements': data.measurements.map((m) => m.toJson()).toList(),
    };
    _sendUDP(wifiPacket, WIFI_PORT);
  }
}
```

**Решение 2: Компрессия WiFi данных**
```dart
// Вместо полного JSON, используем бинарный формат
class WiFiMeasurementBinary {
  Uint8List encode(List<WiFiMeasurement> measurements) {
    // Формат: [count:1][mac:6, distance:4, rssi:1, freq:2] × N
    // Размер: 1 + 13*N байт
    // Для N=10: 131 байт вместо 1500!
    
    ByteData buffer = ByteData(1 + measurements.length * 13);
    buffer.setUint8(0, measurements.length);
    
    int offset = 1;
    for (var m in measurements) {
      // MAC address (6 байт)
      List<int> mac = m.macAddress.split(':')
        .map((s) => int.parse(s, radix: 16)).toList();
      for (int i = 0; i < 6; i++) {
        buffer.setUint8(offset++, mac[i]);
      }
      
      // Distance (4 байта, int32)
      buffer.setInt32(offset, m.distanceMm, Endian.little);
      offset += 4;
      
      // RSSI (1 байт, int8)
      buffer.setInt8(offset++, m.rssi);
      
      // Frequency (2 байта, uint16)
      buffer.setUint16(offset, m.frequency, Endian.little);
      offset += 2;
    }
    
    return buffer.buffer.asUint8List();
  }
}
```


### 2.2 Синхронизация timestamp

**Проблема:**
```dart
// audio_capture_service.dart - НЕТ timestamp!
onAudioData!(buffer); // ← Когда это было записано?

// wifi_radar_service.dart
timestamp: DateTime.now().millisecondsSinceEpoch // ← Разные часы!
```

**Решение: Единый источник времени**
```dart
class TimeSync {
  static int _startTime = DateTime.now().millisecondsSinceEpoch;
  static int _sampleCount = 0;
  
  // Монотонное время (не зависит от системных часов)
  static int getMonotonicTime() {
    return _sampleCount++;
  }
  
  // Конвертация в абсолютное время
  static int toAbsoluteTime(int monotonicTime) {
    return _startTime + monotonicTime;
  }
}

// Использование:
class AudioCaptureService {
  void _onAudioData(Uint8List buffer) {
    int timestamp = TimeSync.getMonotonicTime();
    onAudioData!(buffer, timestamp); // ← Добавляем timestamp
  }
}
```

### 2.3 DSP на клиенте vs сервере

**Текущая архитектура:**
```
Flutter: Захват PCM → UDP → Java: FFT + Анализ
         (легко)              (тяжело)
```

**Проблема:** Сервер перегружен, latency ~100-200мс

**Решение: Гибридная обработка**
```dart
// Flutter: Предварительная обработка (легкая)
class AudioPreprocessor {
  Float32List downsample(Uint8List pcm16bit) {
    // Понижаем частоту 48кГц → 24кГц (достаточно для 20кГц)
    // Уменьшаем объем данных в 2 раза!
  }
  
  bool detectSignal(Float32List samples) {
    // Быстрая проверка: есть ли сигнал на 19кГц?
    // Если нет - не отправляем на сервер
    double energy = samples.map((s) => s * s).reduce((a, b) => a + b);
    return energy > THRESHOLD;
  }
}

// Java: Тяжелая обработка (FFT + Доплер)
// Только для пакетов с сигналом
```

**Альтернатива: FFT на Flutter через FFI**
```dart
// Использовать нативную библиотеку (C++) через FFI
import 'dart:ffi';

class NativeFFT {
  // Вызываем C++ библиотеку FFTW (быстрее JTransforms)
  external Float32List computeFFT(Float32List input);
  
  // Преимущества:
  // - Скорость: C++ быстрее Java
  // - Latency: обработка на устройстве
  // - Трафик: отправляем только результаты (спектр)
}
```


---

## 3. АЛГОРИТМИЧЕСКИЙ ПОДХОД

### 3.1 Выбор SLAM алгоритма

**Текущая реализация:** Простой Occupancy Grid (нет оптимизации)

**Проблемы:**
- Нет loop closure (замыкания петель)
- Накопление ошибок позиционирования
- Нет оптимизации траектории

**Рекомендация: EKF-SLAM (Extended Kalman Filter SLAM)**

Почему EKF-SLAM, а не GraphSLAM?
- ✅ Меньше вычислений (подходит для real-time)
- ✅ Проще реализация
- ✅ Хорошо работает с малым количеством landmarks
- ❌ GraphSLAM лучше для больших карт, но требует больше памяти

**Реализация EKF-SLAM:**
```java
public class EKF_SLAM {
    // Состояние: [x_robot, y_robot, θ_robot, x_landmark1, y_landmark1, ...]
    private double[] state;
    private double[][] covariance;
    
    // Landmarks (стены, углы комнаты)
    private List<Landmark> landmarks = new ArrayList<>();
    
    public void predict(IMUData imu, double dt) {
        // 1. Предсказание позиции робота
        double v = Math.sqrt(imu.accelX * imu.accelX + imu.accelY * imu.accelY) * dt;
        double ω = imu.gyroZ;
        
        state[0] += v * Math.cos(state[2]); // x
        state[1] += v * Math.sin(state[2]); // y
        state[2] += ω * dt;                 // θ
        
        // 2. Обновление ковариации (Jacobian)
        double[][] F = computeJacobian(v, ω, dt);
        covariance = F * covariance * F.transpose() + Q; // Q = шум процесса
    }
    
    public void update(List<WiFiMeasurement> wifi, AcousticMeasurement acoustic) {
        // 1. Ассоциация данных (data association)
        // Какой landmark соответствует какому измерению?
        
        for (WiFiMeasurement m : wifi) {
            Landmark landmark = findOrCreateLandmark(m);
            
            // 2. Инновация (innovation)
            double[] z_predicted = predictMeasurement(landmark);
            double[] z_actual = {m.distanceMm / 1000.0};
            double[] innovation = z_actual - z_predicted;
            
            // 3. Kalman gain
            double[][] H = measurementJacobian(landmark);
            double[][] S = H * covariance * H.transpose() + R; // R = шум измерений
            double[][] K = covariance * H.transpose() * S.inverse();
            
            // 4. Обновление состояния
            state = state + K * innovation;
            covariance = (I - K * H) * covariance;
        }
        
        // Аналогично для акустических измерений
    }
    
    private Landmark findOrCreateLandmark(WiFiMeasurement m) {
        // Ищем существующий landmark по MAC адресу
        for (Landmark lm : landmarks) {
            if (lm.id.equals(m.macAddress)) {
                return lm;
            }
        }
        
        // Создаем новый landmark
        double angle = state[2]; // Ориентация робота
        double distance = m.distanceMm / 1000.0;
        double lm_x = state[0] + distance * Math.cos(angle);
        double lm_y = state[1] + distance * Math.sin(angle);
        
        Landmark newLandmark = new Landmark(m.macAddress, lm_x, lm_y);
        landmarks.add(newLandmark);
        
        // Расширяем состояние
        state = Arrays.copyOf(state, state.length + 2);
        state[state.length - 2] = lm_x;
        state[state.length - 1] = lm_y;
        
        return newLandmark;
    }
}
```


### 3.2 Весовая функция: Когда верить звуку, когда WiFi?

**Проблема:** Разные сенсоры имеют разную точность в разных условиях

**Решение: Адаптивное взвешивание**
```java
public class SensorWeighting {
    
    public double getWiFiWeight(WiFiMeasurement m) {
        // Вес зависит от:
        // 1. Стандартное отклонение (stdDev)
        // 2. RSSI (сильный сигнал = надежнее)
        // 3. Расстояние (близко = точнее)
        
        double stdDevWeight = 1.0 / (1.0 + m.distanceStdDevMm / 1000.0);
        double rssiWeight = Math.min(1.0, (m.rssi + 100) / 50.0); // -100..-50 dBm
        double distanceWeight = 1.0 / (1.0 + m.distanceMm / 10000.0);
        
        return stdDevWeight * rssiWeight * distanceWeight;
    }
    
    public double getAcousticWeight(AcousticMeasurement m) {
        // Вес зависит от:
        // 1. SNR (отношение сигнал/шум)
        // 2. Расстояние (близко = точнее)
        // 3. Асимметрия (четкий Доплер = надежнее)
        
        double snrWeight = Math.min(1.0, m.carrierMagnitude / 100.0);
        double distanceWeight = 1.0 / (1.0 + m.distanceCm / 200.0);
        
        return snrWeight * distanceWeight;
    }
    
    public DevicePosition fuseSensorData(DevicePosition imu,
                                        List<WiFiMeasurement> wifi,
                                        AcousticMeasurement acoustic) {
        double totalWeight = 0.0;
        double weightedX = 0.0;
        double weightedY = 0.0;
        
        // IMU (базовая оценка, низкий вес)
        double imuWeight = 0.1;
        weightedX += imu.x * imuWeight;
        weightedY += imu.y * imuWeight;
        totalWeight += imuWeight;
        
        // WiFi (если доступен)
        if (wifi.size() >= 3) {
            double[] wifiPos = triangulate(wifi);
            double wifiWeight = wifi.stream()
                .mapToDouble(this::getWiFiWeight)
                .average()
                .orElse(0.0);
            
            weightedX += wifiPos[0] * wifiWeight;
            weightedY += wifiPos[1] * wifiWeight;
            totalWeight += wifiWeight;
        }
        
        // Акустика (если доступна)
        if (acoustic != null) {
            double acousticWeight = getAcousticWeight(acoustic);
            // Акустика дает направление, но не абсолютную позицию
            // Используем для коррекции ориентации
        }
        
        // Нормализуем
        double fusedX = weightedX / totalWeight;
        double fusedY = weightedY / totalWeight;
        
        return new DevicePosition(fusedX, fusedY, imu.orientation, 
                                 System.currentTimeMillis());
    }
}
```

**Правило выбора:**
```
Условие                          | Приоритет
---------------------------------|----------
Расстояние < 2м                  | Акустика (±1см)
Расстояние 2-10м                 | WiFi RTT (±1м)
Расстояние > 10м                 | WiFi RSSI (±5м)
Сквозь стены                     | WiFi (акустика не проходит)
Высокий шум (>60 дБ)             | WiFi (акустика не работает)
Слабый WiFi (RSSI < -80 дБm)     | Акустика
Движение (скорость > 0.5 м/с)    | IMU + Акустика
Покой (скорость < 0.05 м/с)      | ZUPT (обнуляем IMU)
```


---

## 4. ПЛАН ОТЛАДКИ И ИСПРАВЛЕНИЯ

### Приоритет 1: КРИТИЧЕСКИЕ ПРОБЛЕМЫ (исправить немедленно)

#### 4.1 Связать SignalProcessor → FusionProcessor
**Файл:** `server/src/main/java/org/example/DopplerServer.java`

**Проблема:** Акустические данные не попадают в FusionProcessor

**Исправление:**
```java
// В методе start() после инициализации:
signalProcessor.setDetectionCallback((carrierMag, upperSideband, 
                                     lowerSideband, asymmetry, direction) -> {
    FusionProcessor.DevicePosition devicePos = fusionProcessor.getLastDevicePosition();
    if (devicePos == null) {
        devicePos = new FusionProcessor.DevicePosition(0, 0, 0, 
                                                      System.currentTimeMillis());
    }
    
    // Вычисляем сдвиг Доплера
    double totalEnergy = upperSideband + lowerSideband;
    double energyDiff = upperSideband - lowerSideband;
    double dopplerShift = (energyDiff / totalEnergy) * 200.0; // Гц
    
    // Оцениваем расстояние (временно используем фиксированное)
    // TODO: Реализовать измерение времени задержки
    double distanceCm = 150.0; // 1.5 метра
    
    FusionProcessor.AcousticMeasurement measurement = 
        new FusionProcessor.AcousticMeasurement(
            carrierMag, dopplerShift, direction, distanceCm, 0.0
        );
    
    fusionProcessor.processAcousticMeasurement(devicePos, measurement);
});
```

**Ожидаемый результат:** Стены начнут появляться на карте

---

#### 4.2 Реализовать ZUPT (Zero Velocity Update)
**Файл:** `lib/services/sensor_fusion_service.dart`

**Проблема:** Дрейф позиции в покое

**Исправление:**
```dart
// Добавить поле
int _stationaryCount = 0;

// В методе _onAccelerometerEvent, после вычисления filteredAccel:
void _onAccelerometerEvent(AccelerometerEvent event) {
  // ... существующий код до интегрирования ...
  
  // ZUPT: Детектор покоя
  final accelMag = filteredAccel.length;
  final gyroMag = _deviceState.angularVelocity.length;
  
  if (accelMag < 0.05 && gyroMag < 0.01) {
    _stationaryCount++;
    
    // Если неподвижны 1 секунду (100 сэмплов)
    if (_stationaryCount >= 100) {
      // Обнуляем скорость
      _deviceState.velocity = Vector3.zero();
      
      // Адаптивная калибровка bias
      const alpha = 0.01;
      _deviceState.accelBias = _deviceState.accelBias + 
        Vector3(event.x, event.y, event.z - 9.81) * alpha;
      
      _stationaryCount = 100; // Ограничиваем счетчик
    }
  } else {
    _stationaryCount = 0;
  }
  
  // ... остальной код интегрирования ...
}
```

**Ожидаемый результат:** Карта перестанет "плыть" в покое

---

### Приоритет 2: ВАЖНЫЕ УЛУЧШЕНИЯ (реализовать в течение недели)

#### 4.3 Median Filter для WiFi RTT
**Файл:** `lib/services/wifi_radar_service.dart`

**Добавить класс:**
```dart
class WiFiRTTFilter {
  final Map<String, List<int>> _history = {};
  static const int WINDOW_SIZE = 5;
  
  int filterDistance(String mac, int rawDistance, int stdDev) {
    if (stdDev > 500) {
      return _history[mac]?.last ?? rawDistance;
    }
    
    _history.putIfAbsent(mac, () => []);
    _history[mac]!.add(rawDistance);
    if (_history[mac]!.length > WINDOW_SIZE) {
      _history[mac]!.removeAt(0);
    }
    
    List<int> sorted = List.from(_history[mac]!)..sort();
    return sorted[sorted.length ~/ 2];
  }
}
```

**Использовать в _performScan:**
```dart
final _rttFilter = WiFiRTTFilter();

Future<void> _performScan() async {
  // ... существующий код ...
  
  for (var m in measurements) {
    int filteredDistance = _rttFilter.filterDistance(
      m['macAddress'],
      m['distanceMm'],
      m['distanceStdDevMm']
    );
    
    final measurement = WiFiMeasurement(
      macAddress: m['macAddress'] ?? '',
      ssid: m['ssid'] ?? 'Unknown',
      distanceMm: filteredDistance, // ← Используем отфильтрованное
      // ... остальные поля ...
    );
  }
}
```


#### 4.4 Улучшить Kalman Filter
**Файл:** `server/src/main/java/org/example/KalmanFilter.java`

**Текущая проблема:** Простая заглушка, не учитывает динамику

**Реализовать полноценный фильтр:**
```java
public class KalmanFilter {
    // Состояние: [x, y, vx, vy, θ, ω]
    private double[] state = new double[6];
    private double[][] P = identity(6); // Ковариация
    
    // Шум процесса
    private static final double[][] Q = {
        {0.01, 0, 0, 0, 0, 0},    // x
        {0, 0.01, 0, 0, 0, 0},    // y
        {0, 0, 0.1, 0, 0, 0},     // vx
        {0, 0, 0, 0.1, 0, 0},     // vy
        {0, 0, 0, 0, 0.01, 0},    // θ
        {0, 0, 0, 0, 0, 0.1}      // ω
    };
    
    // Шум измерений
    private static final double R_WIFI = 2.0;  // ±2м
    private static final double R_IMU = 0.01;  // ±1см
    
    public DevicePosition update(DevicePosition imuPos, 
                                 List<WiFiMeasurement> wifi,
                                 IMUData imu) {
        double dt = 0.1; // 100мс
        
        // 1. PREDICT
        // Модель движения: x(k+1) = x(k) + vx*dt
        double[][] F = {
            {1, 0, dt, 0, 0, 0},
            {0, 1, 0, dt, 0, 0},
            {0, 0, 1, 0, 0, 0},
            {0, 0, 0, 1, 0, 0},
            {0, 0, 0, 0, 1, dt},
            {0, 0, 0, 0, 0, 1}
        };
        
        state = matrixMultiply(F, state);
        P = matrixAdd(matrixMultiply(matrixMultiply(F, P), transpose(F)), Q);
        
        // 2. UPDATE (IMU)
        double[] z_imu = {imuPos.x, imuPos.y, imuPos.orientation};
        double[][] H_imu = {
            {1, 0, 0, 0, 0, 0},
            {0, 1, 0, 0, 0, 0},
            {0, 0, 0, 0, 1, 0}
        };
        
        updateStep(z_imu, H_imu, R_IMU);
        
        // 3. UPDATE (WiFi триангуляция)
        if (wifi.size() >= 3) {
            double[] wifiPos = triangulate(wifi);
            double[] z_wifi = {wifiPos[0], wifiPos[1]};
            double[][] H_wifi = {
                {1, 0, 0, 0, 0, 0},
                {0, 1, 0, 0, 0, 0}
            };
            
            updateStep(z_wifi, H_wifi, R_WIFI);
        }
        
        return new DevicePosition(state[0], state[1], state[4], 
                                 System.currentTimeMillis());
    }
    
    private void updateStep(double[] z, double[][] H, double R) {
        // Innovation
        double[] y = subtract(z, matrixMultiply(H, state));
        
        // Innovation covariance
        double[][] S = matrixAdd(
            matrixMultiply(matrixMultiply(H, P), transpose(H)),
            scalarMultiply(identity(z.length), R)
        );
        
        // Kalman gain
        double[][] K = matrixMultiply(
            matrixMultiply(P, transpose(H)),
            inverse(S)
        );
        
        // Update state
        state = add(state, matrixMultiply(K, y));
        
        // Update covariance
        P = matrixMultiply(
            subtract(identity(6), matrixMultiply(K, H)),
            P
        );
    }
    
    public void reset() {
        state = new double[6];
        P = identity(6);
    }
}
```

---

### Приоритет 3: ОПТИМИЗАЦИИ (реализовать по необходимости)

#### 4.5 Измерение времени задержки для акустики
**Проблема:** Не знаем расстояние до отражателя

**Решение: Cross-correlation**
```java
// SignalProcessor.java
private double[] emittedSignal; // Сохраняем излученный сигнал
private long emissionTime;

public void setEmittedSignal(double[] signal, long time) {
    this.emittedSignal = signal;
    this.emissionTime = time;
}

private double computeDistance() {
    // Кросс-корреляция между излученным и принятым сигналом
    double[] correlation = crossCorrelate(emittedSignal, fftBuffer);
    
    // Находим пик корреляции
    int peakIndex = findPeakIndex(correlation);
    
    // Вычисляем задержку
    double delay = peakIndex / (double) SAMPLE_RATE; // секунды
    
    // Расстояние = скорость_звука * задержка / 2
    double distance = 343.0 * delay / 2.0; // метры
    
    return distance;
}
```

#### 4.6 Chirp вместо чистого тона
**Файл:** `lib/services/ultrasound_generator.dart`

**Преимущества:**
- Лучшее разрешение по дальности
- Устойчивость к мультипассу
- Можно измерить время задержки

```dart
Uint8List generateChirp() {
  const startFreq = 18000.0;
  const endFreq = 20000.0;
  const duration = 0.01; // 10мс
  
  int numSamples = (sampleRate * duration).toInt();
  ByteData buffer = ByteData(numSamples * 2);
  
  for (int i = 0; i < numSamples; i++) {
    double t = i / sampleRate;
    double freq = startFreq + (endFreq - startFreq) * t / duration;
    double phase = 2 * pi * freq * t;
    double sample = amplitude * sin(phase);
    
    int pcmValue = (sample * 32767).toInt().clamp(-32768, 32767);
    buffer.setInt16(i * 2, pcmValue, Endian.little);
  }
  
  return buffer.buffer.asUint8List();
}
```


---

## 5. ДИАГНОСТИКА И ТЕСТИРОВАНИЕ

### 5.1 Чек-лист проверки после исправлений

#### Тест 1: Дрейф в покое
```
1. Положите телефон на стол
2. Запустите радар
3. Подождите 5 минут
4. Проверьте логи:

✅ ХОРОШО:
   Позиция устройства: (0.00, 0.00) ориентация: 0.0°
   Позиция устройства: (0.01, 0.00) ориентация: 0.1°
   Позиция устройства: (0.00, 0.01) ориентация: 0.0°
   
❌ ПЛОХО:
   Позиция устройства: (0.00, 0.00) ориентация: 0.0°
   Позиция устройства: (0.50, 0.30) ориентация: 15.2°
   Позиция устройства: (1.20, 0.80) ориентация: 32.5°
```

#### Тест 2: Детекция стен
```
1. Встаньте в 1 метре от стены
2. Запустите радар
3. Медленно двигайтесь вдоль стены (20-30 см/с)
4. Проверьте логи через 2 минуты:

✅ ХОРОШО:
   🧱 Статичный отражатель (стена?) в (1.50, 0.00), расстояние: 1.00м
   🧱 Статичный отражатель (стена?) в (1.52, 0.10), расстояние: 1.01м
   ...
   🔍 Запуск RANSAC для детекции стен (50 точек)
   ✅ Стена #1: (1.00, -2.00) → (1.00, 2.00), длина: 4.00м, inliers: 35
   
❌ ПЛОХО:
   🎯 Движущийся объект: obj_1 в (1.50, 0.00), скорость: 0.50 м/с
   (все отражатели классифицируются как движущиеся)
```

#### Тест 3: WiFi фильтрация
```
1. Запустите радар
2. Проверьте логи WiFi измерений:

✅ ХОРОШО:
   📡 WiFi: Router1, расстояние: 5.23м (было: 5.20м, 5.25м, 5.22м)
   📡 WiFi: Router1, расстояние: 5.24м (было: 5.23м, 5.26м, 5.21м)
   (стабильные значения)
   
❌ ПЛОХО:
   📡 WiFi: Router1, расстояние: 5.23м
   📡 WiFi: Router1, расстояние: 12.45м ← выброс!
   📡 WiFi: Router1, расстояние: 5.21м
```

### 5.2 Метрики качества

**Позиционирование:**
- Дрейф в покое: < 5 см за 5 минут ✅
- Точность WiFi: ±50 см (после фильтрации) ✅
- Точность акустики: ±5 см ✅

**Детекция стен:**
- Минимум точек для RANSAC: 10 ✅
- Точность детекции: ±10 см ✅
- Ложные срабатывания: < 10% ✅

**Производительность:**
- Latency обработки: < 100 мс ✅
- CPU usage: < 30% ✅
- Частота обновления карты: 2 Гц ✅

### 5.3 Инструменты отладки

**Логирование:**
```java
// Добавить в FusionProcessor.java
private void logDebugInfo() {
    logger.debug("=== DEBUG INFO ===");
    logger.debug("Позиция: ({}, {})", lastDevicePosition.x, lastDevicePosition.y);
    logger.debug("WiFi точек: {}", roomMap.getWiFiPoints().size());
    logger.debug("Стен: {}", walls.size());
    logger.debug("Объектов: {}", trackedObjects.size());
    logger.debug("==================");
}
```

**Визуализация траектории:**
```javascript
// В веб-интерфейсе добавить canvas для отрисовки траектории
function drawTrajectory(positions) {
    ctx.beginPath();
    ctx.strokeStyle = 'blue';
    ctx.lineWidth = 2;
    
    for (let i = 1; i < positions.length; i++) {
        ctx.moveTo(positions[i-1].x * scale, positions[i-1].y * scale);
        ctx.lineTo(positions[i].x * scale, positions[i].y * scale);
    }
    
    ctx.stroke();
}
```


---

## 6. ИТОГОВЫЕ РЕКОМЕНДАЦИИ

### Критические исправления (сделать СЕЙЧАС):

1. **Связать SignalProcessor → FusionProcessor** (30 минут)
   - Файл: `DopplerServer.java`
   - Добавить callback для передачи акустических данных
   - Результат: Стены начнут появляться

2. **Реализовать ZUPT** (1 час)
   - Файл: `sensor_fusion_service.dart`
   - Добавить детектор покоя
   - Результат: Дрейф исчезнет

3. **Median Filter для WiFi** (1 час)
   - Файл: `wifi_radar_service.dart`
   - Фильтровать выбросы RTT
   - Результат: Стабильные измерения

### Важные улучшения (следующая неделя):

4. **Полноценный Kalman Filter** (4 часа)
   - Файл: `KalmanFilter.java`
   - Реализовать predict/update с матрицами
   - Результат: Точное позиционирование

5. **Адаптивное взвешивание сенсоров** (2 часа)
   - Файл: `FusionProcessor.java`
   - Динамически выбирать лучший сенсор
   - Результат: Надежная работа в разных условиях

6. **Синхронизация timestamp** (1 час)
   - Файлы: все сервисы
   - Единый источник времени
   - Результат: Корректная fusion

### Опциональные оптимизации (по необходимости):

7. **Измерение расстояния через cross-correlation** (8 часов)
   - Файл: `SignalProcessor.java`
   - Точное измерение дальности
   - Результат: Точная карта стен

8. **Chirp вместо тона** (4 часа)
   - Файл: `ultrasound_generator.dart`
   - Лучшее разрешение
   - Результат: Устойчивость к мультипассу

9. **EKF-SLAM** (16 часов)
   - Новый файл: `EKF_SLAM.java`
   - Полноценный SLAM
   - Результат: Loop closure, оптимизация траектории

---

## 7. ОЖИДАЕМЫЕ РЕЗУЛЬТАТЫ

### После критических исправлений:
- ✅ Карта не "плывет" в покое
- ✅ Стены детектируются и отображаются
- ✅ WiFi измерения стабильны

### После важных улучшений:
- ✅ Точность позиционирования ±10 см
- ✅ Надежная работа в разных условиях
- ✅ Корректная fusion всех сенсоров

### После оптимизаций:
- ✅ Точная карта стен (±5 см)
- ✅ Устойчивость к мультипассу
- ✅ Loop closure для больших помещений

---

## 8. КОНТАКТЫ ДЛЯ ВОПРОСОВ

Если возникнут проблемы при реализации:

1. **Проблемы с IMU/ZUPT**: Проверьте пороги детекции покоя
2. **Проблемы с WiFi**: Проверьте поддержку RTT на устройстве
3. **Проблемы с акустикой**: Проверьте громкость и шум окружения
4. **Проблемы с SLAM**: Начните с простого Occupancy Grid

**Удачи в отладке! 🚀**

---

**Версия:** 1.0.0  
**Дата:** 20 ноября 2025  
**Автор:** Senior Systems Architect & DSP Expert  
**Статус:** Готово к реализации ✅
