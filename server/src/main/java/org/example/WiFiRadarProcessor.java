package org.example;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Процессор Wi-Fi радара для детекции движения через радиоволны.
 * 
 * Анализирует изменения в Wi-Fi сигналах (RTT и RSSI) для обнаружения
 * движения объектов в пространстве.
 * 
 * Преимущества перед акустическим радаром:
 * - Проникает сквозь стены
 * - Большая дальность (до 100 м)
 * - Не зависит от акустического шума
 * - Работает 24/7 без активного излучения звука
 * 
 * @author Acoustic Radar Team
 */
public class WiFiRadarProcessor {
    
    private static final Logger logger = LoggerFactory.getLogger(WiFiRadarProcessor.class);
    
    // История измерений для каждой точки доступа
    private final Map<String, List<WiFiMeasurement>> measurementHistory = new ConcurrentHashMap<>();
    
    // Максимальный размер истории
    private static final int MAX_HISTORY_SIZE = 100;
    
    // Пороги детекции
    private static final double DISTANCE_THRESHOLD = 0.5; // 50 см изменение расстояния
    private static final double RSSI_THRESHOLD = 3.0;     // 3 dBm изменение RSSI
    
    // Статистика
    private int totalPacketsProcessed = 0;
    private int motionEventsDetected = 0;
    
    // Ссылки на другие компоненты
    private DataRecorder dataRecorder;
    private WebVisualization webVisualization;
    
    /**
     * Конструктор процессора Wi-Fi радара
     */
    public WiFiRadarProcessor() {
        logger.info("✅ WiFiRadarProcessor инициализирован");
        logger.info("   Порог расстояния: {} м", DISTANCE_THRESHOLD);
        logger.info("   Порог RSSI: {} dBm", RSSI_THRESHOLD);
    }
    
