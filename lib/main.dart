// PocoyiMic 0.1.0 — tus sonidos y rolas directo en el micrófono
// del juego (Roblox y el que sea), con Shizuku sin root y el
// liquid glass de Mornye, el mismo de PocoyiTUBE Music.
import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const PocoyiMicApp());
}

class PocoyiMicApp extends StatelessWidget {
  const PocoyiMicApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'PocoyiMic',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        brightness: Brightness.dark,
        scaffoldBackgroundColor: Colors.black,
      ),
      home: const HomeScreen(),
    );
  }
}

/// El vidrio de Mornye: material iOS 27 oscuro con el cuerpo
/// oscurecido (bodyShade 0.55), igual que en PocoyiTUBE Music.
Widget mornyeGlass({
  required double radius,
  required Widget child,
  bool premium = false,
}) {
  return AdaptiveGlass(
    quality: premium ? GlassQuality.premium : GlassQuality.standard,
    shape: LiquidRoundedRectangle(borderRadius: radius),
    settings: LiquidGlassSettings.ios27Dark.copyWith(bodyShade: 0.55),
    child: child,
  );
}

const _channel = MethodChannel('pocoyimic/engine');

class SoundItem {
  const SoundItem(this.id, this.name, this.durationMs);
  final String id;
  final String name;
  final int durationMs;

