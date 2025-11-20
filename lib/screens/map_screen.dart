import 'dart:async';
import 'dart:convert';
import 'package:flutter/material.dart';
import 'dart:math' as math;

/// Экран с картой помещения в реальном времени.
/// 
/// Отображает:
/// - Стены (синие линии)
/// - Объекты (красные точки)
/// - Устройство (зеленый треугольник)
/// - Траекторию движения (серая линия)
class MapScreen extends StatefulWidget {
  const MapScreen({super.key});
  
  @override
  State<MapScreen> createState() => _MapScreenState();
}

class _MapScreenState extends State<MapScreen> {
  // Данные карты
  List<Wall> walls = [];
  List<MapObject> objects = [];
  DevicePosition? devicePosition;
  List<Offset> trajectory = [];
  
  // Параметры отображения
  double scale = 50.0; // пикселей на метр
  Offset offset = Offset.zero;
  
  // Статистика
  int wallsCount = 0;
  int objectsCount = 0;
  
  @override
  void initState() {
    super.initState();
    // TODO: Подключиться к WebSocket серверу для получения обновлений карты
  }
  
  /// Обновляет карту на основе данных от сервера
  void updateMap(Map<String, dynamic> mapData) {
    setState(() {
      // Обновляем позицию устройства
      if (mapData.containsKey('device_position')) {
        final pos = mapData['device_position'];
        devicePosition = DevicePosition(
          x: pos['x'].toDouble(),
          y: pos['y'].toDouble(),
          orientation: pos['orientation'].toDouble(),
        );
        
        // Добавляем в траекторию
        trajectory.add(Offset(devicePosition!.x, devicePosition!.y));
        if (trajectory.length > 100) {
          trajectory.removeAt(0);
        }
      }
      
      // Обновляем стены
      if (mapData.containsKey('walls')) {
        walls.clear();
        for (var wallData in mapData['walls']) {
          walls.add(Wall(
            start: Offset(
              wallData['start']['x'].toDouble(),
              wallData['start']['y'].toDouble(),
            ),
            end: Offset(
              wallData['end']['x'].toDouble(),
              wallData['end']['y'].toDouble(),
            ),
            confidence: wallData['confidence'].toDouble(),
          ));
        }
        wallsCount = walls.length;
      }
      
      // Обновляем объекты
      if (mapData.containsKey('objects')) {
        objects.clear();
        for (var objData in mapData['objects']) {
          objects.add(MapObject(
            id: objData['id'],
            position: Offset(
              objData['position']['x'].toDouble(),
              objData['position']['y'].toDouble(),
            ),
            velocity: Offset(
              objData['velocity']['x'].toDouble(),
              objData['velocity']['y'].toDouble(),
            ),
            confidence: objData['confidence'].toDouble(),
          ));
        }
        objectsCount = objects.length;
      }
    });
  }
  
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Карта помещения'),
        backgroundColor: Colors.blue,
        actions: [
          IconButton(
            icon: const Icon(Icons.refresh),
            onPressed: () {
              setState(() {
                walls.clear();
                objects.clear();
                trajectory.clear();
                devicePosition = null;
              });
            },
            tooltip: 'Очистить карту',
          ),
        ],
      ),
      body: Column(
        children: [
          // Статистика
          Container(
            padding: const EdgeInsets.all(16),
            color: Colors.grey[200],
            child: Row(
              mainAxisAlignment: MainAxisAlignment.spaceAround,
              children: [
                _buildStatItem('Стены', wallsCount, Icons.border_outer, Colors.blue),
                _buildStatItem('Объекты', objectsCount, Icons.circle, Colors.red),
                _buildStatItem('Точек траектории', trajectory.length, Icons.timeline, Colors.grey),
              ],
            ),
          ),
          
          // Карта
          Expanded(
            child: GestureDetector(
              onScaleUpdate: (details) {
                setState(() {
                  scale *= details.scale;
                  scale = scale.clamp(10.0, 200.0);
                  offset += details.focalPointDelta;
                });
              },
              child: CustomPaint(
                painter: MapPainter(
                  walls: walls,
                  objects: objects,
                  devicePosition: devicePosition,
                  trajectory: trajectory,
                  scale: scale,
                  offset: offset,
                ),
                child: Container(),
              ),
            ),
          ),
          
          // Легенда
          Container(
            padding: const EdgeInsets.all(16),
            color: Colors.grey[100],
            child: Row(
              mainAxisAlignment: MainAxisAlignment.spaceAround,
              children: [
                _buildLegendItem('Стены', Colors.blue, isLine: true),
                _buildLegendItem('Объекты', Colors.red),
                _buildLegendItem('Устройство', Colors.green, isTriangle: true),
                _buildLegendItem('Траектория', Colors.grey, isLine: true),
              ],
            ),
          ),
        ],
      ),
    );
  }
  
  Widget _buildStatItem(String label, int value, IconData icon, Color color) {
    return Column(
      children: [
        Icon(icon, color: color, size: 32),
        const SizedBox(height: 4),
        Text(
          value.toString(),
          style: const TextStyle(fontSize: 24, fontWeight: FontWeight.bold),
        ),
        Text(
          label,
          style: const TextStyle(fontSize: 12, color: Colors.grey),
        ),
      ],
    );
  }
  
  Widget _buildLegendItem(String label, Color color, {bool isLine = false, bool isTriangle = false}) {
    return Row(
      children: [
        Container(
          width: 20,
          height: 20,
          decoration: BoxDecoration(
            color: isLine || isTriangle ? Colors.transparent : color,
            border: isLine ? Border(bottom: BorderSide(color: color, width: 3)) : null,
            shape: isTriangle ? BoxShape.rectangle : BoxShape.circle,
          ),
          child: isTriangle
              ? CustomPaint(
                  painter: TrianglePainter(color),
                )
              : null,
        ),
        const SizedBox(width: 8),
        Text(label, style: const TextStyle(fontSize: 12)),
      ],
    );
  }
}

