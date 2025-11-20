import 'dart:async';
import 'dart:io';
import 'dart:typed_data';
import 'package:udp/udp.dart';

/// Сервис для отправки аудио данных на сервер через UDP.
/// 
/// Использует UDP протокол для минимизации задержки передачи.
/// TCP добавляет overhead на установку соединения и подтверждения,
/// что критично для real-time обработки сигналов.
/// 
/// Потеря отдельных пакетов допустима, так как мы работаем
/// с непрерывным потоком данных.
class NetworkService {
  static const int maxPacketSize = 1400; // Максимальный размер UDP пакета (безопасный для MTU)
  
  UDP? _udpSender;
  String? _serverAddress;
  int? _serverPort;
  bool _isConnected = false;
  
  int _packetsSent = 0;
  int _bytesSent = 0;
  
  /// Инициализирует UDP соединение с сервером.
  /// 
  /// [serverAddress] - IP адрес сервера (например, "192.168.1.100").
  /// [serverPort] - порт сервера (например, 9999).
  /// 
  /// UDP не требует установки соединения, но мы сохраняем
  /// адрес назначения для последующей отправки пакетов.
  Future<void> connect(String serverAddress, int serverPort) async {
    try {
      _serverAddress = serverAddress;
      _serverPort = serverPort;
      
      // Создаем UDP endpoint для отправки
      _udpSender = await UDP.bind(Endpoint.any());
      
      _isConnected = true;
      _packetsSent = 0;
      _bytesSent = 0;
      
      print('📡 UDP соединение установлено: $serverAddress:$serverPort');
    } catch (e) {
      print('❌ Ошибка подключения к серверу: $e');
      rethrow;
    }
  }
  
  /// Отправляет сырые данные на сервер (универсальный метод).
  /// 
  /// [data] - любые данные для отправки.
  Future<void> sendRawData(List<int> data) async {
    if (!_isConnected || _udpSender == null) {
      print('⚠️ Нет соединения с сервером');
      return;
    }
    
    try {
      final destination = Endpoint.unicast(
        InternetAddress(_serverAddress!),
        port: Port(_serverPort!),
      );
      
      final Uint8List bytes = Uint8List.fromList(data);
      
      // Если данные больше максимального размера пакета, разбиваем на части
      if (bytes.length <= maxPacketSize) {
        await _udpSender!.send(bytes, destination);
        _packetsSent++;
        _bytesSent += bytes.length;
      } else {
        int offset = 0;
        while (offset < bytes.length) {
          final int chunkSize = (bytes.length - offset).clamp(0, maxPacketSize);
          final Uint8List chunk = bytes.sublist(offset, offset + chunkSize);
          
          await _udpSender!.send(chunk, destination);
          _packetsSent++;
          _bytesSent += chunk.length;
          
          offset += chunkSize;
        }
      }
    } catch (e) {
      print('❌ Ошибка отправки данных: $e');
    }
  }
  
  /// Отправляет аудио данные на сервер.
  /// 
  /// [audioData] - сырые PCM данные с микрофона.
  /// 
  /// Если размер данных превышает maxPacketSize, они разбиваются
  /// на несколько пакетов. Каждый пакет отправляется независимо.
  /// 
  /// Фрагментация на уровне приложения позволяет избежать
  /// фрагментации на уровне IP, что может привести к потерям.
  Future<void> sendAudioData(Uint8List audioData) async {
    if (!_isConnected || _udpSender == null) {
      print('⚠️ Нет соединения с сервером');
      return;
    }
    
    try {
      final destination = Endpoint.unicast(
        InternetAddress(_serverAddress!),
        port: Port(_serverPort!),
      );
      
      // Если данные больше максимального размера пакета, разбиваем на части
      if (audioData.length <= maxPacketSize) {
        // Отправляем один пакет
        await _udpSender!.send(audioData, destination);
        _packetsSent++;
        _bytesSent += audioData.length;
      } else {
        // Разбиваем на несколько пакетов
        int offset = 0;
        while (offset < audioData.length) {
          final int chunkSize = (audioData.length - offset).clamp(0, maxPacketSize);
          final Uint8List chunk = audioData.sublist(offset, offset + chunkSize);
          
          await _udpSender!.send(chunk, destination);
          _packetsSent++;
          _bytesSent += chunk.length;
          
          offset += chunkSize;
        }
      }
      
      // Логируем статистику каждые 100 пакетов
      if (_packetsSent % 100 == 0) {
        final double mbSent = _bytesSent / (1024 * 1024);
        print('📤 Отправлено: $_packetsSent пакетов, ${mbSent.toStringAsFixed(2)} МБ');
      }
    } catch (e) {
      print('❌ Ошибка отправки данных: $e');
    }
  }
  
  /// Отключается от сервера и освобождает ресурсы.
  Future<void> disconnect() async {
    if (!_isConnected) return;
    
    _udpSender?.close();
    _udpSender = null;
    _isConnected = false;
    
    final double mbSent = _bytesSent / (1024 * 1024);
    print('📡 Соединение закрыто. Всего отправлено: $_packetsSent пакетов, ${mbSent.toStringAsFixed(2)} МБ');
  }
  
  /// Проверяет, установлено ли соединение.
  bool get isConnected => _isConnected;
  
  /// Возвращает статистику отправки.
  Map<String, dynamic> getStats() {
    return {
      'packetsSent': _packetsSent,
      'bytesSent': _bytesSent,
      'megabytesSent': _bytesSent / (1024 * 1024),
    };
  }
  
  /// Освобождает ресурсы.
  void dispose() {
    disconnect();
  }
}
