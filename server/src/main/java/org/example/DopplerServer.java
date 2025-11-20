package org.example;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * UDP сервер для приема и обработки аудио данных от мобильного клиента.
 * 
 * Архитектура:
 * - Главный поток слушает UDP порт и принимает пакеты
 * - Пакеты помещаются в очередь (producer-consumer pattern)
 * - Отдельный поток обработки извлекает данные из очереди и выполняет DSP анализ
 * 
 * Использование Virtual Threads (Java 21+) для эффективной обработки
 * множественных соединений без блокировки основного потока.
 * 
 * @author Acoustic Radar Team
 */
public class DopplerServer {
    
    private static final Logger logger = LoggerFactory.getLogger(DopplerServer.class);
    
    private static final int SERVER_PORT = 9999;                    // Порт для прослушивания
    private static final int BUFFER_SIZE = 8192;                    // Размер буфера для UDP пакетов
    private static final int QUEUE_CAPACITY = 100;                  // Размер очереди пакетов
    
    private final DatagramSocket socket;
    private final SignalProcessor signalProcessor;
    private final WiFiRadarProcessor wifiRadarProcessor;
    private final FusionProcessor fusionProcessor;
    private final DataRecorder dataRecorder;
    private final WebVisualization webVisualization;
    

    private final BlockingQueue<byte[]> audioQueue;
    private volatile boolean isRunning;
    
    // Статистика
    private long packetsReceived = 0;
    private long bytesReceived = 0;
    private long lastStatsTime = System.currentTimeMillis();
    
    /**
     * Конструктор сервера.
     * Инициализирует UDP сокет и процессор сигналов.
     * 
     * @throws Exception если не удается создать сокет
     */
    public DopplerServer() throws Exception {
        this.socket = new DatagramSocket(SERVER_PORT);
        this.signalProcessor = new SignalProcessor();
        this.wifiRadarProcessor = new WiFiRadarProcessor();
        this.fusionProcessor = new FusionProcessor();
        this.dataRecorder = new DataRecorder();
        this.webVisualization = new WebVisualization();
        this.audioQueue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        this.isRunning = false;
        
        // Передаем dataRecorder и webVisualization в процессоры
        this.signalProcessor.setDataRecorder(dataRecorder);
        this.signalProcessor.setWebVisualization(webVisualization);
        this.wifiRadarProcessor.setDataRecorder(dataRecorder);
        this.wifiRadarProcessor.setWebVisualization(webVisualization);
        this.fusionProcessor.setDataRecorder(dataRecorder);
        this.fusionProcessor.setWebVisualization(webVisualization);
        
        // Связываем SignalProcessor с FusionProcessor для детекции стен
        // Передаем акустические детекции в FusionProcessor
        this.signalProcessor.setDetectionCallback((carrierMag, upperSideband, lowerSideband, asymmetry, direction) -> {
            FusionProcessor.DevicePosition devicePos = fusionProcessor.getLastDevicePosition();
            if (devicePos == null) {
                // Создаем начальную позицию если её нет
                devicePos = new FusionProcessor.DevicePosition(0, 0, 0, System.currentTimeMillis());
            }
            
            // Вычисляем РЕАЛЬНЫЙ доплеровский сдвиг из асимметрии боковых полос
            // Асимметрия показывает, насколько частота сдвинулась
            // Если asymmetry = 30%, то сдвиг примерно ±60 Гц (для диапазона ±200 Гц)
            double dopplerShift = (upperSideband - lowerSideband) / (upperSideband + lowerSideband + 0.001) * 200.0;
            
            // Если направление "ОТ УСТРОЙСТВА", инвертируем знак
            if ("ОТ УСТРОЙСТВА".equals(direction)) {
                dopplerShift = -dopplerShift;
            }
            
            // Примерное расстояние 1.5м (TODO: вычислить из времени задержки)
            // Для стен это не критично, т.к. мы используем только скорость
            double distanceCm = 150.0;
            
            logger.debug("🔗 Акустика → Fusion: доплер={}Гц, направление={}, магнитуда={}", 
                        String.format("%.1f", dopplerShift), direction, String.format("%.1f", carrierMag));
            
            // Создаем акустическое измерение
            FusionProcessor.AcousticMeasurement measurement = new FusionProcessor.AcousticMeasurement(
                carrierMag,
                dopplerShift,
                direction,
                distanceCm,
                0.0 // Угол 0° (прямо вперед)
            );
            
            fusionProcessor.processAcousticMeasurement(devicePos, measurement);
        });
        
        System.out.println("╔════════════════════════════════════════════════════════╗");
        System.out.println("║     ACOUSTIC DOPPLER RADAR SERVER                     ║");
        System.out.println("║     Мультимодальная система детекции движения         ║");
        System.out.println("║     • Акустический радар (19 кГц)                     ║");
        System.out.println("║     • Wi-Fi радар (2.4/5/6 ГГц)                       ║");
        System.out.println("║     • Fusion Mapping (SLAM + Occupancy Grid)          ║");
        System.out.println("║     Оптимизировано для Samsung Galaxy S24+            ║");
        System.out.println("╚════════════════════════════════════════════════════════╝");
        System.out.println();
        
        logger.info("UDP сервер запущен на порту: {}", SERVER_PORT);
        logger.info("Размер буфера: {} байт", BUFFER_SIZE);
        logger.info("Размер очереди: {} пакетов", QUEUE_CAPACITY);
        logger.info("Логи сохраняются в: logs/acoustic-radar.log");
        logger.info("Детекции сохраняются в: logs/detections.log");
        System.out.println();
    }
    
