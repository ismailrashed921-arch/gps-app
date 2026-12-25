import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_map/flutter_map.dart';
import 'package:latlong2/latlong.dart';
import 'package:shared_preferences/shared_preferences.dart';

const teal = Color(0xFF0D9488);
const darkTeal = Color(0xFF0B3B3A);
const ink = Color(0xFF102A2A);
const muted = Color(0xFF6B7C7C);

const channel = MethodChannel('com.kilagbe.fakegps/mock');

class Place {
  final String name;
  final String area;
  final double lat;
  final double lng;
  const Place(this.name, this.area, this.lat, this.lng);
  LatLng get point => LatLng(lat, lng);
  Map<String, dynamic> toJson() =>
      {'name': name, 'area': area, 'lat': lat, 'lng': lng};
  factory Place.fromJson(Map<String, dynamic> j) => Place(
        j['name'] as String? ?? 'Place',
        j['area'] as String? ?? '',
        (j['lat'] as num).toDouble(),
        (j['lng'] as num).toDouble(),
      );
}

const presetPlaces = <Place>[
  Place('Mohammadpur', 'Mohammadpur, Dhaka', 23.7662, 90.3589),
  Place('Dhanmondi', 'Dhanmondi, Dhaka', 23.7465, 90.3760),
  Place('Agargaon', 'Agargaon, Dhaka', 23.7778, 90.3783),
  Place('Uttara', 'Sector 11, Uttara', 23.8759, 90.3795),
  Place('Gulshan', 'Gulshan Avenue, Dhaka', 23.7925, 90.4078),
  Place('Motijheel', 'Motijheel, Dhaka', 23.7330, 90.4172),
];

void main() => runApp(const FakeGpsApp());

class FakeGpsApp extends StatelessWidget {
  const FakeGpsApp({super.key});
  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Fake GPS',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        useMaterial3: true,
        colorScheme: ColorScheme.fromSeed(seedColor: teal),
        scaffoldBackgroundColor: Colors.white,
        fontFamily: 'Roboto',
      ),
      home: const HomePage(),
    );
  }
}

class HomePage extends StatefulWidget {
  const HomePage({super.key});
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> with WidgetsBindingObserver {
  final mapController = MapController();
  int tab = 0;
  Place selected = presetPlaces.first;
  bool running = false;
  DateTime? startedAt;
  Timer? timer;
  String elapsed = '';
  bool fabOpen = false;

  List<Place> saved = List.of(presetPlaces);
  int intervalSec = 1;
  double accuracy = 3;
  bool keepAwake = true;
  bool startOnLaunch = false;
  bool floating = true;
  bool autoBackup = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    timer?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _syncFromNative();
  }

  /// Floating button may have changed place / on-off outside the app.
  Future<void> _syncFromNative() async {
    try {
      final r = await channel.invokeMethod<Map>('getNativeSelected');
      final isRun = await channel.invokeMethod<bool>('isRunning') ?? false;
      if (!mounted) return;
      setState(() => running = isRun);
      final name = r?['name'] as String?;
      final lat = (r?['lat'] as num?)?.toDouble();
      final lng = (r?['lng'] as num?)?.toDouble();
      if (name != null && lat != null && lng != null && lat != 0) {
        if (name != selected.name ||
            (lat - selected.lat).abs() > 0.00001 ||
            (lng - selected.lng).abs() > 0.00001) {
          setState(() =>
              selected = Place(name, r?['area'] as String? ?? '', lat, lng));
          mapController.move(selected.point, 15);
        }
      }
    } catch (_) {}
  }

  Future<void> _load() async {
    final p = await SharedPreferences.getInstance();
    final raw = p.getString('saved');
    if (raw != null) {
      try {
        saved = (jsonDecode(raw) as List)
            .map((e) => Place.fromJson(e as Map<String, dynamic>))
            .toList();
      } catch (_) {}
    }
    intervalSec = p.getInt('intervalSec') ?? 1;
    accuracy = p.getDouble('accuracy') ?? 3;
    keepAwake = p.getBool('keepAwake') ?? true;
    startOnLaunch = p.getBool('startOnLaunch') ?? false;
    floating = p.getBool('floating') ?? true;
    autoBackup = p.getBool('autoBackup') ?? true;
    final name = p.getString('selectedName');
    final lat = p.getDouble('selectedLat');
    final lng = p.getDouble('selectedLng');
    if (name != null && lat != null && lng != null) {
      selected = Place(name, p.getString('selectedArea') ?? '', lat, lng);
    }
    try {
      running = await channel.invokeMethod<bool>('isRunning') ?? false;
    } catch (_) {}
    if (mounted) setState(() {});
    _save();
    if (keepAwake) _call('keepAwake', {'on': true});
    if (startOnLaunch && !running) _start();
  }

