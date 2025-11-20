import 'dart:convert';
import 'package:flutter/material.dart';
import 'services/ultrasound_generator.dart';
import 'services/audio_capture_service.dart';
import 'services/network_service.dart';
import 'services/wifi_radar_service.dart';
import 'services/sensor_fusion_service.dart';

void main() {
  runApp(const AcousticRadarApp());
}

/// Главное приложение Fusion Radar.
/// 
/// Мультимодальная система картографирования помещений:
/// - Акустический радар (19 кГц) - детекция объектов
/// - Wi-Fi радар (RTT + RSSI) - детекция стен
/// - IMU датчики - позиционирование устройства
/// - SLAM алгоритм - построение карты в реальном времени
class AcousticRadarApp extends StatelessWidget {
  const AcousticRadarApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Fusion Radar - Картографирование',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: Colors.purple),
        useMaterial3: true,
      ),
      home: const RadarScreen(),
    );
  }
}

/// Главный экран управления Fusion радаром.
/// 
/// Позволяет:
/// - Запускать/останавливать систему картографирования
/// - Настраивать параметры подключения к серверу
/// - Просматривать статус работы всех компонентов
class RadarScreen extends StatefulWidget {
  const RadarScreen({super.key});

  @override
  State<RadarScreen> createState() => _RadarScreenState();
}

class _RadarScreenState extends State<RadarScreen> {
  // Сервисы
  final UltrasoundGenerator _ultrasoundGenerator = UltrasoundGenerator();
  final AudioCaptureService _audioCaptureService = AudioCaptureService();
  final NetworkService _networkService = NetworkService();
  final WiFiRadarService _wifiRadarService = WiFiRadarService();
  final SensorFusionService _fusionService = SensorFusionService();
  
  // Состояние системы
  bool _isRadarActive = false;
  String _statusMessage = 'Готов к запуску';
  
  // Настройки подключения
  final TextEditingController _serverAddressController = 
      TextEditingController(text: '192.168.0.112');
  final TextEditingController _serverPortController = 
      TextEditingController(text: '9999');
  
  @override
  void initState() {
    super.initState();
    
    // Настраиваем callback для отправки аудио данных на сервер
    _audioCaptureService.onAudioData = (audioData) {
      _networkService.sendAudioData(audioData);
    };
    
    // Настраиваем callback для Wi-Fi радара
    _wifiRadarService.onRadarData = (radarData) {
      _handleWiFiRadarData(radarData);
    };
  }
  
  /// Обработка данных Wi-Fi радара
  void _handleWiFiRadarData(WiFiRadarData data) {
    // Просто отправляем сырые данные на сервер
    // Анализ движения будет на сервере
    _sendWiFiDataToServer(data);
    
    // Обновляем статус
    setState(() {
      _statusMessage = '📡 Wi-Fi: ${data.measurements.length} точек | Акустика: активна';
    });
  }
  
  /// Отправка Wi-Fi данных на сервер
  Future<void> _sendWiFiDataToServer(WiFiRadarData data) async {
    try {
      // Отправляем каждое измерение отдельным пакетом
      // чтобы избежать превышения MTU (1400 байт)
      int sent = 0;
      for (var m in data.measurements) {
        final packet = {
          'type': 'wifi_radar',
          'timestamp': DateTime.now().millisecondsSinceEpoch,
          'measurement': {
            'ssid': m.ssid,
            'mac': m.macAddress,
            'distance_mm': m.distanceMm,
            'distance_std_dev_mm': m.distanceStdDevMm,
            'rssi': m.rssi,
            'frequency': m.frequency,
            'timestamp': m.timestamp,
          },
        };
        
        // Конвертируем в JSON строку
        final jsonString = jsonEncode(packet);
        
        // Проверяем размер
        final bytes = utf8.encode(jsonString);
        if (bytes.length > 1400) {
          print('⚠️ Пакет слишком большой: ${bytes.length} байт, пропускаем');
          continue;
        }
        
        // Отправляем через UDP
        await _networkService.sendRawData(bytes);
        sent++;
        
        // Небольшая задержка между пакетами (10 мс)
        // чтобы не перегружать сеть
        if (sent < data.measurements.length) {
          await Future.delayed(const Duration(milliseconds: 10));
        }
      }
      
      if (sent > 0) {
        print('📤 Отправлено $sent измерений на сервер');
      }
    } catch (e) {
      print('❌ Ошибка отправки Wi-Fi данных: $e');
    }
  }
  
