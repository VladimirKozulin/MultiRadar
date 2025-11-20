package org.example;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Класс для записи сырых аудио данных и результатов анализа в файлы.
 * 
 * Сохраняет:
 * 1. Сырые PCM данные в бинарный файл (.raw)
 * 2. Лог событий детекции движения (.log)
 * 3. Метаданные сессии (.meta)
 * 
 * Все файлы сохраняются в папку data/ с временной меткой.
 * 
 * @author Acoustic Radar Team
 */
public class DataRecorder {
    
    private static final String DATA_DIR = "data";
    private static final DateTimeFormatter TIMESTAMP_FORMAT = 
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    
    private final String sessionId;
    private final Path sessionDir;
    private final Path rawDataFile;
    private final Path logFile;
    private final Path metaFile;
    
    private FileOutputStream rawDataStream;
    private BufferedWriter logWriter;
    private BufferedWriter metaWriter;
    
    private final AtomicLong totalBytesWritten = new AtomicLong(0);
    private final AtomicLong totalPacketsWritten = new AtomicLong(0);
    private final long sessionStartTime;
    
    private volatile boolean isRecording = false;
    
    /**
     * Конструктор рекордера.
     * Создает директорию для сессии и инициализирует файлы.
     * 
     * @throws IOException если не удается создать файлы
     */
    public DataRecorder() throws IOException {
        this.sessionStartTime = System.currentTimeMillis();
        this.sessionId = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        
        // Создаем директорию для данных
        Path dataDir = Paths.get(DATA_DIR);
        if (!Files.exists(dataDir)) {
            Files.createDirectories(dataDir);
        }
        
        // Создаем директорию для текущей сессии
        this.sessionDir = dataDir.resolve("session_" + sessionId);
        Files.createDirectories(sessionDir);
        
        // Пути к файлам
        this.rawDataFile = sessionDir.resolve("audio_raw.pcm");
        this.logFile = sessionDir.resolve("detection_log.txt");
        this.metaFile = sessionDir.resolve("session_meta.txt");
        
        System.out.println("💾 DataRecorder инициализирован:");
        System.out.println("   Директория сессии: " + sessionDir.toAbsolutePath());
        System.out.println("   Файл данных: " + rawDataFile.getFileName());
        System.out.println("   Файл логов: " + logFile.getFileName());
        System.out.println();
    }
    
    /**
     * Начинает запись данных.
     * Открывает файловые потоки и записывает метаданные.
     * 
     * @throws IOException если не удается открыть файлы
     */
    public void startRecording() throws IOException {
        if (isRecording) {
            return;
        }
        
        // Открываем поток для записи сырых данных
        rawDataStream = new FileOutputStream(rawDataFile.toFile());
        
        // Открываем writer для логов
        logWriter = new BufferedWriter(new FileWriter(logFile.toFile()));
        
        // Открываем writer для метаданных
        metaWriter = new BufferedWriter(new FileWriter(metaFile.toFile()));
        
        // Записываем метаданные сессии
        writeMetadata();
        
        // Записываем заголовок лога
        logWriter.write("=== ACOUSTIC DOPPLER RADAR - DETECTION LOG ===\n");
        logWriter.write("Session ID: " + sessionId + "\n");
        logWriter.write("Start Time: " + LocalDateTime.now() + "\n");
        logWriter.write("==============================================\n\n");
        logWriter.flush();
        
        isRecording = true;
        System.out.println("🔴 Запись данных начата");
    }
    
    /**
     * Записывает метаданные сессии.
     * 
     * @throws IOException если не удается записать
     */
    private void writeMetadata() throws IOException {
        metaWriter.write("=== SESSION METADATA ===\n");
        metaWriter.write("Session ID: " + sessionId + "\n");
        metaWriter.write("Start Time: " + LocalDateTime.now() + "\n");
        metaWriter.write("Sample Rate: 48000 Hz\n");
        metaWriter.write("Audio Format: 16-bit PCM Mono\n");
        metaWriter.write("Carrier Frequency: 19000 Hz\n");
        metaWriter.write("Device: Samsung Galaxy S24+\n");
        metaWriter.write("========================\n\n");
        metaWriter.flush();
    }
    
    /**
     * Записывает блок сырых аудио данных.
     * 
     * @param audioData PCM данные для записи
     * @throws IOException если не удается записать
     */
    public void writeAudioData(byte[] audioData) throws IOException {
        if (!isRecording || rawDataStream == null) {
            return;
        }
        
        rawDataStream.write(audioData);
        totalBytesWritten.addAndGet(audioData.length);
        totalPacketsWritten.incrementAndGet();
    }
    