  Future<void> _save() async {
    final p = await SharedPreferences.getInstance();
    await p.setString(
        'saved', jsonEncode(saved.map((e) => e.toJson()).toList()));
    await p.setInt('intervalSec', intervalSec);
    await p.setDouble('accuracy', accuracy);
    await p.setBool('keepAwake', keepAwake);
    await p.setBool('startOnLaunch', startOnLaunch);
    await p.setBool('floating', floating);
    await p.setBool('autoBackup', autoBackup);
    await p.setString('selectedName', selected.name);
    await p.setString('selectedArea', selected.area);
    await p.setDouble('selectedLat', selected.lat);
    await p.setDouble('selectedLng', selected.lng);
    if (autoBackup) {
      await p.setString('backupJson', _backupJson());
    }
    // Keep floating-button control data in sync (native side).
    _call('syncNative', {
      'savedJson': jsonEncode(saved.map((e) => e.toJson()).toList()),
      'name': selected.name,
      'area': selected.area,
      'lat': selected.lat,
      'lng': selected.lng,
      'intervalMs': intervalSec * 1000,
      'accuracy': accuracy,
    });
  }

  String _backupJson() => jsonEncode({
        'app': 'Fake GPS',
        'version': 2,
        'saved': saved.map((e) => e.toJson()).toList(),
        'intervalSec': intervalSec,
        'accuracy': accuracy,
      });

