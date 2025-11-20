package org.example;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Процессор объединения данных от Wi-Fi и акустического радаров для построения карты.
 * 
 * Реализует алгоритмы:
 * - SLAM (Simultaneous Localization and Mapping)
 * - Kalman Filter для fusion IMU + Wi-Fi
 * - Occupancy Grid Mapping
 * - Wall Detection (RANSAC)
 * - Object Tracking
 * 
 * @author Acoustic Radar Team
 */
public class FusionProcessor {
    
    private static final Logger logger = LoggerFactory.getLogger(FusionProcessor.class);
    
    // Карта помещения
    private final RoomMap roomMap = new RoomMap();
    
    // Kalman Filter для позиционирования
    private final KalmanFilter positionFilter = new KalmanFilter();
    
    // История позиций устройства
    private final List<DevicePosition> positionHistory = new ArrayList<>();
    
    // Обнаруженные стены
    private final List<Wall> walls = new ArrayList<>();
    
    // Отслеживаемые объекты
    private final Map<String, TrackedObject> trackedObjects = new ConcurrentHashMap<>();
    
    // Последняя позиция устройства
    private volatile DevicePosition lastDevicePosition = null;
    
    // Статистика
    private int fusionPacketsProcessed = 0;
    private int wallsDetected = 0;
    private int objectsDetected = 0;
    
    // Ссылки на другие компоненты
    private DataRecorder dataRecorder;
    private WebVisualization webVisualization;
    
    /**
     * Конструктор процессора fusion
     */
    public FusionProcessor() {
        logger.info("✅ FusionProcessor инициализирован");
        logger.info("   Алгоритмы: SLAM, Kalman Filter, Occupancy Grid");
        logger.info("   Разрешение карты: 10 см");
        logger.info("   Адаптивное взвешивание: WiFi + Акустика + IMU");
    }
    
    /**
     * Вычисляет вес WiFi измерения на основе качества сигнала
     */
    private double getWiFiWeight(WiFiMeasurement m) {
        // Вес зависит от:
        // 1. RSSI (сильный сигнал = надежнее)
        // 2. Расстояние (близко = точнее)
        
        double rssiWeight = Math.min(1.0, (m.rssi + 100) / 50.0); // -100..-50 dBm → 0..1
        double distanceWeight = 1.0 / (1.0 + m.distanceMm / 10000.0); // Чем ближе, тем лучше
        
        return rssiWeight * distanceWeight;
    }
    
    /**
     * Вычисляет вес акустического измерения на основе качества сигнала
     */
    private double getAcousticWeight(AcousticMeasurement m) {
        // Вес зависит от:
        // 1. SNR (отношение сигнал/шум)
        // 2. Расстояние (близко = точнее)
        
        double snrWeight = Math.min(1.0, m.carrierMagnitude / 100.0); // 0..100 → 0..1
        double distanceWeight = 1.0 / (1.0 + m.distanceCm / 200.0); // Оптимум до 2м
        
        return snrWeight * distanceWeight;
    }
    
