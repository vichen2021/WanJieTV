// From Cms.App/flutter with the loopback CMS (port 19443) and media fixture
// (port 18765) running:
// flutter test integration_test/windows_cms_acceptance_test.dart -d windows --dart-define=WJ_E2E_CA=<absolute fixture PEM path>
// The CMS must expose both Sintel titles, the Sintel 测试 live channel, the
// 欢迎使用 announcement, and the optional Windows release 99.0.0-e2e.
// The real Windows runner builds and paints AdaptiveShell. This test supplies
// isolated storage and business clients in place of main() startup wiring.
import 'dart:async';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:integration_test/integration_test.dart';
import 'package:marco_movie/core/app_notice_service.dart';
import 'package:marco_movie/core/cms_account.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_service_client.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/main.dart' show AppScrollBehavior;
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/apple_theme.dart';
import 'package:marco_movie/ui/detail_screen.dart';
import 'package:marco_movie/ui/player_screen.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:media_kit/media_kit.dart';
import 'package:media_kit_video/media_kit_video.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:window_manager/window_manager.dart';

const _origin = 'https://localhost:19443';
const _ca = String.fromEnvironment('WJ_E2E_CA');
const _screenshot = String.fromEnvironment('WJ_E2E_SCREENSHOT');
const _movie = '玩界 TVBox 联调 · Sintel';
const _otherMovie = 'Sintel 联调备用影片';

class _LibraryMutationClient extends http.BaseClient {
  final http.Client _client = http.Client();
  final bool block;

  _LibraryMutationClient(this.block);

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    if (block &&
        request.method == 'DELETE' &&
        request.url.path.startsWith('/api/app/member/history')) {
      throw const SocketException('Fixture history mutation unavailable');
    }
    return _client.send(request);
  }

  @override
  void close() => _client.close();
}