/// Painter для отрисовки карты
class MapPainter extends CustomPainter {
  final List<Wall> walls;
  final List<MapObject> objects;
  final DevicePosition? devicePosition;
  final List<Offset> trajectory;
  final double scale;
  final Offset offset;
  
  MapPainter({
    required this.walls,
    required this.objects,
    required this.devicePosition,
    required this.trajectory,
    required this.scale,
    required this.offset,
  });
  
  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    
    // Рисуем сетку
    _drawGrid(canvas, size, center);
    
    // Рисуем траекторию
    if (trajectory.length > 1) {
      final trajectoryPaint = Paint()
        ..color = Colors.grey.withOpacity(0.5)
        ..strokeWidth = 2.0
        ..style = PaintingStyle.stroke;
      
      final path = Path();
      final firstPoint = _worldToScreen(trajectory.first, center);
      path.moveTo(firstPoint.dx, firstPoint.dy);
      
      for (int i = 1; i < trajectory.length; i++) {
        final point = _worldToScreen(trajectory[i], center);
        path.lineTo(point.dx, point.dy);
      }
      
      canvas.drawPath(path, trajectoryPaint);
    }
    
    // Рисуем стены
    final wallPaint = Paint()
      ..color = Colors.blue
      ..strokeWidth = 3.0
      ..style = PaintingStyle.stroke;
    
    for (var wall in walls) {
      final start = _worldToScreen(wall.start, center);
      final end = _worldToScreen(wall.end, center);
      canvas.drawLine(start, end, wallPaint);
      
      // Рисуем точки на концах стен
      canvas.drawCircle(start, 4, Paint()..color = Colors.blue);
      canvas.drawCircle(end, 4, Paint()..color = Colors.blue);
    }
    
    // Рисуем объекты
    final objectPaint = Paint()
      ..color = Colors.red
      ..style = PaintingStyle.fill;
    
    for (var obj in objects) {
      final pos = _worldToScreen(obj.position, center);
      canvas.drawCircle(pos, 8, objectPaint);
      
      // Рисуем вектор скорости
      if (obj.velocity.distance > 0.01) {
        final velocityEnd = _worldToScreen(
          obj.position + obj.velocity * 0.5,
          center,
        );
        canvas.drawLine(
          pos,
          velocityEnd,
          Paint()
            ..color = Colors.red
            ..strokeWidth = 2.0
            ..style = PaintingStyle.stroke,
        );
      }
    }
    
