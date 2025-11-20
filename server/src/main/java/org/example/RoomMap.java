package org.example;

import java.util.ArrayList;
import java.util.List;

/**
 * Карта помещения с Occupancy Grid.
 * 
 * Представляет помещение как сетку ячеек, где каждая ячейка имеет вероятность
 * быть занятой (стена/объект) или свободной.
 * 
 * Использует log-odds представление для эффективного обновления вероятностей.
 * 
 * @author Acoustic Radar Team
 */
public class RoomMap {
    
    // Параметры карты
    private static final double RESOLUTION = 0.1; // 10 см на ячейку
    private static final int WIDTH = 100;  // 10 метров
    private static final int HEIGHT = 100; // 10 метров
    
    // Occupancy Grid (log-odds представление)
    private final double[][] grid = new double[WIDTH][HEIGHT];
    
    // Точки от Wi-Fi радара (для детекции стен)
    private final List<Point2D> wifiPoints = new ArrayList<>();
    
    // Центр карты (начальная позиция устройства)
    private final int centerX = WIDTH / 2;
    private final int centerY = HEIGHT / 2;
    
    /**
     * Конструктор карты
     */
    public RoomMap() {
        // Инициализируем карту (log-odds = 0 означает вероятность 0.5)
        for (int x = 0; x < WIDTH; x++) {
            for (int y = 0; y < HEIGHT; y++) {
                grid[x][y] = 0.0;
            }
        }
    }
    
    /**
     * Обновляет карту на основе новых измерений
     */
    public void updateGrid(FusionProcessor.DevicePosition devicePos,
                          List<FusionProcessor.WiFiMeasurement> wifiMeasurements,
                          FusionProcessor.AcousticMeasurement acousticMeasurement) {
        
        // Конвертируем позицию устройства в координаты сетки
        int deviceGridX = worldToGridX(devicePos.x);
        int deviceGridY = worldToGridY(devicePos.y);
        
        // Помечаем позицию устройства как свободную
        if (isValidCell(deviceGridX, deviceGridY)) {
            updateCell(deviceGridX, deviceGridY, -0.4); // Свободная ячейка
        }
        
        // Обрабатываем Wi-Fi измерения
        for (FusionProcessor.WiFiMeasurement m : wifiMeasurements) {
            double distance = m.distanceMm / 1000.0; // мм → м
            double angle = Math.toRadians(devicePos.orientation + m.angle);
            
            double targetX = devicePos.x + distance * Math.cos(angle);
            double targetY = devicePos.y + distance * Math.sin(angle);
            
            int targetGridX = worldToGridX(targetX);
            int targetGridY = worldToGridY(targetY);
            
            // Трассируем луч от устройства до цели
            traceRay(deviceGridX, deviceGridY, targetGridX, targetGridY, true);
        }
        
        // Обрабатываем акустическое измерение
        if (acousticMeasurement != null) {
            double distance = acousticMeasurement.distanceCm / 100.0; // см → м
            double angle = Math.toRadians(devicePos.orientation + acousticMeasurement.angle);
            
            double targetX = devicePos.x + distance * Math.cos(angle);
            double targetY = devicePos.y + distance * Math.sin(angle);
            
            int targetGridX = worldToGridX(targetX);
            int targetGridY = worldToGridY(targetY);
            
            // Трассируем луч
            traceRay(deviceGridX, deviceGridY, targetGridX, targetGridY, false);
        }
    }
    
    /**
     * Трассирует луч от начальной точки до конечной (алгоритм Брезенхема)
     * 
     * @param x0 начальная X
     * @param y0 начальная Y
     * @param x1 конечная X
     * @param y1 конечная Y
     * @param isWiFi true если Wi-Fi (статичный отражатель), false если акустика (динамичный)
     */
    private void traceRay(int x0, int y0, int x1, int y1, boolean isWiFi) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        
        int x = x0;
        int y = y0;
        
        while (true) {
            // Все ячейки на пути луча - свободные
            if (isValidCell(x, y) && (x != x1 || y != y1)) {
                updateCell(x, y, -0.2); // Свободная ячейка
            }
            
            if (x == x1 && y == y1) {
                break;
            }
            
            int e2 = 2 * err;
            if (e2 > -dy) {
                err -= dy;
                x += sx;
            }
            if (e2 < dx) {
                err += dx;
                y += sy;
            }
        }
        