  String get durationLabel {
    final totalSeconds = durationMs ~/ 1000;
    final minutes = totalSeconds ~/ 60;
    final seconds = totalSeconds % 60;
    return '$minutes:${seconds.toString().padLeft(2, '0')}';
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  String _shizuku = 'NOT_RUNNING';
  bool _live = false;
  String? _liveTarget;
  String? _playingId;
  int _progressMs = 0;
  bool _loop = false;
  bool _monitor = false;
  bool _bubble = false;
  double _voiceGain = 1.0;
  double _musicGain = 1.0;
  List<SoundItem> _sounds = const [];
  String _targetName = 'Roblox';
  String _targetPackage = 'com.roblox.client';
  bool _importing = false;
  Timer? _pollTimer;

  @override
  void initState() {
    super.initState();
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'stateChanged') {
        _applyState(Map<String, dynamic>.from(call.arguments as Map));
      }
    });
    _refresh();
    _pollTimer = Timer.periodic(const Duration(milliseconds: 700), (_) {
      if (_playingId != null || !_live) _refreshStateOnly();
    });
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    await _refreshStateOnly();
    final sounds = await _channel.invokeMethod<List<dynamic>>('listSounds');
    if (!mounted) return;
    setState(() => _sounds = _parseSounds(sounds));
  }

  Future<void> _refreshStateOnly() async {
    try {
      final state = await _channel.invokeMethod<Map<dynamic, dynamic>>('state');
      if (state != null && mounted) {
        _applyState(Map<String, dynamic>.from(state));
      }
    } catch (_) {}
  }

  void _applyState(Map<String, dynamic> state) {
    if (!mounted) return;
    setState(() {
      _shizuku = state['shizuku'] as String? ?? 'NOT_RUNNING';
      _live = state['live'] as bool? ?? false;
      _liveTarget = state['liveTarget'] as String?;
      _playingId = state['playingId'] as String?;
      _progressMs = (state['progressMs'] as num?)?.toInt() ?? 0;
      _loop = state['loop'] as bool? ?? false;
      _monitor = state['monitor'] as bool? ?? false;
      _bubble = state['bubble'] as bool? ?? false;
    });
  }

  List<SoundItem> _parseSounds(List<dynamic>? raw) {
    if (raw == null) return const [];
    return raw.map((entry) {
      final map = Map<String, dynamic>.from(entry as Map);
      return SoundItem(
        map['id'] as String,
        map['name'] as String,
        (map['durationMs'] as num?)?.toInt() ?? 0,
      );
    }).toList();
  }

  void _showMessage(String message) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message), behavior: SnackBarBehavior.floating),
    );
  }

  Future<void> _toggleLive() async {
    if (_live) {
      await _channel.invokeMethod('stop');
      await _refreshStateOnly();
      return;
    }
    final error = await _channel.invokeMethod<String>('start', {
      'package': _targetPackage,
      'name': _targetName,
    });
    if (error != null && mounted) _showMessage(error);
    await _refreshStateOnly();
  }

  Future<void> _pickTarget() async {
    final apps = await _channel.invokeMethod<List<dynamic>>('listApps');
    if (!mounted || apps == null) return;
    final parsed = apps
        .map((e) => Map<String, dynamic>.from(e as Map))
        .toList();
    // Roblox, Discord y WhatsApp hasta arriba.
    const favorites = ['com.roblox.client', 'com.discord', 'com.whatsapp'];
    parsed.sort((a, b) {
      final ai = favorites.indexOf(a['package'] as String);
      final bi = favorites.indexOf(b['package'] as String);
      if (ai != -1 || bi != -1) {
        return (ai == -1 ? 99 : ai).compareTo(bi == -1 ? 99 : bi);
      }
      return (a['name'] as String)
          .toLowerCase()
          .compareTo((b['name'] as String).toLowerCase());
    });
    if (!mounted) return;
    await showModalBottomSheet<void>(
      context: context,
      backgroundColor: Colors.transparent,
      isScrollControlled: true,
      builder: (sheetContext) {
        return Padding(
          padding: const EdgeInsets.fromLTRB(14, 0, 14, 24),
          child: mornyeGlass(
            radius: 32,
            premium: true,
            child: SizedBox(
              height: MediaQuery.of(sheetContext).size.height * 0.62,
              child: Column(
                children: [
                  const Padding(
                    padding: EdgeInsets.fromLTRB(20, 18, 20, 8),
                    child: Align(
                      alignment: Alignment.centerLeft,
                      child: Text(
                        '¿Dónde se va a escuchar?',
                        style: TextStyle(
                          color: Colors.white,
                          fontSize: 20,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ),
                  Expanded(
                    child: ListView.builder(
                      itemCount: parsed.length,
                      itemBuilder: (_, index) {
                        final app = parsed[index];
                        final selected = app['package'] == _targetPackage;
                        return ListTile(
                          leading: Icon(
                            selected
                                ? CupertinoIcons.check_mark_circled_solid
                                : CupertinoIcons.app,
                            color: selected
                                ? const Color(0xFF2EE6A8)
                                : Colors.white70,
                          ),
                          title: Text(
                            app['name'] as String,
                            style: const TextStyle(color: Colors.white),
                          ),
                          onTap: () {
                            setState(() {
                              _targetName = app['name'] as String;
                              _targetPackage = app['package'] as String;
                            });
                            Navigator.of(sheetContext).pop();
                          },
                        );
                      },
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }

  Future<void> _importSounds() async {
    setState(() => _importing = true);
    try {
      final result = await _channel.invokeMethod<Map<dynamic, dynamic>>(
        'importSounds',
      );
      if (!mounted) return;
      if (result != null) {
        setState(() {
          _sounds = _parseSounds(result['sounds'] as List<dynamic>?);
        });
        final error = result['error'] as String?;
        if (error != null) _showMessage('Un archivo no se pudo: $error');
      }
    } finally {
      if (mounted) setState(() => _importing = false);
    }
  }

  Future<void> _toggleBubble(bool enable) async {
    final error = await _channel.invokeMethod<String>('bubble', {
      'enable': enable,
    });
    if (error != null && mounted) _showMessage(error);
    await _refreshStateOnly();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: Stack(
        children: [
          const _Background(),
          SafeArea(
            child: ListView(
              padding: const EdgeInsets.fromLTRB(18, 14, 18, 40),
              children: [
                const Text(
                  'PocoyiMic',
                  style: TextStyle(
                    color: Colors.white,
                    fontSize: 38,
                    fontWeight: FontWeight.w800,
                    letterSpacing: -0.5,
                  ),
                ),
                const SizedBox(height: 2),
                const Text(
                  'Tus rolas y sonidos directo en el micrófono del juego',
                  style: TextStyle(color: Colors.white70, fontSize: 15),
                ),
                const SizedBox(height: 20),
                _statusCard(),
                const SizedBox(height: 14),
                _controlsCard(),
                const SizedBox(height: 14),
                _soundsCard(),
                const SizedBox(height: 18),
                const Text(
                  'Cómo se usa: inicia PocoyiMic, entra a Roblox, apaga y '
                  'enciende tu micrófono una vez, y pica un sonido. Tu voz '
                  'se sigue escuchando mezclada con la rola. 🎤',
                  style: TextStyle(color: Colors.white54, fontSize: 13),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _statusCard() {
    final (icon, title, subtitle, actionLabel, action) = switch (_shizuku) {
      'NOT_INSTALLED' => (
          CupertinoIcons.arrow_down_circle,
          'Falta Shizuku',
          'Es gratis y sin root. PocoyiMic lo necesita para meterse al micrófono del juego.',
          'Instalar Shizuku',
          () => _channel.invokeMethod('installShizuku'),
        ),
      'NOT_RUNNING' => (
          CupertinoIcons.play_circle,
          'Shizuku no está iniciado',
          'Ábrelo y pícale «Iniciar vía depuración inalámbrica». Sin PC, desde tu celular.',
          'Abrir Shizuku',
          () => _channel.invokeMethod('openShizuku'),
        ),
      'NEED_PERMISSION' => (
          CupertinoIcons.lock_shield,
          'Dale permiso a PocoyiMic',
          'Shizuku te va a preguntar si PocoyiMic puede usarlo. Dile que sí.',
          'Dar permiso',
          () => _channel.invokeMethod('requestShizukuPermission'),
        ),
      _ => (
          _live
              ? CupertinoIcons.mic_fill
              : CupertinoIcons.check_mark_circled_solid,
          _live ? 'En vivo en $_liveTarget' : 'Shizuku conectado',
          _live
              ? 'Apaga y enciende el micrófono en el juego una vez si no se escucha.'
              : 'Listo. Elige la app y pícale Iniciar.',
          null,
          null,
        ),
    };

    return mornyeGlass(
      radius: 30,
      premium: true,
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  icon,
                  color: _live
                      ? const Color(0xFF2EE6A8)
                      : Colors.white,
                  size: 30,
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        style: const TextStyle(
                          color: Colors.white,
                          fontSize: 19,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        subtitle,
                        style: const TextStyle(
                          color: Colors.white70,
                          fontSize: 13.5,
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
            if (actionLabel != null) ...[
              const SizedBox(height: 14),
              _glassButton(
                label: actionLabel,
                icon: CupertinoIcons.arrow_right_circle_fill,
                onTap: () async {
                  await action?.call();
                  await _refreshStateOnly();
                },
              ),
            ],
            const SizedBox(height: 14),
            Row(
              children: [
                Expanded(
                  child: _glassButton(
                    label: 'Escuchar en: $_targetName',
                    icon: CupertinoIcons.gamecontroller_fill,
                    onTap: _live ? null : _pickTarget,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 10),
            _glassButton(
              label: _live ? 'Detener' : 'Iniciar en $_targetName',
              icon: _live
                  ? CupertinoIcons.stop_circle_fill
                  : CupertinoIcons.mic_circle_fill,
              accent: true,
              onTap: _shizuku == 'READY' ? _toggleLive : null,
            ),
          ],
        ),
      ),
    );
  }

  Widget _controlsCard() {
    return mornyeGlass(
      radius: 30,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(18, 16, 18, 10),
        child: Column(
          children: [
            _gainSlider(
              label: 'Tu voz',
              icon: CupertinoIcons.mic_fill,
              value: _voiceGain,
              onChanged: (value) {
                setState(() => _voiceGain = value);
                _channel.invokeMethod('setGains', {
                  'voice': _voiceGain,
                  'music': _musicGain,
                });
              },
            ),
            _gainSlider(
              label: 'La rola',
              icon: CupertinoIcons.music_note_2,
              value: _musicGain,
              onChanged: (value) {
                setState(() => _musicGain = value);
                _channel.invokeMethod('setGains', {
                  'voice': _voiceGain,
                  'music': _musicGain,
                });
              },
            ),
            _toggleRow(
              label: 'Repetir la rola',
              icon: CupertinoIcons.repeat,
              value: _loop,
              onChanged: (value) {
                setState(() => _loop = value);
                _channel.invokeMethod('setLoop', {'value': value});
              },
            ),
            _toggleRow(
              label: 'Escuchar la rola en mi bocina',
              icon: CupertinoIcons.speaker_2_fill,
              value: _monitor,
              onChanged: (value) {
                setState(() => _monitor = value);
                _channel.invokeMethod('setMonitor', {'value': value});
              },
            ),
            _toggleRow(
              label: 'Burbuja encima del juego',
              icon: CupertinoIcons.circle_grid_hex_fill,
              value: _bubble,
              onChanged: _toggleBubble,
            ),
          ],
        ),
      ),
    );
  }

  Widget _gainSlider({
    required String label,
    required IconData icon,
    required double value,
    required ValueChanged<double> onChanged,
  }) {
    return Row(
      children: [
        Icon(icon, color: Colors.white70, size: 20),
        const SizedBox(width: 10),
        SizedBox(
          width: 64,
          child: Text(
            label,
            style: const TextStyle(color: Colors.white, fontSize: 14.5),
          ),
        ),
        Expanded(
          child: CupertinoSlider(
            value: value,
            min: 0,
            max: 1.6,
            activeColor: const Color(0xFF2EE6A8),
            onChanged: onChanged,
          ),
        ),
        SizedBox(
          width: 42,
          child: Text(
            '${(value * 100).round()}%',
            textAlign: TextAlign.end,
            style: const TextStyle(color: Colors.white70, fontSize: 13),
          ),
        ),
      ],
    );
  }

  Widget _toggleRow({
    required String label,
    required IconData icon,
    required bool value,
    required ValueChanged<bool> onChanged,
  }) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(
        children: [
          Icon(icon, color: Colors.white70, size: 20),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              label,
              style: const TextStyle(color: Colors.white, fontSize: 14.5),
            ),
          ),
          CupertinoSwitch(
            value: value,
            activeTrackColor: const Color(0xFF19C2A6),
            onChanged: onChanged,
          ),
        ],
      ),
    );
  }

  Widget _soundsCard() {
    return mornyeGlass(
      radius: 30,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(18, 16, 18, 16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Expanded(
                  child: Text(
                    'Mis sonidos',
                    style: TextStyle(
                      color: Colors.white,
                      fontSize: 19,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
                _glassButton(
                  label: _importing ? 'Importando…' : 'Importar',
                  icon: CupertinoIcons.plus_circle_fill,
                  compact: true,
                  onTap: _importing ? null : _importSounds,
                ),
              ],
            ),
            const SizedBox(height: 6),
            if (_sounds.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 14),
                child: Text(
                  'Todavía no tienes sonidos. Importa rolas, baits o lo que '
                  'quieras desde tus archivos. 🎵',
                  style: TextStyle(color: Colors.white70, fontSize: 14),
                ),
              )
            else
              ..._sounds.map(_soundRow),
          ],
        ),
      ),
    );
  }

  Widget _soundRow(SoundItem sound) {
    final playing = _playingId == sound.id;
    final progress = sound.durationMs > 0
        ? (_progressMs / sound.durationMs).clamp(0.0, 1.0)
        : 0.0;
    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: GestureDetector(
        onTap: () async {
          if (playing) {
            await _channel.invokeMethod('stopPlayback');
          } else {
            if (!_live) {
              _showMessage(
                'Primero pícale Iniciar para que se escuche en el juego',
              );
            }
            await _channel.invokeMethod('play', {'id': sound.id});
          }
          await _refreshStateOnly();
        },
        onLongPress: () async {
          final updated = await _channel.invokeMethod<List<dynamic>>(
            'deleteSound',
            {'id': sound.id},
          );
          if (mounted) setState(() => _sounds = _parseSounds(updated));
        },
        child: mornyeGlass(
          radius: 22,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
            child: Column(
              children: [
                Row(
                  children: [
                    Icon(
                      playing
                          ? CupertinoIcons.stop_circle_fill
                          : CupertinoIcons.play_circle_fill,
                      color: playing
                          ? const Color(0xFFFF5C7A)
                          : const Color(0xFF2EE6A8),
                      size: 34,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Text(
                        sound.name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          color: Colors.white,
                          fontSize: 15.5,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                    Text(
                      sound.durationLabel,
                      style: const TextStyle(
                        color: Colors.white60,
                        fontSize: 13,
                      ),
                    ),
                  ],
                ),
                if (playing) ...[
                  const SizedBox(height: 10),
                  ClipRRect(
                    borderRadius: BorderRadius.circular(4),
                    child: LinearProgressIndicator(
                      value: progress,
                      minHeight: 5,
                      backgroundColor: Colors.white24,
                      valueColor: const AlwaysStoppedAnimation(
                        Color(0xFF2EE6A8),
                      ),
                    ),
                  ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _glassButton({
    required String label,
    required IconData icon,
    required VoidCallback? onTap,
    bool accent = false,
    bool compact = false,
  }) {
    return GestureDetector(
      onTap: onTap,
      child: Opacity(
        opacity: onTap == null ? 0.45 : 1,
        child: mornyeGlass(
          radius: compact ? 20 : 24,
          premium: accent,
          child: Padding(
            padding: EdgeInsets.symmetric(
              horizontal: compact ? 14 : 18,
              vertical: compact ? 9 : 14,
            ),
            child: Row(
              mainAxisSize: compact ? MainAxisSize.min : MainAxisSize.max,
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(
                  icon,
                  color: accent ? const Color(0xFF2EE6A8) : Colors.white,
                  size: compact ? 18 : 22,
                ),
                const SizedBox(width: 8),
                Flexible(
                  child: Text(
                    label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: Colors.white,
                      fontSize: compact ? 14 : 16,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _Background extends StatelessWidget {
  const _Background();

  @override
  Widget build(BuildContext context) {
    return Container(
      decoration: const BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [Color(0xFF063B33), Color(0xFF041A24), Color(0xFF050914)],
        ),
      ),
      child: Stack(
        children: [
          Positioned(
            top: -80,
            right: -60,
            child: _blob(const Color(0xFF2EE6A8), 280),
          ),
          Positioned(
            top: 320,
            left: -110,
            child: _blob(const Color(0xFF0EA5B7), 300),
          ),
          Positioned(
            bottom: -90,
            right: -40,
            child: _blob(const Color(0xFF7B4DFF), 260),
          ),
        ],
      ),
    );
  }

  Widget _blob(Color color, double size) {
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        gradient: RadialGradient(
          colors: [color.withValues(alpha: 0.55), color.withValues(alpha: 0)],
        ),
      ),
    );
  }
}