    /**
     * Обрабатывает пакет данных Wi-Fi радара
     * 
     * @param jsonData JSON данные от клиента
     */
    public void processWiFiPacket(String jsonData) {
        try {
            totalPacketsProcessed++;
            
            // Парсим JSON
            Gson gson = new Gson();
            JsonObject data = gson.fromJson(jsonData, JsonObject.class);
            
            // Проверяем тип пакета
            String type = data.has("type") ? data.get("type").getAsString() : "unknown";
            if (!"wifi_radar".equals(type)) {
                logger.warn("⚠️ Неизвестный тип пакета: {}", type);
                return;
            }
            
            // Извлекаем измерение (теперь одно на пакет)
            List<WiFiMeasurement> measurements = new ArrayList<>();
            
            if (data.has("measurement")) {
                // Новый формат - одно измерение на пакет
                var m = data.getAsJsonObject("measurement");
                WiFiMeasurement measurement = new WiFiMeasurement(
                    m.get("ssid").getAsString(),
                    m.get("mac").getAsString(),
                    m.get("distance_mm").getAsInt(),
                    m.get("rssi").getAsInt(),
                    m.get("frequency").getAsInt(),
                    m.get("timestamp").getAsLong()
                );
                measurements.add(measurement);
            } else if (data.has("measurements")) {
                // Старый формат - массив измерений (для совместимости)
                var measurementsArray = data.getAsJsonArray("measurements");
                for (var elem : measurementsArray) {
                    var m = elem.getAsJsonObject();
                    WiFiMeasurement measurement = new WiFiMeasurement(
                        m.get("ssid").getAsString(),
                        m.get("mac").getAsString(),
                        m.get("distance_mm").getAsInt(),
                        m.get("rssi").getAsInt(),
                        m.get("frequency").getAsInt(),
                        m.get("timestamp").getAsLong()
                    );
                    measurements.add(measurement);
                }
            }
            
            if (measurements.isEmpty()) {
                logger.debug("📡 Пакет без измерений");
                return;
            }
            
            logger.debug("📡 Получено {} измерений от клиента", measurements.size());
            
            // Сохраняем в историю
            for (WiFiMeasurement m : measurements) {
                addToHistory(m);
            }
            
            // Отправляем измерения в веб-интерфейс (каждые 10 пакетов)
            if (totalPacketsProcessed % 10 == 0 && webVisualization != null) {
                // Собираем последние измерения от всех точек
                List<WiFiMeasurement> latestMeasurements = new ArrayList<>();
                measurementHistory.forEach((mac, history) -> {
                    if (!history.isEmpty()) {
                        latestMeasurements.add(history.get(history.size() - 1));
                    }
                });
                webVisualization.sendWiFiMeasurements(latestMeasurements);
            }
            
            // Анализируем движение НА СЕРВЕРЕ
            MotionAnalysis analysis = analyzeMotion(measurements);
            
            // Логируем результаты
            if (analysis.motionDetected) {
                motionEventsDetected++;
                
                logger.info("📡 Wi-Fi ДВИЖЕНИЕ ОБНАРУЖЕНО:");
                logger.info("   Направление: {}", analysis.direction);
                logger.info("   Интенсивность: {:.0f}%", analysis.intensity * 100);
                logger.info("   Затронутые точки: {}", String.join(", ", analysis.affectedAPs));
                logger.info("   Изменение расстояния: {:.2f} м", analysis.distanceChange);
                logger.info("   Изменение RSSI: {:.1f} dBm", analysis.rssiChange);
                
                // Записываем в лог
                if (dataRecorder != null && dataRecorder.isRecording()) {
                    try {
                        dataRecorder.logWiFiDetection(
                            analysis.direction,
                            analysis.intensity,
                            analysis.distanceChange,
                            analysis.rssiChange,
                            analysis.affectedAPs
                        );
                    } catch (Exception e) {
                        logger.error("❌ Ошибка записи Wi-Fi детекции: {}", e.getMessage());
                    }
                }
                
                // Отправляем в веб-интерфейс
                if (webVisualization != null) {
                    webVisualization.sendWiFiDetection(analysis);
                }
            }
            
            // Периодическая статистика (каждые 50 пакетов)
            if (totalPacketsProcessed % 50 == 0) {
                logger.info("📊 Wi-Fi Radar статистика:");
                logger.info("   Обработано пакетов: {}", totalPacketsProcessed);
                logger.info("   Детекций движения: {}", motionEventsDetected);
                logger.info("   Отслеживаемых точек: {}", measurementHistory.size());
                
                // Показываем последние измерения от каждой точки
                measurementHistory.forEach((mac, history) -> {
                    if (!history.isEmpty()) {
                        WiFiMeasurement last = history.get(history.size() - 1);
                        logger.info("   Точка {}: расстояние {:.2f}м, RSSI {}dBm, измерений: {}", 
                                   last.ssid, last.distanceMm / 1000.0, last.rssi, history.size());
                    }
                });
            }
            
        } catch (com.google.gson.JsonSyntaxException e) {
            logger.error("❌ Ошибка парсинга JSON: {}", e.getMessage());
            logger.error("   Проблемный пакет (первые 200 символов): {}", 
                        jsonData.length() > 200 ? jsonData.substring(0, 200) + "..." : jsonData);
            logger.error("   Размер пакета: {} байт", jsonData.length());
        } catch (Exception e) {
            logger.error("❌ Ошибка обработки Wi-Fi пакета: {}", e.getMessage(), e);
        }
    }
    
    /**
     * Добавляет измерение в историю
     */
    private void addToHistory(WiFiMeasurement measurement) {
        String key = measurement.macAddress;
        
        measurementHistory.putIfAbsent(key, new ArrayList<>());
        List<WiFiMeasurement> history = measurementHistory.get(key);
        
        history.add(measurement);
        
        // Ограничиваем размер истории
        while (history.size() > MAX_HISTORY_SIZE) {
            history.remove(0);
        }
    }
    
