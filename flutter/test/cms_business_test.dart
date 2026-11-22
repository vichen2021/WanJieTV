import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_account.dart';
import 'package:marco_movie/core/cms_library.dart';
import 'package:marco_movie/core/cms_service_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'cms_account_test.dart' show ok, tokens;

const _origin = 'https://cms.example.test';
const _movie = CmsVideo(id: 'opaque-42', title: '测试影片');
const _identity = {'sourceKey': 'official', 'itemId': 'opaque-42'};
const _recordId = 'ecfaba3d-fc22-4a4d-9106-a8bee92dbc03';
const _member = {
  'id': 'account-id',
  'memberName': 'account1',
  'nickName': '旧昵称'
};
const _otherMember = {'id': 'other-id', 'memberName': 'account2'};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('library preserves old records when official content reuses a site key',
      () async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final files = InMemoryStorageFileStore();
    final storage = await StorageService.init(fileStore: files);
    final credentials = InMemorySecureCredentialStore();
    const officialPath = '/api/app/tvbox/official/config';
    const officialConfig =
        '{"sites":[{"key":"official","name":"Official","type":1,"api":"https://player.example/api"}]}';
    const unrelatedConfig =
        '{"sites":[{"key":"official","name":"Other","type":1,"api":"https://other.example/api"}]}';
    final imported = await storage.saveConfig(unrelatedConfig,
        origin: 'https://other.example/config');
    final unrelated = imported.publicSupportedSites.single;
    await storage.toggleFavorite(unrelated, _movie);
    await storage.upsertWatchHistory(
      WatchHistoryEntry(
        site: unrelated.key,
        id: _movie.id,
        title: _movie.title,
        position: 23750,
        updated: 1767225600000,
      ),
      immediate: true,
      triggerSync: false,
    );
    await storage.removeSubscription(unrelated.subscriptionId);
    await storage.saveConfig(officialConfig, origin: '$_origin$officialPath');
    final savedFavorites = prefs.getString(StorageService.keyFavorites);
    final savedHistory = prefs.getString(StorageService.keyWatchHistory);
    expect(storage.getFavorites().single.id, _movie.id);
    expect(storage.getWatchHistory().single.id, _movie.id);

    final writes = <String>[];
    final account = CmsAccountSession.fromOrigin(
      _origin,
      deviceType: 'windows',
      storage: credentials,
      createClient: () => MockClient((request) async {
        switch (request.url.path) {
          case '/api/app/member/auth/login':
            final name = jsonDecode(request.body)['memberName'];
            if (name == _otherMember['memberName']) {
              return ok({...tokens('two'), 'member': _otherMember});
            }
            expect(name, _member['memberName']);
            return ok({...tokens('one'), 'member': _member});
          case '/api/app/member/auth/profile':
            return ok(request.headers['authorization'] == 'Bearer access-two'
                ? _otherMember
                : _member);
          case '/api/app/member/favorite/list':
          case '/api/app/member/history/list':
            return ok({'items': [], 'totalCount': 0});
          case '/api/app/member/favorite/toggle':
            writes.add(request.url.path);
            return ok({'isFavorited': true});
          case '/api/app/member/history/record':
            writes.add(request.url.path);
            return http.Response('', 204);
          default:
            fail('Unexpected member request ${request.url.path}');
        }
      }),
    )!;
    addTearDown(account.dispose);
    await account.authenticate(memberName: 'account1', password: 'password1');
    expect(account.profile?.id, _member['id']);
    final service = CmsServiceClient.fromOrigin(
      _origin,
      platform: 'windows',
      versionCode: () async => 71,
      createClient: () => MockClient((request) async {
        switch (request.url.path) {
          case '/api/app/config/init':
            return ok({
              'contentService': {'code': 'official', 'configPath': officialPath}
            });
          case officialPath:
            return http.Response(officialConfig, 200);
          case '/api/app/member/auth/device-register':
            return ok({...tokens('guest'), 'member': _member});
          default:
            fail('Unexpected service request ${request.url.path}');
        }
      }),
    )!;

    storage.enableAccountLibrary(account, service, credentials, 'windows');
    final library = storage.accountLibrary!;
    addTearDown(library.dispose);
    await library.start();
    expect(library.sourceFor(unrelated.sourceKey)?.sourceApi,
        'https://player.example/api');
    // Let the background requests to the in-memory fixtures complete.
    await Future<void>.delayed(Duration.zero);
    await account.signOutLocally();
    await account.authenticate(memberName: 'account2', password: 'password2');
    expect(account.profile?.id, _otherMember['id']);
    await Future<void>.delayed(Duration.zero);

    expect(writes, isEmpty);
    expect(prefs.getString(StorageService.keyFavorites), savedFavorites);
    expect(prefs.getString(StorageService.keyWatchHistory), savedHistory);
    expect(prefs.getString('wj_legacy_library_owner_v1'), isNull);
    expect(storage.getFavorites(), isEmpty);
    expect(storage.getWatchHistory(), isEmpty);

    final reopened = await StorageService.init(fileStore: files);
    expect(reopened.getFavorites().single.id, _movie.id);
    expect(reopened.getWatchHistory().single.position, 23750);
  });

  test(
      'profile mutations, all-device logout and feedback use the signed-in CMS session',
      () async {
    final store = InMemorySecureCredentialStore();
    final writes = <String>[];
    final account = CmsAccountSession.fromOrigin(
      _origin,
      deviceType: 'windows',
      storage: store,
      createClient: () => MockClient((request) async {
        expect(request.url.origin, _origin);
        expect(request.followRedirects, isFalse);
        final action = request.url.path;
        if (action.endsWith('/auth/login')) {
          return ok({...tokens('one'), 'member': _member});
        }
        expect(request.headers['authorization'], 'Bearer access-one');
        switch (action) {
          case '/api/app/member/auth/profile':
          case '/api/app/member/profile/profile' when request.method == 'GET':
            return ok(_member);
          case '/api/app/member/profile/profile':
            expect(request.method, 'PUT');
            expect(jsonDecode(request.body), {'nickName': '新昵称'});
          case '/api/app/member/profile/password':
            expect(request.method, 'PUT');
            expect(jsonDecode(request.body), {
              'oldPassword': 'password1',
              'newPassword': 'password2',
              'confirmPassword': 'password2'
            });
          case '/api/app/feedback':
            expect(request.method, 'POST');
            expect(jsonDecode(request.body), {'content': '这是一条足够长的测试反馈'});
          case '/api/app/member/auth/logout-all':
            expect(request.method, 'POST');
          default:
            fail('Unexpected route $action');
        }
        writes.add(action);
        return http.Response('', 204);
      }),
    )!;
    addTearDown(account.dispose);
    await account.authenticate(memberName: 'account1', password: 'password1');
    expect((await account.loadMemberProfile()).nickName, '旧昵称');
    await account.updateMemberProfile({'nickName': '新昵称'});
    await account.changePassword(
        oldPassword: 'password1',
        newPassword: 'password2',
        confirmPassword: 'password2');
    await CmsServiceClient.fromOrigin(_origin, platform: 'windows')!
        .sendFeedback(account, ' 这是一条足够长的测试反馈 ', '');
    await account.signOut(allDevices: true);
    expect(writes, [
      '/api/app/member/profile/profile',
      '/api/app/member/profile/password',
      '/api/app/feedback',
      '/api/app/member/auth/logout-all',
    ]);
    expect(account.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test(
      'initialization suppresses ads and validates official binding and navigation',
      () async {
    final requests = <String>[];
    final service = CmsServiceClient.fromOrigin(
      _origin,
      platform: 'windows',
      versionCode: () async => 71,
      createClient: () => MockClient((request) async {
        requests.add(request.url.path);
        expect(request.headers['authorization'], isNull);
        switch (request.url.path) {
          case '/api/app/config/init':
            expect(request.url.queryParameters, {
              'platform': 'windows',
              'versionCode': '71',
              'includeAds': 'false'
            });
            return ok({
              'contentService': {
                'code': 'official',
                'configPath': '/api/app/tvbox/official/config'
              },
              'navs': [
                {'action': 0, 'code': 'favorite', 'url': '/user/favorite'},
                {'action': 1, 'code': 'favorite', 'url': '/user/favorite'},
                {
                  'action': 0,
                  'code': 'history',
                  'url': 'https://untrusted.example'
                },
              ],
            });
          case '/api/app/nav/list':
            return ok([
              {'action': 'Page', 'code': 'history', 'url': '/user/history'}
            ]);
          case '/api/app/version/check':
            expect(request.url.queryParameters,
                {'platform': 'windows', 'versionCode': '71'});
            return ok({
              'hasUpdate': true,
              'isForce': true,
              'browserDownloadUrl': 'https://untrusted.example/version'
            });
          default:
            fail('Unexpected route');
        }
      }),
    )!;
    final startup = await service.initialize();
    expect(startup.content?.configUrl.toString(),
        '$_origin/api/app/tvbox/official/config');
    expect(startup.destinations, [CmsDestination.favorites]);
    expect(await service.navigation(), [CmsDestination.history]);
    final version = await service.checkVersion();
    expect(version.requiredUpdate, isTrue);
    expect(version.browserUrl, isNull);
    expect(requests, [
      '/api/app/config/init',
      '/api/app/nav/list',
      '/api/app/version/check'
    ]);
  });

  test(
      'official content gates writes and episode progress converts between milliseconds and seconds',
      () async {
    final store = InMemorySecureCredentialStore();
    final service = CmsServiceClient.fromOrigin(
      _origin,
      platform: 'windows',
      versionCode: () async => 71,
      createClient: () => MockClient((request) async {
        expect(request.headers['authorization'], isNull);
        if (request.url.path.endsWith('/init')) {
          return ok({
            'contentService': {
              'code': 'official',
              'configPath': '/api/app/tvbox/official/config'
            }
          });
        }
        if (request.url.path.endsWith('/device-register')) {
          expect(jsonDecode(request.body)['installationSecret'],
              matches(r'^[a-f0-9]{64}$'));
          return ok({...tokens('guest'), 'member': _member});
        }
        expect(request.url.path, '/api/app/tvbox/official/config');
        return http.Response(
            '{"sites":[{"key":"official","name":"官方","type":1,"api":"https://player.example/api"}]}',
            200,
            headers: {'content-type': 'application/json; charset=utf-8'});
      }),
    )!;
    final writes = <String>[];
    bool favorite = false;
    final account = CmsAccountSession.fromOrigin(
      _origin,
      deviceType: 'windows',
      storage: store,
      createClient: () => MockClient((request) async {
        switch (request.url.path) {
          case '/api/app/member/auth/login':
            return ok({...tokens('one'), 'member': _member});
          case '/api/app/member/auth/profile':
            return ok(_member);
          case '/api/app/member/favorite/check':
            expect(request.url.queryParameters, _identity);
            return ok(favorite);
          case '/api/app/member/favorite/toggle':
            expect(jsonDecode(request.body),
                {..._identity, 'vodName': _movie.title, 'isFavorited': true});
            favorite = true;
          case '/api/app/member/history/last':
            expect(request.url.queryParameters, _identity);
            return ok({
              'id': _recordId,
              ..._identity,
              'vodName': _movie.title,
              'source': '线路1',
              'fj': '第2集',
              'seek': 23.75,
              'total': 240
            });
          case '/api/app/member/favorite/list':
          case '/api/app/member/history/list':
            return ok({
              'items': [
                {'id': _recordId, ..._identity, 'vodName': _movie.title}
              ],
              'totalCount': 1
            });
          case '/api/app/member/history/record':
            final body = jsonDecode(request.body) as Map;
            expect(body['sourceKey'], _identity['sourceKey']);
            expect(body['itemId'], _identity['itemId']);
            expect(body['seek'], 23.75);
            expect(body['total'], 240);
            expect(body['playedAt'], '2026-01-01T00:00:00.000Z');
          case '/api/app/member/history' when request.method == 'DELETE':
            expect(jsonDecode(request.body), {
              'ids': [_recordId]
            });
          case '/api/app/member/history/clear':
            expect(request.method, 'DELETE');
          default:
            fail('Unexpected route');
        }
        writes.add(request.url.path);
        return request.url.path.endsWith('/favorite/toggle')
            ? ok({'isFavorited': true})
            : http.Response('', 204);
      }),
    )!;
    final library = CmsLibrary(
      account: account,
      service: service,
      secretStore: store,
      deviceType: 'windows',
    );
    addTearDown(() {
      library.dispose();
      account.dispose();
    });
    await library.start();
    final site = library.sourceFor('official')!;
    final duplicate =
        CmsSite(key: site.key, name: site.name, type: site.type, api: site.api);
    expect(library.supports(duplicate, _movie.id), isFalse);
    const invalid = WatchHistoryEntry(
        site: 'official',
        id: 'opaque-42',
        title: '测试影片',
        episode: '第2集',
        position: 23750,
        duration: 240000,
        updated: 1767225600000);
    await library.record(site, invalid, expectedOwner: null);
    expect(writes, isEmpty);

    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    await library.prepareDetail(site, _movie.id);
    expect(library.progressFor(site, _movie.id)?.position, 23750);
    expect(await library.toggle(site, _movie), isTrue);
    await library.record(site, invalid, expectedOwner: _member['id']);
    final history = await library.list(history: true);
    expect(history.total, 1);
    await library.removeHistory(history.items.single);
    await library.clearHistory();
    expect(writes, [
      '/api/app/member/favorite/toggle',
      '/api/app/member/history/record',
      '/api/app/member/history',
      '/api/app/member/history/clear',
    ]);
    await account.signOutLocally();
    expect(library.favorites, isEmpty);
    expect(library.history, isEmpty);
  });
}
