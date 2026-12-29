// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/ohos_runtime.dart';
import 'package:marco_movie/ui/motion/brand_logo_loader.dart';
import 'package:flutter/rendering.dart';

void main() {
  tearDown(() {
    OhosRuntime.resetForTesting();
  });

  testWidgets('银光掠影按原速循环，在减少动态效果时静止', (tester) async {
    final key = GlobalKey();
    Widget sample(bool reduced) => Directionality(
          textDirection: TextDirection.ltr,
          child: Center(
            child: RepaintBoundary(
              key: key,
              child: BrandLogoLoader(
                size: 48,
                reduceMotionOverride: reduced,
                semanticsLabel: '正在获取片源',
              ),
            ),
          ),
        );
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.runAsync(() async {
      await precacheImage(const ExactAssetImage('assets/xh_loading.png'),
          tester.element(find.byType(SizedBox)));
    });

    Future<List<int>> pixels() async {
      final result = await tester.runAsync(() async {
        final boundary =
            key.currentContext!.findRenderObject()! as RenderRepaintBoundary;
        final image = await boundary.toImage();
        final bytes = await image.toByteData();
        image.dispose();
        return bytes!.buffer.asUint8List();
      });
      return result!;
    }

    await tester.pumpWidget(sample(false));
    await tester.pump();
    expect(find.bySemanticsLabel('正在获取片源'), findsOneWidget);
    expect(tester.getSize(find.byKey(key)), const Size.square(48));
    final first = await pixels();
    expect(first.any((pixel) => pixel != 0), isTrue);
    await tester.pump(const Duration(milliseconds: 600));
    expect(await pixels(), isNot(orderedEquals(first)));
    await tester.pump(const Duration(milliseconds: 1000));
    expect(await pixels(), orderedEquals(first));
    await tester.pumpWidget(sample(true));
    await tester.pump(const Duration(milliseconds: 600));
    expect(await pixels(), orderedEquals(first));
    await tester.pumpWidget(const SizedBox.shrink());
    expect(tester.takeException(), isNull);
  });

  testWidgets(
      'BrandLogoLoader runs 1.6s loop, stops under reduce-motion, when covered or in background',
      (tester) async {
    final key = GlobalKey<BrandLogoLoaderState>();
    var active = true;
    late StateSetter outerSetState;

    await tester.pumpWidget(
      MaterialApp(
        home: StatefulBuilder(
          builder: (context, setState) {
            outerSetState = setState;
            return Center(
              child: BrandLogoLoader(
                key: key,
                size: 56,
                active: active,
              ),
            );
          },
        ),
      ),
    );

    await tester.pump(const Duration(milliseconds: 400));
    expect(key.currentState!.isAnimating, isTrue);
    expect(key.currentState!.isReducedMotion, isFalse);
    expect(key.currentState!.phase, closeTo(0.25, 0.05));
    expect(tester.takeException(), isNull);

    // App backgrounded -> stops animation controller immediately.
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    await tester.pump();
    expect(key.currentState!.isAnimating, isFalse);

    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump(const Duration(milliseconds: 400));
    expect(key.currentState!.isAnimating, isTrue);

    // Route occlusion -> stops animation controller immediately.
    final nav = Navigator.of(key.currentContext!);
    nav.push<void>(
      MaterialPageRoute<void>(
        builder: (_) => const Scaffold(body: Text('Covered')),
      ),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    expect(key.currentState!.isAnimating, isFalse);
    nav.pop();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    expect(key.currentState!.isAnimating, isTrue);

    // active == false -> stops immediately.
    outerSetState(() => active = false);
    await tester.pump();
    expect(key.currentState!.isAnimating, isFalse);

    // 减少动态效果时只显示第一帧。
    final rmKey = GlobalKey<BrandLogoLoaderState>();
    await tester.pumpWidget(
      MediaQuery(
        data: const MediaQueryData(disableAnimations: true),
        child: Directionality(
          textDirection: TextDirection.ltr,
          child: Center(child: BrandLogoLoader(key: rmKey, size: 44)),
        ),
      ),
    );
    await tester.pump(const Duration(milliseconds: 800));
    expect(rmKey.currentState!.isReducedMotion, isTrue);
    expect(rmKey.currentState!.isAnimating, isFalse);
    expect(rmKey.currentState!.phase, 0);
    expect(tester.takeException(), isNull);

    // 鸿蒙手持设备与其他客户端同速。
    OhosRuntime.debugIsOhosOverride = true;
    final ohosKey = GlobalKey<BrandLogoLoaderState>();
    await tester.pumpWidget(
      Directionality(
        textDirection: TextDirection.ltr,
        child: Center(child: BrandLogoLoader(key: ohosKey, size: 44)),
      ),
    );
    await tester.pump(const Duration(milliseconds: 200));
    expect(ohosKey.currentState!.isAnimating, isTrue);
    OhosRuntime.debugDeviceTypeOverride = 'tv';
    final tv = GlobalKey<BrandLogoLoaderState>();
    await tester.pumpWidget(Directionality(
      textDirection: TextDirection.ltr,
      child: Center(child: BrandLogoLoader(key: tv, size: 24)),
    ));
    expect(tv.currentState!.isAnimating, isFalse);
    expect(find.byType(CupertinoActivityIndicator), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