    /**
     * Обрабатывает fusion пакет от клиента
     * 
     * @param jsonData JSON данные
     */
    public void processFusionPacket(String jsonData) {
        try {
            fusionPacketsProcessed++;
            
            if (fusionPacketsProcessed == 1) {
                logger.info("🎉 Первый fusion пакет получен! Начинаем построение карты...");
                logger.info("   Размер пакета: {} символов", jsonData.length());
            }
            
            // Проверяем валидность JSON (должен заканчиваться на '}')
            if (!jsonData.trim().endsWith("}")) {
                logger.error("❌ Невалидный JSON: пакет обрезан (размер: {} символов)", jsonData.length());
                logger.error("   Последние 50 символов: {}", 
                           jsonData.length() > 50 ? jsonData.substring(jsonData.length() - 50) : jsonData);
                return;
            }
            
            // Парсим JSON
            Gson gson = new Gson();
            JsonObject data = gson.fromJson(jsonData, JsonObject.class);
            
            // Проверяем тип
            String type = data.has("type") ? data.get("type").getAsString() : "unknown";
            if (!"fusion_data".equals(type)) {
                logger.warn("⚠️ Неизвестный тип пакета: {}", type);
                return;
            }
            
            logger.debug("📦 Обработка fusion пакета #{}", fusionPacketsProcessed);
            
            long timestamp = data.get("timestamp").getAsLong();
            
            // Извлекаем позицию устройства (из IMU)
            JsonObject devicePosJson = data.getAsJsonObject("device_position");
            DevicePosition devicePosition = new DevicePosition(
                devicePosJson.get("x").getAsDouble(),
                devicePosJson.get("y").getAsDouble(),
                devicePosJson.get("orientation").getAsDouble(),
                timestamp
            );
            
            // Извлекаем IMU данные
            JsonObject imuJson = data.getAsJsonObject("imu_data");
            IMUData imuData = parseIMUData(imuJson);
            
            // Извлекаем Wi-Fi данные (если есть)
            List<WiFiMeasurement> wifiMeasurements = new ArrayList<>();
            if (data.has("wifi_data")) {
                JsonObject wifiJson = data.getAsJsonObject("wifi_data");
                wifiMeasurements = parseWiFiMeasurements(wifiJson);
            }
            
            // Извлекаем акустические данные (если есть)
            AcousticMeasurement acousticMeasurement = null;
            if (data.has("acoustic_data")) {
                JsonObject acousticJson = data.getAsJsonObject("acoustic_data");
                acousticMeasurement = parseAcousticMeasurement(acousticJson);
            }
            
            // === FUSION АЛГОРИТМ ===
            
            // 1. Обновляем позицию устройства через Kalman Filter
            DevicePosition correctedPosition = positionFilter.update(
                devicePosition, 
                wifiMeasurements, 
                imuData
            );
            
            // ЗАЩИТА ОТ ДРЕЙФА: Если позиция слишком далеко от начала - сбрасываем
            double distanceFromOrigin = Math.sqrt(
                correctedPosition.x * correctedPosition.x + 
                correctedPosition.y * correctedPosition.y
            );
            
            if (distanceFromOrigin > 50.0) { // Больше 50 метров - явный дрейф
                logger.warn("⚠️ ДРЕЙФ обнаружен! Позиция: ({}, {}), расстояние: {}м. Сброс позиции.", 
                           String.format("%.2f", correctedPosition.x), 
                           String.format("%.2f", correctedPosition.y),
                           String.format("%.2f", distanceFromOrigin));
                
                // Сбрасываем позицию к последней разумной или к началу
                if (!positionHistory.isEmpty()) {
                    DevicePosition lastGood = positionHistory.get(positionHistory.size() - 1);
                    correctedPosition = new DevicePosition(
                        lastGood.x, lastGood.y, 
                        correctedPosition.orientation, // Ориентацию сохраняем
                        correctedPosition.timestamp
                    );
                } else {
                    correctedPosition = new DevicePosition(0, 0, 
                        correctedPosition.orientation, 
                        correctedPosition.timestamp);
                }
                
                // Сбрасываем Kalman Filter
                positionFilter.reset();
            }
            
            positionHistory.add(correctedPosition);
            lastDevicePosition = correctedPosition; // Сохраняем для использования извне
            
            // 2. Обрабатываем Wi-Fi данные → детекция стен
            if (!wifiMeasurements.isEmpty()) {
                processWiFiForWalls(correctedPosition, wifiMeasurements);
            }
            
            // 3. Обрабатываем акустические данные → детекция объектов И СТЕН
            // ВАЖНО: Акустические данные приходят отдельно через SignalProcessor
            // Здесь мы их НЕ получаем в fusion пакете
            // Нужно использовать данные из SignalProcessor напрямую
            if (acousticMeasurement != null) {
                processAcousticForObjects(correctedPosition, acousticMeasurement);
            } else {
                // Акустические данные не в fusion пакете - это нормально
                // Они обрабатываются отдельно в SignalProcessor
            }
            
            // 4. Обновляем Occupancy Grid
            roomMap.updateGrid(correctedPosition, wifiMeasurements, acousticMeasurement);
            
            // 5. Отправляем обновление карты в веб-интерфейс (каждые 5 пакетов)
            if (fusionPacketsProcessed % 5 == 0 && webVisualization != null) {
                logger.debug("📤 Отправка обновления карты (пакет #{})", fusionPacketsProcessed);
                sendMapUpdate();
            }
            
            // Периодическая статистика
            if (fusionPacketsProcessed % 50 == 0) {
                logger.info("📊 Fusion статистика:");
                logger.info("   Обработано пакетов: {}", fusionPacketsProcessed);
                logger.info("   Позиция устройства: ({}, {}) ориентация: {}°", 
                           String.format("%.2f", correctedPosition.x), String.format("%.2f", correctedPosition.y), 
                           String.format("%.1f", correctedPosition.orientation));
                logger.info("   Обнаружено стен: {}", walls.size());
                logger.info("   Отслеживаемых объектов: {}", trackedObjects.size());
                logger.info("   Размер карты: {}x{} ячеек", roomMap.getWidth(), roomMap.getHeight());
            }
            
        } catch (Exception e) {
            logger.error("❌ Ошибка обработки fusion пакета: {}", e.getMessage(), e);
        }
    }
    
