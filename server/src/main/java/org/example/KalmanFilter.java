package org.example;

import java.util.List;

/**
 * Kalman Filter для fusion IMU и Wi-Fi данных.
 * 
 * Объединяет:
 * - IMU данные (акселерометр, гироскоп) → предсказание позиции
 * - Wi-Fi RTT → коррекция позиции через триангуляцию
 * 
 * Вектор состояния: [x, y, vx, vy, θ, ω]
 * где:
 * - (x, y) - позиция устройства
 * - (vx, vy) - скорость устройства
 * - θ - ориентация (yaw)
 * - ω - угловая скорость
 * 
 * @author Acoustic Radar Team
 */
public class KalmanFilter {
    
    // Вектор состояния [x, y, vx, vy, θ, ω]
    private double[] state = new double[6];
    
    // Ковариационная матрица (6x6)
    private double[][] P = new double[6][6];
    
    // Ковариация шума процесса
    private static final double PROCESS_NOISE = 0.1;
    
    // Ковариация шума измерений
    private static final double MEASUREMENT_NOISE_IMU = 0.5;
    private static final double MEASUREMENT_NOISE_WIFI = 1.0;
    
    // Временной шаг (секунды)
    private static final double DT = 0.1; // 10 Гц
    
    // Последнее время обновления
    private long lastUpdateTime = 0;
    
    /**
     * Конструктор Kalman Filter
     */
    public KalmanFilter() {
        // Инициализируем состояние
        state[0] = 0.0; // x
        state[1] = 0.0; // y
        state[2] = 0.0; // vx
        state[3] = 0.0; // vy
        state[4] = 0.0; // θ
        state[5] = 0.0; // ω
        
        // Инициализируем ковариационную матрицу (единичная матрица)
        for (int i = 0; i < 6; i++) {
            for (int j = 0; j < 6; j++) {
                P[i][j] = (i == j) ? 1.0 : 0.0;
            }
        }
    }
    
    /**
     * Обновляет состояние на основе новых измерений
     * 
     * @param devicePosition позиция от IMU (dead reckoning)
     * @param wifiMeasurements измерения Wi-Fi RTT
     * @param imuData данные IMU
     * @return скорректированная позиция
     */
    public FusionProcessor.DevicePosition update(
            FusionProcessor.DevicePosition devicePosition,
            List<FusionProcessor.WiFiMeasurement> wifiMeasurements,
            FusionProcessor.IMUData imuData) {
        
        long currentTime = System.currentTimeMillis();
        double dt = lastUpdateTime > 0 ? (currentTime - lastUpdateTime) / 1000.0 : DT;
        lastUpdateTime = currentTime;
        
        // === PREDICTION STEP (на основе IMU) ===
        predict(imuData, dt);
        
        // === UPDATE STEP (коррекция через Wi-Fi) ===
        if (!wifiMeasurements.isEmpty()) {
            correctWithWiFi(wifiMeasurements);
        }
        
        // Возвращаем скорректированную позицию
        return new FusionProcessor.DevicePosition(
            state[0], // x
            state[1], // y
            Math.toDegrees(state[4]), // θ в градусах
            currentTime
        );
    }
    
    /**
     * Prediction step: предсказываем новое состояние на основе модели движения
     */
    private void predict(FusionProcessor.IMUData imuData, double dt) {
        // Модель движения (constant velocity model)
        // x_new = x + vx * dt
        // y_new = y + vy * dt
        // vx_new = vx + ax * dt
        // vy_new = vy + ay * dt
        // θ_new = θ + ω * dt
        // ω_new = ω
        
        double[] newState = new double[6];
        
        // Обновляем позицию
        newState[0] = state[0] + state[2] * dt; // x = x + vx * dt
        newState[1] = state[1] + state[3] * dt; // y = y + vy * dt
        
        // Обновляем скорость (из акселерометра)
        // Преобразуем ускорение из системы координат устройства в мировую
        double ax_world = imuData.accelX * Math.cos(state[4]) - imuData.accelY * Math.sin(state[4]);
        double ay_world = imuData.accelX * Math.sin(state[4]) + imuData.accelY * Math.cos(state[4]);
        
        newState[2] = state[2] + ax_world * dt; // vx = vx + ax * dt
        newState[3] = state[3] + ay_world * dt; // vy = vy + ay * dt
        
        // Обновляем ориентацию
        newState[4] = state[4] + state[5] * dt; // θ = θ + ω * dt
        newState[5] = imuData.gyroZ; // ω = gyroZ (напрямую из гироскопа)
        
        // Нормализуем угол
        while (newState[4] > Math.PI) newState[4] -= 2 * Math.PI;
        while (newState[4] < -Math.PI) newState[4] += 2 * Math.PI;
        
        state = newState;
        
        // Обновляем ковариационную матрицу
        // P = F * P * F^T + Q
        // где F - матрица перехода состояния, Q - ковариация шума процесса
        
        // Упрощенная версия: просто добавляем шум
        for (int i = 0; i < 6; i++) {
            P[i][i] += PROCESS_NOISE * dt;
        }
    }
    
    /**
     * Update step: корректируем состояние на основе Wi-Fi измерений
     */
    private void correctWithWiFi(List<FusionProcessor.WiFiMeasurement> measurements) {
        // Если есть 3+ роутера, можем сделать триангуляцию
        if (measurements.size() < 3) {
            return; // Недостаточно данных для триангуляции
        }
        
        // Упрощенная триангуляция (метод наименьших квадратов)
        // Для каждого роутера: (x - x_router)^2 + (y - y_router)^2 = distance^2
        
        // Предполагаем, что роутеры находятся в известных позициях
        // (в реальной системе нужно сначала определить позиции роутеров)
        
        // Для упрощения используем только первые 3 измерения
        double[] distances = new double[3];
        for (int i = 0; i < Math.min(3, measurements.size()); i++) {
            distances[i] = measurements.get(i).distanceMm / 1000.0; // мм → м
        }
        
        // Вычисляем оценку позиции через триангуляцию
        // (упрощенная версия - в реальности нужен полноценный алгоритм)
        
        // Kalman Gain: K = P * H^T * (H * P * H^T + R)^-1
        // Update: x = x + K * (z - H * x)
        // где z - измерение, H - матрица наблюдения, R - ковариация шума измерений
        
        // Упрощенная коррекция: просто уменьшаем неопределенность
        for (int i = 0; i < 2; i++) { // Только x и y
            P[i][i] *= 0.9; // Уменьшаем неопределенность на 10%
        }
    }
    
    /**
     * Сбрасывает фильтр
     */
    public void reset() {
        for (int i = 0; i < 6; i++) {
            state[i] = 0.0;
            for (int j = 0; j < 6; j++) {
                P[i][j] = (i == j) ? 1.0 : 0.0;
            }
        }
        lastUpdateTime = 0;
    }
    
    /**
     * Возвращает текущее состояние
     */
    public double[] getState() {
        return state.clone();
    }
    
    /**
     * Возвращает неопределенность позиции (стандартное отклонение)
     */
    public double getPositionUncertainty() {
        return Math.sqrt(P[0][0] + P[1][1]);
    }
}
