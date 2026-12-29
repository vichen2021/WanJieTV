import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_account.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_service_client.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'cms_account_test.dart' show ok, tokens;

void main() {
  testWidgets(
      'settings reaches signed-in feedback and the account library overview',
      (tester) async {
    const origin = 'https://cms.example.test';
    const member = {'id': 'fixture-account', 'memberName': 'account1'};
    final paths = <String>[];
    final store = InMemorySecureCredentialStore();
    final account = CmsAccountSession.fromOrigin(
      origin,
      deviceType: 'ios',
      storage: store,
      createClient: () => MockClient((request) async {
        final path = request.url.path;
        paths.add(path);
        if (path.endsWith('/auth/login'))
          return ok({...tokens('one'), 'member': member});
        expectSync(request.headers['authorization'], 'Bearer access-one');
        switch (path) {
          case '/api/app/member/auth/profile':
            return ok(member);
          case '/api/app/member/favorite/list':
            return ok({
              'items': [
                {
                  'id': 'd66d1dbf-51dc-4c68-886c-f7c48ce5b322',
                  'vodName': '收藏的一部影片'
                }
              ],
              'totalCount': 1
            });
          case '/api/app/member/history/list':
            return ok({
              'items': [
                {
                  'id': 'cf640d50-db7b-4ca9-92c0-33f0ccfd121c',
                  'vodName': '看过的一部影片',
                  'seek': 25,
                  'total': 50
                }
              ],
              'totalCount': 1
            });
          case '/api/app/feedback':
            expectSync(jsonDecode(request.body), {'content': '测试正常入口提交的一条反馈'});
            return ok(null);
          default:
            fail('Unexpected request $path');
        }
      }),
    )!;
    addTearDown(account.dispose);
    final service = CmsServiceClient.fromOrigin(
      origin,
      platform: 'ios',
      versionCode: () async => 71,
      createClient: () => MockClient((request) async {
        final path = request.url.path;
        paths.add(path);
        if (path.endsWith('/config/init')) {
          expectSync(request.url.queryParameters['includeAds'], 'false');
          return ok({
            'version': {'hasUpdate': false},
            'navs': []
          });
        }
        return ok([
          {'action': 'Page', 'code': 'history', 'url': '/user/history'}
        ]);
      }),
    )!;
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(390, 844);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    SharedPreferences.setMockInitialValues({
      'onboarding_done_version': 1,
      'official_channel_notice_version': 1,
    });
    final storage = await StorageService.init();
    storage.enableAccountLibrary(account, service, store, 'ios');
    addTearDown(storage.accountLibrary!.dispose);
    await tester.pumpWidget(MaterialApp(
      theme: ThemeData.dark(),
      home: AdaptiveShell(
          storage: storage,
          client: CmsClient(),
          account: account,
          services: service),
    ));
    await tester.pumpAndSettle();
    expect(find.text('内容暂未准备好'), findsOneWidget);
    expect(find.textContaining('导入配置'), findsNothing);
    await tester.tap(find.text('设置').last);
    await tester.pumpAndSettle();
    expect(find.text('服务与帮助'), findsOneWidget);
    expect(
        find.byKey(const ValueKey('settings-category-sources')), findsNothing);
    await tester.tap(find.text('服务与帮助'));
    await tester.pumpAndSettle();
    expect(find.text('观看历史'), findsOneWidget);
    await tester.tap(find.text('意见反馈'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '测试正常入口提交的一条反馈');
    await tester.tap(find.text('提交反馈'));
    await tester.pumpAndSettle();
    expect(find.text('反馈已提交'), findsOneWidget);
    expect(paths, contains('/api/app/nav/list'));

    final navigator =
        tester.state<NavigatorState>(find.byType(Navigator).first);
    navigator.pop();
    await tester.pumpAndSettle();
    navigator.pop();
    await tester.pumpAndSettle();
    await tester.tap(find.text('片库').last);
    await tester.pumpAndSettle();
    expect(find.text('收藏的一部影片'), findsOneWidget);
    expect(find.text('看过的一部影片'), findsOneWidget);
    expect(find.textContaining('50%'), findsOneWidget);
    await account.signOutLocally();
    await tester.pumpAndSettle();
    expect(find.text('收藏的一部影片'), findsNothing);
    expect(find.text('看过的一部影片'), findsNothing);
    expect(find.text('星汇账号'), findsOneWidget);
    expect(find.text('玩界账号'), findsNothing);
  }, variant: TargetPlatformVariant.only(TargetPlatform.iOS));
}
