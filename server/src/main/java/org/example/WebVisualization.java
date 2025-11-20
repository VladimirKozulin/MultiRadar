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
        <h1>🎯 Acoustic Doppler Radar</h1>
        <p class="subtitle">Real-time визуализация ультразвукового радара</p>
        
        <div class="status">
            <div class="status-item">
                <div class="status-label">Несущая частота</div>
                <div class="status-value" id="carrierMag">0.0</div>
            </div>
            <div class="status-item">
                <div class="status-label">SNR (дБ)</div>
                <div class="status-value" id="snr">0.0</div>
            </div>
            <div class="status-item">
                <div class="status-label">Детекций</div>
                <div class="status-value" id="detectionCount">0</div>
            </div>
        </div>
        
        <div class="charts">
            <div class="chart-container">
                <div class="chart-title">📊 Спектр (18-20 кГц)</div>
                <canvas id="spectrumChart"></canvas>
            </div>
            <div class="chart-container">
                <div class="chart-title">📈 История детекций</div>
                <canvas id="detectionChart"></canvas>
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
        let detectionCount = 0;
        let pingInterval = null;
        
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
        
        // График детекций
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
            } else if (data.type === 'diagnostics') {
                updateDiagnostics(data);
            }
        };
        
        function updateSpectrum(data) {
            const freqsKHz = data.frequencies.map(f => (f / 1000).toFixed(1));
            spectrumChart.data.labels = freqsKHz;
            spectrumChart.data.datasets[0].data = data.magnitudes;
            spectrumChart.update('none');
        }
        
        function updateDetection(data) {
            detectionCount++;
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
        
        function updateDiagnostics(data) {
            if (data.carrierMagnitude !== undefined) {
                document.getElementById('carrierMag').textContent = data.carrierMagnitude.toFixed(1);
            }
            if (data.snr !== undefined) {
                document.getElementById('snr').textContent = data.snr.toFixed(1);
            }
        }
    </script>
</body>
</html>
                """;
    }
}