    /**
     * Обрабатывает Wi-Fi данные для детекции стен
     * 
     * ВАЖНО: Wi-Fi RTT дает расстояние до роутера, а не до стены!
     * Мы НЕ ЗНАЕМ где находится роутер, поэтому НЕ МОЖЕМ использовать
     * Wi-Fi для прямой детекции стен.
     * 
     * Wi-Fi используется только для:
     * 1. Коррекции позиции устройства (триангуляция)
     * 2. Детекции движения (изменение RSSI)
     * 
     * Для детекции стен используем АКУСТИЧЕСКИЙ радар!
     */
    private void processWiFiForWalls(DevicePosition devicePos, List<WiFiMeasurement> measurements) {
        // Wi-Fi данные НЕ используются для детекции стен
        // Оставляем метод пустым или используем для других целей
        
        // TODO: Использовать Wi-Fi для триангуляции позиции устройства
        // TODO: Использовать изменения RSSI для детекции движения
        
        logger.debug("Wi-Fi измерений: {}, но они не используются для стен", measurements.size());
    }
    
    /**
     * Детекция стен методом RANSAC
     * 
     * RANSAC (Random Sample Consensus) - алгоритм для выделения линий из облака точек
     */
    private void detectWallsRANSAC() {
        List<Point2D> wifiPoints = roomMap.getWiFiPoints();
        
        if (wifiPoints.size() < 10) {
            logger.debug("⚠️ Недостаточно точек для RANSAC: {} (нужно минимум 10)", wifiPoints.size());
            return; // Недостаточно точек
        }
        
        logger.info("🔍 Запуск RANSAC для детекции стен ({} точек)", wifiPoints.size());
        
        List<Wall> detectedWalls = new ArrayList<>();
        List<Point2D> remainingPoints = new ArrayList<>(wifiPoints);
        
        // Ищем до 10 стен
        for (int wallIdx = 0; wallIdx < 10 && remainingPoints.size() > 10; wallIdx++) {
            Wall bestWall = null;
            int bestInliers = 0;
            
            // RANSAC итерации (увеличено до 200 для лучшей точности)
            for (int iter = 0; iter < 200; iter++) {
                // Случайно выбираем 2 точки
                Random rand = new Random();
                Point2D p1 = remainingPoints.get(rand.nextInt(remainingPoints.size()));
                Point2D p2 = remainingPoints.get(rand.nextInt(remainingPoints.size()));
                
                if (p1.distanceTo(p2) < 0.3) {
                    continue; // Точки слишком близко (минимум 30 см)
                }
                
                // Строим линию через эти точки
                Wall candidateWall = new Wall(p1, p2);
                
                // Считаем inliers (точки близкие к линии)
                int inliers = 0;
                for (Point2D p : remainingPoints) {
                    if (candidateWall.distanceToPoint(p) < 0.15) { // 15 см порог (увеличен для устойчивости)
                        inliers++;
                    }
                }
                
                if (inliers > bestInliers) {
                    bestInliers = inliers;
                    bestWall = candidateWall;
                }
            }
            
            // Если нашли хорошую стену (минимум 5 точек И длина > 0.5м)
            if (bestWall != null && bestInliers >= 5 && bestWall.length() > 0.5) {
                detectedWalls.add(bestWall);
                wallsDetected++;
                
                // Удаляем inliers из оставшихся точек
                final Wall finalBestWall = bestWall; // Делаем effectively final
                remainingPoints.removeIf(p -> finalBestWall.distanceToPoint(p) < 0.15);
                
                logger.info("   ✅ Стена #{}: ({}, {}) → ({}, {}), длина: {}м, точек: {}", 
                           wallIdx + 1, 
                           String.format("%.2f", bestWall.start.x), String.format("%.2f", bestWall.start.y),
                           String.format("%.2f", bestWall.end.x), String.format("%.2f", bestWall.end.y),
                           String.format("%.2f", bestWall.length()),
                           bestInliers);
            } else {
                if (bestWall != null) {
                    logger.debug("   ⚠️ Кандидат на стену отклонен: inliers={}, длина={}м", 
                               bestInliers, String.format("%.2f", bestWall.length()));
                }
                break; // Больше стен не найдено
            }
        }
        
        // Обновляем список стен
        walls.clear();
        walls.addAll(detectedWalls);
        
        logger.info("🏗️ Итого обнаружено стен: {} (всего точек обработано: {})", 
                   walls.size(), wifiPoints.size());
    }
    