void main() {
  if (!Platform.isWindows || _ca.isEmpty) {
    test('Windows fixture opt-in', () {},
        skip: 'Requires Windows and WJ_E2E_CA');
    return;
  }
  final binding = IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  binding.framePolicy = LiveTestWidgetsFlutterBindingFramePolicy.fullyLive;

  testWidgets('Windows real CMS and media acceptance', (tester) async {
    SecurityContext.defaultContext.setTrustedCertificates(_ca);
    MediaKit.ensureInitialized();
    await windowManager.ensureInitialized();
    await windowManager.setSize(const Size(1280, 800));
    await windowManager.setTitleBarStyle(TitleBarStyle.hidden,
        windowButtonVisibility: false);
    SharedPreferences.setMockInitialValues({
      'onboarding_done_version': 1,
      'official_channel_notice_version': 1,
    });
    final directory = await Directory.systemTemp.createTemp('wj_windows_e2e_');
    final secure = InMemorySecureCredentialStore();
    final storage = await StorageService.init(
        dataDirectory: directory, secureStore: secure);
    final media = CmsClient();
    var blockHistoryMutation = false;
    final account = CmsAccountSession.fromOrigin(_origin,
        deviceType: 'windows',
        storage: secure,
        createClient: () => _LibraryMutationClient(blockHistoryMutation))!;
    final services = CmsServiceClient.fromOrigin(_origin,
        platform: 'windows', versionCode: () async => 83)!;
    final notices = AppNoticeService.fromOrigin(_origin)!;
    storage.enableAccountLibrary(account, services, secure, 'windows');
    final screenshotKey = GlobalKey();

    var assertionCount = 0;
    void check(Object? actual, Object? matcher, {String? reason}) {
      expect(actual, matcher, reason: reason);
      assertionCount++;
    }

    Future<void> waitFor(FutureOr<bool> Function() predicate, String label,
        [Duration timeout = const Duration(seconds: 20)]) async {
      final clock = Stopwatch()..start();
      var satisfied = await predicate();
      while (!satisfied && clock.elapsed < timeout) {
        await tester.pump(const Duration(milliseconds: 80));
        await Future<void>.delayed(const Duration(milliseconds: 80));
        satisfied = await predicate();
      }
      if (!satisfied) {
        final labels = tester
            .widgetList<Text>(find.byType(Text))
            .map((text) => text.data)
            .whereType<String>()
            .toSet();
        debugPrint('Visible text at "$label": ${labels.join(' | ')}');
      }
      check(satisfied, isTrue, reason: label);
    }

    Future<void> show(Finder finder, String label) =>
        waitFor(() => finder.evaluate().isNotEmpty, label);

    Future<void> tap(Finder finder, String label) async {
      await show(finder, label);
      await tester.ensureVisible(finder.first);
      await tester.pump(const Duration(milliseconds: 120));
      await tester.tap(finder.first);
      await tester.pump(const Duration(milliseconds: 250));
    }

    Future<void> visible(String label) => show(find.text(label), label);
    Future<void> action(String label) => tap(find.text(label), label);
    Future<void> input(String key, String value) async {
      final field = find.byKey(ValueKey(key));
      await show(field, key);
      await tester.ensureVisible(field);
      await tester.enterText(field, value);
      await tester.pump();
    }

    Future<void> report(String label) async {
      debugPrint('WJ-WINDOWS-OK $label');
      await tester.pump();
    }

    Future<void> back() => action('返回');

    Future<void> settings() => tap(find.byTooltip('设置'), 'Windows 设置');

    Future<void> openAccount() async {
      await settings();
      await action('玩界账号');
    }

    Future<void> register(String name, String nickname) async {
      await action('注册账号');
      await input('wj-member-name', name);
      await input('wj-nickname', nickname);
      await input('wj-password', 'WindowsE2e_1');
      await action('注册');
      await visible(nickname);
    }

    Future<void> logout({bool all = false}) async {
      await action(all ? '退出所有设备' : '退出登录');
      await action('退出');
      await show(find.byKey(const ValueKey('wj-password')), '退出后登录表单');
    }

    Future<void> openSearchResult(String query, String id) async {
      await tap(find.byTooltip('搜索影片 · Ctrl+K'), 'Windows 搜索入口');
      await input('windows-search-input', query);
      await tap(find.widgetWithText(WinButton, '搜索'), 'Windows 搜索按钮');
      final result = find.byWidgetPredicate((widget) {
        final key = widget.key;
        return widget is InkWell &&
            key is ValueKey<String> &&
            key.value.startsWith('windows-search-') &&
            key.value.endsWith('-$id');
      });
      await tap(result, 'CMS 搜索结果 $id');
      await show(find.byType(DetailScreen), '点击搜索结果打开详情');
    }

    Player? nativePlayer() {
      final videos = find.byType(Video).evaluate();
      if (videos.isEmpty) return null;
      return (videos.first.widget as Video).controller.player;
    }

    bool decoded({String? queryParameter, String? value}) {
      final state = nativePlayer()?.state;
      if (state == null ||
          !state.playing ||
          (state.width ?? 0) <= 0 ||
          state.position.inMilliseconds <= 500) {
        return false;
      }
      if (queryParameter == null) return true;
      final playlist = state.playlist;
      return playlist.medias.isNotEmpty &&
          Uri.parse(playlist.medias[playlist.index].uri)
                  .queryParameters[queryParameter] ==
              value;
    }

    Future<void> escapePlayer(String label) async {
      await tester.sendKeyEvent(LogicalKeyboardKey.escape);
      await waitFor(() => find.byType(PlayerScreen).evaluate().isEmpty, label);
    }

    final tag = DateTime.now().millisecondsSinceEpoch.toRadixString(36);
    final nameA = 'wjwa$tag';
    final nameB = 'wjwb$tag';
    const nicknameA = '桌面验收 A';
    const nicknameB = '桌面验收 B';
    const changedNickname = '桌面验收 A 已编辑';

    try {
      await tester.pumpWidget(RepaintBoundary(
          key: screenshotKey,
          child: MaterialApp(
            debugShowCheckedModeBanner: false,
            scrollBehavior: const AppScrollBehavior(),
            theme: ThemeData.dark(useMaterial3: true).copyWith(
              scaffoldBackgroundColor: AppleColors.background,
              textTheme: ThemeData.dark()
                  .textTheme
                  .apply(fontFamily: 'Microsoft YaHei UI'),
            ),
            builder: (context, child) =>
                WindowsAppearanceHost(directory: directory, child: child!),
            home: AdaptiveShell(
                storage: storage,
                client: media,
                account: account,
                services: services,
                notices: notices),
          )));

      await visible(_movie);
      if (_screenshot.isNotEmpty) {
        await tester.pump();
        final boundary = screenshotKey.currentContext!.findRenderObject()!
            as RenderRepaintBoundary;
        final image = await boundary.toImage();
        try {
          final bytes =
              (await image.toByteData(format: ui.ImageByteFormat.png))!;
          await File(_screenshot).writeAsBytes(bytes.buffer.asUint8List());
        } finally {
          image.dispose();
        }
      }
      check(find.textContaining('导入配置'), findsNothing);
      await action('我的');
      await visible('玩界账号');
      check(find.text('暂无收藏'), findsNothing);
      await settings();
      check(find.text('内容来源'), findsNothing);
      check(find.text('同步与备份'), findsNothing);
      await report('游客、官方首页和本机片库隐藏');

      await action('直播');
      await visible('本地直播联调');
      await action('Sintel 测试');
      await waitFor(decoded, '直播流实际解码', const Duration(seconds: 35));
      await action('发现');
      await waitFor(
          () => find.byType(PlayerScreen).evaluate().isEmpty, '离开直播页释放内嵌播放器');
      check(storage.getWatchHistory(), isEmpty);
      await report('游客直播、实机解码和无观看记录');

      await action('发现');
      await visible('全部');
      await openSearchResult('Sintel 联调备用影片', 'wj-sintel-alt');
      await visible(_otherMovie);
      await visible('立即播放');
      await action('收藏');
      await show(find.byKey(const ValueKey('wj-password')), '游客收藏进入登录');
      check(storage.getWatchHistory(), isEmpty);
      await register(nameA, nicknameA);
      await back();
      await back();
      await report('影片浏览搜索、游客收藏登录门槛和 A 注册');

      await openAccount();
      await action('编辑资料');
      await input('wj-edit-nickname', changedNickname);
      await input('wj-edit-email', 'windows-e2e@example.test');
      await action('保存');
      await visible(changedNickname);
      await visible('windows-e2e@example.test');
      await action('修改密码');
      await input('wj-old-password', 'WindowsE2e_1');
      await input('wj-new-password', 'WindowsE2e_2');
      await input('wj-confirm-password', 'WindowsE2e_2');
      await action('保存');
      await visible('密码已修改');
      await back();
      await report('会员资料读写与修改密码');

      await action('公告');
      await visible('欢迎使用');
      await action('欢迎使用');
      await visible('公告详情');
      await back();
      await back();
      await action('服务与帮助');
      await action('检查更新');
      await visible('发现新版本');
      await show(find.textContaining('99.0.0-e2e'), '更新版本 99.0.0-e2e');
      await visible('观看历史');
      await action('意见反馈');
      final feedback = find.byType(TextField).first;
      await show(feedback, '反馈输入框');
      await tester.enterText(feedback, 'Windows 本地业务验收的合成反馈');
      await action('提交反馈');
      await visible('反馈已提交');
      await back();
      await back();
      await report('公告详情、CMS 导航、版本检查和真实反馈提交');

      await openSearchResult('Sintel', 'wj-sintel');
      await visible(_movie);
      await visible('立即播放');
      await action('收藏');
      await visible('已收藏');
      await action('立即播放');
      await show(find.byType(PlayerScreen), 'Windows 播放器入口');
      await waitFor(decoded, '实际解码画面尺寸和播放时钟推进', const Duration(seconds: 35));
      final player = nativePlayer()!;
      await tester.sendKeyEvent(LogicalKeyboardKey.f11);
      await waitFor(windowManager.isFullScreen, 'Windows F11 原生全屏');
      await tester.sendKeyEvent(LogicalKeyboardKey.escape);
      await waitFor(() async => !await windowManager.isFullScreen(),
          'Windows Esc 退出原生全屏');
      check(find.byType(PlayerScreen), findsOneWidget);
      await tester.sendKeyEvent(LogicalKeyboardKey.space);
      await waitFor(() => !player.state.playing, 'Windows 空格暂停');
      final positionBefore = player.state.position;
      await tester.sendKeyEvent(LogicalKeyboardKey.arrowRight);
      await waitFor(
          () =>
              player.state.position >
              positionBefore + const Duration(seconds: 5),
          'Windows 方向键快进');
      await tester.sendKeyEvent(LogicalKeyboardKey.space);
      await waitFor(() => player.state.playing, 'Windows 空格继续');
      await escapePlayer('退出播放提交进度');
      await visible('继续观看');
      await action('继续观看');
      await show(find.byType(PlayerScreen), '续播窗口');
      final resumed = tester.widget<PlayerScreen>(find.byType(PlayerScreen));
      check(resumed.initialPositionMs, greaterThan(0));
      await waitFor(
          () =>
              (nativePlayer()?.state.position.inMilliseconds ?? 0) >=
              resumed.initialPositionMs - 1000,
          '解码续播跳转到已保存进度');
      await tester.sendKeyEvent(LogicalKeyboardKey.keyN);
      await waitFor(() => decoded(queryParameter: 'episode', value: '2'),
          'Windows N 切到第 2 集并解码');
      await escapePlayer('关闭续播');
      await back();
      await report('收藏、解码、全屏、暂停、快进、观看保存、续播和切集');

      await action('我的');
      await visible(_movie);
      await action('观看历史');
      await visible(_movie);
      await openAccount();
      await logout(all: true);
      await register(nameB, nicknameB);
      await back();
      await action('我的');
      await visible('暂无观看记录');
      check(find.text(_movie), findsNothing);
      await action('收藏');
      await visible('暂无收藏');
      await openAccount();
      await logout();
      await input('wj-member-name', nameA);
      await input('wj-password', 'WindowsE2e_Wrong');
      await action('登录');
      await visible('登录失败，请检查用户名和密码');
      await input('wj-password', 'WindowsE2e_2');
      await action('登录');
      await visible(changedNickname);
      await back();
      await action('我的');
      await visible(_movie);
      await report('两种退出、错误密码、改密后登录和 A/B 数据隔离');

      await openSearchResult(_otherMovie, 'wj-sintel-alt');
      await action('收藏');
      await visible('已收藏');
      await action('立即播放');
      await waitFor(decoded, '备用影片实际解码');
      await tester.sendKeyEvent(LogicalKeyboardKey.arrowRight);
      await waitFor(() => (nativePlayer()?.state.position.inSeconds ?? 0) > 5,
          '备用影片实际产生进度');
      await escapePlayer('备用影片提交进度');
      await back();

      await action('我的');
      await action('收藏');
      await visible(_movie);
      await visible(_otherMovie);
      final removeFavorite = find.byTooltip('取消收藏 $_otherMovie');
      await tap(removeFavorite, '从 Windows 收藏列表取消备用影片收藏');
      await waitFor(() => removeFavorite.evaluate().isEmpty, '取消收藏已刷新列表');
      await visible(_movie);

      await action('观看历史');
      await visible(_movie);
      await visible(_otherMovie);
      final removeHistory = find.byTooltip('删除观看记录 $_otherMovie');
      await tap(removeHistory, '删除备用影片历史');
      await visible('删除这条观看历史？');
      await action('取消');
      await visible(_otherMovie);

      blockHistoryMutation = true;
      await tap(removeHistory, '断开历史写入后请求删除');
      await action('删除');
      await visible('操作失败，请重试');
      await visible(_movie);
      await visible(_otherMovie);
      blockHistoryMutation = false;
      await report('历史删除提交失败时明确提示并保留两条历史');

      await tap(removeHistory, '恢复网络后重试删除备用影片历史');
      await action('删除');
      await waitFor(() => removeHistory.evaluate().isEmpty, '备用影片历史已删除');
      await visible(_movie);
      await action('收藏');
      await visible(_movie);
      check(find.text(_otherMovie), findsNothing);
      await action('观看历史');
      await visible(_movie);
      check(find.text(_otherMovie), findsNothing);
      await report('取消收藏与删除一条历史经重新加载保持生效，保留相邻影片');

      await action('清空');
      await visible('清空观看历史？');
      await action('取消');
      await visible(_movie);
      await action('清空');
      await visible('清空观看历史？');
      await tap(
          find.descendant(
              of: find.byType(AlertDialog), matching: find.text('清空')),
          '确认清空观看历史');
      await visible('暂无观看记录');
      await openAccount();
      await logout();
      await input('wj-member-name', nameA);
      await input('wj-password', 'WindowsE2e_2');
      await action('登录');
      await visible(changedNickname);
      await back();
      await action('我的');
      await action('观看历史');
      await visible('暂无观看记录');
      await action('收藏');
      await visible(_movie);
      check(find.text(_otherMovie), findsNothing);
      await report('确认清空历史并重新登录验证服务端空历史及独立收藏');

      await openAccount();
      final restoredSession = CmsAccountSession.fromOrigin(_origin,
          deviceType: 'windows', storage: secure)!;
      try {
        await restoredSession.restore();
        check(restoredSession.state, CmsAccountState.signedIn);
        check(restoredSession.profile?.nickName, changedNickname);
      } finally {
        restoredSession.dispose();
      }
      await report('重建 Windows 客户端会话后通过已保存凭据恢复登录');

      final secondDevice = CmsAccountSession.fromOrigin(_origin,
          deviceType: 'windows', storage: InMemorySecureCredentialStore())!;
      try {
        await secondDevice.authenticate(
            memberName: nameA, password: 'WindowsE2e_2');
        check(secondDevice.state, CmsAccountState.signedIn);
        await secondDevice.signOut(allDevices: true);
        check(secondDevice.state, CmsAccountState.signedOut);
      } finally {
        secondDevice.dispose();
      }
      await action('编辑资料');
      await visible('登录已失效，请重新登录');
      await show(find.byKey(const ValueKey('wj-password')), '失效后恢复登录表单');
      check(storage.getWatchHistory(), isEmpty);
      check(storage.getFavorites(), isEmpty);
      await report('服务端撤销会话后清空 Windows 账号片库并提示重新登录');
      debugPrint('WJ-WINDOWS-ASSERTIONS $assertionCount');
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
      storage.accountLibrary?.dispose();
      account.dispose();
    }
  }, timeout: const Timeout(Duration(minutes: 6)));
}