  /// JSON сериализация через стандартную библиотеку
  String _jsonEncode(Map<String, dynamic> data) {
    return jsonEncode(data);
  }
  
  /// Запускает систему радара в режиме Fusion.
  /// 
  /// Последовательность запуска:
  /// 1. Подключение к серверу
  /// 2. Запуск Sensor Fusion (IMU датчики)
  /// 3. Запуск акустического радара (ультразвук + захват)
  /// 4. Запуск Wi-Fi радара
  /// 5. Объединение всех данных и отправка на сервер
  Future<void> _startRadar() async {
    try {
      setState(() {
        _statusMessage = 'Подключение к серверу...';
      });
      
      // 1. Подключаемся к серверу
      await _networkService.connect(
        _serverAddressController.text,
        int.parse(_serverPortController.text),
      );
      
      setState(() {
        _statusMessage = 'Калибровка IMU датчиков...\nПоложите устройство на стол';
      });
      
      // 2. Запускаем Sensor Fusion Service (IMU)
      await _fusionService.start();
      
      // Настраиваем callback для отправки fusion данных
      int packetCount = 0;
      _fusionService.onFusionData = (fusionData) {
        // Конвертируем в JSON и отправляем
        final jsonString = fusionData.toJson();
        final bytes = utf8.encode(jsonString);
        
        packetCount++;
        
        // Логируем размер первых 5 пакетов
        if (packetCount <= 5) {
          print('📦 Fusion пакет #$packetCount: ${bytes.length} байт');
          if (bytes.length > 1400) {
            print('⚠️ ВНИМАНИЕ: Пакет больше 1400 байт! Будет обрезан.');
          }
        }
        
        // Проверяем размер
        if (bytes.length > 1400) {
          print('❌ Ошибка: Fusion пакет слишком большой (${bytes.length} байт)');
          print('   Пропускаем отправку...');
          return;
        }
        
        _networkService.sendRawData(bytes);
      };
      
      setState(() {
        _statusMessage = 'Запуск акустического радара...';
      });
      
      // 3. Запускаем генерацию ультразвука
      await _ultrasoundGenerator.startTransmission();
      
      // Запускаем захват с микрофона
      await _audioCaptureService.startCapture();
      
      setState(() {
        _statusMessage = 'Запуск Wi-Fi радара...';
      });
      
      // 4. Запускаем Wi-Fi радар
      await _wifiRadarService.startScanning();
      
      // 5. Связываем данные радаров с fusion сервисом
      _wifiRadarService.onRadarData = (radarData) {
        // Обновляем fusion данные
        _fusionService.updateWiFiData(radarData);
        
        // Также отправляем отдельно для веб-графиков
        _sendWiFiDataToServer(radarData);
      };
      
      setState(() {
        _isRadarActive = true;
        _statusMessage = '✅ Fusion радар активен. Создание карты помещения...';
      });
      
      print('🎯 Система Fusion Radar запущена');
      print('   • IMU датчики: калибровка завершена');
      print('   • Акустический радар: 19 кГц');
      print('   • Wi-Fi радар: RTT + RSSI');
      print('   • Fusion: 10 Гц');
      print('   • Режим: Картографирование помещения');
    } catch (e) {
      setState(() {
        _statusMessage = '❌ Ошибка: $e';
      });
      
      print('❌ Ошибка запуска: $e');
      
      // В случае ошибки останавливаем все компоненты
      await _stopRadar();
    }
  }
  