    /**
     * Возвращает последнюю позицию устройства
     */
    public DevicePosition getLastDevicePosition() {
        return lastDevicePosition;
    }
    
    /**
     * Публичный метод для обработки акустических измерений извне
     */
    public void processAcousticMeasurement(DevicePosition devicePos, AcousticMeasurement measurement) {
        processAcousticForObjects(devicePos, measurement);
    }
    
    // Счетчик последовательных детекций для каждой позиции
    private final Map<String, Integer> detectionCounter = new ConcurrentHashMap<>();
    
    /**
     * Обрабатывает акустические данные для детекции объектов И СТЕН
     */
    private void processAcousticForObjects(DevicePosition devicePos, AcousticMeasurement measurement) {
        // Вычисляем позицию отражателя в мировых координатах
        double distance = measurement.distanceCm / 100.0; // см → м
        
        // ВАЖНО: Используем ориентацию устройства для 360° сканирования!
        // Даже если телефон неподвижен, его ориентация меняется
        double angle = measurement.angle; // Угол относительно устройства (обычно 0° - прямо вперед)
        
        double worldAngle = devicePos.orientation + angle;
        double reflectorX = devicePos.x + distance * Math.cos(Math.toRadians(worldAngle));
        double reflectorY = devicePos.y + distance * Math.sin(Math.toRadians(worldAngle));
        
        logger.debug("📐 Ориентация устройства: {}°, мировой угол: {}°", 
                    String.format("%.1f", devicePos.orientation),
                    String.format("%.1f", worldAngle));
        
        // Вычисляем скорость из Доплера
        double speedOfSound = 343.0; // м/с
        double carrierFreq = 19000.0; // Гц
        double velocity = measurement.dopplerShift * speedOfSound / (2 * carrierFreq);
        
        // НОВЫЙ ПОДХОД: Используем стабильность позиции вместо скорости
        // Гипсокартон вибрирует, но остается на месте
        // Движущиеся объекты меняют позицию
        
        // Округляем позицию до 20 см для группировки
        String positionKey = String.format("%.1f_%.1f", 
            Math.round(reflectorX * 5) / 5.0, 
            Math.round(reflectorY * 5) / 5.0);
        
        // Увеличиваем счетчик для этой позиции
        int count = detectionCounter.getOrDefault(positionKey, 0) + 1;
        detectionCounter.put(positionKey, count);
        
        // Если позиция детектируется 5+ раз подряд - это СТЕНА
        // Если позиция меняется - это ОБЪЕКТ
        boolean isStationary = count >= 5;
        
        logger.info("🔍 Акустика: позиция=({}, {}), доплер={}Гц, скорость={}м/с, детекций={}, тип={}", 
                    String.format("%.2f", reflectorX), String.format("%.2f", reflectorY),
                    String.format("%.2f", measurement.dopplerShift), 
                    String.format("%.3f", velocity), count,
                    isStationary ? "СТЕНА" : "ОБЪЕКТ");
        
        if (isStationary) {
            // СТАТИЧНЫЙ ОТРАЖАТЕЛЬ = СТЕНА
            // Добавляем точку для детекции стен
            roomMap.addWiFiPoint(reflectorX, reflectorY, -50); // Используем фиксированный RSSI
            
            // Вычисляем вес акустического измерения
            double acousticWeight = getAcousticWeight(measurement);
            
            logger.info("🧱 СТЕНА: позиция ({}, {}), расстояние: {}м, угол: {}°, детекций: {}, вес: {}", 
                        String.format("%.2f", reflectorX), String.format("%.2f", reflectorY), 
                        String.format("%.2f", distance), 
                        String.format("%.1f", worldAngle),
                        count,
                        String.format("%.2f", acousticWeight));
            
            // Каждые 25 пакетов пытаемся выделить стены
            if (fusionPacketsProcessed % 25 == 0) {
                detectWallsRANSAC();
            }
        } else {
            // ДВИЖУЩИЙСЯ ОТРАЖАТЕЛЬ = ОБЪЕКТ
            double velocityX = velocity * Math.cos(Math.toRadians(worldAngle));
            double velocityY = velocity * Math.sin(Math.toRadians(worldAngle));
            
            if ("ОТ УСТРОЙСТВА".equals(measurement.direction)) {
                velocityX = -velocityX;
                velocityY = -velocityY;
            }
            
            // Ищем ближайший отслеживаемый объект
            TrackedObject nearestObject = null;
            double minDistance = 0.5;
            
            for (TrackedObject obj : trackedObjects.values()) {
                double dist = Math.sqrt(
                    Math.pow(obj.x - reflectorX, 2) + 
                    Math.pow(obj.y - reflectorY, 2)
                );
                if (dist < minDistance) {
                    minDistance = dist;
                    nearestObject = obj;
                }
            }
            
            if (nearestObject != null) {
                nearestObject.update(reflectorX, reflectorY, velocityX, velocityY);
            } else {
                String objectId = "obj_" + (trackedObjects.size() + 1);
                TrackedObject newObject = new TrackedObject(objectId, reflectorX, reflectorY, velocityX, velocityY);
                trackedObjects.put(objectId, newObject);
                objectsDetected++;
                
                double acousticWeight = getAcousticWeight(measurement);
                
                logger.info("🎯 ОБЪЕКТ обнаружен: {} в ({}, {}), скорость: {} м/с, направление: {}, вес: {}", 
                           objectId, String.format("%.2f", reflectorX), String.format("%.2f", reflectorY), 
                           String.format("%.2f", velocity), measurement.direction, String.format("%.2f", acousticWeight));
            }
        }
        
        // Удаляем старые объекты
        long currentTime = System.currentTimeMillis();
        trackedObjects.entrySet().removeIf(entry -> 
            currentTime - entry.getValue().lastUpdateTime > 5000
        );
        
        // Очищаем счетчик детекций каждые 100 пакетов (чтобы не переполнялся)
        if (fusionPacketsProcessed % 100 == 0) {
            // Оставляем только позиции с count >= 3
            detectionCounter.entrySet().removeIf(entry -> entry.getValue() < 3);
        }
    }
    