    /**
     * Анализирует движение на основе истории измерений
     */
    private MotionAnalysis analyzeMotion(List<WiFiMeasurement> currentMeasurements) {
        MotionAnalysis analysis = new MotionAnalysis();
        
        for (WiFiMeasurement current : currentMeasurements) {
            List<WiFiMeasurement> history = measurementHistory.get(current.macAddress);
            
            if (history == null || history.size() < 5) {
                continue; // Недостаточно данных
            }
            
            // Берем последние 10 измерений
            int startIdx = Math.max(0, history.size() - 10);
            List<WiFiMeasurement> recent = history.subList(startIdx, history.size());
            
            // Вычисляем статистику расстояния
            double[] distances = recent.stream()
                .mapToDouble(m -> m.distanceMm / 1000.0)
                .toArray();
            
            double meanDistance = Arrays.stream(distances).average().orElse(0.0);
            double stdDevDistance = calculateStdDev(distances, meanDistance);
            
            // Вычисляем статистику RSSI
            double[] rssiValues = recent.stream()
                .mapToDouble(m -> m.rssi)
                .toArray();
            
            double meanRSSI = Arrays.stream(rssiValues).average().orElse(0.0);
            double stdDevRSSI = calculateStdDev(rssiValues, meanRSSI);
            
            // Детекция движения
            if (stdDevDistance > DISTANCE_THRESHOLD || stdDevRSSI > RSSI_THRESHOLD) {
                analysis.motionDetected = true;
                analysis.affectedAPs.add(current.ssid);
                
                // Интенсивность (0-1)
                double intensity = Math.min(1.0, stdDevDistance / 2.0);
                if (intensity > analysis.intensity) {
                    analysis.intensity = intensity;
                }
                
                // Определяем направление по тренду
                double firstDistance = distances[0];
                double lastDistance = distances[distances.length - 1];
                double trend = lastDistance - firstDistance;
                
                analysis.distanceChange = Math.max(analysis.distanceChange, Math.abs(trend));
                analysis.rssiChange = Math.max(analysis.rssiChange, stdDevRSSI);
                
                if (Math.abs(trend) > 0.3) { // 30 см изменение
                    if (trend > 0) {
                        analysis.direction = "УДАЛЯЕТСЯ";
                    } else {
                        analysis.direction = "ПРИБЛИЖАЕТСЯ";
                    }
                }
            }
        }
        
        return analysis;
    }
    
    /**
     * Вычисляет стандартное отклонение
     */
    private double calculateStdDev(double[] values, double mean) {
        double sumSquaredDiff = 0.0;
        for (double value : values) {
            double diff = value - mean;
            sumSquaredDiff += diff * diff;
        }
        return Math.sqrt(sumSquaredDiff / values.length);
    }
    
    /**
     * Устанавливает DataRecorder
     */
    public void setDataRecorder(DataRecorder dataRecorder) {
        this.dataRecorder = dataRecorder;
    }
    
    /**
     * Устанавливает WebVisualization
     */
    public void setWebVisualization(WebVisualization webVisualization) {
        this.webVisualization = webVisualization;
    }
    
    /**
     * Возвращает статистику
     */
    public String getStats() {
        return String.format(
            "Пакетов: %d | Детекций: %d | Точек: %d",
            totalPacketsProcessed,
            motionEventsDetected,
            measurementHistory.size()
        );
    }
    
    /**
     * Класс для хранения одного Wi-Fi измерения
     */
    static class WiFiMeasurement {
        String ssid;
        String macAddress;
        int distanceMm;
        int rssi;
        int frequency;
        long timestamp;
        
        WiFiMeasurement(String ssid, String macAddress, int distanceMm, 
                       int rssi, int frequency, long timestamp) {
            this.ssid = ssid;
            this.macAddress = macAddress;
            this.distanceMm = distanceMm;
            this.rssi = rssi;
            this.frequency = frequency;
            this.timestamp = timestamp;
        }
    }
    
    /**
     * Результат анализа движения
     */
    public static class MotionAnalysis {
        boolean motionDetected = false;
        double intensity = 0.0;
        String direction = "UNKNOWN";
        List<String> affectedAPs = new ArrayList<>();
        double distanceChange = 0.0;
        double rssiChange = 0.0;
    }
}
