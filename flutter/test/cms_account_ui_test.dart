import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:marco_movie/core/cms_account.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/tv/tv_living_room_shell.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'cms_account_test.dart' show ok, session, tokens;

void main() {
  const member = {
    'id': 'test-member',
    'memberName': 'account1',
    'nickName': '测试昵称',
    'groupName': '普通会员',
  };

  Future<void> mount(WidgetTester tester, CmsAccountSession? account,
      {bool tv = false}) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize =
        tv ? const Size(1920, 1080) : const Size(390, 844);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    SharedPreferences.setMockInitialValues({
      'onboarding_done_version': 1,
      'official_channel_notice_version': 1,
    });
    final storage = await StorageService.init();
    final client = CmsClient();
    await tester.pumpWidget(MaterialApp(
      theme: ThemeData.dark(),
      home: tv
          ? TvLivingRoomShell(
              storage: storage, client: client, account: account)
          : AdaptiveShell(storage: storage, client: client, account: account),
    ));
    await tester.pump(const Duration(milliseconds: 600));
    await tester.tap(find.text('设置').last);
    await tester.pumpAndSettle();
  }

  testWidgets('account entry is hidden without a configured CMS',
      (tester) async {
    await mount(tester, null);
    expect(find.text('星汇账号'), findsNothing);
    expect(find.text('玩界账号'), findsNothing);
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));

  testWidgets('cold-start offline account can revoke after reconnecting',
      (tester) async {
    final store = InMemorySecureCredentialStore();
    final first = session(
        store,
        (request) async => request.url.path.endsWith('/login')
            ? ok({...tokens('one'), 'member': member})
            : ok(member));
    await first.authenticate(memberName: 'account1', password: 'test_pwd');
    first.dispose();
    var offline = true;
    final requests = <String>[];
    final restored = session(store, (request) async {
      final action = request.url.pathSegments.last;
      requests.add(action);
      switch (action) {
        case 'refresh':
          expect(request.headers['authorization'], 'Bearer refresh-one');
          if (offline) throw http.ClientException('offline');
          return ok(tokens('two'));
        case 'logout':
          expect(request.headers['authorization'], 'Bearer access-two');
          return ok(null);
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(restored.dispose);
    await mount(tester, restored);
    await tester.tap(find.text('星汇账号'));
    await tester.pumpAndSettle();
    expect(find.text('暂时无法读取账号'), findsOneWidget);
    expect(find.text('测试昵称'), findsNothing);
    offline = false;
    await tester.tap(find.text('退出登录'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('退出'));
    await tester.pumpAndSettle();
    expect(requests, ['refresh', 'refresh', 'logout']);
    expect(find.byKey(const ValueKey('wj-password')), findsOneWidget);
    expect(store.rawData, hasLength(1));
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));

  testWidgets('mobile settings open login, profile and sign out',
      (tester) async {
    var profiles = 0;
    var logouts = 0;
    final account = session(InMemorySecureCredentialStore(), (request) async {
      switch (request.url.pathSegments.last) {
        case 'login':
          return ok({...tokens('one'), 'member': member});
        case 'profile':
          profiles++;
          return ok(member);
        case 'logout':
          logouts++;
          return ok(null);
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(account.dispose);

    await mount(tester, account);
    await tester.tap(find.text('星汇账号'));
    await tester.pumpAndSettle();
    await tester.enterText(
        find.byKey(const ValueKey('wj-member-name')), 'account1');
    await tester.enterText(
        find.byKey(const ValueKey('wj-password')), 'test_pwd');
    await tester.tap(find.text('登录').last);
    await tester.pumpAndSettle();
    expect(find.text('测试昵称'), findsOneWidget);
    expect(find.text('普通会员'), findsOneWidget);
    expect(profiles, 1);
    await tester.tap(find.text('退出登录'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('退出').last);
    await tester.pumpAndSettle();
    expect(logouts, 1);
    expect(find.text('测试昵称'), findsNothing);
    expect(find.byKey(const ValueKey('wj-password')), findsOneWidget);
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));

  testWidgets('TV account entry and remote field activation return to settings',
      (tester) async {
    final account = session(InMemorySecureCredentialStore(),
        (_) async => throw StateError('Unexpected API call'));
    addTearDown(account.dispose);
    await mount(tester, account, tv: true);
    await tester.tap(find.text('玩界账号'));
    await tester.pumpAndSettle();
    await tester.sendKeyEvent(LogicalKeyboardKey.select);
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('wj-tv-keyboard')), findsOneWidget);
    for (var i = 0; i < 2; i++) {
      await tester.sendKeyEvent(LogicalKeyboardKey.goBack,
          physicalKey: PhysicalKeyboardKey.escape);
      await tester.pumpAndSettle();
    }
    expect(find.text('系统设置'), findsOneWidget);
    expect(FocusManager.instance.primaryFocus?.debugLabel, 'Settings account');
  });
}
