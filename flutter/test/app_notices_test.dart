import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/app_notice_service.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/tv/tv_living_room_shell.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:shared_preferences/shared_preferences.dart';

const _origin = 'https://cms.wanjie.test';
const _notice = {
  'id': '71f69b67-4ee1-4568-8e88-0425b93cb3ab',
  'title': '服务公告',
  'intro': '开播信息',
  'content': '<p>第一行 &amp; 第二行</p><script>ignored()</script>'
      '<p><a href="https://external.example">查看说明</a><br>最后一行</p>',
  'isTop': true,
  'isForce': true,
  'creationTime': '2026-11-21 07:25:53',
};

http.Response _envelope(List<Object?> data,
        {bool succeeded = true, int statusCode = 200, Object? errors}) =>
    http.Response(
      jsonEncode({
        'statusCode': statusCode,
        'succeeded': succeeded,
        'data': data,
        'errors': errors,
      }),
      200,
      headers: const {'content-type': 'application/json; charset=utf-8'},
    );

AppNoticeService _service(Future<http.Response> Function(http.Request) send) =>
    AppNoticeService.fromOrigin(_origin, createClient: () => MockClient(send))!;

void main() {
  test('accepts only a root HTTPS origin and omits unconfigured service', () {
    for (final invalid in [
      '',
      'http://cms.wanjie.test',
      'https://user:pass@cms.wanjie.test',
      'https://@cms.wanjie.test',
      'https://cms.wanjie.test/path',
      'https://cms.wanjie.test/deeper/../',
      'https://cms.wanjie.test/?',
      'https://cms.wanjie.test/#',
      'https://cms.wanjie.test:70000',
      'https:///cms.wanjie.test',
      'https://.',
      'https://bad..host',
      'https://-bad.example.test',
      'https://bad-.example.test',
      'https://${'a' * 64}.example.test',
    ]) {
      expect(AppNoticeService.fromOrigin(invalid), isNull, reason: invalid);
    }
    expect(AppNoticeService.fromOrigin('$_origin/'), isNotNull);
    expect(AppNoticeService.fromOrigin('https://cms-1.wanjie.test:8443'),
        isNotNull);
    expect(AppNoticeService.fromOrigin('https://[::1]:8443'), isNotNull);
  });

  test('uses a bounded public endpoint and normalizes stored notice text',
      () async {
    final service = _service((request) async {
      expect(request.method, 'GET');
      expect(request.url.toString(),
          '$_origin/api/app/notice/list?maxResultCount=10');
      expect(request.headers['authorization'], isNull);
      expect(request.followRedirects, isFalse);
      return _envelope([
        _notice,
        {
          ..._notice,
          'id': '54d38e85-00b2-46c5-bc8f-f2e865493554',
          'intro': null,
          'content': '数值 < 10\n第二行',
        },
      ]);
    });
    final notices = await service.list();
    expect(notices.first.title, '服务公告');
    expect(notices.first.isTop, isTrue);
    expect(notices.first.content, '第一行 & 第二行\n查看说明\n最后一行');
    expect(notices.last.intro, isEmpty);
    expect(notices.last.content, '数值 < 10\n第二行');
  });

  test('rejects failed envelopes, redirects and an oversized response',
      () async {
    for (final response in [
      _envelope([], succeeded: false),
      _envelope([], statusCode: 403),
      _envelope([], errors: ['错误']),
      _envelope([
        {'title': 3}
      ]),
      http.Response('', 302, headers: {'location': 'https://foreign.example'}),
      _envelope([
        {..._notice, 'content': 'x' * (256 * 1024 + 1)},
      ]),
    ]) {
      await expectLater(
        _service((_) async => response).list(),
        throwsA(isA<FormatException>()),
      );
    }
    expect(await _service((_) async => _envelope([])).list(), isEmpty);
  });

  Future<void> mount(
    WidgetTester tester,
    Size size, {
    AppNoticeService? notices,
    bool tv = false,
    bool windows = false,
  }) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = size;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    SharedPreferences.setMockInitialValues({
      'onboarding_done_version': 1,
      'official_channel_notice_version': 1,
    });
    final storage = await StorageService.init();
    final mediaClient = CmsClient(
      client:
          MockClient((_) async => http.Response('{"class":[],"list":[]}', 200)),
    );
    final appearance = windows ? WindowsAppearance(Directory.systemTemp) : null;
    if (appearance != null) addTearDown(appearance.dispose);
    await tester.pumpWidget(MaterialApp(
      theme: ThemeData.dark(),
      builder: appearance == null
          ? null
          : (_, child) =>
              WindowsAppearanceScope(controller: appearance, child: child!),
      home: tv
          ? TvLivingRoomShell(
              storage: storage, client: mediaClient, notices: notices)
          : AdaptiveShell(
              storage: storage, client: mediaClient, notices: notices),
    ));
    await tester.pump(const Duration(milliseconds: 600));
  }

  Future<void> openSettings(WidgetTester tester, {bool windows = false}) async {
    await tester.tap(windows ? find.byTooltip('设置') : find.text('设置').last);
    await tester.pumpAndSettle();
  }

  Future<void> openNotices(WidgetTester tester) async {
    final entry = find.text('公告');
    await tester.ensureVisible(entry);
    await tester.tap(entry);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
  }

  testWidgets('settings hide announcements with no configured service',
      (tester) async {
    await mount(tester, const Size(390, 844));
    await openSettings(tester);
    expect(find.text('公告'), findsNothing);
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));

  testWidgets('phone settings load, retry and show inert notice detail',
      (tester) async {
    final pending = Completer<http.Response>();
    var calls = 0;
    await mount(tester, const Size(390, 844), notices: _service((_) {
      calls++;
      return calls == 1 ? pending.future : Future.value(_envelope([_notice]));
    }));
    await openSettings(tester);
    expect(calls, 0);
    await openNotices(tester);
    expect(find.text('正在加载公告…'), findsOneWidget);
    pending.complete(_envelope([], succeeded: false));
    await tester.pumpAndSettle();
    expect(find.text('公告加载失败'), findsOneWidget);
    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();
    expect(find.text('置顶'), findsOneWidget);
    expect(find.text('开播信息'), findsOneWidget);
    await tester.tap(find.text('服务公告'));
    await tester.pumpAndSettle();
    expect(find.text('第一行 & 第二行\n查看说明\n最后一行'), findsOneWidget);
    expect(find.textContaining('ignored'), findsNothing);
    expect(find.textContaining('external.example'), findsNothing);
    expect(calls, 2);
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));

  testWidgets('tablet and Mac settings open the announcements empty state',
      (tester) async {
    await mount(tester, const Size(1024, 768),
        notices: _service((_) async => _envelope([])));
    await openSettings(tester);
    await openNotices(tester);
    await tester.pumpAndSettle();
    expect(find.text('暂无公告'), findsOneWidget);
  },
      variant: TargetPlatformVariant({
        TargetPlatform.iOS,
        TargetPlatform.macOS,
        TargetPlatform.android,
      }));

  testWidgets('Windows settings open the announcements empty state',
      (tester) async {
    await mount(tester, const Size(1280, 720),
        windows: true, notices: _service((_) async => _envelope([])));
    await openSettings(tester, windows: true);
    await openNotices(tester);
    await tester.pumpAndSettle();
    expect(find.text('暂无公告'), findsOneWidget);
  }, variant: TargetPlatformVariant.only(TargetPlatform.windows));

  testWidgets('TV settings restore focus after remote select and back',
      (tester) async {
    await mount(tester, const Size(1920, 1080),
        tv: true, notices: _service((_) async => _envelope([_notice])));
    await openSettings(tester);
    await openNotices(tester);
    await tester.pumpAndSettle();
    expect(find.text('开播信息'), findsOneWidget);
    await tester.sendKeyEvent(LogicalKeyboardKey.select);
    await tester.pumpAndSettle();
    expect(find.textContaining('第一行 & 第二行'), findsOneWidget);
    await tester.sendKeyEvent(
      LogicalKeyboardKey.goBack,
      physicalKey: PhysicalKeyboardKey.escape,
    );
    await tester.pumpAndSettle();
    expect(find.text('开播信息'), findsOneWidget);
    expect(FocusManager.instance.primaryFocus?.debugLabel,
        'First announcement action');
    await tester.sendKeyEvent(
      LogicalKeyboardKey.goBack,
      physicalKey: PhysicalKeyboardKey.escape,
    );
    await tester.pumpAndSettle();
    expect(find.text('系统设置'), findsOneWidget);
    expect(FocusManager.instance.primaryFocus?.debugLabel,
        'Settings announcements');
  });
}
