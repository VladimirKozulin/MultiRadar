package org.example;

import com.google.gson.Gson;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Веб-интерфейс для визуализации работы радара в реальном времени.
 * 
 * Предоставляет:
 * - WebSocket для передачи данных спектра и детекций
 * - HTML страницу с графиками (Chart.js)
 * - Real-time обновление спектрограммы
 * 
 * Доступен по адресу: http://localhost:8080
 * 
 * @author Acoustic Radar Team
 */
public class WebVisualization {
    
    private static final Logger logger = LoggerFactory.getLogger(WebVisualization.class);
    private static final int WEB_PORT = 8080;
    
    private final Javalin app;
    private final Gson gson;
    private final Set<WsContext> clients;
    
    /**
     * Конструктор веб-визуализации.
     */
    public WebVisualization() {
        this.gson = new Gson();
        this.clients = ConcurrentHashMap.newKeySet();
        
        // Создаем Javalin приложение
        this.app = Javalin.create();
        
        // Настраиваем маршруты
        setupRoutes();
        
        logger.info("🌐 Веб-интерфейс инициализирован");
    }
    
    /**
     * Настраивает маршруты веб-сервера.
     */
    private void setupRoutes() {
        // Главная страница
        app.get("/", ctx -> {
            ctx.html(getHtmlPage());
        });
        
        // WebSocket для real-time данных
        app.ws("/ws", ws -> {
            ws.onConnect(ctx -> {
                clients.add(ctx);
                logger.info("🔌 Клиент подключен к WebSocket: {}", ctx.session.getRemoteAddress());
                
                // Отправляем приветственное сообщение
                Map<String, Object> welcome = new HashMap<>();
                welcome.put("type", "connected");
                welcome.put("message", "Подключено к Acoustic Doppler Radar");
                ctx.send(gson.toJson(welcome));
            });
            
            ws.onMessage(ctx -> {
                // Обрабатываем ping от клиента для поддержания соединения
                if ("ping".equals(ctx.message())) {
                    ctx.send("{\"type\":\"pong\"}");
                }
            });
            
            ws.onClose(ctx -> {
                clients.remove(ctx);
                logger.info("🔌 Клиент отключен от WebSocket");
            });
            
            ws.onError(ctx -> {
                logger.error("❌ Ошибка WebSocket: {}", ctx.error().getMessage());
            });
        });
        
        // API для получения статистики
        app.get("/api/stats", ctx -> {
            Map<String, Object> stats = new HashMap<>();
            stats.put("connectedClients", clients.size());
            stats.put("timestamp", System.currentTimeMillis());
            ctx.json(stats);
        });
    }
    
    /**
     * Запускает веб-сервер.
     */
    public void start() {
        app.start(WEB_PORT);
        logger.info("🌐 Веб-интерфейс запущен: http://localhost:{}", WEB_PORT);
        logger.info("📊 Откройте браузер для визуализации в реальном времени");
    }
    
    /**
     * Останавливает веб-сервер.
     */
    public void stop() {
        app.stop();
        logger.info("🌐 Веб-интерфейс остановлен");
    }
    
    /**
     * Отправляет данные спектра всем подключенным клиентам.
     * 
     * @param frequencies массив частот
     * @param magnitudes массив магнитуд
     * @param carrierFreq несущая частота
     */
    public void sendSpectrum(double[] frequencies, double[] magnitudes, double carrierFreq) {
        if (clients.isEmpty()) return;
        
        Map<String, Object> data = new HashMap<>();
        data.put("type", "spectrum");
        data.put("frequencies", frequencies);
        data.put("magnitudes", magnitudes);
        data.put("carrierFreq", carrierFreq);
        data.put("timestamp", System.currentTimeMillis());
        
        String json = gson.toJson(data);
        clients.forEach(ctx -> {
            try {
                ctx.send(json);
            } catch (Exception e) {
                logger.error("Ошибка отправки данных клиенту: {}", e.getMessage());
            }
        });
    }
    
    /**
     * Отправляет событие детекции движения.
     * 
     * @param direction направление движения
     * @param carrierMag магнитуда несущей
     * @param upperSideband верхняя боковая полоса
     * @param lowerSideband нижняя боковая полоса
     * @param asymmetry асимметрия в процентах
     */
    public void sendDetection(String direction, double carrierMag, double upperSideband, 
                             double lowerSideband, double asymmetry) {
        if (clients.isEmpty()) return;
        
        Map<String, Object> data = new HashMap<>();
        data.put("type", "detection");
        data.put("direction", direction);
        data.put("carrierMagnitude", carrierMag);
        data.put("upperSideband", upperSideband);
        data.put("lowerSideband", lowerSideband);
        data.put("asymmetry", asymmetry);
        data.put("timestamp", System.currentTimeMillis());
        
        String json = gson.toJson(data);
        clients.forEach(ctx -> {
            try {
                ctx.send(json);
            } catch (Exception e) {
                logger.error("Ошибка отправки детекции клиенту: {}", e.getMessage());
            }
        });
    }
    
