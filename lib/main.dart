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
  factory Place.fromJson(Map<String, dynamic> j) {
    double coord(Object? v) =>
        v is num ? v.toDouble() : double.parse(v.toString());
    return Place(
      j['name']?.toString() ?? 'Place',
      j['area']?.toString() ?? '',
      coord(j['lat'] ?? j['latitude']),
      coord(j['lng'] ?? j['lon'] ?? j['longitude']),
    );
  }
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
  bool canOverlay = false;
  bool mockSelected = false;
  bool hasLocPerm = false;
  bool batteryExempt = false;
  bool prefsRunning = false;
  int _startGen = 0;
  LatLng? realPoint;
  double? realAccuracy;
  Timer? realTimer;
  Timer? syncTimer;
  DateTime? _lastLocalAt;
  bool setupSheetShown = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
    // Floating button sits OVER this app too: changing place there
    // does not trigger a resume, so poll native state every second.
    syncTimer = Timer.periodic(
        const Duration(seconds: 1), (_) => _syncFromNative());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    timer?.cancel();
    realTimer?.cancel();
    syncTimer?.cancel();
    mapController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      // Restart polling paused below.
      syncTimer ??= Timer.periodic(
          const Duration(seconds: 1), (_) => _syncFromNative());
      _syncFromNative();
      _refreshSetup(startOverlayIfAllowed: true);
      _startRealPolling();
    } else if (state == AppLifecycleState.paused) {
      // Another app is in front: 1s native sync + 2s real-location
      // polling + GPS listener only drain battery. The floating
      // button over THIS app keeps the app resumed, so sync
      // there is unaffected.
      syncTimer?.cancel();
      syncTimer = null;
      realTimer?.cancel();
      realTimer = null;
      _call('stopRealLocation');
    }
  }

  /// Floating button may have changed place / on-off outside the
  /// app (or over this app). Native prefs are the source of truth:
  /// pull selected place + running + start time into the UI.
  Future<void> _syncFromNative() async {
    // A local pick/start/stop syncs to native async; do not let a
    // poll in between revert it to the previous native place.
    final last = _lastLocalAt;
    if (last != null &&
        DateTime.now().difference(last) <
            const Duration(milliseconds: 1500)) {
      return;
    }
    try {
      final r = await channel.invokeMethod<Map>('getNativeSelected');
      if (!mounted || r == null) return;
      final isRun = r['running'] as bool? ??
          await channel.invokeMethod<bool>('isRunning') ??
          false;
      final name = r['name'] as String?;
      final lat = (r['lat'] as num?)?.toDouble();
      final lng = (r['lng'] as num?)?.toDouble();
      final startedMs = (r['startedAtMs'] as num?)?.toInt() ?? 0;
      var changed = false;
      if (name != null && lat != null && lng != null &&
          lat.isFinite && lng.isFinite &&
          lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180 &&
          !(lat == 0 && lng == 0) &&
          (name != selected.name ||
              (lat - selected.lat).abs() > 0.00001 ||
              (lng - selected.lng).abs() > 0.00001)) {
        selected = Place(name, r['area'] as String? ?? '', lat, lng);
        changed = true;
        try {
          mapController.move(selected.point, 15);
        } catch (_) {}
        // Persist locally WITHOUT syncNative back (no overwrite loop).
        final p = await SharedPreferences.getInstance();
        await p.setString('selectedName', selected.name);
        await p.setString('selectedArea', selected.area);
        await p.setDouble('selectedLat', selected.lat);
        await p.setDouble('selectedLng', selected.lng);
      }
      if (isRun != running) changed = true;
      running = isRun;
      if (running) {
        startedAt = startedMs > 0
            ? DateTime.fromMillisecondsSinceEpoch(startedMs)
            : (startedAt ?? DateTime.now());
        _ensureElapsedTimer();
      } else {
        startedAt = null;
        elapsed = '';
        timer?.cancel();
      }
      if (changed && mounted) setState(() {});
    } catch (_) {}
  }

  void _ensureElapsedTimer() {
    // Called on every 1s native sync: do not cancel/recreate
    // the timer each time.
    if (timer?.isActive ?? false) return;
    void tick() {
      if (startedAt == null || !mounted) return;
      final d = DateTime.now().difference(startedAt!);
      final txt =
          '${d.inMinutes.toString().padLeft(2, '0')}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';
      if (txt != elapsed) setState(() => elapsed = txt);
    }
    tick();
    timer = Timer.periodic(const Duration(seconds: 1), (_) => tick());
  }

  /// Setup state: mock-app selection + overlay permission.
  /// Starts the floating bubble automatically when permission is
  /// already granted (never re-opens Settings on its own).
  Future<void> _refreshSetup({bool startOverlayIfAllowed = false}) async {
    try {
      final overlay = await channel.invokeMethod<bool>('canOverlay') ?? false;
      final mock = await channel.invokeMethod<bool>('mockAppSelected') ?? false;
      final perm = await channel.invokeMethod<bool>('hasLocationPermission') ?? false;
      final battery = await channel.invokeMethod<bool>('batteryExempt') ?? false;
      if (!mounted) return;
      setState(() {
        canOverlay = overlay;
        mockSelected = mock;
        hasLocPerm = perm;
        batteryExempt = battery;
      });
      if (startOverlayIfAllowed && floating && overlay) {
        await _call('overlay', {'on': true, 'request': false});
      }
    } catch (_) {}
  }

  Future<void> _launchPermissions() async {
    try { await channel.invokeMethod('requestLaunchPermissions'); } catch (_) {}
    await _refreshSetup(startOverlayIfAllowed: true);
    _startRealPolling();
    if (mounted && (!hasLocPerm || !mockSelected || !canOverlay || !batteryExempt) && !setupSheetShown) {
      setupSheetShown = true;
      await _showSetupSheet();
    }
  }
  void _startRealPolling() {
    _call('startRealLocation');
    _pollReal();
    realTimer?.cancel();
    realTimer = Timer.periodic(const Duration(seconds: 2), (_) => _pollReal());
  }
  Future<void> _pollReal() async {
    try {
      final r = await channel.invokeMethod<Map>('getRealLocation');
      final lat=(r?['lat'] as num?)?.toDouble(); final lng=(r?['lng'] as num?)?.toDouble();
      if (!mounted || lat==null || lng==null) return;
      final acc=(r?['accuracy'] as num?)?.toDouble();
      // Skip the rebuild when nothing moved: this poll runs
      // every 2s and rebuilt the whole map each time.
      if (realPoint != null &&
          (realPoint!.latitude - lat).abs() < 0.000001 &&
          (realPoint!.longitude - lng).abs() < 0.000001 &&
          realAccuracy == acc) {
        return;
      }
      setState((){ realPoint=LatLng(lat,lng); realAccuracy=acc; });
    } catch (_) {}
  }
  Future<void> _showSetupSheet() async {
    await showModalBottomSheet<void>(context: context, isScrollControlled: true,
      shape: const RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(24))),
      builder: (ctx) => StatefulBuilder(builder: (ctx,setLocal){
        Widget step(IconData icon,String title,String sub,bool done,String btn,Future<void> Function() onTap)=>ListTile(
          leading: CircleAvatar(backgroundColor: done?teal.withValues(alpha:.12):const Color(0xFFFFF1F2), child: Icon(done?Icons.check:icon,color:done?teal:const Color(0xFFF43F5E))),
          title:Text(title,style:const TextStyle(fontWeight:FontWeight.w700,color:ink)), subtitle:Text(sub),
          trailing: done?null:FilledButton(style:FilledButton.styleFrom(backgroundColor:teal),onPressed:() async {await onTap(); await Future.delayed(const Duration(milliseconds:600)); await _refreshSetup(startOverlayIfAllowed:true); setLocal((){});},child:Text(btn)));
        return SafeArea(child: Padding(padding:const EdgeInsets.fromLTRB(20,18,20,20),child:Column(mainAxisSize:MainAxisSize.min,crossAxisAlignment:CrossAxisAlignment.stretch,children:[
          const Text('Set up Fake GPS',style:TextStyle(fontSize:22,fontWeight:FontWeight.w800,color:ink)),
          const SizedBox(height:4), const Text('One time only. Then pick a place and tap Start.',style:TextStyle(color:muted)),
          const SizedBox(height:12),
          step(Icons.location_on_outlined,'Location permission',hasLocPerm?'Allowed':'Needed to show your real location',hasLocPerm,'Allow',() async {await channel.invokeMethod('requestLaunchPermissions'); _startRealPolling();}),
          step(Icons.developer_mode,'Mock location app',mockSelected?'Fake GPS selected':'Developer options → Select mock location app → Fake GPS',mockSelected,'Open',()=>_call('openDevOptions')),
          step(Icons.bubble_chart_outlined,'Floating button',canOverlay?'Allowed over other apps':'Allow display over other apps',canOverlay,'Allow',() async {setState(()=>floating=true);_save();await _call('overlay',{'on':true,'request':true});}),
          step(Icons.battery_saver_outlined,'Battery: no restrictions',batteryExempt?'Mock will not be killed in background':'Without this, the phone may kill mock location silently',batteryExempt,'Allow',() async {await _call('requestBatteryExempt');}),
          const SizedBox(height:12),
          FilledButton(style:FilledButton.styleFrom(backgroundColor:teal,padding:const EdgeInsets.symmetric(vertical:14)),onPressed:()=>Navigator.pop(ctx),child:const Text('Done')),
        ])));
      }));
    await _refreshSetup(startOverlayIfAllowed:true);
  }
  Future<void> _load() async {
    final p = await SharedPreferences.getInstance();
    final raw = p.getString('saved');
    if (raw != null) {
      try {
        // Per-entry parse: one corrupt entry must not wipe the
        // whole saved list back to presets.
        final parsed = <Place>[];
        for (final e in jsonDecode(raw) as List) {
          try {
            final place = Place.fromJson(e as Map<String, dynamic>);
            if (place.lat.isFinite &&
                place.lng.isFinite &&
                place.lat >= -90 &&
                place.lat <= 90 &&
                place.lng >= -180 &&
                place.lng <= 180) {
              parsed.add(place);
            }
          } catch (_) {}
        }
        saved = parsed;
      } catch (_) {
        // Corrupt saved list: recover from the auto-backup copy
        // instead of silently resetting to presets (which the
        // _save below would then make permanent).
        try {
          final backup = p.getString('backupJson');
          if (backup != null) {
            final decoded = jsonDecode(backup);
            final list = decoded is Map ? decoded['saved'] : null;
            if (list is List) {
              final recovered = <Place>[];
              for (final e in list) {
                try {
                  final place =
                      Place.fromJson(e as Map<String, dynamic>);
                  if (place.lat.isFinite &&
                      place.lng.isFinite &&
                      place.lat >= -90 &&
                      place.lat <= 90 &&
                      place.lng >= -180 &&
                      place.lng <= 180) {
                    recovered.add(place);
                  }
                } catch (_) {}
              }
              if (recovered.isNotEmpty) saved = recovered;
            }
          }
        } catch (_) {}
      }
    }
    intervalSec = (p.getInt('intervalSec') ?? 1).clamp(1, 60);
    accuracy = (p.getDouble('accuracy') ?? 3).clamp(1, 100).toDouble();
    keepAwake = p.getBool('keepAwake') ?? true;
    startOnLaunch = p.getBool('startOnLaunch') ?? false;
    floating = p.getBool('floating') ?? true;
    autoBackup = p.getBool('autoBackup') ?? true;
    final name = p.getString('selectedName');
    final lat = p.getDouble('selectedLat');
    final lng = p.getDouble('selectedLng');
    if (name != null && lat != null && lng != null &&
        lat.isFinite && lng.isFinite &&
        lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180 &&
        !(lat == 0 && lng == 0)) {
      selected = Place(name, p.getString('selectedArea') ?? '', lat, lng);
    }
    try {
      // Floating button may have changed place while the app was
      // closed: native selection wins, otherwise _save() below
      // would overwrite it back to the old place.
      final r = await channel.invokeMethod<Map>('getNativeSelected');
      final nName = r?['name'] as String?;
      final nLat = (r?['lat'] as num?)?.toDouble();
      final nLng = (r?['lng'] as num?)?.toDouble();
      if (nName != null && nLat != null && nLng != null &&
          nLat.isFinite && nLng.isFinite &&
          nLat >= -90 && nLat <= 90 && nLng >= -180 && nLng <= 180 &&
          !(nLat == 0 && nLng == 0)) {
        selected = Place(nName, r?['area'] as String? ?? '', nLat, nLng);
      }
      running = r?['running'] as bool? ??
          await channel.invokeMethod<bool>('isRunning') ??
          false;
      prefsRunning = r?['prefsRunning'] as bool? ?? false;
      final startedMs = (r?['startedAtMs'] as num?)?.toInt() ?? 0;
      if (running && startedMs > 0) {
        startedAt = DateTime.fromMillisecondsSinceEpoch(startedMs);
        _ensureElapsedTimer();
      }
    } catch (_) {}
    if (mounted) setState(() {});
    // Pin always in view: centre the map on the loaded place
    // (initialCenter was the preset before prefs finished loading).
    WidgetsBinding.instance.addPostFrameCallback((_) {
      try {
        mapController.move(selected.point, 15);
      } catch (_) {}
    });
    _save();
    if (keepAwake) _call('keepAwake', {'on': true});
    await _refreshSetup(startOverlayIfAllowed: true);
    await _launchPermissions();
    if (!running && prefsRunning && mockSelected && hasLocPerm) {
      // Prefs say mock was running but the service is dead:
      // the system killed it (HyperOS does this). Revive it
      // on launch instead of leaving location silently real.
      // Stop always clears prefs, so this cannot resurrect a
      // mock the user deliberately turned off.
      _start();
    } else if (startOnLaunch && !running) {
      _start();
    }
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

  Map<String, dynamic> _backupData() => {
        'app': 'Fake GPS',
        'version': 2,
        'saved': saved.map((e) => e.toJson()).toList(),
        'intervalSec': intervalSec,
        'accuracy': accuracy,
      };

  String _backupJson() => jsonEncode(_backupData());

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
    _lastLocalAt = DateTime.now();
    final gen = ++_startGen;
    final wasRunning = running;
    dynamic ok;
    try {
      ok = await channel.invokeMethod('start', {
      'lat': selected.lat,
      'lng': selected.lng,
      'name': selected.name == 'Selected place' && selected.area.isNotEmpty ? selected.area : selected.name,
      'intervalMs': intervalSec * 1000,
        'accuracy': accuracy,
      });
    } on PlatformException catch (e) {
      if (e.code == 'MOCK_NOT_SELECTED' && mounted) {
        await _refreshSetup();
        if (!mounted) return;
        final go = await showDialog<bool>(
          context: context,
          builder: (ctx) => AlertDialog(
            title: const Text('Select Fake GPS first'),
            content: const Text(
                'Developer options → Select mock location app → Fake GPS.\n\nThen come back and tap Start.'),
            actions: [
              TextButton(
                  onPressed: () => Navigator.pop(ctx, false),
                  child: const Text('Later')),
              FilledButton(
                  onPressed: () => Navigator.pop(ctx, true),
                  child: const Text('Open Developer options')),
            ],
          ),
        );
        if (go == true) _call('openDevOptions');
      } else if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text(e.message ?? 'Something went wrong')));
      }
      return;
    }
    if (ok == true && gen == _startGen && mounted) {
      setState(() {
        running = true;
        // Place/accuracy change while running must not reset
        // the elapsed clock (the service keeps its start time).
        if (!wasRunning) {
          startedAt = DateTime.now();
          elapsed = '00:00';
        }
      });
      _ensureElapsedTimer();
    }
  }

  Future<void> _stop() async {
    _lastLocalAt = DateTime.now();
    _startGen++;
    await _call('stop');
    timer?.cancel();
    setState(() {
      running = false;
      startedAt = null;
      elapsed = '';
    });
    // Show the real place again fast instead of the stale
    // pre-mock point.
    _startRealPolling();
  }

  /// Active = running AND same place by name + coordinates
  /// (duplicate names used to both show Active).
  bool _isActivePlace(Place place) =>
      running &&
      place.name == selected.name &&
      (place.lat - selected.lat).abs() < 0.00001 &&
      (place.lng - selected.lng).abs() < 0.00001;

  void _pick(Place place, {bool goMap = false, bool moveCamera = true}) {
    _lastLocalAt = DateTime.now();
    setState(() {
      selected = place;
      if (goMap) tab = 0;
    });
    if (moveCamera) {
      try {
        mapController.move(place.point, 15);
      } catch (_) {}
    }
    _save();
    if (running) _start();
  }

  /// Long-press (press and hold) on the map ONLY: pin moves to
  /// that exact spot. Plain tap does nothing. Camera stays
  /// where it is — no jump, no zoom change.
  void _longPressPin(LatLng point) {
    _pick(
      Place('Selected place', '', point.latitude, point.longitude),
      moveCamera: false,
    );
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
        onDestinationSelected: (i) {
          setState(() {
            tab = i;
            fabOpen = false;
          });
          if (i == 0) {
            try {
              mapController.move(
                  selected.point, mapController.camera.zoom);
            } catch (_) {}
          }
        },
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
            minZoom: 10,
            maxZoom: 18,
            // Map fully stable/locked: no drag, no pan, no
            // pinch slide left/right. Zoom only with the
            // + / - buttons. A plain tap does NOTHING;
            // only a long-press (press and hold) drops
            // the pin. Selecting a saved place or
            // my-location recentres the map.
            interactionOptions: const InteractionOptions(
              flags: InteractiveFlag.none,
            ),
            onLongPress: (_, point) => _longPressPin(point),
          ),
          children: [
            TileLayer(
              urlTemplate: 'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
              userAgentPackageName: 'com.kilagbe.fakegps',
            ),
            // Pin is ALWAYS on the map at the selected place:
            // a dot on the exact coordinate + big pin above it,
            // tip resting on the point, white halo so it is
            // visible on any map colour.
            if (!running && realPoint != null)
              CircleLayer(circles: [CircleMarker(point: realPoint!, radius: (realAccuracy ?? 20).clamp(10, 200).toDouble(), useRadiusInMeter: true, color: const Color(0xFF2563EB).withValues(alpha: .12), borderColor: const Color(0xFF2563EB).withValues(alpha: .35), borderStrokeWidth: 1)]),
            MarkerLayer(markers: [
              // Every saved place stays pinned on the map with its
              // name. Tap a saved pin to select that place.
              for (final place in saved)
                Marker(
                  point: place.point,
                  width: 124,
                  height: 82,
                  alignment: Alignment.topCenter,
                  child: GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: () => _pick(place, moveCamera: false),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Container(
                          constraints: const BoxConstraints(maxWidth: 118),
                          padding: const EdgeInsets.symmetric(
                              horizontal: 8, vertical: 3),
                          decoration: BoxDecoration(
                            color: Colors.white,
                            borderRadius: BorderRadius.circular(12),
                            border: Border.all(color: teal, width: 1),
                            boxShadow: const [
                              BoxShadow(color: Colors.black26, blurRadius: 4)
                            ],
                          ),
                          child: Text(
                            place.name,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                                color: ink,
                                fontSize: 11.5,
                                fontWeight: FontWeight.w700),
                          ),
                        ),
                        // Selected place already has the big pin
                        // below; only its name label is added here.
                        if ((place.lat - selected.lat).abs() > 0.000001 ||
                            (place.lng - selected.lng).abs() > 0.000001)
                          const Stack(
                            alignment: Alignment.center,
                            children: [
                              Icon(Icons.location_on,
                                  color: Colors.white, size: 42),
                              Icon(Icons.location_on,
                                  color: darkTeal, size: 35),
                            ],
                          ),
                      ],
                    ),
                  ),
                ),
              if (!running && realPoint != null)
                Marker(point: realPoint!, width: 22, height: 22, child: Container(decoration: BoxDecoration(color: const Color(0xFF2563EB), shape: BoxShape.circle, border: Border.all(color: Colors.white, width: 3), boxShadow: const [BoxShadow(color: Colors.black38, blurRadius: 4)]))),
              Marker(
                point: selected.point,
                width: 18,
                height: 18,
                child: Container(
                  decoration: BoxDecoration(
                    color: teal,
                    shape: BoxShape.circle,
                    border: Border.all(color: Colors.white, width: 3),
                    boxShadow: const [
                      BoxShadow(color: Colors.black38, blurRadius: 4)
                    ],
                  ),
                ),
              ),
              Marker(
                point: selected.point,
                width: 56,
                height: 56,
                alignment: Alignment.topCenter,
                child: const Stack(
                  alignment: Alignment.center,
                  children: [
                    Icon(Icons.location_on,
                        color: Colors.white, size: 56),
                    Icon(Icons.location_on, color: teal, size: 48),
                  ],
                ),
              ),
            ]),
          ],
        ),
        SafeArea(
          child: Align(
            alignment: Alignment.topLeft,
            child: Padding(
              padding: const EdgeInsets.all(14),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                decoration: BoxDecoration(
                  color: Colors.white,
                  borderRadius: BorderRadius.circular(20),
                  boxShadow: const [
                    BoxShadow(
                        color: Colors.black26,
                        blurRadius: 8,
                        offset: Offset(0, 2))
                  ],
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(running?Icons.gps_fixed:Icons.gps_not_fixed, color: running?teal:muted, size: 16),
                    const SizedBox(width: 6),
                    Text(running?'Mock ON':'Mock OFF',
                        style: TextStyle(
                            color: ink,
                            fontSize: 12.5,
                            fontWeight: FontWeight.w600)),
                  ],
                ),
              ),
              const SizedBox(height: 8),
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                decoration: BoxDecoration(
                  color: Colors.white.withValues(alpha: .92),
                  borderRadius: BorderRadius.circular(14),
                  boxShadow: const [
                    BoxShadow(color: Colors.black26, blurRadius: 6)
                  ],
                ),
                child: const Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.touch_app_outlined, color: muted, size: 14),
                    SizedBox(width: 5),
                    Text('Hold map to drop pin',
                        style: TextStyle(
                            color: muted,
                            fontSize: 11.5,
                            fontWeight: FontWeight.w600)),
                  ],
                ),
              ),
              const SizedBox(height: 6),
              // OpenStreetMap tile licence requires attribution.
              const Padding(
                padding: EdgeInsets.only(left: 4),
                child: Text('© OpenStreetMap contributors',
                    style: TextStyle(
                        color: muted,
                        fontSize: 10,
                        fontWeight: FontWeight.w600)),
              ),
                ],
              ),
            ),
          ),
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
                    mapController.move(mapController.camera.center,
                        (z + 1).clamp(10, 18).toDouble());
                  }, label: 'Zoom in'),
                  const SizedBox(height: 8),
                  _roundBtn(Icons.remove, () {
                    final z = mapController.camera.zoom;
                    mapController.move(mapController.camera.center,
                        (z - 1).clamp(10, 18).toDouble());
                  }, label: 'Zoom out'),
                  const SizedBox(height: 8),
                  _roundBtn(Icons.my_location, () { final t=running?selected.point:(realPoint??selected.point); mapController.move(t,15); if(realPoint==null) _launchPermissions(); }, label: 'My location'),
                ],
              ),
            ),
          ),
        ),
        if (floating && fabOpen)
          Positioned.fill(
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () => setState(() => fabOpen = false),
              child: const ColoredBox(color: Colors.transparent),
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
                  // Same as floating button: saved locations list.
                  // Tap a place to change to it; Off stops mock.
                  Container(
                    width: 202,
                    padding: const EdgeInsets.all(8),
                    decoration: BoxDecoration(
                      color: Colors.white,
                      borderRadius: BorderRadius.circular(20),
                      boxShadow: const [
                        BoxShadow(color: Colors.black26, blurRadius: 18, offset: Offset(0, 6))
                      ],
                    ),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        Padding(
                          padding: const EdgeInsets.fromLTRB(6, 2, 6, 8),
                          child: Row(
                            children: [
                              Icon(Icons.circle,
                                  size: 9,
                                  color: running
                                      ? teal
                                      : const Color(0xFFCBD5E1)),
                              const SizedBox(width: 6),
                              Text(running ? 'GPS ON' : 'GPS OFF',
                                  style: TextStyle(
                                      fontSize: 12,
                                      fontWeight: FontWeight.w800,
                                      color: running ? teal : muted)),
                              const Spacer(),
                              const Text('Saved',
                                  style: TextStyle(
                                      fontSize: 11.5, color: muted)),
                            ],
                          ),
                        ),
                        ConstrainedBox(
                          // Fit short/landscape screens too.
                          constraints: BoxConstraints(
                              maxHeight: (MediaQuery.of(context).size.height *
                                      0.42)
                                  .clamp(120, 282)
                                  .toDouble()),
                          child: saved.isEmpty
                              ? const Padding(
                                  padding: EdgeInsets.symmetric(vertical: 14),
                                  child: Text('No saved locations',
                                      textAlign: TextAlign.center,
                                      style: TextStyle(color: muted)),
                                )
                              : ListView.separated(
                                  shrinkWrap: true,
                                  itemCount: saved.length,
                                  separatorBuilder: (_, __) =>
                                      const SizedBox(height: 7),
                                  itemBuilder: (_, i) {
                                    final place = saved[i];
                                    final active = running &&
                                        place.name == selected.name &&
                                        (place.lat - selected.lat).abs() <
                                            0.00001 &&
                                        (place.lng - selected.lng).abs() <
                                            0.00001;
                                    return FilledButton(
                                      style: FilledButton.styleFrom(
                                        backgroundColor: active
                                            ? teal
                                            : const Color(0xFFF1F5F9),
                                        foregroundColor:
                                            active ? Colors.white : ink,
                                        alignment: Alignment.centerLeft,
                                        padding: const EdgeInsets.symmetric(
                                            horizontal: 14, vertical: 8),
                                        shape: RoundedRectangleBorder(
                                            borderRadius:
                                                BorderRadius.circular(14)),
                                      ),
                                      onPressed: () {
                                        _pick(place, moveCamera: false);
                                        if (!running) _start();
                                        setState(() => fabOpen = false);
                                      },
                                      child: Text(
                                        active ? '◎  ✓ ${place.name}' : '◎  ${place.name}',
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    );
                                  },
                                ),
                        ),
                        const SizedBox(height: 7),
                        FilledButton(
                          style: FilledButton.styleFrom(
                            backgroundColor: const Color(0xFFFFF1F2),
                            foregroundColor: const Color(0xFFE11D48),
                            padding: const EdgeInsets.symmetric(vertical: 10),
                            shape: RoundedRectangleBorder(
                                borderRadius: BorderRadius.circular(13)),
                            textStyle: const TextStyle(
                                fontWeight: FontWeight.w700),
                          ),
                          onPressed: () {
                            if (running) _stop();
                            setState(() => fabOpen = false);
                          },
                          child: Text(
                              running ? 'Turn OFF' : 'Turn OFF (already off)'),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 10),
                ],
                Material(
                  color: teal,
                  shape: const CircleBorder(),
                  elevation: 6,
                  child: InkWell(
                    customBorder: const CircleBorder(),
                    onTap: () => setState(() => fabOpen = !fabOpen),
                    child: SizedBox(
                      width: 46,
                      height: 46,
                      child: Icon(
                          fabOpen ? Icons.close : Icons.gps_fixed,
                          color: Colors.white,
                          size: 22),
                    ),
                  ),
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
                        selected.name == 'Selected place' && selected.area.isNotEmpty ? selected.area : selected.name,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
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
                const SizedBox(height: 4),
                Text(
                  '${selected.lat.toStringAsFixed(6)}, ${selected.lng.toStringAsFixed(6)}',
                  style: const TextStyle(color: muted, fontSize: 13),
                ),
                const SizedBox(height: 3),
                Text(running ? 'Live location: ${selected.lat.toStringAsFixed(6)}, ${selected.lng.toStringAsFixed(6)}  \u00b1${accuracy.toStringAsFixed(0)} m' : (realPoint==null ? 'Real location: waiting\u2026' : 'Real: ${realPoint!.latitude.toStringAsFixed(6)}, ${realPoint!.longitude.toStringAsFixed(6)}${realAccuracy==null?'':'  \u00b1${realAccuracy!.toStringAsFixed(0)} m'}'), style: TextStyle(color: running ? teal : const Color(0xFF2563EB), fontSize: 12.5, fontWeight: FontWeight.w600)),
                const SizedBox(height: 12),
                Row(
                  children: [
                    Expanded(
                      child: FilledButton(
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
                    ),
                    const SizedBox(width: 10),
                    OutlinedButton.icon(
                      style: OutlinedButton.styleFrom(
                        foregroundColor: teal,
                        side: const BorderSide(color: teal),
                        padding: const EdgeInsets.symmetric(
                            horizontal: 16, vertical: 15),
                        shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(14)),
                      ),
                      onPressed: _addCurrent,
                      icon: const Icon(Icons.bookmark_add_outlined),
                      label: const Text('Save'),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }

  Widget _roundBtn(IconData icon, VoidCallback onTap, {String? label}) {
    return Semantics(
      button: true,
      label: label,
      child: Material(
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
                onPressed: _addByCoordinates,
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
                    color: _isActivePlace(place)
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
                subtitle: Text('${place.lat.toStringAsFixed(6)}, ${place.lng.toStringAsFixed(6)}', style: const TextStyle(color: muted, fontSize: 12.5)),
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (_isActivePlace(place))
                      const Text('Active',
                          style: TextStyle(
                              color: teal, fontWeight: FontWeight.w700)),
                    IconButton(
                      icon: const Icon(Icons.delete_outline, color: muted),
                      onPressed: () {
                        final index = saved.indexOf(place);
                        setState(() => saved.remove(place));
                        _save();
                        // One tap used to delete forever: offer undo.
                        ScaffoldMessenger.of(context).showSnackBar(
                          SnackBar(
                            content: Text('Deleted: ${place.name}'),
                            action: SnackBarAction(
                              label: 'Undo',
                              onPressed: () {
                                setState(() => saved.insert(
                                    index.clamp(0, saved.length), place));
                                _save();
                              },
                            ),
                          ),
                        );
                      },
                    ),
                  ],
                ),
                onTap: () => _pick(place, goMap: true),
              ),
            ),
          if (saved.isEmpty) const Padding(padding: EdgeInsets.only(top: 40), child: Center(child: Text('No saved places yet. Tap + to add by coordinates, or Save a pin from the map.', textAlign: TextAlign.center, style: TextStyle(color: muted)))),
        ],
      ),
    );
  }

  InputDecoration _coordField(String label, String hint, IconData icon) {
    OutlineInputBorder border(Color c, double w) => OutlineInputBorder(
        borderRadius: BorderRadius.circular(16),
        borderSide: BorderSide(color: c, width: w));
    return InputDecoration(
      labelText: label,
      hintText: hint,
      hintStyle: const TextStyle(color: Color(0xFF94A3B8), fontSize: 13),
      labelStyle: const TextStyle(color: muted, fontWeight: FontWeight.w600),
      floatingLabelStyle:
          const TextStyle(color: teal, fontWeight: FontWeight.w700),
      prefixIcon: Icon(icon, color: teal, size: 20),
      filled: true,
      fillColor: const Color(0xFFF0FDF9),
      contentPadding:
          const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
      enabledBorder: border(const Color(0xFFCCFBF1), 1),
      focusedBorder: border(teal, 1.6),
      border: border(const Color(0xFFCCFBF1), 1),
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
          backgroundColor: Colors.white,
          insetPadding:
              const EdgeInsets.symmetric(horizontal: 24, vertical: 24),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(26)),
          titlePadding: const EdgeInsets.fromLTRB(22, 22, 22, 6),
          contentPadding: const EdgeInsets.fromLTRB(22, 10, 22, 4),
          actionsPadding: const EdgeInsets.fromLTRB(16, 6, 16, 16),
          title: const Row(children: [
            CircleAvatar(
                radius: 22,
                backgroundColor: Color(0xFFCCFBF1),
                child: Icon(Icons.add_location_alt, color: teal, size: 22)),
            SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('Add place',
                      style: TextStyle(
                          fontSize: 19,
                          fontWeight: FontWeight.w800,
                          color: ink)),
                  SizedBox(height: 2),
                  Text('Save a place by its coordinates',
                      style: TextStyle(fontSize: 12.5, color: muted)),
                ],
              ),
            ),
          ]),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(
                controller: nameC,
                textCapitalization: TextCapitalization.words,
                decoration: _coordField('Name', 'e.g. Home', Icons.place_outlined),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: latC,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: _coordField('Latitude', '23.766200', Icons.my_location),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: lngC,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: _coordField('Longitude', '90.358900', Icons.explore_outlined),
              ),
              const Padding(
                padding: EdgeInsets.only(top: 10, left: 4),
                child: Text('Tip: paste "lat, lng" in Latitude — both fill in.',
                    style: TextStyle(fontSize: 11.5, color: muted)),
              ),
              if (error != null)
                Container(
                  margin: const EdgeInsets.only(top: 10),
                  padding:
                      const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                  decoration: BoxDecoration(
                    color: const Color(0xFFFFF1F2),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Row(children: [
                    const Icon(Icons.error_outline,
                        size: 16, color: Color(0xFFE11D48)),
                    const SizedBox(width: 8),
                    Expanded(
                        child: Text(error!,
                            style: const TextStyle(
                                color: Color(0xFFE11D48),
                                fontSize: 12.5,
                                fontWeight: FontWeight.w600))),
                  ]),
                ),
            ],
          ),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(ctx),
                style: TextButton.styleFrom(foregroundColor: muted),
                child: const Text('Cancel')),
            FilledButton(
              style: FilledButton.styleFrom(
                backgroundColor: teal,
                foregroundColor: Colors.white,
                padding:
                    const EdgeInsets.symmetric(horizontal: 26, vertical: 13),
                shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(14)),
                textStyle: const TextStyle(fontWeight: FontWeight.w700),
              ),
              onPressed: () {
                var latText = latC.text.trim(); var lngText = lngC.text.trim();
                if (latText.contains(',')) { final parts=latText.split(','); if(parts.length>=2){latText=parts[0].trim(); if(lngText.isEmpty) lngText=parts[1].trim();} }
                final lat = double.tryParse(latText);
                final lng = double.tryParse(lngText);
                // tryParse('NaN') succeeds and NaN passes every
                // range comparison: check finite explicitly.
                if (lat == null || lng == null ||
                    !lat.isFinite || !lng.isFinite) {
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
    nameC.dispose();
    latC.dispose();
    lngC.dispose();
    if (place == null) return;
    setState(() => saved = [
          place,
          ...saved.where((e) => !(e.lat == place.lat && e.lng == place.lng)),
        ]);
    _pick(place, goMap: true);
  }

  Future<void> _addCurrent() async {
    final pin = selected;
    final controller = TextEditingController(
        text: pin.name == 'Selected place' ? '' : pin.name);
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: Colors.white,
        insetPadding:
            const EdgeInsets.symmetric(horizontal: 24, vertical: 24),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(26)),
        titlePadding: const EdgeInsets.fromLTRB(22, 22, 22, 6),
        contentPadding: const EdgeInsets.fromLTRB(22, 10, 22, 4),
        actionsPadding: const EdgeInsets.fromLTRB(16, 6, 16, 16),
        title: const Row(children: [
          CircleAvatar(
              radius: 22,
              backgroundColor: Color(0xFFCCFBF1),
              child: Icon(Icons.push_pin, color: teal, size: 22)),
          SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('Save pin location',
                    style: TextStyle(
                        fontSize: 19,
                        fontWeight: FontWeight.w800,
                        color: ink)),
                SizedBox(height: 2),
                Text('This pin will stay on the map',
                    style: TextStyle(fontSize: 12.5, color: muted)),
              ],
            ),
          ),
        ]),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Container(
              padding:
                  const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
              decoration: BoxDecoration(
                color: const Color(0xFFF0FDF9),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: const Color(0xFFCCFBF1)),
              ),
              child: Row(children: [
                const Icon(Icons.my_location, size: 17, color: teal),
                const SizedBox(width: 9),
                Text(
                  '${pin.lat.toStringAsFixed(6)}, ${pin.lng.toStringAsFixed(6)}',
                  style: const TextStyle(
                      color: ink,
                      fontSize: 13.5,
                      fontWeight: FontWeight.w700),
                ),
              ]),
            ),
            const SizedBox(height: 14),
            TextField(
              controller: controller,
              autofocus: true,
              textCapitalization: TextCapitalization.words,
              decoration:
                  _coordField('Name', 'e.g. Home', Icons.place_outlined),
            ),
          ],
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(ctx),
              style: TextButton.styleFrom(foregroundColor: muted),
              child: const Text('Cancel')),
          FilledButton(
              style: FilledButton.styleFrom(
                backgroundColor: teal,
                foregroundColor: Colors.white,
                padding:
                    const EdgeInsets.symmetric(horizontal: 26, vertical: 13),
                shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(14)),
                textStyle: const TextStyle(fontWeight: FontWeight.w700),
              ),
              onPressed: () => Navigator.pop(ctx, controller.text.trim()),
              child: const Text('Save')),
        ],
      ),
    );
    controller.dispose();
    if (name == null) return; // Cancel only; empty name still saves
    final saveName = name.isEmpty ? 'Saved place' : name;
    final place = Place(saveName, pin.area, pin.lat, pin.lng);
    setState(() {
      selected = place;
      saved = [
        place,
        ...saved.where((e) => !(e.lat == pin.lat && e.lng == pin.lng)),
      ];
    });
    _save();
    // Running mock keeps the old name in its notification and
    // native prefs until restarted at the same place.
    if (running) _start();
    if (mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Saved: $saveName')));
    }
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
          _section('SETUP'),
          _card([
            ListTile(
              leading: Icon(hasLocPerm ? Icons.check_circle : Icons.error_outline, color: hasLocPerm ? teal : const Color(0xFFF43F5E)),
              title: const Text('Location permission'),
              subtitle: Text(hasLocPerm ? (realPoint==null?'Allowed — finding real location':'Real location showing on map') : 'Not allowed yet'),
              trailing: FilledButton(style: FilledButton.styleFrom(backgroundColor: teal), onPressed: () async { await channel.invokeMethod('requestLaunchPermissions'); await _refreshSetup(startOverlayIfAllowed:true); _startRealPolling(); }, child: const Text('Allow')),
            ),
            ListTile(
              leading: Icon(
                  mockSelected ? Icons.check_circle : Icons.error_outline,
                  color: mockSelected ? teal : const Color(0xFFF43F5E)),
              title: const Text('Mock location app'),
              subtitle: Text(mockSelected
                  ? 'Fake GPS selected'
                  : 'Not selected — Developer options'),
              trailing: FilledButton(
                style: FilledButton.styleFrom(backgroundColor: teal),
                onPressed: () => _call('openDevOptions'),
                child: const Text('Open'),
              ),
            ),
            ListTile(
              leading: Icon(
                  canOverlay ? Icons.check_circle : Icons.error_outline,
                  color: canOverlay ? teal : const Color(0xFFF43F5E)),
              title: const Text('Floating over other apps'),
              subtitle: Text(canOverlay ? 'Allowed' : 'Not allowed yet'),
              trailing: FilledButton(
                style: FilledButton.styleFrom(backgroundColor: teal),
                onPressed: () async {
                  setState(() => floating = true);
                  _save();
                  await _call('overlay', {'on': true, 'request': true});
                  await _refreshSetup(startOverlayIfAllowed: true);
                },
                child: const Text('Allow'),
              ),
            ),
            ListTile(
              leading: Icon(
                  batteryExempt ? Icons.check_circle : Icons.error_outline,
                  color: batteryExempt ? teal : const Color(0xFFF43F5E)),
              title: const Text('Battery: no restrictions'),
              subtitle: Text(batteryExempt
                  ? 'Mock will not be killed in background'
                  : 'Phone may kill mock location silently'),
              trailing: FilledButton(
                style: FilledButton.styleFrom(backgroundColor: teal),
                onPressed: () async {
                  await _call('requestBatteryExempt');
                  await _refreshSetup(startOverlayIfAllowed: true);
                },
                child: const Text('Allow'),
              ),
            ),
          ]),
          const SizedBox(height: 18),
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
            _row('Export JSON backup', 'Save .json file', _exportBackup),
            _row('Import JSON backup', 'Choose .json file', _importBackup),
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
              subtitle: Text(canOverlay ? 'On map + over other apps' : 'Tap Allow above first'),
              value: floating,
              activeThumbColor: teal,
              onChanged: (v) async {
                setState(() => floating = v);
                _save();
                await _call('overlay', {'on': v, 'request': v});
                await _refreshSetup(startOverlayIfAllowed: v);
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

  Future<void> _exportBackup() async {
    final now = DateTime.now();
    String two(int v) => v.toString().padLeft(2, '0');
    final fileName =
        'fake-gps-backup-${now.year}-${two(now.month)}-${two(now.day)}.json';
    try {
      // Android file picker (ACTION_CREATE_DOCUMENT): the user chooses
      // where on the phone the backup file is saved. No copy-paste,
      // no storage permission needed.
      final savedName = await channel.invokeMethod<String>('exportBackupFile', {
        'fileName': fileName,
        'content': const JsonEncoder.withIndent('  ').convert(_backupData()),
      });
      if (!mounted || savedName == null) return; // picker cancelled
      ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Backup saved: $savedName')));
    } on PlatformException catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text(e.message ?? 'Backup save failed')));
      }
    }
  }

  Future<void> _importBackup() async {
    String? text;
    try {
      // Android file picker (ACTION_OPEN_DOCUMENT): the user selects
      // the backup file from the phone. No copy-paste.
      text = await channel.invokeMethod<String>('importBackupFile');
    } on PlatformException catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text(e.message ?? 'Backup import failed')));
      }
      return;
    }
    if (text == null || text.trim().isEmpty) return; // picker cancelled
    try {
      final decoded = jsonDecode(text);
      // New backup: {"saved":[...]}. Old app backup file
      // saved_locations_backup.json: [{name,lat,lng}, ...].
      final Map<String, dynamic> j =
          decoded is Map<String, dynamic> ? decoded : <String, dynamic>{};
      final rawList = decoded is List
          ? decoded
          : (j['saved'] ?? j['locations'] ?? j['places']);
      if (rawList is! List) throw const FormatException('No saved places');
      final list = rawList.map((e) {
        final place = Place.fromJson(e as Map<String, dynamic>);
        if (!place.lat.isFinite ||
            !place.lng.isFinite ||
            place.lat < -90 ||
            place.lat > 90 ||
            place.lng < -180 ||
            place.lng > 180) {
          throw const FormatException('Bad coordinate in backup');
        }
        return place;
      }).toList();
      // Dedupe by coordinates; clamp settings from the file so
      // a hand-edited backup cannot set interval 0 / accuracy -5.
      final seen = <String>{};
      final deduped = list
          .where((e) => seen.add('${e.lat},${e.lng}'))
          .toList();
      if (deduped.isEmpty) {
        // Valid JSON but no places: never wipe the saved list.
        if (mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
              const SnackBar(content: Text('Backup file has no places')));
        }
        return;
      }
      setState(() {
        saved = deduped;
        intervalSec = ((j['intervalSec'] as num?)?.toInt() ?? intervalSec)
            .clamp(1, 60);
        accuracy = ((j['accuracy'] as num?)?.toDouble() ?? accuracy)
            .clamp(1, 100)
            .toDouble();
      });
      if (deduped.isNotEmpty) {
        // Go through _pick: syncs native, moves camera, and if
        // mock is running restarts it at the imported place
        // (before, prefs said the new place while the mock kept
        // pushing the old one).
        _pick(deduped.first);
      } else {
        _save();
      }
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text('${deduped.length} places restored')));
      }
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(content: Text('Backup file not valid')));
      }
    }
  }
}