    // Рисуем устройство
    if (devicePosition != null) {
      final devicePos = _worldToScreen(
        Offset(devicePosition!.x, devicePosition!.y),
        center,
      );
      
      _drawDevice(canvas, devicePos, devicePosition!.orientation);
    }
  }
  
  /// Рисует сетку
  void _drawGrid(Canvas canvas, Size size, Offset center) {
    final gridPaint = Paint()
      ..color = Colors.grey.withOpacity(0.2)
      ..strokeWidth = 1.0;
    
    // Вертикальные линии (каждый метр)
    for (double x = -10; x <= 10; x += 1.0) {
      final screenX = center.dx + offset.dx + x * scale;
      if (screenX >= 0 && screenX <= size.width) {
        canvas.drawLine(
          Offset(screenX, 0),
          Offset(screenX, size.height),
          gridPaint,
        );
      }
    }
    
    // Горизонтальные линии
    for (double y = -10; y <= 10; y += 1.0) {
      final screenY = center.dy + offset.dy + y * scale;
      if (screenY >= 0 && screenY <= size.height) {
        canvas.drawLine(
          Offset(0, screenY),
          Offset(size.width, screenY),
          gridPaint,
        );
      }
    }
    
    // Оси координат (жирные)
    final axisPaint = Paint()
      ..color = Colors.grey.withOpacity(0.5)
      ..strokeWidth = 2.0;
    
    canvas.drawLine(
      Offset(center.dx + offset.dx, 0),
      Offset(center.dx + offset.dx, size.height),
      axisPaint,
    );
    
    canvas.drawLine(
      Offset(0, center.dy + offset.dy),
      Offset(size.width, center.dy + offset.dy),
      axisPaint,
    );
  }
  
  /// Рисует устройство (треугольник с направлением)
  void _drawDevice(Canvas canvas, Offset position, double orientation) {
    final paint = Paint()
      ..color = Colors.green
      ..style = PaintingStyle.fill;
    
    final path = Path();
    
    // Треугольник размером 20 пикселей
    final size = 20.0;
    final angle = orientation * math.pi / 180;
    
    // Вершина треугольника (направление)
    final tip = Offset(
      position.dx + size * math.cos(angle),
      position.dy + size * math.sin(angle),
    );
    
    // Левый угол
    final left = Offset(
      position.dx + size * 0.5 * math.cos(angle + 2.5),
      position.dy + size * 0.5 * math.sin(angle + 2.5),
    );
    
    // Правый угол
    final right = Offset(
      position.dx + size * 0.5 * math.cos(angle - 2.5),
      position.dy + size * 0.5 * math.sin(angle - 2.5),
    );
    
    path.moveTo(tip.dx, tip.dy);
    path.lineTo(left.dx, left.dy);
    path.lineTo(right.dx, right.dy);
    path.close();
    
    canvas.drawPath(path, paint);
    
    // Обводка
    canvas.drawPath(
      path,
      Paint()
        ..color = Colors.green.shade700
        ..strokeWidth = 2.0
        ..style = PaintingStyle.stroke,
    );
  }
  
  /// Преобразует мировые координаты в экранные
  Offset _worldToScreen(Offset world, Offset center) {
    return Offset(
      center.dx + offset.dx + world.dx * scale,
      center.dy + offset.dy - world.dy * scale, // Y инвертирован
    );
  }
  
  @override
  bool shouldRepaint(MapPainter oldDelegate) => true;
}

/// Painter для треугольника в легенде
class TrianglePainter extends CustomPainter {
  final Color color;
  
  TrianglePainter(this.color);
  
  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..color = color
      ..style = PaintingStyle.fill;
    
    final path = Path();
    path.moveTo(size.width / 2, 0);
    path.lineTo(0, size.height);
    path.lineTo(size.width, size.height);
    path.close();
    
    canvas.drawPath(path, paint);
  }
  
  @override
  bool shouldRepaint(TrianglePainter oldDelegate) => false;
}

/// Стена на карте
class Wall {
  final Offset start;
  final Offset end;
  final double confidence;
  
  Wall({required this.start, required this.end, required this.confidence});
}

/// Объект на карте
class MapObject {
  final String id;
  final Offset position;
  final Offset velocity;
  final double confidence;
  
  MapObject({
    required this.id,
    required this.position,
    required this.velocity,
    required this.confidence,
  });
}

/// Позиция устройства
class DevicePosition {
  final double x;
  final double y;
  final double orientation;
  
  DevicePosition({required this.x, required this.y, required this.orientation});
}