    /**
     * Отправляет диагностическую информацию.
     * 
     * @param info карта с диагностическими данными
     */
    public void sendDiagnostics(Map<String, Object> info) {
        if (clients.isEmpty()) return;
        
        Map<String, Object> data = new HashMap<>();
        data.put("type", "diagnostics");
        data.putAll(info);
        data.put("timestamp", System.currentTimeMillis());
        
        String json = gson.toJson(data);
        clients.forEach(ctx -> {
            try {
                ctx.send(json);
            } catch (Exception e) {
                logger.error("Ошибка отправки диагностики клиенту: {}", e.getMessage());
            }
        });
    }
    
    /**
     * Отправляет событие детекции движения через Wi-Fi.
     * 
     * @param analysis результат анализа движения
     */
    public void sendWiFiDetection(org.example.WiFiRadarProcessor.MotionAnalysis analysis) {
        if (clients.isEmpty()) return;
        
        Map<String, Object> data = new HashMap<>();
        data.put("type", "wifi_detection");
        data.put("direction", analysis.direction);
        data.put("intensity", analysis.intensity);
        data.put("distanceChange", analysis.distanceChange);
        data.put("rssiChange", analysis.rssiChange);
        data.put("affectedAPs", analysis.affectedAPs);
        data.put("timestamp", System.currentTimeMillis());
        
        String json = gson.toJson(data);
        clients.forEach(ctx -> {
            try {
                ctx.send(json);
            } catch (Exception e) {
                logger.error("Ошибка отправки Wi-Fi детекции клиенту: {}", e.getMessage());
            }
        });
    }
    
    /**
     * Отправляет данные Wi-Fi измерений (для графика RSSI).
     * 
     * @param measurements список измерений
     */
    public void sendWiFiMeasurements(java.util.List<org.example.WiFiRadarProcessor.WiFiMeasurement> measurements) {
        if (clients.isEmpty()) return;
        
        java.util.List<Map<String, Object>> measurementsList = new java.util.ArrayList<>();
        for (var m : measurements) {
            Map<String, Object> measurement = new HashMap<>();
            measurement.put("ssid", m.ssid);
            measurement.put("mac", m.macAddress);
            measurement.put("rssi", m.rssi);
            measurement.put("distance", m.distanceMm / 1000.0);
            measurementsList.add(measurement);
        }
        
        Map<String, Object> data = new HashMap<>();
        data.put("type", "wifi_measurements");
        data.put("measurements", measurementsList);
        data.put("timestamp", System.currentTimeMillis());
        
        String json = gson.toJson(data);
        clients.forEach(ctx -> {
            try {
                ctx.send(json);
            } catch (Exception e) {
                logger.error("Ошибка отправки Wi-Fi измерений клиенту: {}", e.getMessage());
            }
        });
    }
    
    /**
     * Отправляет обновление карты клиентам.
     * 
     * @param mapData данные карты (позиция устройства, стены, объекты, occupancy grid)
     */
    public void sendMapUpdate(Map<String, Object> mapData) {
        if (clients.isEmpty()) {
            logger.debug("⚠️ Нет подключенных WebSocket клиентов для отправки карты");
            return;
        }
        
        try {
            String json = gson.toJson(mapData);
            logger.debug("📤 Отправка карты {} клиентам (размер: {} байт)", clients.size(), json.length());
            
            // Отправляем всем подключенным клиентам
            int sent = 0;
            for (WsContext ctx : clients) {
                try {
                    ctx.send(json);
                    sent++;
                } catch (Exception e) {
                    logger.error("Ошибка отправки обновления карты клиенту: {}", e.getMessage());
                }
            }
            
            if (sent > 0) {
                logger.debug("✅ Карта отправлена {} клиентам", sent);
            }
        } catch (Exception e) {
            logger.error("❌ Ошибка отправки обновления карты: {}", e.getMessage());
        }
    }
    