  Future<dynamic> _call(String method, [Map<String, dynamic>? args]) async {
    try {
      return await channel.invokeMethod(method, args);
    } on PlatformException catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text(e.message ?? 'Something went wrong')),
        );
      }
      return null;
    }
  }

  Future<void> _start() async {
    final ok = await _call('start', {
      'lat': selected.lat,
      'lng': selected.lng,
      'name': selected.area.isEmpty ? selected.name : selected.area,
      'intervalMs': intervalSec * 1000,
      'accuracy': accuracy,
    });
    if (ok == true) {
      setState(() {
        running = true;
        startedAt = DateTime.now();
        elapsed = '00:00';
      });
      timer?.cancel();
      timer = Timer.periodic(const Duration(seconds: 1), (_) {
        if (startedAt == null) return;
        final d = DateTime.now().difference(startedAt!);
        setState(() => elapsed =
            '${d.inMinutes.toString().padLeft(2, '0')}:${(d.inSeconds % 60).toString().padLeft(2, '0')}');
      });
    }
  }

  Future<void> _stop() async {
    await _call('stop');
    timer?.cancel();
    setState(() {
      running = false;
      startedAt = null;
      elapsed = '';
    });
  }

  void _pick(Place place, {bool goMap = false}) {
    setState(() {
      selected = place;
      if (goMap) tab = 0;
    });
    mapController.move(place.point, 15);
    _save();
    if (running) _start();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: IndexedStack(
        index: tab,
        children: [_mapScreen(), _savedScreen(), _settingsScreen()],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: tab,
        onDestinationSelected: (i) => setState(() {
          tab = i;
          fabOpen = false;
        }),
        backgroundColor: Colors.white,
        indicatorColor: teal.withValues(alpha: 0.14),
        destinations: const [
          NavigationDestination(
              icon: Icon(Icons.location_on_outlined),
              selectedIcon: Icon(Icons.location_on, color: teal),
              label: 'Map'),
          NavigationDestination(
              icon: Icon(Icons.bookmark_border),
              selectedIcon: Icon(Icons.bookmark, color: teal),
              label: 'Saved'),
          NavigationDestination(
              icon: Icon(Icons.settings_outlined),
              selectedIcon: Icon(Icons.settings, color: teal),
              label: 'Settings'),
        ],
      ),
    );
  }

  // ---------- Map (clean home: big map, place name, Start) ----------
  Widget _mapScreen() {
    return Stack(
      children: [
        FlutterMap(
          mapController: mapController,
          options: MapOptions(
            initialCenter: selected.point,
            initialZoom: 15,
            onTap: (_, point) {
              _pick(Place('Selected place', 'Dhaka', point.latitude,
                  point.longitude));
            },
          ),
          children: [
            TileLayer(
              urlTemplate: 'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
              userAgentPackageName: 'com.kilagbe.fakegps',
            ),
            MarkerLayer(markers: [
              Marker(
                point: selected.point,
                width: 52,
                height: 52,
                child: const Icon(Icons.location_on, color: teal, size: 52),
              ),
            ]),
          ],
        ),
        SafeArea(
          child: Align(
            alignment: Alignment.topRight,
            child: Padding(
              padding: const EdgeInsets.all(14),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  _roundBtn(Icons.add, () {
                    final z = mapController.camera.zoom;
                    mapController.move(mapController.camera.center, z + 1);
                  }),
                  const SizedBox(height: 8),
                  _roundBtn(Icons.remove, () {
                    final z = mapController.camera.zoom;
                    mapController.move(mapController.camera.center, z - 1);
                  }),
                  const SizedBox(height: 8),
                  _roundBtn(Icons.my_location,
                      () => mapController.move(selected.point, 15)),
                ],
              ),
            ),
          ),
        ),
        if (floating)
          Positioned(
            right: 16,
            bottom: 150,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                if (fabOpen) ...[
                  _fabAction(running ? 'Stop' : 'Start',
                      running ? Icons.stop : Icons.play_arrow, () {
                    setState(() => fabOpen = false);
                    running ? _stop() : _start();
                  }),
                  _fabAction('Saved', Icons.bookmark, () {
                    setState(() {
                      fabOpen = false;
                      tab = 1;
                    });
                  }),
                  _fabAction('Hide', Icons.visibility_off, () {
                    setState(() {
                      fabOpen = false;
                      floating = false;
                    });
                    _save();
                  }),
                  const SizedBox(height: 10),
                ],
                FloatingActionButton(
                  heroTag: 'fab',
                  backgroundColor: teal,
                  foregroundColor: Colors.white,
                  shape: const CircleBorder(),
                  onPressed: () => setState(() => fabOpen = !fabOpen),
                  child: Icon(fabOpen ? Icons.close : Icons.gps_fixed),
                ),
              ],
            ),
          ),
        Align(
          alignment: Alignment.bottomCenter,
          child: Container(
            margin: const EdgeInsets.fromLTRB(16, 0, 16, 14),
            padding: const EdgeInsets.fromLTRB(20, 16, 20, 18),
            decoration: BoxDecoration(
              color: Colors.white,
              borderRadius: BorderRadius.circular(22),
              boxShadow: const [
                BoxShadow(color: Colors.black26, blurRadius: 18, offset: Offset(0, 6))
              ],
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        selected.area.isEmpty ? selected.name : selected.area,
                        style: const TextStyle(
                            fontSize: 19, fontWeight: FontWeight.w700, color: ink),
                      ),
                    ),
                    if (running)
                      Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 10, vertical: 4),
                        decoration: BoxDecoration(
                          color: teal.withValues(alpha: 0.12),
                          borderRadius: BorderRadius.circular(20),
                        ),
                        child: Text('LIVE $elapsed',
                            style: const TextStyle(
                                color: teal,
                                fontWeight: FontWeight.w700,
                                fontSize: 12)),
                      ),
                  ],
                ),
                const SizedBox(height: 12),
                FilledButton(
                  style: FilledButton.styleFrom(
                    backgroundColor: running ? const Color(0xFFF43F5E) : teal,
                    foregroundColor: Colors.white,
                    padding: const EdgeInsets.symmetric(vertical: 15),
                    shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(14)),
                    textStyle: const TextStyle(
                        fontSize: 16, fontWeight: FontWeight.w700),
                  ),
                  onPressed: running ? _stop : _start,
                  child: Text(running ? 'Stop' : 'Start'),
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }

  Widget _roundBtn(IconData icon, VoidCallback onTap) {
    return Material(
      color: Colors.white,
      shape: const CircleBorder(),
      elevation: 3,
      child: InkWell(
        customBorder: const CircleBorder(),
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.all(10),
          child: Icon(icon, color: ink, size: 22),
        ),
      ),
    );
  }

  Widget _fabAction(String label, IconData icon, VoidCallback onTap) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: FilledButton.icon(
        style: FilledButton.styleFrom(
          backgroundColor: Colors.white,
          foregroundColor: teal,
          elevation: 3,
          shape:
              RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
        ),
        onPressed: onTap,
        icon: Icon(icon, size: 18),
        label: Text(label),
      ),
    );
  }

  // ---------- Saved ----------
  Widget _savedScreen() {
    return SafeArea(
      child: ListView(
        padding: const EdgeInsets.fromLTRB(20, 18, 20, 24),
        children: [
          Row(
            children: [
              const Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Saved',
                        style: TextStyle(
                            fontSize: 28, fontWeight: FontWeight.w800, color: ink)),
                    Text('Saved places',
                        style: TextStyle(color: muted, fontSize: 14)),
                  ],
                ),
              ),
              IconButton.filled(
                style: IconButton.styleFrom(backgroundColor: teal),
                onPressed: _addCurrent,
                icon: const Icon(Icons.add, color: Colors.white),
              ),
            ],
          ),
          const SizedBox(height: 18),
          for (final place in saved)
            Card(
              elevation: 0,
              margin: const EdgeInsets.only(bottom: 10),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(16),
                side: BorderSide(
                    color: place.name == selected.name && running
                        ? teal
                        : const Color(0xFFE3ECEC)),
              ),
              child: ListTile(
                contentPadding:
                    const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
                leading: CircleAvatar(
                  backgroundColor: teal.withValues(alpha: 0.12),
                  child: const Icon(Icons.location_on, color: teal),
                ),
                title: Text(place.name,
                    style: const TextStyle(
                        fontWeight: FontWeight.w700, color: ink)),
                subtitle: Text(place.area,
                    style: const TextStyle(color: muted)),
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (place.name == selected.name && running)
                      const Text('Active',
                          style: TextStyle(
                              color: teal, fontWeight: FontWeight.w700)),
                    IconButton(
                      icon: const Icon(Icons.delete_outline, color: muted),
                      onPressed: () {
                        setState(() => saved.remove(place));
                        _save();
                      },
                    ),
                  ],
                ),
                onTap: () => _pick(place, goMap: true),
              ),
            ),
          const SizedBox(height: 6),
          OutlinedButton.icon(
            style: OutlinedButton.styleFrom(
              foregroundColor: teal,
              side: const BorderSide(color: teal),
              padding: const EdgeInsets.symmetric(vertical: 14),
              shape: RoundedRectangleBorder(
                  borderRadius: BorderRadius.circular(14)),
            ),
            onPressed: _addCurrent,
            icon: const Icon(Icons.add),
            label: const Text('Add place'),
          ),
          const SizedBox(height: 10),
          OutlinedButton.icon(
            style: OutlinedButton.styleFrom(
              foregroundColor: teal,
              side: const BorderSide(color: teal),
              padding: const EdgeInsets.symmetric(vertical: 14),
              shape: RoundedRectangleBorder(
                  borderRadius: BorderRadius.circular(14)),
            ),
            onPressed: _addByCoordinates,
            icon: const Icon(Icons.pin_drop_outlined),
            label: const Text('Add by coordinates'),
          ),
        ],
      ),
    );
  }

  Future<void> _addByCoordinates() async {
    final nameC = TextEditingController();
    final latC = TextEditingController();
    final lngC = TextEditingController();
    String? error;
    final place = await showDialog<Place>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) => AlertDialog(
          title: const Text('Add by coordinates'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(
                controller: nameC,
                decoration: const InputDecoration(hintText: 'Name, e.g. Home'),
              ),
              TextField(
                controller: latC,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: const InputDecoration(
                    hintText: 'Latitude, e.g. 23.7662'),
              ),
              TextField(
                controller: lngC,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: const InputDecoration(
                    hintText: 'Longitude, e.g. 90.3589'),
              ),
              if (error != null)
                Padding(
                  padding: const EdgeInsets.only(top: 10),
                  child: Text(error!,
                      style: const TextStyle(color: Color(0xFFF43F5E))),
                ),
            ],
          ),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: const Text('Cancel')),
            FilledButton(
              onPressed: () {
                final lat = double.tryParse(latC.text.trim());
                final lng = double.tryParse(lngC.text.trim());
                if (lat == null || lng == null) {
                  setLocal(() => error = 'Number ঠিক করে দাও');
                  return;
                }
                if (lat < -90 || lat > 90) {
                  setLocal(() => error = 'Latitude -90 থেকে 90-এর মধ্যে');
                  return;
                }
                if (lng < -180 || lng > 180) {
                  setLocal(() => error = 'Longitude -180 থেকে 180-এর মধ্যে');
                  return;
                }
                final name = nameC.text.trim().isEmpty
                    ? 'Coordinate place'
                    : nameC.text.trim();
                Navigator.pop(
                    ctx,
                    Place(name,
                        '${lat.toStringAsFixed(6)}, ${lng.toStringAsFixed(6)}',
                        lat, lng));
              },
              child: const Text('Save'),
            ),
          ],
        ),
      ),
    );
    if (place == null) return;
    setState(() => saved = [place, ...saved]);
    _pick(place, goMap: true);
  }

  Future<void> _addCurrent() async {
    final controller = TextEditingController();
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Save this place'),
        content: TextField(
          controller: controller,
          autofocus: true,
          decoration: const InputDecoration(hintText: 'Name, e.g. Home'),
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: const Text('Cancel')),
          FilledButton(
              onPressed: () => Navigator.pop(ctx, controller.text.trim()),
              child: const Text('Save')),
        ],
      ),
    );
    if (name == null || name.isEmpty) return;
    setState(() {
      saved = [
        Place(name, selected.area, selected.lat, selected.lng),
        ...saved,
      ];
    });
    _save();
  }

  // ---------- Settings (backup lives here) ----------
  Widget _settingsScreen() {
    return SafeArea(
      child: ListView(
        padding: const EdgeInsets.fromLTRB(20, 18, 20, 24),
        children: [
          const Text('Settings',
              style: TextStyle(
                  fontSize: 28, fontWeight: FontWeight.w800, color: ink)),
          const SizedBox(height: 16),
          Container(
            padding: const EdgeInsets.all(18),
            decoration: BoxDecoration(
              color: darkTeal,
              borderRadius: BorderRadius.circular(18),
            ),
            child: Row(
              children: [
                Icon(Icons.circle,
                    color: running ? const Color(0xFF2DD4BF) : Colors.white38,
                    size: 12),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Text('Mock location',
                          style: TextStyle(
                              color: Colors.white,
                              fontWeight: FontWeight.w700,
                              fontSize: 16)),
                      Text(running ? 'Running — ${selected.name}' : 'Ready to use',
                          style: const TextStyle(color: Colors.white70)),
                    ],
                  ),
                ),
                Container(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
                  decoration: BoxDecoration(
                    color: Colors.white24,
                    borderRadius: BorderRadius.circular(16),
                  ),
                  child: Text(running ? 'ON' : 'OFF',
                      style: const TextStyle(
                          color: Colors.white, fontWeight: FontWeight.w700)),
                ),
              ],
            ),
          ),
          const SizedBox(height: 20),
          _section('LOCATION'),
          _card([
            _row('Accuracy', '${accuracy.toStringAsFixed(0)} m', () async {
              final v = await _choose<double>(
                  'Accuracy', [3, 5, 10], (e) => '${e.toStringAsFixed(0)} m');
              if (v != null) {
                setState(() => accuracy = v);
                _save();
                if (running) _start();
              }
            }),
            _row('Update interval', '$intervalSec second${intervalSec > 1 ? 's' : ''}',
                () async {
              final v = await _choose<int>(
                  'Update interval', [1, 2, 5], (e) => '$e second${e > 1 ? 's' : ''}');
              if (v != null) {
                setState(() => intervalSec = v);
                _save();
                if (running) _start();
              }
            }),
            _row('Developer options', 'Select mock app', () {
              _call('openDevOptions');
            }),
          ]),
          const SizedBox(height: 18),
          _section('BACKUP'),
          _card([
            _row('Export backup', 'Copy', () async {
              await Clipboard.setData(ClipboardData(text: _backupJson()));
              if (mounted) {
                ScaffoldMessenger.of(context).showSnackBar(const SnackBar(
                    content: Text('Backup copied — paste it somewhere safe')));
              }
            }),
            _row('Import backup', 'Paste', _importBackup),
            SwitchListTile(
              title: const Text('Auto backup'),
              value: autoBackup,
              activeThumbColor: teal,
              onChanged: (v) {
                setState(() => autoBackup = v);
                _save();
              },
            ),
          ]),
          const SizedBox(height: 18),
          _section('APP'),
          _card([
            SwitchListTile(
              title: const Text('Floating button'),
              subtitle: const Text('On map + over other apps'),
              value: floating,
              activeThumbColor: teal,
              onChanged: (v) async {
                setState(() => floating = v);
                _save();
                await _call('overlay', {'on': v});
              },
            ),
            SwitchListTile(
              title: const Text('Keep screen awake'),
              value: keepAwake,
              activeThumbColor: teal,
              onChanged: (v) {
                setState(() => keepAwake = v);
                _save();
                _call('keepAwake', {'on': v});
              },
            ),
            SwitchListTile(
              title: const Text('Start on launch'),
              value: startOnLaunch,
              activeThumbColor: teal,
              onChanged: (v) {
                setState(() => startOnLaunch = v);
                _save();
              },
            ),
          ]),
          const SizedBox(height: 16),
          const Text(
            'First time: Developer options → Select mock location app → Fake GPS. Then pick a place and tap Start.',
            style: TextStyle(color: muted, fontSize: 13),
          ),
        ],
      ),
    );
  }

  Widget _section(String text) => Padding(
        padding: const EdgeInsets.only(bottom: 8),
        child: Text(text,
            style: const TextStyle(
                color: muted, fontWeight: FontWeight.w700, fontSize: 12)),
      );

  Widget _card(List<Widget> children) {
    return Container(
      decoration: BoxDecoration(
        border: Border.all(color: const Color(0xFFE3ECEC)),
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(children: children),
    );
  }

  Widget _row(String title, String value, VoidCallback onTap) {
    return ListTile(
      title: Text(title, style: const TextStyle(color: ink)),
      trailing: Row(mainAxisSize: MainAxisSize.min, children: [
        Text(value, style: const TextStyle(color: muted)),
        const Icon(Icons.chevron_right, color: muted),
      ]),
      onTap: onTap,
    );
  }

  Future<T?> _choose<T>(String title, List<T> options, String Function(T) label) {
    return showDialog<T>(
      context: context,
      builder: (ctx) => SimpleDialog(
        title: Text(title),
        children: [
          for (final o in options)
            SimpleDialogOption(
              onPressed: () => Navigator.pop(ctx, o),
              child: Text(label(o)),
            ),
        ],
      ),
    );
  }

  Future<void> _importBackup() async {
    final controller = TextEditingController();
    final text = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Import backup'),
        content: TextField(
          controller: controller,
          maxLines: 5,
          decoration: const InputDecoration(hintText: 'Paste backup here'),
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: const Text('Cancel')),
          FilledButton(
              onPressed: () => Navigator.pop(ctx, controller.text),
              child: const Text('Import')),
        ],
      ),
    );
    if (text == null || text.trim().isEmpty) return;
    try {
      final j = jsonDecode(text) as Map<String, dynamic>;
      final list = (j['saved'] as List)
          .map((e) => Place.fromJson(e as Map<String, dynamic>))
          .toList();
      setState(() {
        saved = list;
        intervalSec = (j['intervalSec'] as num?)?.toInt() ?? intervalSec;
        accuracy = (j['accuracy'] as num?)?.toDouble() ?? accuracy;
      });
      _save();
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text('${list.length} places restored')));
      }
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(content: Text('Backup not valid')));
      }
    }
  }
}
