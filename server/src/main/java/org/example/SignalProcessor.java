package org.example;

import org.jtransforms.fft.DoubleFFT_1D;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Процессор сигналов для анализа эффекта Доплера.
 * 
 * Выполняет цифровую обработку сигналов (DSP) для детекции движения
 * на основе сдвига частоты отраженного ультразвукового сигнала.
 * 
 * Физический принцип:
 * Когда объект движется к источнику звука, частота отраженного сигнала
 * увеличивается (положительный сдвиг Доплера).
 * Когда объект удаляется - частота уменьшается (отрицательный сдвиг).
 * 
 * Формула Доплера: f' = f * (v + v_observer) / (v - v_source)
 * Для малых скоростей: Δf ≈ 2 * f * v / c
 * где f - несущая частота, v - скорость объекта, c - скорость звука (343 м/с)
 * 
 * @author Acoustic Radar Team
 */
public class SignalProcessor {
    
    private static final Logger logger = LoggerFactory.getLogger(SignalProcessor.class);
    
    // Константы системы
    private static final int SAMPLE_RATE = 48000;           // Частота дискретизации (Гц)
    private static final int CARRIER_FREQUENCY = 19000;     // Несущая частота ультразвука (Гц)
    private static final int FFT_SIZE = 4096;               // Размер окна FFT (должен быть степенью 2)
    
    /**
     * Почему FFT_SIZE = 4096?
     * 
     * Частотное разрешение FFT: Δf = Fs / N
     * где Fs - частота дискретизации, N - размер FFT
     * 
     * Для 48000 Гц и 4096 точек: Δf = 48000 / 4096 ≈ 11.7 Гц
     * 
     * Это позволяет детектировать движение со скоростью:
     * v = Δf * c / (2 * f) = 11.7 * 343 / (2 * 19000) ≈ 0.1 м/с = 10 см/с
     * 
     * Временное разрешение: T = N / Fs = 4096 / 48000 ≈ 85 мс
     * Это приемлемая задержка для real-time детекции жестов.
     */
    
    private static final double DOPPLER_THRESHOLD = 15.0;   // Порог детекции сдвига (Гц)
    private static final double MAGNITUDE_THRESHOLD = 10.0; // Порог амплитуды для фильтрации шума (понижен для тестирования)
    
    private int processedBlocks = 0; // Счетчик обработанных блоков
    
    private final DoubleFFT_1D fft;
    private final double[] fftBuffer;
    private final double[] window;
    private DataRecorder dataRecorder;
    private WebVisualization webVisualization;
    
    // Callback для передачи детекций в FusionProcessor
    private DetectionCallback detectionCallback;
    
    /**
     * Конструктор процессора сигналов.
     * Инициализирует FFT и оконную функцию.
     */
    public SignalProcessor() {
        this.fft = new DoubleFFT_1D(FFT_SIZE);
        this.fftBuffer = new double[FFT_SIZE * 2]; // Комплексные числа: [real, imag, real, imag, ...]
        this.window = createHannWindow(FFT_SIZE);
        
        double freqResolution = SAMPLE_RATE / (double) FFT_SIZE;
        double timeWindow = FFT_SIZE / (double) SAMPLE_RATE * 1000;
        
        logger.info("✅ SignalProcessor инициализирован:");
        logger.info("   - Размер FFT: {}", FFT_SIZE);
        logger.info("   - Частотное разрешение: {:.2f} Гц", freqResolution);
        logger.info("   - Временное окно: {:.2f} мс", timeWindow);
    }
    