    /**
     * Записывает событие детекции движения в лог.
     * 
     * @param direction направление движения ("К УСТРОЙСТВУ" или "ОТ УСТРОЙСТВА")
     * @param carrierMagnitude магнитуда несущей частоты
     * @param upperSideband энергия верхней боковой полосы
     * @param lowerSideband энергия нижней боковой полосы
     * @throws IOException если не удается записать
     */
    public void logDetection(String direction, double carrierMagnitude, 
                            double upperSideband, double lowerSideband) throws IOException {
        if (!isRecording || logWriter == null) {
            return;
        }
        
        long elapsedMs = System.currentTimeMillis() - sessionStartTime;
        double elapsedSec = elapsedMs / 1000.0;
        
        String logEntry = String.format(
            "[%.3f сек] АКУСТИКА: %s | Несущая: %.1f | Верхняя: %.1f | Нижняя: %.1f%n",
            elapsedSec, direction, carrierMagnitude, upperSideband, lowerSideband
        );
        
        logWriter.write(logEntry);
        logWriter.flush();
    }
    
    /**
     * Записывает событие детекции движения через Wi-Fi в лог.
     * 
     * @param direction направление движения
     * @param intensity интенсивность движения (0-1)
     * @param distanceChange изменение расстояния (м)
     * @param rssiChange изменение RSSI (dBm)
     * @param affectedAPs затронутые точки доступа
     * @throws IOException если не удается записать
     */
    public void logWiFiDetection(String direction, double intensity, 
                                 double distanceChange, double rssiChange,
                                 java.util.List<String> affectedAPs) throws IOException {
        if (!isRecording || logWriter == null) {
            return;
        }
        
        long elapsedMs = System.currentTimeMillis() - sessionStartTime;
        double elapsedSec = elapsedMs / 1000.0;
        
        String logEntry = String.format(
            "[%.3f сек] Wi-Fi: %s | Интенсивность: %.0f%% | Δd: %.2f м | ΔRSSI: %.1f dBm | Точки: %s%n",
            elapsedSec, direction, intensity * 100, distanceChange, rssiChange, 
            String.join(", ", affectedAPs)
        );
        
        logWriter.write(logEntry);
        logWriter.flush();
    }
    
    /**
     * Останавливает запись и закрывает файлы.
     * Записывает финальную статистику.
     * 
     * @throws IOException если не удается закрыть файлы
     */
    public void stopRecording() throws IOException {
        if (!isRecording) {
            return;
        }
        
        isRecording = false;
        
        // Записываем финальную статистику в метаданные
        long sessionDuration = System.currentTimeMillis() - sessionStartTime;
        double durationSec = sessionDuration / 1000.0;
        double mbWritten = totalBytesWritten.get() / (1024.0 * 1024.0);
        
        metaWriter.write("\n=== SESSION STATISTICS ===\n");
        metaWriter.write(String.format("Duration: %.2f seconds\n", durationSec));
        metaWriter.write(String.format("Total Packets: %d\n", totalPacketsWritten.get()));
        metaWriter.write(String.format("Total Data: %.2f MB\n", mbWritten));
        metaWriter.write(String.format("Average Rate: %.2f MB/s\n", mbWritten / durationSec));
        metaWriter.write("End Time: " + LocalDateTime.now() + "\n");
        metaWriter.write("==========================\n");
        
        // Закрываем все потоки
        if (rawDataStream != null) {
            rawDataStream.close();
        }
        if (logWriter != null) {
            logWriter.close();
        }
        if (metaWriter != null) {
            metaWriter.close();
        }
        
        System.out.println("\n💾 Запись данных остановлена");
        System.out.println("   Сохранено: " + String.format("%.2f МБ", mbWritten));
        System.out.println("   Пакетов: " + totalPacketsWritten.get());
        System.out.println("   Длительность: " + String.format("%.2f сек", durationSec));
        System.out.println("   Директория: " + sessionDir.toAbsolutePath());
    }
    
    /**
     * Проверяет, идет ли запись.
     * 
     * @return true если запись активна
     */
    public boolean isRecording() {
        return isRecording;
    }
    
    /**
     * Возвращает путь к директории сессии.
     * 
     * @return путь к директории
     */
    public Path getSessionDirectory() {
        return sessionDir;
    }
    
    /**
     * Возвращает статистику записи.
     * 
     * @return строка со статистикой
     */
    public String getStats() {
        double mbWritten = totalBytesWritten.get() / (1024.0 * 1024.0);
        long durationMs = System.currentTimeMillis() - sessionStartTime;
        double durationSec = durationMs / 1000.0;
        
        return String.format(
            "Записано: %.2f МБ | Пакетов: %d | Время: %.1f сек",
            mbWritten, totalPacketsWritten.get(), durationSec
        );
    }
}
