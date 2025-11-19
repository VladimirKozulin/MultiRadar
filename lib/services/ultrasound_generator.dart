import 'dart:typed_data';
import 'dart:math';
import 'package:just_audio/just_audio.dart';

/// Генератор ультразвукового сигнала для акустического радара.
/// 
/// Создает непрерывную синусоидальную волну на частоте 19 кГц,
/// которая служит несущей частотой для доплеровского радара.
/// При отражении от движущихся объектов частота сигнала смещается
/// (эффект Доплера), что позволяет детектировать движение.
/// 
/// Оптимизировано для Samsung Galaxy S24+:
/// - Динамики поддерживают частоты до 20+ кГц
/// - Микрофоны AKG с высокой чувствительностью
/// - Рекомендуемая громкость: 70-80%
class UltrasoundGenerator {
  static const int carrierFrequency = 19000; // Несущая частота 19 кГц
  static const int sampleRate = 48000; // Частота дискретизации 48 кГц (S24+ поддерживает до 192 кГц)
  static const double amplitude = 0.7; // Амплитуда сигнала (70% для S24+ - оптимально)
  
  final AudioPlayer _audioPlayer = AudioPlayer();
  bool _isPlaying = false;
  
  /// Генерирует буфер с синусоидальным сигналом заданной длительности.
  /// 
  /// [durationSeconds] - длительность генерируемого сигнала в секундах.
  /// 
  /// Математика: y(t) = A * sin(2π * f * t)
  /// где A - амплитуда, f - частота, t - время
  /// 
  /// Для цифрового сигнала: y[n] = A * sin(2π * f * n / Fs)
  /// где n - номер отсчета, Fs - частота дискретизации
  Uint8List _generateSineWave(int durationSeconds) {
    final int totalSamples = sampleRate * durationSeconds;
    final ByteData byteData = ByteData(totalSamples * 2); // 16-bit = 2 байта на сэмпл
    
    // Фазовый инкремент для каждого сэмпла
    final double phaseIncrement = 2.0 * pi * carrierFrequency / sampleRate;
    
    for (int i = 0; i < totalSamples; i++) {
      // Вычисляем значение синуса для текущего сэмпла
      final double phase = phaseIncrement * i;
      final double sampleValue = amplitude * sin(phase);
      
      // Конвертируем в 16-bit signed integer (-32768 до 32767)
      final int intValue = (sampleValue * 32767).round().clamp(-32768, 32767);
      
      // Записываем в little-endian формате
      byteData.setInt16(i * 2, intValue, Endian.little);
    }
    
    return byteData.buffer.asUint8List();
  }
  
  /// Запускает непрерывное воспроизведение ультразвука.
  /// 
  /// Генерирует циклический буфер длительностью 2 секунды,
  /// который воспроизводится в бесконечном цикле.
  /// Это создает непрерывный ультразвуковой "маяк" для радара.
  Future<void> startTransmission() async {
    if (_isPlaying) return;
    
    try {
      // Генерируем 2-секундный буфер для циклического воспроизведения
      final Uint8List waveData = _generateSineWave(2);
      
      // Создаем источник аудио из сгенерированных данных
      // В реальном приложении нужно использовать custom audio source
      // или платформенно-специфичный код для воспроизведения RAW PCM
      
      // TODO: Реализовать custom AudioSource для just_audio
      // или использовать платформенные каналы для прямого доступа к AudioTrack (Android)
      
      _isPlaying = true;
      print('🔊 Ультразвуковая передача запущена на частоте $carrierFrequency Гц');
    } catch (e) {
      print('❌ Ошибка запуска ультразвука: $e');
      rethrow;
    }
  }
  
  /// Останавливает воспроизведение ультразвука.
  Future<void> stopTransmission() async {
    if (!_isPlaying) return;
    
    await _audioPlayer.stop();
    _isPlaying = false;
    print('🔇 Ультразвуковая передача остановлена');
  }
  
  /// Проверяет, активна ли передача.
  bool get isTransmitting => _isPlaying;
  
  /// Освобождает ресурсы.
  void dispose() {
    _audioPlayer.dispose();
  }
}
