import 'dart:async';
import 'dart:typed_data';
import 'package:mic_stream/mic_stream.dart';
import 'package:permission_handler/permission_handler.dart';

/// Сервис захвата аудио с микрофона для доплеровского радара.
/// 
/// Захватывает сырой PCM поток с микрофона в реальном времени.
/// Данные записываются без сжатия для сохранения точности
/// частотного анализа на сервере.
/// 
/// Оптимизировано для Samsung Galaxy S24+:
/// - Использует высококачественные AKG микрофоны
/// - Поддержка частот до 24 кГц (Nyquist для 48 кГц)
/// - Низкий уровень шума благодаря аппаратной фильтрации
class AudioCaptureService {
  static const int sampleRate = 48000; // Частота дискретизации 48 кГц (оптимально для S24+)
  static const int channelConfig = 1; // Моно (1 канал) - используем основной микрофон
  static const int audioFormat = 16; // 16-bit PCM
  
  Stream<Uint8List>? _audioStream;
  StreamSubscription<Uint8List>? _streamSubscription;
  bool _isCapturing = false;
  
  /// Callback для обработки захваченных аудио данных.
  Function(Uint8List data)? onAudioData;
  
  /// Запрашивает разрешение на использование микрофона.
  /// 
  /// Необходимо вызвать перед началом захвата аудио.
  /// Возвращает true, если разрешение получено.
  Future<bool> requestPermission() async {
    final status = await Permission.microphone.request();
    
    if (status.isGranted) {
      print('✅ Разрешение на микрофон получено');
      return true;
    } else if (status.isDenied) {
      print('❌ Разрешение на микрофон отклонено');
      return false;
    } else if (status.isPermanentlyDenied) {
      print('❌ Разрешение на микрофон отклонено навсегда. Откройте настройки.');
      await openAppSettings();
      return false;
    }
    
    return false;
  }
  
  /// Запускает захват аудио с микрофона.
  /// 
  /// Создает поток PCM данных с высокой частотой дискретизации (48 кГц),
  /// необходимой для корректного захвата ультразвуковых частот до 20 кГц.
  /// 
  /// По теореме Найквиста-Шеннона: Fs >= 2 * Fmax
  /// Для захвата 20 кГц нужно минимум 40 кГц, используем 48 кГц для запаса.
  Future<void> startCapture() async {
    if (_isCapturing) {
      print('⚠️ Захват уже запущен');
      return;
    }
    
    try {
      // Проверяем разрешение
      final hasPermission = await requestPermission();
      if (!hasPermission) {
        throw Exception('Нет разрешения на использование микрофона');
      }
      
      // Настраиваем параметры захвата
      _audioStream = MicStream.microphone(
        audioSource: AudioSource.DEFAULT,
        sampleRate: sampleRate,
        channelConfig: ChannelConfig.CHANNEL_IN_MONO,
        audioFormat: AudioFormat.ENCODING_PCM_16BIT,
      );
      
      // Подписываемся на поток данных
      _streamSubscription = _audioStream!.listen(
        (Uint8List buffer) {
          // Передаем сырые PCM данные в callback
          if (onAudioData != null) {
            onAudioData!(buffer);
          }
        },
        onError: (error) {
          print('❌ Ошибка захвата аудио: $error');
        },
        onDone: () {
          print('🎤 Захват аудио завершен');
          _isCapturing = false;
        },
      );
      
      _isCapturing = true;
      print('🎤 Захват аудио запущен: $sampleRate Гц, $audioFormat-bit, моно');
    } catch (e) {
      print('❌ Ошибка запуска захвата: $e');
      rethrow;
    }
  }
  
  /// Останавливает захват аудио.
  Future<void> stopCapture() async {
    if (!_isCapturing) return;
    
    await _streamSubscription?.cancel();
    _streamSubscription = null;
    _audioStream = null;
    _isCapturing = false;
    
    print('🎤 Захват аудио остановлен');
  }
  
  /// Проверяет, активен ли захват.
  bool get isCapturing => _isCapturing;
  
  /// Освобождает ресурсы.
  void dispose() {
    stopCapture();
  }
}