  /// Останавливает систему радара.
  Future<void> _stopRadar() async {
    try {
      // Останавливаем все компоненты
      await _fusionService.stop();
      await _audioCaptureService.stopCapture();
      await _ultrasoundGenerator.stopTransmission();
      await _wifiRadarService.stopScanning();
      await _networkService.disconnect();
      
      setState(() {
        _isRadarActive = false;
        _statusMessage = 'Радар остановлен';
      });
      
      print('🛑 Система Fusion Radar остановлена');
    } catch (e) {
      setState(() {
        _statusMessage = '❌ Ошибка остановки: $e';
      });
    }
  }
  
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        backgroundColor: Theme.of(context).colorScheme.inversePrimary,
        title: const Text('🗺️ Fusion Radar - Картографирование'),
      ),
      body: SingleChildScrollView(
        child: Padding(
          padding: const EdgeInsets.all(16.0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
            // Индикатор состояния радара
            Card(
              color: _isRadarActive ? Colors.green[100] : Colors.grey[200],
              child: Padding(
                padding: const EdgeInsets.all(16.0),
                child: Column(
                  children: [
                    Icon(
                      _isRadarActive ? Icons.radar : Icons.radar_outlined,
                      size: 64,
                      color: _isRadarActive ? Colors.green : Colors.grey,
                    ),
                    const SizedBox(height: 8),
                    Text(
                      _statusMessage,
                      style: Theme.of(context).textTheme.titleMedium,
                      textAlign: TextAlign.center,
                    ),
                  ],
                ),
              ),
            ),
            
            const SizedBox(height: 24),
            
            // Настройки подключения
            Text(
              'Настройки сервера',
              style: Theme.of(context).textTheme.titleLarge,
            ),
            const SizedBox(height: 8),
            
            TextField(
              controller: _serverAddressController,
              decoration: const InputDecoration(
                labelText: 'IP адрес сервера',
                border: OutlineInputBorder(),
                prefixIcon: Icon(Icons.computer),
              ),
              enabled: !_isRadarActive,
            ),
            
            const SizedBox(height: 8),
            
            TextField(
              controller: _serverPortController,
              decoration: const InputDecoration(
                labelText: 'Порт',
                border: OutlineInputBorder(),
                prefixIcon: Icon(Icons.settings_ethernet),
              ),
              keyboardType: TextInputType.number,
              enabled: !_isRadarActive,
            ),
            
            const SizedBox(height: 24),
            
            // Информация о системе
            Card(
              child: Padding(
                padding: const EdgeInsets.all(16.0),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Параметры системы',
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                    const SizedBox(height: 8),
                    _buildInfoRow('Устройство', 'Samsung Galaxy S24+'),
                    _buildInfoRow('Режим', 'Fusion (Акустика + Wi-Fi + IMU)'),
                    _buildInfoRow('Акустика', '19 кГц, ±1 см, 1-2 м'),
                    _buildInfoRow('Wi-Fi', '2.4/5/6 ГГц, ±1-2 м, до 100 м'),
                    _buildInfoRow('IMU', 'Акселерометр + Гироскоп + Магнетометр'),
                    _buildInfoRow('Алгоритмы', 'SLAM + Kalman Filter + RANSAC'),
                    const SizedBox(height: 8),
                    const Text(
                      '💡 Совет: Установите громкость 70-80% и медленно перемещайтесь по комнате',
                      style: TextStyle(fontSize: 12, fontStyle: FontStyle.italic),
                    ),
                  ],
                ),
              ),
            ),
            
            const SizedBox(height: 24),
            
            // Кнопки управления
            ElevatedButton(
              onPressed: _isRadarActive ? _stopRadar : _startRadar,
              style: ElevatedButton.styleFrom(
                backgroundColor: _isRadarActive ? Colors.red : Colors.green,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(vertical: 16, horizontal: 8),
                minimumSize: const Size(double.infinity, 50),
              ),
              child: FittedBox(
                fit: BoxFit.scaleDown,
                child: Text(
                  _isRadarActive ? 'ОСТАНОВИТЬ РАДАР' : 'ЗАПУСТИТЬ РАДАР',
                  style: const TextStyle(fontSize: 16, fontWeight: FontWeight.bold),
                  textAlign: TextAlign.center,
                ),
              ),
            ),
            
            const SizedBox(height: 8),
            
            // Кнопка сброса позиции
            if (_isRadarActive)
              ElevatedButton.icon(
                onPressed: () {
                  _fusionService.resetPosition();
                  setState(() {
                    _statusMessage = '🔄 Позиция сброшена. Новая точка отсчета.';
                  });
                },
                icon: const Icon(Icons.my_location),
                label: const Text('СБРОСИТЬ ПОЗИЦИЮ'),
                style: ElevatedButton.styleFrom(
                  backgroundColor: Colors.orange,
                  foregroundColor: Colors.white,
                  padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 8),
                  minimumSize: const Size(double.infinity, 45),
                ),
              ),
              
              const SizedBox(height: 16),
            ],
          ),
        ),
      ),
    );
  }
  
  /// Вспомогательный метод для отображения информационной строки.
  Widget _buildInfoRow(String label, String value) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4.0),
      child: Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Text(label, style: const TextStyle(fontWeight: FontWeight.w500)),
          Text(value, style: const TextStyle(color: Colors.grey)),
        ],
      ),
    );
  }
  
  @override
  void dispose() {
    _fusionService.dispose();
    _ultrasoundGenerator.dispose();
    _audioCaptureService.dispose();
    _networkService.dispose();
    _wifiRadarService.dispose();
    _serverAddressController.dispose();
    _serverPortController.dispose();
    super.dispose();
  }
}