        // Конечная точка - занятая ячейка
        if (isValidCell(x1, y1)) {
            if (isWiFi) {
                updateCell(x1, y1, 0.7); // Высокая вероятность (стена)
            } else {
                updateCell(x1, y1, 0.4); // Средняя вероятность (объект)
            }
        }
    }
    
    /**
     * Обновляет вероятность занятости ячейки (log-odds)
     * 
     * @param x координата X
     * @param y координата Y
     * @param logOddsUpdate изменение log-odds
     */
    private void updateCell(int x, int y, double logOddsUpdate) {
        grid[x][y] += logOddsUpdate;
        
        // Ограничиваем значения
        grid[x][y] = Math.max(-5.0, Math.min(5.0, grid[x][y]));
    }
    
    /**
     * Добавляет точку от Wi-Fi радара
     */
    public void addWiFiPoint(double worldX, double worldY, int rssi) {
        wifiPoints.add(new Point2D(worldX, worldY));
        
        // Ограничиваем размер списка
        if (wifiPoints.size() > 1000) {
            wifiPoints.remove(0);
        }
    }
    
    /**
     * Возвращает список точек от Wi-Fi радара
     */
    public List<Point2D> getWiFiPoints() {
        return new ArrayList<>(wifiPoints);
    }
    
    /**
     * Конвертирует мировую координату X в координату сетки
     */
    private int worldToGridX(double worldX) {
        return centerX + (int) Math.round(worldX / RESOLUTION);
    }
    
    /**
     * Конвертирует мировую координату Y в координату сетки
     */
    private int worldToGridY(double worldY) {
        return centerY + (int) Math.round(worldY / RESOLUTION);
    }
    
    /**
     * Проверяет, находится ли ячейка в пределах карты
     */
    private boolean isValidCell(int x, int y) {
        return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT;
    }
    
    /**
     * Возвращает вероятность занятости ячейки (0-100)
     */
    public int getCellProbability(int x, int y) {
        if (!isValidCell(x, y)) return 50;
        
        // Конвертируем log-odds в вероятность
        // P = 1 / (1 + exp(-logOdds))
        double probability = 1.0 / (1.0 + Math.exp(-grid[x][y]));
        return (int) Math.round(probability * 100);
    }
    
    /**
     * Возвращает данные карты для отправки клиенту
     */
    public int[] getGridData() {
        int[] data = new int[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                data[y * WIDTH + x] = getCellProbability(x, y);
            }
        }
        return data;
    }
    
    /**
     * Очищает карту
     */
    public void clear() {
        for (int x = 0; x < WIDTH; x++) {
            for (int y = 0; y < HEIGHT; y++) {
                grid[x][y] = 0.0;
            }
        }
        wifiPoints.clear();
    }
    
    /**
     * Возвращает разрешение карты (метров на ячейку)
     */
    public double getResolution() {
        return RESOLUTION;
    }
    
    /**
     * Возвращает ширину карты (ячеек)
     */
    public int getWidth() {
        return WIDTH;
    }
    
    /**
     * Возвращает высоту карты (ячеек)
     */
    public int getHeight() {
        return HEIGHT;
    }
}

/**
 * Точка в 2D пространстве
 */
class Point2D {
    double x, y;
    
    Point2D(double x, double y) {
        this.x = x;
        this.y = y;
    }
    
    double distanceTo(Point2D other) {
        double dx = this.x - other.x;
        double dy = this.y - other.y;
        return Math.sqrt(dx * dx + dy * dy);
    }
}

/**
 * Стена (линия между двумя точками)
 */
class Wall {
    Point2D start, end;
    
    Wall(Point2D start, Point2D end) {
        this.start = start;
        this.end = end;
    }
    
    /**
     * Вычисляет расстояние от точки до линии
     */
    double distanceToPoint(Point2D p) {
        // Формула расстояния от точки до прямой
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        
        double numerator = Math.abs(dy * p.x - dx * p.y + end.x * start.y - end.y * start.x);
        double denominator = Math.sqrt(dx * dx + dy * dy);
        
        return numerator / denominator;
    }
    
    double length() {
        return start.distanceTo(end);
    }
}
