package com.example.mobile_sonar;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.net.wifi.rtt.RangingRequest;
import android.net.wifi.rtt.RangingResult;
import android.net.wifi.rtt.RangingResultCallback;
import android.net.wifi.rtt.WifiRttManager;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Wi-Fi Radar Plugin для Flutter
 * 
 * Предоставляет доступ к Wi-Fi RTT (Round-Trip Time) для измерения
 * расстояния до точек доступа и детекции движения.
 * 
 * Требования:
 * - Android 9+ (API 28+)
 * - Поддержка 802.11mc (Wi-Fi RTT)
 * - Разрешения: ACCESS_FINE_LOCATION, CHANGE_WIFI_STATE
 */
public class WiFiRadarPlugin implements FlutterPlugin, MethodCallHandler {
    private static final String CHANNEL = "com.example.mobile_sonar/wifi_radar";
    
    private Context context;
    private android.app.Activity activity;
    private MethodChannel channel;
    private WifiRttManager rttManager;
    private WifiManager wifiManager;
    private Executor executor;
    
    public WiFiRadarPlugin(android.app.Activity activity) {
        this.activity = activity;
    }
    
    @Override
    public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
        context = binding.getApplicationContext();
        channel = new MethodChannel(binding.getBinaryMessenger(), CHANNEL);
        channel.setMethodCallHandler(this);
        
        // Инициализируем менеджеры
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            rttManager = (WifiRttManager) context.getSystemService(Context.WIFI_RTT_RANGING_SERVICE);
        }
        wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        executor = Executors.newSingleThreadExecutor();
    }
    
    @Override
    public void onMethodCall(@NonNull MethodCall call, @NonNull Result result) {
        switch (call.method) {
            case "isRTTAvailable":
                result.success(isRTTAvailable());
                break;
                
            case "requestPermissions":
                requestPermissions(result);
                break;
                
            case "performRTTScan":
                performRTTScan(result);
                break;
                
            case "performRSSIScan":
                performRSSIScan(result);
                break;
                
            default:
                result.notImplemented();
                break;
        }
    }
    
    /**
     * Проверяет доступность Wi-Fi RTT
     */
    private boolean isRTTAvailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return false; // RTT доступен только с Android 9+
        }
        
        if (rttManager == null) {
            return false;
        }
        
        return rttManager.isAvailable();
    }
    
    /**
     * Запрашивает необходимые разрешения
     */
    private void requestPermissions(Result result) {
        // Проверяем разрешения
        boolean hasLocationPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;
        
        boolean hasWifiPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CHANGE_WIFI_STATE
        ) == PackageManager.PERMISSION_GRANTED;
        
        boolean hasWifiStatePermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_WIFI_STATE
        ) == PackageManager.PERMISSION_GRANTED;
        
        if (hasLocationPermission && hasWifiPermission && hasWifiStatePermission) {
            result.success(true);
        } else {
            // Разрешения уже должны быть запрошены в MainActivity
            // Если их нет - возвращаем false
            result.success(false);
        }
    }
    
    /**
     * Выполняет RTT сканирование
     */
    private void performRTTScan(Result result) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            result.error("NOT_SUPPORTED", "RTT требует Android 9+", null);
            return;
        }
        
        if (rttManager == null || !rttManager.isAvailable()) {
            result.error("NOT_AVAILABLE", "RTT недоступен", null);
            return;
        }
        
        // Сканируем Wi-Fi сети
        wifiManager.startScan();
        List<ScanResult> scanResults = wifiManager.getScanResults();
        
        // Фильтруем только точки с поддержкой RTT (802.11mc)
        List<ScanResult> rttCapable = new ArrayList<>();
        for (ScanResult sr : scanResults) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (sr.is80211mcResponder()) {
                    rttCapable.add(sr);
                }
            }
        }
        
        if (rttCapable.isEmpty()) {
            // Нет точек с RTT - возвращаем пустой результат
            Map<String, Object> emptyResult = new HashMap<>();
            emptyResult.put("measurements", new ArrayList<>());
            emptyResult.put("timestamp", System.currentTimeMillis());
            result.success(emptyResult);
            return;
        }
        
        // Создаем запрос на измерение
        RangingRequest.Builder builder = new RangingRequest.Builder();
        for (ScanResult sr : rttCapable) {
            builder.addAccessPoint(sr);
        }
        RangingRequest request = builder.build();
        
        // Выполняем измерение
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            rttManager.startRanging(request, executor, new RangingResultCallback() {
                @Override
                public void onRangingResults(@NonNull List<RangingResult> results) {
                    // Формируем результат
                    List<Map<String, Object>> measurements = new ArrayList<>();
                    
                    for (RangingResult rr : results) {
                        if (rr.getStatus() == RangingResult.STATUS_SUCCESS) {
                            Map<String, Object> measurement = new HashMap<>();
                            measurement.put("macAddress", rr.getMacAddress().toString());
                            measurement.put("ssid", getSSIDForMAC(rr.getMacAddress().toString(), scanResults));
                            measurement.put("distanceMm", rr.getDistanceMm());
                            measurement.put("distanceStdDevMm", rr.getDistanceStdDevMm());
                            measurement.put("rssi", rr.getRssi());
                            
                            // Определяем частоту
                            int frequency = getFrequencyForMAC(rr.getMacAddress().toString(), scanResults);
                            measurement.put("frequency", frequency);
                            
                            measurements.add(measurement);
                        }
                    }
                    
                    Map<String, Object> finalResult = new HashMap<>();
                    finalResult.put("measurements", measurements);
                    finalResult.put("timestamp", System.currentTimeMillis());
                    
                    result.success(finalResult);
                }
                
                @Override
                public void onRangingFailure(int code) {
                    result.error("RANGING_FAILED", "RTT измерение не удалось: " + code, null);
                }
            });
        }
    }
    
    /**
     * Выполняет RSSI сканирование (запасной вариант)
     */
    private void performRSSIScan(Result result) {
        wifiManager.startScan();
        List<ScanResult> scanResults = wifiManager.getScanResults();
        
        List<Map<String, Object>> networks = new ArrayList<>();
        
        for (ScanResult sr : scanResults) {
            Map<String, Object> network = new HashMap<>();
            network.put("ssid", sr.SSID);
            network.put("macAddress", sr.BSSID);
            network.put("rssi", sr.level);
            network.put("frequency", sr.frequency);
            
            networks.add(network);
        }
        
        Map<String, Object> finalResult = new HashMap<>();
        finalResult.put("networks", networks);
        finalResult.put("timestamp", System.currentTimeMillis());
        
        result.success(finalResult);
    }
    
    /**
     * Получает SSID по MAC адресу
     */
    private String getSSIDForMAC(String mac, List<ScanResult> scanResults) {
        for (ScanResult sr : scanResults) {
            if (sr.BSSID.equals(mac)) {
                return sr.SSID;
            }
        }
        return "Unknown";
    }
    
    /**
     * Получает частоту по MAC адресу
     */
    private int getFrequencyForMAC(String mac, List<ScanResult> scanResults) {
        for (ScanResult sr : scanResults) {
            if (sr.BSSID.equals(mac)) {
                return sr.frequency;
            }
        }
        return 2400; // По умолчанию 2.4 ГГц
    }
    
    @Override
    public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
        channel.setMethodCallHandler(null);
    }
}