    /**
     * Создает оконную функцию Ханна (Hann window).
     * 
     * Оконная функция необходима для уменьшения спектральной утечки (spectral leakage).
     * Без окна резкие границы сигнала создают артефакты в частотной области.
     * 
     * Формула окна Ханна: w(n) = 0.5 * (1 - cos(2π * n / (N-1)))
     * 
     * @param size размер окна
     * @return массив коэффициентов окна
     */
    private double[] createHannWindow(int size) {
        double[] window = new double[size];
        for (int i = 0; i < size; i++) {
            window[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (size - 1)));
        }
        return window;
    }
    
    private byte[] buffer = new byte[FFT_SIZE * 2]; // Буфер для накопления данных
    private int bufferPosition = 0;
    
    /**
     * Обрабатывает блок аудио данных и детектирует движение.
     * 
     * Алгоритм:
     * 1. Накопление данных в буфере до FFT_SIZE сэмплов
     * 2. Конвертация PCM в double массив
     * 3. Применение оконной функции
     * 4. Выполнение FFT
     * 5. Поиск пика несущей частоты
     * 6. Анализ боковых лепестков для определения направления движения
     * 
     * @param pcmData сырые PCM данные (16-bit signed, little-endian)
     */
    public void processAudioBlock(byte[] pcmData) {
        // Накапливаем данные в буфере
        int bytesToCopy = Math.min(pcmData.length, buffer.length - bufferPosition);
        System.arraycopy(pcmData, 0, buffer, bufferPosition, bytesToCopy);
        bufferPosition += bytesToCopy;
        
        // Если буфер заполнен, обрабатываем
        if (bufferPosition >= buffer.length) {
            processFullBuffer();
            bufferPosition = 0; // Сбрасываем позицию
        }
    }
    
    /**
     * Обрабатывает полный буфер данных.
     */
    private void processFullBuffer() {
        int samplesAvailable = buffer.length / 2; // 2 байта на сэмпл (16-bit)
        if (samplesAvailable < FFT_SIZE) {
            return; // Недостаточно данных
        }
        
        // Конвертируем PCM в double и применяем окно
        for (int i = 0; i < FFT_SIZE; i++) {
            // Читаем 16-bit signed integer (little-endian)
            int sample = (buffer[i * 2] & 0xFF) | (buffer[i * 2 + 1] << 8);
            
            // Нормализуем в диапазон [-1.0, 1.0] и применяем окно
            double normalizedSample = sample / 32768.0;
            fftBuffer[i * 2] = normalizedSample * window[i];     // Реальная часть
            fftBuffer[i * 2 + 1] = 0.0;                          // Мнимая часть
        }
        
        // Выполняем FFT
        fft.complexForward(fftBuffer);
        
        // Анализируем спектр
        analyzeSpectrum();
        
        processedBlocks++;
    }
    
    /**
     * Анализирует спектр после FFT для детекции эффекта Доплера.
     * 
     * Ищет пик на несущей частоте (19 кГц) и анализирует боковые лепестки:
     * - Если энергия выше несущей частоты больше - объект приближается
     * - Если энергия ниже несущей частоты больше - объект удаляется
     */
    private void analyzeSpectrum() {
        // Вычисляем индекс бина для несущей частоты
        // Индекс бина: bin = f * N / Fs
        int carrierBin = (int) Math.round((double) CARRIER_FREQUENCY * FFT_SIZE / SAMPLE_RATE);
        
        // Диапазон для анализа боковых лепестков (±200 Гц от несущей)
        int sidebandRange = (int) Math.round(200.0 * FFT_SIZE / SAMPLE_RATE);
        
        // Вычисляем магнитуду на несущей частоте
        double carrierMagnitude = getMagnitude(carrierBin);
        
        // Диагностика: выводим спектр каждые 50 блоков (примерно раз в 4 секунды)
        if (processedBlocks % 50 == 0) {
            logSpectrumDiagnostics(carrierBin, carrierMagnitude);
        }
        
        // Отправляем спектр в веб-интерфейс каждые 10 блоков (примерно раз в секунду)
        if (processedBlocks % 10 == 0 && webVisualization != null) {
            sendSpectrumToWeb(carrierBin);
        }
        
        // Если сигнал слишком слабый, игнорируем (вероятно, шум)
        if (carrierMagnitude < MAGNITUDE_THRESHOLD) {
            return;
        }
        
        // Анализируем верхнюю боковую полосу (объект приближается)
        double upperSidebandEnergy = 0.0;
        for (int i = carrierBin + 1; i <= carrierBin + sidebandRange && i < FFT_SIZE / 2; i++) {
            upperSidebandEnergy += getMagnitude(i);
        }
        
        // Анализируем нижнюю боковую полосу (объект удаляется)
        double lowerSidebandEnergy = 0.0;
        for (int i = carrierBin - sidebandRange; i < carrierBin && i >= 0; i++) {
            lowerSidebandEnergy += getMagnitude(i);
        }
        
        // Вычисляем разницу энергий
        double energyDifference = upperSidebandEnergy - lowerSidebandEnergy;
        double totalSidebandEnergy = upperSidebandEnergy + lowerSidebandEnergy;
        
        // Детектируем движение, если разница энергий значительна
        if (totalSidebandEnergy > MAGNITUDE_THRESHOLD) {
            double ratio = Math.abs(energyDifference) / totalSidebandEnergy;
            
            if (ratio > 0.3) { // Порог асимметрии 30%
                String direction;
                String emoji;
                if (energyDifference > 0) {
                    // Больше энергии в верхней боковой полосе
                    direction = "К УСТРОЙСТВУ";
                    emoji = "🔵";
                } else {
                    // Больше энергии в нижней боковой полосе
                    direction = "ОТ УСТРОЙСТВА";
                    emoji = "🔴";
                }
                
                // Логируем в консоль и файл
                logger.info("{} ДВИЖЕНИЕ: {} | Несущая: {} | Верхняя: {} | Нижняя: {} | Асимметрия: {}%",
                           emoji, direction, 
                           String.format("%.1f", carrierMagnitude), 
                           String.format("%.1f", upperSidebandEnergy), 
                           String.format("%.1f", lowerSidebandEnergy), 
                           String.format("%.1f", ratio * 100));
                
                // Логируем детекцию в отдельный файл через DataRecorder
                if (dataRecorder != null && dataRecorder.isRecording()) {
                    try {
                        dataRecorder.logDetection(direction, carrierMagnitude, 
                                                 upperSidebandEnergy, lowerSidebandEnergy);
                    } catch (Exception e) {
                        logger.error("❌ Ошибка записи лога детекции: {}", e.getMessage());
                    }
                }
                
                // Отправляем детекцию в веб-интерфейс
                if (webVisualization != null) {
                    webVisualization.sendDetection(direction, carrierMagnitude, 
                                                   upperSidebandEnergy, lowerSidebandEnergy, ratio * 100);
                }
                
                // Отправляем детекцию в FusionProcessor через callback
                if (detectionCallback != null) {
                    detectionCallback.onDetection(carrierMagnitude, upperSidebandEnergy, 
                                                 lowerSidebandEnergy, ratio * 100, direction);
                    logger.debug("✅ Акустическая детекция отправлена в FusionProcessor");
                } else {
                    logger.warn("⚠️ DetectionCallback не установлен! Детекция не передана в FusionProcessor");
                }
            }
        }
    }
    
    /**
     * Вычисляет магнитуду (амплитуду) комплексного числа в FFT буфере.
     * 
     * Магнитуда: |Z| = sqrt(Re² + Im²)
     * 
     * @param bin индекс частотного бина
     * @return магнитуда сигнала
     */
    private double getMagnitude(int bin) {
        double real = fftBuffer[bin * 2];
        double imag = fftBuffer[bin * 2 + 1];
        return Math.sqrt(real * real + imag * imag);
    }
    
    /**
     * Возвращает частоту для заданного индекса бина.
     * 
     * @param bin индекс бина
     * @return частота в Гц
     */
    private double binToFrequency(int bin) {
        return (double) bin * SAMPLE_RATE / FFT_SIZE;
    }
    
    /**
     * Устанавливает DataRecorder для логирования детекций.
     * 
     * @param dataRecorder рекордер данных
     */
    public void setDataRecorder(DataRecorder dataRecorder) {
        this.dataRecorder = dataRecorder;
    }
    
    /**
     * Устанавливает WebVisualization для real-time визуализации.
     * 
     * @param webVisualization веб-визуализация
     */
    public void setWebVisualization(WebVisualization webVisualization) {
        this.webVisualization = webVisualization;
    }
    
    /**
     * Устанавливает callback для передачи детекций
     */
    public void setDetectionCallback(DetectionCallback callback) {
        this.detectionCallback = callback;
    }
    
    /**
     * Интерфейс для callback детекций
     */
    @FunctionalInterface
    public interface DetectionCallback {
        void onDetection(double carrierMag, double upperSideband, double lowerSideband, double asymmetry, String direction);
    }
    
    /**
     * Выводит диагностическую информацию о спектре.
     * Показывает реальные значения магнитуды в интересующем диапазоне.
     * 
     * @param carrierBin индекс бина несущей частоты
     * @param carrierMagnitude магнитуда на несущей частоте
     */
    private void logSpectrumDiagnostics(int carrierBin, double carrierMagnitude) {
        logger.info("🔬 ДИАГНОСТИКА СПЕКТРА (блок #{}):", processedBlocks);
        logger.info("   Несущая частота (19 кГц): магнитуда = {:.2f}", carrierMagnitude);
        
        // Показываем топ-5 пиков в диапазоне 18-20 кГц
        int startBin = (int) Math.round(18000.0 * FFT_SIZE / SAMPLE_RATE);
        int endBin = (int) Math.round(20000.0 * FFT_SIZE / SAMPLE_RATE);
        
        // Находим максимальные пики
        double[] peaks = new double[5];
        int[] peakBins = new int[5];
        
        for (int i = startBin; i <= endBin && i < FFT_SIZE / 2; i++) {
            double mag = getMagnitude(i);
            
            // Вставляем в топ-5 если больше минимального
            for (int j = 0; j < 5; j++) {
                if (mag > peaks[j]) {
                    // Сдвигаем остальные
                    for (int k = 4; k > j; k--) {
                        peaks[k] = peaks[k-1];
                        peakBins[k] = peakBins[k-1];
                    }
                    peaks[j] = mag;
                    peakBins[j] = i;
                    break;
                }
            }
        }
        
        logger.info("   Топ-5 пиков в диапазоне 18-20 кГц:");
        for (int i = 0; i < 5; i++) {
            if (peaks[i] > 0) {
                double freq = binToFrequency(peakBins[i]);
                logger.info("      {}. {:.1f} Гц: магнитуда = {:.2f}", i + 1, freq, peaks[i]);
            }
        }
        
        // Показываем средний уровень шума
        double noiseSum = 0;
        int noiseCount = 0;
        for (int i = startBin; i <= endBin && i < FFT_SIZE / 2; i++) {
            if (Math.abs(i - carrierBin) > 20) { // Вдали от несущей
                noiseSum += getMagnitude(i);
                noiseCount++;
            }
        }
        double avgNoise = noiseCount > 0 ? noiseSum / noiseCount : 0;
        double snr = 20 * Math.log10(carrierMagnitude / (avgNoise + 0.001));
        
        logger.info("   Средний уровень шума: {:.2f}", avgNoise);
        logger.info("   SNR (отношение сигнал/шум): {:.1f} дБ", snr);
        logger.info("   Порог детекции: {:.2f}", MAGNITUDE_THRESHOLD);
        
        // Отправляем диагностику в веб-интерфейс
        if (webVisualization != null) {
            Map<String, Object> diagnostics = new HashMap<>();
            diagnostics.put("carrierMagnitude", carrierMagnitude);
            diagnostics.put("avgNoise", avgNoise);
            diagnostics.put("snr", 20 * Math.log10(carrierMagnitude / (avgNoise + 0.001)));
            diagnostics.put("threshold", MAGNITUDE_THRESHOLD);
            webVisualization.sendDiagnostics(diagnostics);
        }
    }
    
    /**
     * Отправляет данные спектра в веб-интерфейс.
     * 
     * @param carrierBin индекс бина несущей частоты
     */
    private void sendSpectrumToWeb(int carrierBin) {
        // Диапазон 18-20 кГц
        int startBin = (int) Math.round(18000.0 * FFT_SIZE / SAMPLE_RATE);
        int endBin = (int) Math.round(20000.0 * FFT_SIZE / SAMPLE_RATE);
        
        int numPoints = endBin - startBin + 1;
        double[] frequencies = new double[numPoints];
        double[] magnitudes = new double[numPoints];
        
        for (int i = 0; i < numPoints; i++) {
            int bin = startBin + i;
            frequencies[i] = binToFrequency(bin);
            magnitudes[i] = getMagnitude(bin);
        }
        
        webVisualization.sendSpectrum(frequencies, magnitudes, CARRIER_FREQUENCY);
    }
    
    /**
     * Выводит спектр в консоль для отладки (опционально).
     * Полезно для визуализации частотного содержимого сигнала.
     */
    public void printSpectrum() {
        System.out.println("\n=== СПЕКТРАЛЬНЫЙ АНАЛИЗ ===");
        
        // Выводим только интересующий диапазон (18-20 кГц)
        int startBin = (int) Math.round(18000.0 * FFT_SIZE / SAMPLE_RATE);
        int endBin = (int) Math.round(20000.0 * FFT_SIZE / SAMPLE_RATE);
        
        for (int i = startBin; i <= endBin && i < FFT_SIZE / 2; i++) {
            double frequency = binToFrequency(i);
            double magnitude = getMagnitude(i);
            
            if (magnitude > 10.0) { // Показываем только значимые пики
                System.out.printf("%.1f Гц: %.2f%n", frequency, magnitude);
            }
        }
        
        System.out.println("===========================\n");
    }
    
    /**
     * Возвращает статистику обработки
     */
    public String getStats() {
        return String.format("Блоков: %d", processedBlocks);
    }
}