    /**
     * Отправляет обновление карты в веб-интерфейс
     */
    private void sendMapUpdate() {
        if (webVisualization == null) {
            logger.warn("⚠️ WebVisualization не инициализирован");
            return;
        }
        
        // Текущая позиция устройства
        DevicePosition currentPos = positionHistory.isEmpty() ? 
            new DevicePosition(0, 0, 0, 0) : 
            positionHistory.get(positionHistory.size() - 1);
        
        logger.debug("🗺️ Создание обновления карты: позиция ({}, {}), стен: {}, объектов: {}", 
                    currentPos.x, currentPos.y, walls.size(), trackedObjects.size());
        
        // Формируем данные карты
        Map<String, Object> mapData = new HashMap<>();
        mapData.put("type", "map_update");
        mapData.put("timestamp", System.currentTimeMillis());
        
        // Позиция устройства
        Map<String, Object> devicePos = new HashMap<>();
        devicePos.put("x", currentPos.x);
        devicePos.put("y", currentPos.y);
        devicePos.put("orientation", currentPos.orientation);
        mapData.put("device_position", devicePos);
        
        // Стены
        List<Map<String, Object>> wallsList = new ArrayList<>();
        for (Wall wall : walls) {
            Map<String, Object> wallData = new HashMap<>();
            wallData.put("start", Map.of("x", wall.start.x, "y", wall.start.y));
            wallData.put("end", Map.of("x", wall.end.x, "y", wall.end.y));
            wallData.put("confidence", 0.9);
            wallsList.add(wallData);
        }
        mapData.put("walls", wallsList);
        
        // Объекты
        List<Map<String, Object>> objectsList = new ArrayList<>();
        for (TrackedObject obj : trackedObjects.values()) {
            Map<String, Object> objData = new HashMap<>();
            objData.put("id", obj.id);
            objData.put("position", Map.of("x", obj.x, "y", obj.y));
            objData.put("velocity", Map.of("x", obj.vx, "y", obj.vy));
            objData.put("type", "dynamic");
            objData.put("confidence", obj.confidence);
            objectsList.add(objData);
        }
        mapData.put("objects", objectsList);
        
        // Occupancy Grid (упрощенная версия)
        Map<String, Object> gridData = new HashMap<>();
        gridData.put("resolution", roomMap.getResolution());
        gridData.put("width", roomMap.getWidth());
        gridData.put("height", roomMap.getHeight());
        gridData.put("data", roomMap.getGridData());
        mapData.put("occupancy_grid", gridData);
        
        // Отправляем
        webVisualization.sendMapUpdate(mapData);
    }
    