    /**
     * Запускает сервер.
     * Создает два потока:
     * 1. Поток приема UDP пакетов
     * 2. Поток обработки аудио данных
     */
    public void start() {
        isRunning = true;
        
        // Запускаем веб-интерфейс
        webVisualization.start();
        
        // Запускаем поток обработки аудио (Virtual Thread для эффективности)
        Thread.ofVirtual().name("audio-processor").start(this::processAudioQueue);
        
        // Запускаем поток статистики
        Thread.ofVirtual().name("stats-reporter").start(this::reportStats);
        
        logger.info("✅ Сервер готов к приему данных...");
        logger.info("⏳ Ожидание подключения клиента...");
        System.out.println();
        
        // Главный цикл приема пакетов
        receivePackets();
    }
    
    /**
     * Главный цикл приема UDP пакетов.
     * Работает в текущем потоке и блокируется на socket.receive().
     */
    private void receivePackets() {
        byte[] buffer = new byte[BUFFER_SIZE];
        
        while (isRunning) {
            try {
                // Создаем пакет для приема данных
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                
                // Блокирующий вызов - ждем входящий пакет
                socket.receive(packet);
                
                // Обновляем статистику
                packetsReceived++;
                bytesReceived += packet.getLength();
                
                // Копируем данные пакета (т.к. buffer переиспользуется)
                byte[] audioData = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, audioData, 0, packet.getLength());
                
                // Проверяем тип данных (первые байты могут содержать маркер)
                // Если это JSON (начинается с '{'), обрабатываем как структурированные данные
                if (audioData.length > 0 && audioData[0] == '{') {
                    try {
                        String jsonData = new String(audioData, "UTF-8");
                        
                        // Определяем тип пакета по содержимому
                        if (jsonData.contains("\"type\":\"fusion_data\"")) {
                            // Fusion пакет (объединенные данные)
                            logger.info("🔀 Получен Fusion пакет: {} байт", audioData.length);
                            Thread.ofVirtual().start(() -> fusionProcessor.processFusionPacket(jsonData));
                        } else if (jsonData.contains("\"type\":\"wifi_radar\"")) {
                            // Wi-Fi пакет
                            logger.debug("📡 Получен Wi-Fi пакет: {} байт", audioData.length);
                            Thread.ofVirtual().start(() -> wifiRadarProcessor.processWiFiPacket(jsonData));
                        } else {
                            logger.warn("⚠️ Неизвестный тип JSON пакета: {}", 
                                       jsonData.length() > 100 ? jsonData.substring(0, 100) + "..." : jsonData);
                        }
                    } catch (Exception e) {
                        logger.error("❌ Ошибка обработки JSON пакета: {}", e.getMessage());
                    }
                } else {
                    // Акустический пакет (сырые PCM данные)
                    // Помещаем в очередь для обработки
                    // Если очередь полна, offer вернет false (не блокируется)
                    if (!audioQueue.offer(audioData)) {
                        logger.warn("⚠️ Очередь переполнена! Пакет пропущен.");
                    }
                }
                
                // Логируем первый полученный пакет и начинаем запись
                if (packetsReceived == 1) {
                    InetAddress clientAddress = packet.getAddress();
                    int clientPort = packet.getPort();
                    logger.info("📡 Подключен клиент: {}:{}", clientAddress.getHostAddress(), clientPort);
                    logger.info("🎵 Начинаем обработку аудио потока...");
                    logger.info("💾 Данные сохраняются в: {}", dataRecorder.getSessionDirectory().toAbsolutePath());
                    System.out.println();
                    
                    // Начинаем запись данных
                    try {
                        dataRecorder.startRecording();
                    } catch (Exception e) {
                        logger.error("❌ Ошибка запуска записи: {}", e.getMessage());
                    }
                }
                
            } catch (Exception e) {
                if (isRunning) {
                    logger.error("❌ Ошибка приема пакета: {}", e.getMessage());
                }
            }
        }
    }
    
    /**
     * Поток обработки аудио данных из очереди.
     * Извлекает пакеты и передает их в SignalProcessor для DSP анализа.
     */
    private void processAudioQueue() {
        logger.info("🔧 Поток обработки аудио запущен");
        
        while (isRunning) {
            try {
                // Блокирующее извлечение из очереди
                byte[] audioData = audioQueue.take();
                
                // Сохраняем сырые данные
                try {
                    dataRecorder.writeAudioData(audioData);
                } catch (Exception e) {
                    logger.error("❌ Ошибка записи данных: {}", e.getMessage());
                }
                
                // Передаем данные в процессор сигналов
                signalProcessor.processAudioBlock(audioData);
                
            } catch (InterruptedException e) {
                if (isRunning) {
                    logger.warn("⚠️ Поток обработки прерван");
                }
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                logger.error("❌ Ошибка обработки аудио: {}", e.getMessage(), e);
            }
        }
        
        logger.info("🔧 Поток обработки аудио остановлен");
    }
    
    /**
     * Поток вывода статистики.
     * Выводит информацию о скорости приема данных каждые 5 секунд.
     */
    private void reportStats() {
        while (isRunning) {
            try {
                Thread.sleep(5000); // Каждые 5 секунд
                
                long currentTime = System.currentTimeMillis();
                long elapsedSeconds = (currentTime - lastStatsTime) / 1000;
                
                if (elapsedSeconds > 0 && packetsReceived > 0) {
                    double mbReceived = bytesReceived / (1024.0 * 1024.0);
                    double mbPerSecond = mbReceived / elapsedSeconds;
                    int queueSize = audioQueue.size();
                    
                    logger.info("📊 СТАТИСТИКА:");
                    logger.info("   UDP: Пакетов: {} | Данных: {:.2f} МБ ({:.2f} МБ/с) | Очередь: {}/{}", 
                               packetsReceived, mbReceived, mbPerSecond, queueSize, QUEUE_CAPACITY);
                    logger.info("   Акустика: {}", signalProcessor.getStats());
                    logger.info("   Wi-Fi: {}", wifiRadarProcessor.getStats());
                    logger.info("   Fusion: {}", fusionProcessor.getStats());
                    logger.info("   Запись: {}", dataRecorder.getStats());
                }
                
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }
    
    /**
     * Останавливает сервер и освобождает ресурсы.
     */
    public void stop() {
        logger.info("🛑 Остановка сервера...");
        isRunning = false;
        
        // Останавливаем веб-интерфейс
        webVisualization.stop();
        
        // Останавливаем запись данных
        try {
            if (dataRecorder.isRecording()) {
                dataRecorder.stopRecording();
            }
        } catch (Exception e) {
            logger.error("❌ Ошибка остановки записи: {}", e.getMessage());
        }
        
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        
        logger.info("✅ Сервер остановлен");
    }
    
    /**
     * Точка входа в приложение.
     * 
     * @param args аргументы командной строки (не используются)
     */
    public static void main(String[] args) {
        DopplerServer server = null;
        
        try {
            // Создаем и запускаем сервер
            server = new DopplerServer();
            
            // Добавляем shutdown hook для корректного завершения
            final DopplerServer finalServer = server;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\n⚠️ Получен сигнал завершения...");
                finalServer.stop();
            }));
            
            // Запускаем сервер (блокирующий вызов)
            server.start();
            
        } catch (Exception e) {
            System.err.println("❌ КРИТИЧЕСКАЯ ОШИБКА: " + e.getMessage());
            e.printStackTrace();
            
            if (server != null) {
                server.stop();
            }
            
            System.exit(1);
        }
    }
}
