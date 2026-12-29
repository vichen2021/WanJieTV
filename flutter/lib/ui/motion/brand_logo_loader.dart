// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
import 'dart:ui' as ui;

import 'package:flutter/cupertino.dart';

import '../../core/ohos_runtime.dart';
import 'motion_tokens.dart';

/// 星汇「银光掠影」按 20 毫秒一格循环播放，原稿末帧的停留已计入图集。
class BrandLogoLoader extends StatefulWidget {
  final double size;
  final bool active;
  final bool? reduceMotionOverride;
  final String? semanticsLabel;
  final Widget? label;

  const BrandLogoLoader({
    super.key,
    this.size = 44,
    this.active = true,
    this.reduceMotionOverride,
    this.semanticsLabel,
    this.label,
  });

  /// 保留系统下拉手势和回弹过程，松手刷新后开始扫光。
  static Widget buildRefreshIndicator(
    BuildContext context,
    RefreshIndicatorMode mode,
    double pulledExtent,
    double triggerDistance,
    double indicatorExtent,
  ) {
    if (mode == RefreshIndicatorMode.inactive || pulledExtent <= 0) {
      return const SizedBox.shrink();
    }
    return Center(
      child: BrandLogoLoader(
        size: pulledExtent.clamp(0.0, 28.0).toDouble(),
        active: mode == RefreshIndicatorMode.armed ||
            mode == RefreshIndicatorMode.refresh,
        semanticsLabel: mode == RefreshIndicatorMode.drag ? '下拉刷新' : '正在刷新',
      ),
    );
  }

  @override
  State<BrandLogoLoader> createState() => BrandLogoLoaderState();
}

@visibleForTesting
class BrandLogoLoaderState extends State<BrandLogoLoader>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  late final AnimationController _controller;
  final bool _smartScreen = OhosRuntime.isSmartScreenHardware;
  ImageStream? _stream;
  late final ImageStreamListener _listener;
  ImageInfo? _sheet;
  bool _lifecycleResumed = true;
  bool _tickerModeEnabled = true;
  bool _isCurrentRoute = true;
  bool _reduceMotion = false;

  bool get isAnimating => _controller.isAnimating;
  bool get isReducedMotion => _reduceMotion;
  double get phase => _controller.value;

  @override
  void initState() {
    super.initState();
    final initial = WidgetsBinding.instance.lifecycleState;
    _lifecycleResumed = initial == null || initial == AppLifecycleState.resumed;
    _controller = AnimationController(
      vsync: this,
      duration: MotionTokens.durationLogoLoop,
    );
    WidgetsBinding.instance.addObserver(this);
    if (_smartScreen) return;
    // 交给 Flutter 的图片缓存共享一次解码结果，不为每个动画帧创建 Image。
    _stream = const ExactAssetImage('assets/xh_loading.png')
        .resolve(ImageConfiguration.empty);
    _listener = ImageStreamListener((sheet, synchronous) {
      _sheet?.dispose();
      _sheet = sheet;
      if (!synchronous) setState(() {});
    });
    _stream!.addListener(_listener);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _lifecycleResumed = state == AppLifecycleState.resumed;
    _syncController();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _tickerModeEnabled = TickerMode.of(context);
    _isCurrentRoute = ModalRoute.isCurrentOf(context) ?? true;
    _updateMotion();
  }

  @override
  void didUpdateWidget(covariant BrandLogoLoader oldWidget) {
    super.didUpdateWidget(oldWidget);
    _updateMotion();
  }

  void _updateMotion() {
    _reduceMotion = widget.reduceMotionOverride ??
        MediaQuery.maybeDisableAnimationsOf(context) ??
        false;
    _syncController();
  }

  /// 遮挡、切后台或关闭动画时立即停止时钟，减少动态效果保留首帧。
  void _syncController() {
    if (_smartScreen || _reduceMotion || !widget.active) {
      _controller.reset();
    } else if (!_tickerModeEnabled || !_isCurrentRoute || !_lifecycleResumed) {
      _controller.stop();
    } else if (!_controller.isAnimating) {
      _controller.repeat();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _stream?.removeListener(_listener);
    _sheet?.dispose();
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // 智慧屏沿用原系统指示器，不解码手机端动图。
    if (_smartScreen) {
      return widget.label ??
          CupertinoActivityIndicator(
            radius: widget.size / 2,
            animating: widget.active && !_reduceMotion,
          );
    }
    final image = _sheet?.image;
    final indicator = RepaintBoundary(
      child: SizedBox.square(
        dimension: widget.size,
        child: image == null
            ? null
            : CustomPaint(painter: _SilverSweepPainter(image, _controller)),
      ),
    );
    final label = widget.label;
    if (label == null) {
      return Semantics(
          label: widget.semanticsLabel ?? '正在加载', child: indicator);
    }
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [indicator, const SizedBox(width: 8), Flexible(child: label)],
    );
  }
}

/// 只重绘等待标识，列表和播放器本身不参与动画重建。
class _SilverSweepPainter extends CustomPainter {
  final ui.Image image;
  final Animation<double> phase;
  final Paint _paint = Paint()..filterQuality = FilterQuality.medium;

  _SilverSweepPainter(this.image, this.phase) : super(repaint: phase);

  @override
  void paint(Canvas canvas, Size size) {
    final index = (phase.value * 80).floor() % 80;
    final cell = image.width / 8;
    // 与手机端保持同一裁切范围，剔除四周透明留白。
    final source = Rect.fromLTWH(
      (index % 8) * cell,
      (index ~/ 8) * cell,
      cell,
      cell,
    ).deflate(cell / 12);
    final target = Rect.fromCenter(
      center: size.center(Offset.zero),
      width: size.shortestSide,
      height: size.shortestSide,
    );
    canvas.drawImageRect(image, source, target, _paint);
  }

  @override
  bool shouldRepaint(_SilverSweepPainter old) =>
      old.image != image || old.phase != phase;
}