    /**
     * Возвращает HTML страницу с визуализацией.
     */
    private String getHtmlPage() {
        return """
<!DOCTYPE html>
<html lang="ru">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Acoustic Doppler Radar - Визуализация</title>
    <script src="https://cdn.jsdelivr.net/npm/chart.js@4.4.0/dist/chart.umd.min.js"></script>
    <style>
        * { margin: 0; padding: 0; box-sizing: border-box; }
        body {
            font-family: 'Segoe UI', Tahoma, Geneva, Verdana, sans-serif;
            background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
            color: #fff;
            padding: 20px;
        }
        .container { max-width: 1400px; margin: 0 auto; }
        h1 {
            text-align: center;
            margin-bottom: 10px;
            font-size: 2.5em;
            text-shadow: 2px 2px 4px rgba(0,0,0,0.3);
        }
        .subtitle {
            text-align: center;
            margin-bottom: 30px;
            opacity: 0.9;
            font-size: 1.1em;
        }
        .status {
            background: rgba(255,255,255,0.1);
            backdrop-filter: blur(10px);
            border-radius: 15px;
            padding: 20px;
            margin-bottom: 20px;
            display: flex;
            justify-content: space-around;
            align-items: center;
        }
        .status-item {
            text-align: center;
        }
        .status-label {
            font-size: 0.9em;
            opacity: 0.8;
            margin-bottom: 5px;
        }
        .status-value {
            font-size: 1.8em;
            font-weight: bold;
        }
        .charts {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 20px;
            margin-bottom: 20px;
        }
        .chart-container {
            background: rgba(255,255,255,0.95);
            border-radius: 15px;
            padding: 20px;
            box-shadow: 0 8px 32px rgba(0,0,0,0.2);
        }
        .chart-title {
            color: #333;
            font-size: 1.3em;
            margin-bottom: 15px;
            font-weight: 600;
        }
        .detections {
            background: rgba(255,255,255,0.1);
            backdrop-filter: blur(10px);
            border-radius: 15px;
            padding: 20px;
            max-height: 300px;
            overflow-y: auto;
        }
        .detection-item {
            background: rgba(255,255,255,0.1);
            padding: 12px;
            margin-bottom: 10px;
            border-radius: 8px;
            border-left: 4px solid;
            animation: slideIn 0.3s ease;
        }
        .detection-approaching { border-left-color: #4CAF50; }
        .detection-receding { border-left-color: #f44336; }
        @keyframes slideIn {
            from { transform: translateX(-20px); opacity: 0; }
            to { transform: translateX(0); opacity: 1; }
        }
        .connection-status {
            position: fixed;
            top: 20px;
            right: 20px;
            padding: 10px 20px;
            border-radius: 25px;
            font-weight: bold;
            box-shadow: 0 4px 12px rgba(0,0,0,0.2);
        }
        .connected { background: #4CAF50; }
        .disconnected { background: #f44336; }
        canvas { max-height: 300px; }
    </style>
</head>
<body>
    <div class="connection-status disconnected" id="connectionStatus">⚫ Отключено</div>
    
    <div class="container">
        <h1>🎯 Acoustic Doppler Radar + Wi-Fi</h1>
        <p class="subtitle">Мультимодальная система детекции движения</p>
        
        <div class="status">
            <div class="status-item">
                <div class="status-label">🔊 Акустика</div>
                <div class="status-value" id="acousticCount">0</div>
            </div>
            <div class="status-item">
                <div class="status-label">📡 Wi-Fi</div>
                <div class="status-value" id="wifiCount">0</div>
            </div>
            <div class="status-item">
                <div class="status-label">Всего детекций</div>
                <div class="status-value" id="detectionCount">0</div>
            </div>
        </div>
        
        <div class="charts">
            <div class="chart-container">
                <div class="chart-title">📊 Акустический спектр (18-20 кГц)</div>
                <canvas id="spectrumChart"></canvas>
            </div>
            <div class="chart-container">
                <div class="chart-title">📡 Wi-Fi сигналы (RSSI)</div>
                <canvas id="wifiChart"></canvas>
            </div>
        </div>
        
        <div class="charts">
            <div class="chart-container">
                <div class="chart-title">📈 История акустических детекций</div>
                <canvas id="detectionChart"></canvas>
            </div>
            <div class="chart-container">
                <div class="chart-title">📊 История Wi-Fi детекций</div>
                <canvas id="wifiDetectionChart"></canvas>
            </div>
        </div>
        
        <!-- Карта помещения -->
        <div class="chart-row">
            <div class="chart-container" style="grid-column: 1 / -1;">
                <div class="chart-title">🗺️ Карта помещения (вид сверху)</div>
                <canvas id="mapCanvas" width="800" height="600" style="border: 2px solid #333; background: white; cursor: move;"></canvas>
                <div style="margin-top: 10px; display: flex; gap: 20px; justify-content: space-between; align-items: center;">
                    <div style="display: flex; gap: 20px;">
                        <span>🔵 Стены</span>
                        <span>🔴 Объекты</span>
                        <span>🟢 Устройство</span>
                        <span style="color: gray;">━━ Траектория</span>
                    </div>
                    <div style="display: flex; gap: 10px;">
                        <button onclick="resetMapView()" style="padding: 5px 15px; cursor: pointer;">🎯 Центрировать</button>
                        <button onclick="zoomIn()" style="padding: 5px 15px; cursor: pointer;">🔍 +</button>
                        <button onclick="zoomOut()" style="padding: 5px 15px; cursor: pointer;">🔍 -</button>
                        <button onclick="clearTrajectory()" style="padding: 5px 15px; cursor: pointer;">🗑️ Очистить</button>
                        <span id="mapScale" style="padding: 5px 10px; background: #f0f0f0; border-radius: 4px;">Масштаб: 10x</span>
                        <span id="mapInfo" style="padding: 5px 10px; background: #e3f2fd; border-radius: 4px; font-size: 11px;">Позиция: (0.0, 0.0)</span>
                    </div>
                </div>
                <div style="margin-top: 5px; text-align: center; color: #666; font-size: 12px;">
                    💡 Используйте колесико мыши для масштабирования, перетаскивайте карту мышью
                </div>
            </div>
        </div>
        
        <div class="detections">
            <div class="chart-title">🎯 Последние детекции</div>
            <div id="detectionsList"></div>
        </div>
    </div>
    
    <script>
        // WebSocket подключение
        const ws = new WebSocket('ws://' + window.location.host + '/ws');
        let acousticCount = 0;
        let wifiCount = 0;
        let detectionCount = 0;
        let pingInterval = null;
        
        // Данные Wi-Fi точек доступа
        const wifiData = new Map(); // MAC -> {ssid, rssi, distance}
        
        // График спектра
        const spectrumCtx = document.getElementById('spectrumChart').getContext('2d');
        const spectrumChart = new Chart(spectrumCtx, {
            type: 'line',
            data: {
                labels: [],
                datasets: [{
                    label: 'Магнитуда',
                    data: [],
                    borderColor: '#667eea',
                    backgroundColor: 'rgba(102, 126, 234, 0.1)',
                    borderWidth: 2,
                    fill: true,
                    tension: 0.4
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    y: { beginAtZero: true, title: { display: true, text: 'Магнитуда' } },
                    x: { title: { display: true, text: 'Частота (кГц)' } }
                },
                animation: { duration: 200 }
            }
        });
        
        // График акустических детекций
        const detectionCtx = document.getElementById('detectionChart').getContext('2d');
        const detectionChart = new Chart(detectionCtx, {
            type: 'bar',
            data: {
                labels: [],
                datasets: [{
                    label: 'К устройству',
                    data: [],
                    backgroundColor: 'rgba(76, 175, 80, 0.7)'
                }, {
                    label: 'От устройства',
                    data: [],
                    backgroundColor: 'rgba(244, 67, 54, 0.7)'
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    y: { beginAtZero: true, title: { display: true, text: 'Асимметрия (%)' } },
                    x: { title: { display: true, text: 'Время' } }
                }
            }
        });
        
        // График Wi-Fi сигналов (RSSI)
        const wifiCtx = document.getElementById('wifiChart').getContext('2d');
        const wifiChart = new Chart(wifiCtx, {
            type: 'line',
            data: {
                labels: [],
                datasets: []
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    y: { 
                        title: { display: true, text: 'RSSI (dBm)' },
                        reverse: true  // Меньше = лучше для RSSI
                    },
                    x: { title: { display: true, text: 'Время' } }
                },
                animation: { duration: 200 }
            }
        });
        
        // График Wi-Fi детекций
        const wifiDetectionCtx = document.getElementById('wifiDetectionChart').getContext('2d');
        const wifiDetectionChart = new Chart(wifiDetectionCtx, {
            type: 'bar',
            data: {
                labels: [],
                datasets: [{
                    label: 'Приближается',
                    data: [],
                    backgroundColor: 'rgba(33, 150, 243, 0.7)'
                }, {
                    label: 'Удаляется',
                    data: [],
                    backgroundColor: 'rgba(255, 152, 0, 0.7)'
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    y: { beginAtZero: true, title: { display: true, text: 'Интенсивность (%)' } },
                    x: { title: { display: true, text: 'Время' } }
                }
            }
        });
        
        // Обработка WebSocket сообщений
        ws.onopen = () => {
            document.getElementById('connectionStatus').className = 'connection-status connected';
            document.getElementById('connectionStatus').textContent = '🟢 Подключено';
            
            // Отправляем ping каждые 20 секунд для поддержания соединения
            pingInterval = setInterval(() => {
                if (ws.readyState === WebSocket.OPEN) {
                    ws.send('ping');
                }
            }, 20000);
        };
        
        ws.onclose = () => {
            document.getElementById('connectionStatus').className = 'connection-status disconnected';
            document.getElementById('connectionStatus').textContent = '⚫ Отключено';
            
            if (pingInterval) {
                clearInterval(pingInterval);
                pingInterval = null;
            }
        };
        
        ws.onmessage = (event) => {
            const data = JSON.parse(event.data);
            
            if (data.type === 'spectrum') {
                updateSpectrum(data);
            } else if (data.type === 'detection') {
                updateDetection(data);
            } else if (data.type === 'wifi_detection') {
                updateWiFiDetection(data);
            } else if (data.type === 'wifi_measurements') {
                updateWiFiMeasurements(data);
            } else if (data.type === 'diagnostics') {
                updateDiagnostics(data);
            } else if (data.type === 'map_update') {
                updateMap(data);
            } else {
                console.log('Неизвестный тип сообщения:', data.type);
            }
        };
        
        function updateSpectrum(data) {
            const freqsKHz = data.frequencies.map(f => (f / 1000).toFixed(1));
            spectrumChart.data.labels = freqsKHz;
            spectrumChart.data.datasets[0].data = data.magnitudes;
            spectrumChart.update('none');
        }
        
        function updateDetection(data) {
            acousticCount++;
            detectionCount++;
            document.getElementById('acousticCount').textContent = acousticCount;
            document.getElementById('detectionCount').textContent = detectionCount;
            
            // Добавляем в список
            const list = document.getElementById('detectionsList');
            const time = new Date().toLocaleTimeString();
            const item = document.createElement('div');
            item.className = 'detection-item detection-' + 
                (data.direction === 'К УСТРОЙСТВУ' ? 'approaching' : 'receding');
            item.innerHTML = `
                <strong>${time}</strong> - ${data.direction === 'К УСТРОЙСТВУ' ? '🔵' : '🔴'} ${data.direction}<br>
                Асимметрия: ${data.asymmetry.toFixed(1)}% | Несущая: ${data.carrierMagnitude.toFixed(1)}
            `;
            list.insertBefore(item, list.firstChild);
            
            // Ограничиваем количество элементов
            while (list.children.length > 10) {
                list.removeChild(list.lastChild);
            }
            
            // Обновляем график детекций
            detectionChart.data.labels.push(time);
            if (data.direction === 'К УСТРОЙСТВУ') {
                detectionChart.data.datasets[0].data.push(data.asymmetry);
                detectionChart.data.datasets[1].data.push(0);
            } else {
                detectionChart.data.datasets[0].data.push(0);
                detectionChart.data.datasets[1].data.push(data.asymmetry);
            }
            
            // Ограничиваем историю
            if (detectionChart.data.labels.length > 20) {
                detectionChart.data.labels.shift();
                detectionChart.data.datasets[0].data.shift();
                detectionChart.data.datasets[1].data.shift();
            }
            
            detectionChart.update();
        }
        
        function updateWiFiDetection(data) {
            wifiCount++;
            detectionCount++;
            document.getElementById('wifiCount').textContent = wifiCount;
            document.getElementById('detectionCount').textContent = detectionCount;
            
            // Добавляем в список
            const list = document.getElementById('detectionsList');
            const time = new Date().toLocaleTimeString();
            const item = document.createElement('div');
            item.className = 'detection-item detection-' + 
                (data.direction === 'ПРИБЛИЖАЕТСЯ' ? 'approaching' : 'receding');
            item.innerHTML = `
                <strong>${time}</strong> - 📡 Wi-Fi: ${data.direction}<br>
                Интенсивность: ${(data.intensity * 100).toFixed(0)}% | 
                Δd: ${data.distanceChange.toFixed(2)}м | 
                ΔRSSI: ${data.rssiChange.toFixed(1)}dBm<br>
                Точки: ${data.affectedAPs.join(', ')}
            `;
            list.insertBefore(item, list.firstChild);
            
            // Ограничиваем количество элементов
            while (list.children.length > 10) {
                list.removeChild(list.lastChild);
            }
            
            // Обновляем график Wi-Fi детекций
            wifiDetectionChart.data.labels.push(time);
            if (data.direction === 'ПРИБЛИЖАЕТСЯ') {
                wifiDetectionChart.data.datasets[0].data.push(data.intensity * 100);
                wifiDetectionChart.data.datasets[1].data.push(0);
            } else {
                wifiDetectionChart.data.datasets[0].data.push(0);
                wifiDetectionChart.data.datasets[1].data.push(data.intensity * 100);
            }
            
            // Ограничиваем историю
            if (wifiDetectionChart.data.labels.length > 20) {
                wifiDetectionChart.data.labels.shift();
                wifiDetectionChart.data.datasets[0].data.shift();
                wifiDetectionChart.data.datasets[1].data.shift();
            }
            
            wifiDetectionChart.update();
            
            // Обновляем график RSSI для затронутых точек
            updateWiFiSignals(data);
        }
        
        function updateWiFiMeasurements(data) {
            const time = new Date().toLocaleTimeString();
            
            // Обновляем данные для каждой точки доступа
            data.measurements.forEach(m => {
                // Сохраняем в Map
                wifiData.set(m.mac, {
                    ssid: m.ssid,
                    rssi: m.rssi,
                    distance: m.distance
                });
                
                // Ищем или создаем dataset для этой точки
                let dataset = wifiChart.data.datasets.find(ds => ds.label === m.ssid);
                
                if (!dataset) {
                    // Создаем новый dataset
                    const colors = [
                        'rgba(255, 99, 132, 1)',
                        'rgba(54, 162, 235, 1)',
                        'rgba(255, 206, 86, 1)',
                        'rgba(75, 192, 192, 1)',
                        'rgba(153, 102, 255, 1)',
                        'rgba(255, 159, 64, 1)'
                    ];
                    const color = colors[wifiChart.data.datasets.length % colors.length];
                    
                    dataset = {
                        label: m.ssid,
                        data: [],
                        borderColor: color,
                        backgroundColor: color.replace('1)', '0.1)'),
                        borderWidth: 2,
                        fill: false,
                        tension: 0.4
                    };
                    wifiChart.data.datasets.push(dataset);
                }
                
                // Добавляем точку данных (RSSI)
                dataset.data.push(m.rssi);
                
                // Ограничиваем историю
                if (dataset.data.length > 30) {
                    dataset.data.shift();
                }
            });
            
            // Обновляем метки времени
            if (wifiChart.data.labels.length === 0 || 
                wifiChart.data.labels[wifiChart.data.labels.length - 1] !== time) {
                wifiChart.data.labels.push(time);
            }
            
            // Ограничиваем метки
            if (wifiChart.data.labels.length > 30) {
                wifiChart.data.labels.shift();
                // Удаляем первую точку из всех datasets
                wifiChart.data.datasets.forEach(ds => {
                    if (ds.data.length > 30) {
                        ds.data.shift();
                    }
                });
            }
            
            wifiChart.update('none');
        }
        
        function updateWiFiSignals(data) {
            // Эта функция теперь не нужна, так как updateWiFiMeasurements обрабатывает все
        }
        
        function updateDiagnostics(data) {
            if (data.carrierMagnitude !== undefined) {
                document.getElementById('carrierMag').textContent = data.carrierMagnitude.toFixed(1);
            }
            if (data.snr !== undefined) {
                document.getElementById('snr').textContent = data.snr.toFixed(1);
            }
        }
        
        // Карта
        const mapCanvas = document.getElementById('mapCanvas');
        const mapCtx = mapCanvas.getContext('2d');
        let mapScale = 10; // пикселей на метр (начинаем с меньшего масштаба)
        let mapOffsetX = 0; // Смещение карты
        let mapOffsetY = 0;
        let trajectory = [];
        let autoCenter = true; // Автоматическое центрирование
        let smoothedDevicePos = null; // Сглаженная позиция устройства
        const smoothingFactor = 0.3; // Коэффициент сглаживания (0-1)
        
        // Управление мышью
        let isDragging = false;
        let lastMouseX = 0;
        let lastMouseY = 0;
        
        mapCanvas.addEventListener('mousedown', (e) => {
            isDragging = true;
            lastMouseX = e.clientX;
            lastMouseY = e.clientY;
            autoCenter = false; // Отключаем автоцентрирование при ручном управлении
        });
        
        mapCanvas.addEventListener('mousemove', (e) => {
            if (isDragging) {
                const dx = e.clientX - lastMouseX;
                const dy = e.clientY - lastMouseY;
                mapOffsetX += dx;
                mapOffsetY += dy;
                lastMouseX = e.clientX;
                lastMouseY = e.clientY;
            }
        });
        
        mapCanvas.addEventListener('mouseup', () => {
            isDragging = false;
        });
        
        mapCanvas.addEventListener('wheel', (e) => {
            e.preventDefault();
            const delta = e.deltaY > 0 ? 0.9 : 1.1;
            mapScale *= delta;
            mapScale = Math.max(0.5, Math.min(500, mapScale)); // Ограничиваем 0.5-500
            updateScaleDisplay();
        });
        
        function resetMapView() {
            autoCenter = true;
            mapScale = 10;
            mapOffsetX = 0;
            mapOffsetY = 0;
            updateScaleDisplay();
        }
        
        function zoomIn() {
            mapScale *= 1.2;
            mapScale = Math.min(100, mapScale);
            updateScaleDisplay();
        }
        
        function zoomOut() {
            mapScale *= 0.8;
            mapScale = Math.max(0.5, mapScale);
            updateScaleDisplay();
        }
        
        function clearTrajectory() {
            trajectory = [];
        }
        
        function updateScaleDisplay() {
            document.getElementById('mapScale').textContent = 'Масштаб: ' + mapScale.toFixed(1) + 'x';
            if (smoothedDevicePos) {
                document.getElementById('mapInfo').textContent = 
                    'Позиция: (' + smoothedDevicePos.x.toFixed(2) + 'm, ' + smoothedDevicePos.y.toFixed(2) + 'm) | ' +
                    'Угол: ' + smoothedDevicePos.orientation.toFixed(1) + '°';
            }
        }
        
        function updateMap(data) {
            console.log('📍 Обновление карты:', data);
            console.log('   Позиция устройства:', data.device_position);
            console.log('   Стен:', data.walls ? data.walls.length : 0);
            console.log('   Объектов:', data.objects ? data.objects.length : 0);
            
            // Сглаживание позиции устройства
            if (data.device_position) {
                if (smoothedDevicePos === null) {
                    smoothedDevicePos = {
                        x: data.device_position.x,
                        y: data.device_position.y,
                        orientation: data.device_position.orientation
                    };
                } else {
                    // Экспоненциальное сглаживание
                    smoothedDevicePos.x = smoothedDevicePos.x * (1 - smoothingFactor) + data.device_position.x * smoothingFactor;
                    smoothedDevicePos.y = smoothedDevicePos.y * (1 - smoothingFactor) + data.device_position.y * smoothingFactor;
                    smoothedDevicePos.orientation = smoothedDevicePos.orientation * (1 - smoothingFactor) + data.device_position.orientation * smoothingFactor;
                }
            }
            
            // Автоматическое центрирование на устройстве (используем сглаженную позицию)
            if (autoCenter && smoothedDevicePos) {
                mapOffsetX = -smoothedDevicePos.x * mapScale;
                mapOffsetY = smoothedDevicePos.y * mapScale;
            }
            
            // Очищаем canvas
            mapCtx.clearRect(0, 0, mapCanvas.width, mapCanvas.height);
            
            // Рисуем сетку
            drawGrid();
            
            // Добавляем текущую позицию в траекторию (используем сглаженную)
            if (smoothedDevicePos) {
                // Добавляем только если переместились достаточно далеко (> 5 см)
                const lastPoint = trajectory.length > 0 ? trajectory[trajectory.length - 1] : null;
                const distance = lastPoint ? 
                    Math.sqrt(Math.pow(smoothedDevicePos.x - lastPoint.x, 2) + Math.pow(smoothedDevicePos.y - lastPoint.y, 2)) : 
                    999;
                
                if (distance > 0.05) { // 5 см
                    trajectory.push({
                        x: smoothedDevicePos.x,
                        y: smoothedDevicePos.y
                    });
                    if (trajectory.length > 200) trajectory.shift();
                }
            }
            
            // Рисуем траекторию
            if (trajectory.length > 1) {
                mapCtx.strokeStyle = 'rgba(128, 128, 128, 0.5)';
                mapCtx.lineWidth = 2;
                mapCtx.beginPath();
                const first = worldToScreen(trajectory[0]);
                mapCtx.moveTo(first.x, first.y);
                for (let i = 1; i < trajectory.length; i++) {
                    const point = worldToScreen(trajectory[i]);
                    mapCtx.lineTo(point.x, point.y);
                }
                mapCtx.stroke();
            }
            
            // Рисуем стены
            if (data.walls) {
                mapCtx.strokeStyle = 'blue';
                mapCtx.lineWidth = 3;
                data.walls.forEach(wall => {
                    const start = worldToScreen(wall.start);
                    const end = worldToScreen(wall.end);
                    mapCtx.beginPath();
                    mapCtx.moveTo(start.x, start.y);
                    mapCtx.lineTo(end.x, end.y);
                    mapCtx.stroke();
                    
                    // Точки на концах
                    mapCtx.fillStyle = 'blue';
                    mapCtx.beginPath();
                    mapCtx.arc(start.x, start.y, 4, 0, Math.PI * 2);
                    mapCtx.fill();
                    mapCtx.beginPath();
                    mapCtx.arc(end.x, end.y, 4, 0, Math.PI * 2);
                    mapCtx.fill();
                });
            }
            
            // Рисуем объекты
            if (data.objects) {
                mapCtx.fillStyle = 'red';
                data.objects.forEach(obj => {
                    const pos = worldToScreen(obj.position);
                    mapCtx.beginPath();
                    mapCtx.arc(pos.x, pos.y, 8, 0, Math.PI * 2);
                    mapCtx.fill();
                    
                    // Вектор скорости
                    if (obj.velocity && (obj.velocity.x !== 0 || obj.velocity.y !== 0)) {
                        const velEnd = worldToScreen({
                            x: obj.position.x + obj.velocity.x * 0.5,
                            y: obj.position.y + obj.velocity.y * 0.5
                        });
                        mapCtx.strokeStyle = 'red';
                        mapCtx.lineWidth = 2;
                        mapCtx.beginPath();
                        mapCtx.moveTo(pos.x, pos.y);
                        mapCtx.lineTo(velEnd.x, velEnd.y);
                        mapCtx.stroke();
                    }
                });
            }
            
            // Рисуем устройство (используем сглаженную позицию)
            if (smoothedDevicePos) {
                const pos = worldToScreen(smoothedDevicePos);
                drawDevice(pos.x, pos.y, smoothedDevicePos.orientation);
            }
            
            // Обновляем информацию
            updateScaleDisplay();
        }
        
        function drawGrid() {
            const centerX = mapCanvas.width / 2;
            const centerY = mapCanvas.height / 2;
            
            // Вычисляем диапазон видимых метров
            const visibleRange = Math.ceil(Math.max(mapCanvas.width, mapCanvas.height) / mapScale / 2) + 5;
            
            // Определяем шаг сетки в зависимости от масштаба
            let gridStep = 1; // метры
            if (mapScale < 5) gridStep = 5;
            else if (mapScale < 2) gridStep = 10;
            else if (mapScale > 50) gridStep = 0.5;
            else if (mapScale > 100) gridStep = 0.1;
            
            mapCtx.strokeStyle = 'rgba(200, 200, 200, 0.3)';
            mapCtx.lineWidth = 1;
            mapCtx.fillStyle = 'rgba(100, 100, 100, 0.7)';
            mapCtx.font = '10px Arial';
            
            // Вертикальные линии с метражом
            for (let x = -visibleRange; x <= visibleRange; x += gridStep) {
                const screenX = centerX + mapOffsetX + x * mapScale;
                if (screenX >= 0 && screenX <= mapCanvas.width) {
                    mapCtx.beginPath();
                    mapCtx.moveTo(screenX, 0);
                    mapCtx.lineTo(screenX, mapCanvas.height);
                    mapCtx.stroke();
                    
                    // Подписи (каждые 5 линий или если шаг >= 5)
                    if (x % (gridStep >= 5 ? gridStep : 5) === 0 && x !== 0) {
                        mapCtx.fillText(x + 'm', screenX + 2, 15);
                    }
                }
            }
            
            // Горизонтальные линии с метражом
            for (let y = -visibleRange; y <= visibleRange; y += gridStep) {
                const screenY = centerY + mapOffsetY - y * mapScale;
                if (screenY >= 0 && screenY <= mapCanvas.height) {
                    mapCtx.beginPath();
                    mapCtx.moveTo(0, screenY);
                    mapCtx.lineTo(mapCanvas.width, screenY);
                    mapCtx.stroke();
                    
                    // Подписи
                    if (y % (gridStep >= 5 ? gridStep : 5) === 0 && y !== 0) {
                        mapCtx.fillText(y + 'm', 5, screenY - 2);
                    }
                }
            }
            
            // Оси (жирные)
            mapCtx.strokeStyle = 'rgba(100, 100, 100, 0.5)';
            mapCtx.lineWidth = 2;
            const axisX = centerX + mapOffsetX;
            const axisY = centerY + mapOffsetY;
            mapCtx.beginPath();
            mapCtx.moveTo(axisX, 0);
            mapCtx.lineTo(axisX, mapCanvas.height);
            mapCtx.moveTo(0, axisY);
            mapCtx.lineTo(mapCanvas.width, axisY);
            mapCtx.stroke();
            
            // Подписи осей
            mapCtx.fillStyle = 'rgba(0, 0, 0, 0.8)';
            mapCtx.font = 'bold 12px Arial';
            mapCtx.fillText('0m', axisX + 5, axisY - 5);
        }
        
        function drawDevice(x, y, orientation) {
            mapCtx.save();
            mapCtx.translate(x, y);
            mapCtx.rotate(orientation * Math.PI / 180);
            
            mapCtx.fillStyle = 'green';
            mapCtx.beginPath();
            mapCtx.moveTo(20, 0);
            mapCtx.lineTo(-10, -10);
            mapCtx.lineTo(-10, 10);
            mapCtx.closePath();
            mapCtx.fill();
            
            mapCtx.strokeStyle = 'darkgreen';
            mapCtx.lineWidth = 2;
            mapCtx.stroke();
            
            mapCtx.restore();
        }
        
        function worldToScreen(point) {
            const centerX = mapCanvas.width / 2;
            const centerY = mapCanvas.height / 2;
            return {
                x: centerX + mapOffsetX + point.x * mapScale,
                y: centerY + mapOffsetY - point.y * mapScale // Y инвертирован
            };
        }
    </script>
</body>
</html>
                """;
    }
}