    /**
     * Парсит IMU данные из JSON
     */
    private IMUData parseIMUData(JsonObject json) {
        JsonObject accel = json.getAsJsonObject("acceleration");
        JsonObject gyro = json.getAsJsonObject("gyroscope");
        JsonObject mag = json.getAsJsonObject("magnetometer");
        JsonObject orient = json.getAsJsonObject("orientation");
        
        return new IMUData(
            accel.get("x").getAsDouble(),
            accel.get("y").getAsDouble(),
            accel.get("z").getAsDouble(),
            gyro.get("x").getAsDouble(),
            gyro.get("y").getAsDouble(),
            gyro.get("z").getAsDouble(),
            mag.get("x").getAsDouble(),
            mag.get("y").getAsDouble(),
            mag.get("z").getAsDouble(),
            orient.get("azimuth").getAsDouble(),
            orient.get("pitch").getAsDouble(),
            orient.get("roll").getAsDouble()
        );
    }
    
    /**
     * Парсит Wi-Fi измерения из JSON
     */
    private List<WiFiMeasurement> parseWiFiMeasurements(JsonObject json) {
        List<WiFiMeasurement> measurements = new ArrayList<>();
        
        if (json.has("measurements")) {
            var array = json.getAsJsonArray("measurements");
            for (var elem : array) {
                var m = elem.getAsJsonObject();
                measurements.add(new WiFiMeasurement(
                    m.get("ssid").getAsString(),
                    m.get("mac").getAsString(),
                    m.get("distance_mm").getAsInt(),
                    m.get("rssi").getAsInt(),
                    m.get("frequency").getAsInt(),
                    m.has("angle") ? m.get("angle").getAsDouble() : 0.0
                ));
            }
        }
        
        return measurements;
    }
    
