import 'package:flutter/material.dart';
import 'services/ultrasound_generator.dart';
import 'services/audio_capture_service.dart';
import 'services/network_service.dart';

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
  
  // Состояние системы
  bool _isRadarActive = false;
  String _statusMessage = 'Готов к запуску';
  
  // Настройки подключения
  final TextEditingController _serverAddressController = 
      TextEditingController(text: '192.168.1.100');
  final TextEditingController _serverPortController = 
      TextEditingController(text: '9999');
  
  @override
  void initState() {
    super.initState();
    
    // Настраиваем callback для отправки аудио данных на сервер
    _audioCaptureService.onAudioData = (audioData) {
      _networkService.sendAudioData(audioData);
    };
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
  
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        backgroundColor: Theme.of(context).colorScheme.inversePrimary,
        title: const Text('Acoustic Doppler Radar'),
      ),
      body: Padding(
        padding: const EdgeInsets.all(16.0),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            // Индикатор состояния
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
                ),
              ),
            ),
            
            const Spacer(),
            
            // Кнопка управления
            ElevatedButton(
              onPressed: _isRadarActive ? _stopRadar : _startRadar,
              style: ElevatedButton.styleFrom(
                backgroundColor: _isRadarActive ? Colors.red : Colors.green,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(vertical: 16),
              ),
              child: Text(
                _isRadarActive ? 'ОСТАНОВИТЬ РАДАР' : 'ЗАПУСТИТЬ РАДАР',
                style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
            ),
          ],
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
    _serverAddressController.dispose();
    _serverPortController.dispose();
    super.dispose();
  }
}
