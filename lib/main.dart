import 'dart:convert';
import 'package:flutter/material.dart';
import 'services/ultrasound_generator.dart';
import 'services/audio_capture_service.dart';
import 'services/network_service.dart';
import 'services/wifi_radar_service.dart';

void main() {
  runApp(const AcousticRadarApp());
}

/// Главное приложение Acoustic Doppler Radar.
/// 
/// Превращает смартфон в активный сонар для детекции движения
/// с использованием эффекта Доплера на ультразвуковых частотах.
class AcousticRadarApp extends StatelessWidget {
  const AcousticRadarApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Acoustic Doppler Radar',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: Colors.blue),
        useMaterial3: true,
      ),
      home: const RadarScreen(),
    );
  }
}

/// Главный экран управления радаром.
/// 
/// Позволяет запускать/останавливать систему и настраивать
/// параметры подключения к серверу.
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
  
  // Состояние системы
  bool _isRadarActive = false;
  bool _isWiFiRadarActive = false;
  String _statusMessage = 'Готов к запуску';
  String _wifiStatusMessage = 'Wi-Fi радар готов';
  
  // Режим работы
  String _radarMode = 'acoustic'; // 'acoustic' или 'wifi'
  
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
      _wifiStatusMessage = '📡 Отправка данных... (${data.measurements.length} точек)';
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
  
  /// Запускает систему радара.
  /// 
  /// Последовательность запуска:
  /// 1. Подключение к серверу
  /// 2. Запуск генерации ультразвука (передатчик)
  /// 3. Запуск захвата аудио (приемник)
  Future<void> _startRadar() async {
    try {
      setState(() {
        _statusMessage = 'Подключение к серверу...';
      });
      
      // Подключаемся к серверу
      await _networkService.connect(
        _serverAddressController.text,
        int.parse(_serverPortController.text),
      );
      
      setState(() {
        _statusMessage = 'Запуск ультразвуковой передачи...';
      });
      
      // Запускаем генерацию ультразвука
      await _ultrasoundGenerator.startTransmission();
      
      setState(() {
        _statusMessage = 'Запуск захвата аудио...';
      });
      
      // Запускаем захват с микрофона
      await _audioCaptureService.startCapture();
      
      setState(() {
        _isRadarActive = true;
        _statusMessage = '✅ Радар активен. Детекция движения...';
      });
      
      print('🎯 Система Acoustic Doppler Radar запущена');
    } catch (e) {
      setState(() {
        _statusMessage = '❌ Ошибка: $e';
      });
      
      // В случае ошибки останавливаем все компоненты
      await _stopRadar();
    }
  }
  
  /// Останавливает систему радара.
  Future<void> _stopRadar() async {
    try {
      // Останавливаем все компоненты
      await _audioCaptureService.stopCapture();
      await _ultrasoundGenerator.stopTransmission();
      await _networkService.disconnect();
      
      setState(() {
        _isRadarActive = false;
        _statusMessage = 'Радар остановлен';
      });
      
      print('🛑 Система Acoustic Doppler Radar остановлена');
    } catch (e) {
      setState(() {
        _statusMessage = '❌ Ошибка остановки: $e';
      });
    }
  }
  
  /// Запускает Wi-Fi радар
  Future<void> _startWiFiRadar() async {
    try {
      setState(() {
        _wifiStatusMessage = 'Проверка доступности Wi-Fi RTT...';
      });
      
      // Проверяем доступность
      final available = await _wifiRadarService.isAvailable();
      if (!available) {
        setState(() {
          _wifiStatusMessage = '❌ Wi-Fi RTT недоступен на этом устройстве';
        });
        return;
      }
      
      setState(() {
        _wifiStatusMessage = 'Подключение к серверу...';
      });
      
      // Подключаемся к серверу
      await _networkService.connect(
        _serverAddressController.text,
        int.parse(_serverPortController.text),
      );
      
      setState(() {
        _wifiStatusMessage = 'Запуск Wi-Fi сканирования...';
      });
      
      // Запускаем Wi-Fi радар
      await _wifiRadarService.startScanning();
      
      setState(() {
        _isWiFiRadarActive = true;
        _wifiStatusMessage = '✅ Wi-Fi радар активен. Детекция движения...';
      });
      
      print('📡 Wi-Fi Radar запущен');
    } catch (e) {
      setState(() {
        _wifiStatusMessage = '❌ Ошибка: $e';
      });
      
      await _stopWiFiRadar();
    }
  }
  
  /// Останавливает Wi-Fi радар
  Future<void> _stopWiFiRadar() async {
    try {
      await _wifiRadarService.stopScanning();
      await _networkService.disconnect();
      
      setState(() {
        _isWiFiRadarActive = false;
        _wifiStatusMessage = 'Wi-Fi радар остановлен';
      });
      
      print('🛑 Wi-Fi Radar остановлен');
    } catch (e) {
      setState(() {
        _wifiStatusMessage = '❌ Ошибка остановки: $e';
      });
    }
  }
  
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        backgroundColor: Theme.of(context).colorScheme.inversePrimary,
        title: const Text('Acoustic Doppler Radar'),
      ),
      body: SingleChildScrollView(
        child: Padding(
          padding: const EdgeInsets.all(16.0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
            // Переключатель режима
            Card(
              color: Colors.blue[50],
              child: Padding(
                padding: const EdgeInsets.all(16.0),
                child: Column(
                  children: [
                    Text(
                      'Режим работы',
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                    const SizedBox(height: 12),
                    SegmentedButton<String>(
                      segments: const [
                        ButtonSegment(
                          value: 'acoustic',
                          label: Text('🔊 Акустика'),
                          icon: Icon(Icons.graphic_eq),
                        ),
                        ButtonSegment(
                          value: 'wifi',
                          label: Text('📡 Wi-Fi'),
                          icon: Icon(Icons.wifi),
                        ),
                      ],
                      selected: {_radarMode},
                      onSelectionChanged: (Set<String> newSelection) {
                        setState(() {
                          _radarMode = newSelection.first;
                        });
                      },
                    ),
                  ],
                ),
              ),
            ),
            
            const SizedBox(height: 16),
            
            // Индикатор состояния акустического радара
            if (_radarMode == 'acoustic')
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
            
            // Индикатор состояния Wi-Fi радара
            if (_radarMode == 'wifi')
              Card(
                color: _isWiFiRadarActive ? Colors.blue[100] : Colors.grey[200],
                child: Padding(
                  padding: const EdgeInsets.all(16.0),
                  child: Column(
                    children: [
                      Icon(
                        _isWiFiRadarActive ? Icons.wifi : Icons.wifi_outlined,
                        size: 64,
                        color: _isWiFiRadarActive ? Colors.blue : Colors.grey,
                      ),
                      const SizedBox(height: 8),
                      Text(
                        _wifiStatusMessage,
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
                    if (_radarMode == 'acoustic') ...[
                      _buildInfoRow('Несущая частота', '19 кГц'),
                      _buildInfoRow('Частота дискретизации', '48 кГц'),
                      _buildInfoRow('Формат аудио', '16-bit PCM Mono'),
                      _buildInfoRow('Протокол', 'UDP'),
                      const SizedBox(height: 8),
                      const Text(
                        '💡 Совет: Установите громкость 70-80% для оптимальной работы',
                        style: TextStyle(fontSize: 12, fontStyle: FontStyle.italic),
                      ),
                    ],
                    if (_radarMode == 'wifi') ...[
                      _buildInfoRow('Технология', 'Wi-Fi RTT (802.11mc)'),
                      _buildInfoRow('Частоты', '2.4 / 5 / 6 ГГц'),
                      _buildInfoRow('Точность', '±1-2 метра'),
                      _buildInfoRow('Дальность', 'до 100 метров'),
                      _buildInfoRow('Частота сканирования', '10 Гц'),
                      const SizedBox(height: 8),
                      const Text(
                        '💡 Совет: Убедитесь, что роутер поддерживает 802.11mc (Wi-Fi RTT)',
                        style: TextStyle(fontSize: 12, fontStyle: FontStyle.italic),
                      ),
                    ],
                  ],
                ),
              ),
            ),
            
            const SizedBox(height: 24),
            
            // Кнопка управления
            if (_radarMode == 'acoustic')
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
            
            if (_radarMode == 'wifi')
              ElevatedButton(
                onPressed: _isWiFiRadarActive ? _stopWiFiRadar : _startWiFiRadar,
                style: ElevatedButton.styleFrom(
                  backgroundColor: _isWiFiRadarActive ? Colors.red : Colors.blue,
                  foregroundColor: Colors.white,
                  padding: const EdgeInsets.symmetric(vertical: 16, horizontal: 8),
                  minimumSize: const Size(double.infinity, 50),
                ),
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Text(
                    _isWiFiRadarActive ? 'ОСТАНОВИТЬ Wi-Fi' : 'ЗАПУСТИТЬ Wi-Fi',
                    style: const TextStyle(fontSize: 16, fontWeight: FontWeight.bold),
                    textAlign: TextAlign.center,
                  ),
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
    _ultrasoundGenerator.dispose();
    _audioCaptureService.dispose();
    _networkService.dispose();
    _wifiRadarService.dispose();
    _serverAddressController.dispose();
    _serverPortController.dispose();
    super.dispose();
  }
}