    /**
     * Парсит акустическое измерение из JSON
     */
    private AcousticMeasurement parseAcousticMeasurement(JsonObject json) {
        return new AcousticMeasurement(
            json.get("carrier_magnitude").getAsDouble(),
            json.get("doppler_shift").getAsDouble(),
            json.get("direction").getAsString(),
            json.get("distance_cm").getAsDouble(),
            json.has("angle") ? json.get("angle").getAsDouble() : 0.0
        );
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
            "Пакетов: %d | Стен: %d | Объектов: %d",
            fusionPacketsProcessed,
            walls.size(),
            trackedObjects.size()
        );
    }
    
    /**
     * Сбрасывает карту
     */
    public void resetMap() {
        roomMap.clear();
        walls.clear();
        trackedObjects.clear();
        positionHistory.clear();
        positionFilter.reset();
        
        fusionPacketsProcessed = 0;
        wallsDetected = 0;
        objectsDetected = 0;
        
        logger.info("🔄 Карта сброшена");
    }
    
    // === ВСПОМОГАТЕЛЬНЫЕ КЛАССЫ ===
    
    /**
     * Позиция устройства (публичный класс)
     */
    public static class DevicePosition {
        double x, y;
        double orientation; // Градусы
        long timestamp;
        
        public DevicePosition(double x, double y, double orientation, long timestamp) {
            this.x = x;
            this.y = y;
            this.orientation = orientation;
            this.timestamp = timestamp;
        }
    }
    
    /**
     * IMU данные
     */
    static class IMUData {
        double accelX, accelY, accelZ;
        double gyroX, gyroY, gyroZ;
        double magX, magY, magZ;
        double azimuth, pitch, roll;
        
        IMUData(double ax, double ay, double az, double gx, double gy, double gz,
                double mx, double my, double mz, double azimuth, double pitch, double roll) {
            this.accelX = ax; this.accelY = ay; this.accelZ = az;
            this.gyroX = gx; this.gyroY = gy; this.gyroZ = gz;
            this.magX = mx; this.magY = my; this.magZ = mz;
            this.azimuth = azimuth; this.pitch = pitch; this.roll = roll;
        }
    }
    
    /**
     * Wi-Fi измерение
     */
    static class WiFiMeasurement {
        String ssid, macAddress;
        int distanceMm, rssi, frequency;
        double angle;
        
        WiFiMeasurement(String ssid, String mac, int dist, int rssi, int freq, double angle) {
            this.ssid = ssid;
            this.macAddress = mac;
            this.distanceMm = dist;
            this.rssi = rssi;
            this.frequency = freq;
            this.angle = angle;
        }
    }
    
    /**
     * Акустическое измерение (публичный класс)
     */
    public static class AcousticMeasurement {
        double carrierMagnitude, dopplerShift, distanceCm, angle;
        String direction;
        
        public AcousticMeasurement(double mag, double doppler, String dir, double dist, double angle) {
            this.carrierMagnitude = mag;
            this.dopplerShift = doppler;
            this.direction = dir;
            this.distanceCm = dist;
            this.angle = angle;
        }
    }
    
    /**
     * Отслеживаемый объект
     */
    static class TrackedObject {
        String id;
        double x, y;
        double vx, vy;
        double confidence;
        long lastUpdateTime;
        
        TrackedObject(String id, double x, double y, double vx, double vy) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
            this.confidence = 0.5;
            this.lastUpdateTime = System.currentTimeMillis();
        }
        
        void update(double newX, double newY, double newVx, double newVy) {
            // Простой Kalman Filter (упрощенная версия)
            double alpha = 0.3; // Коэффициент сглаживания
            this.x = alpha * newX + (1 - alpha) * this.x;
            this.y = alpha * newY + (1 - alpha) * this.y;
            this.vx = alpha * newVx + (1 - alpha) * this.vx;
            this.vy = alpha * newVy + (1 - alpha) * this.vy;
            this.confidence = Math.min(1.0, this.confidence + 0.1);
            this.lastUpdateTime = System.currentTimeMillis();
        }
    }
}
