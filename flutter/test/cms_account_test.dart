import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_account.dart';
import 'package:marco_movie/core/secure_credential_store.dart';

const _origin = 'https://cms.example.test';
const _member = {
  'id': '4a892a72-12cc-4814-a8cf-48bec63c27d9',
  'memberName': 'account1',
  'nickName': '看片人',
  'groupName': '普通会员',
  'points': 3,
};

http.Response ok(Object? data) => http.Response(
      jsonEncode({'statusCode': 200, 'succeeded': true, 'data': data}),
      200,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );

Map<String, dynamic> tokens(String suffix) => {
      'accessToken': 'access-$suffix',
      'refreshToken': 'refresh-$suffix',
      'expiresIn': 900,
    };

CmsAccountSession session(
  SecureCredentialStore storage,
  Future<http.Response> Function(http.Request) handle, {
  String origin = _origin,
}) =>
    CmsAccountSession.fromOrigin(
      origin,
      deviceType: 'windows',
      storage: storage,
      createClient: () => MockClient((request) {
        expect(request.url.origin, origin);
        expect(request.url.path, startsWith('/api/app/member/auth/'));
        expect(request.url.hasQuery, isFalse);
        expect(request.followRedirects, isFalse);
        expect(request.headers['cookie'], isNull);
        return handle(request);
      }),
    )!;

void main() {
  test(
      'login reads profile and stores only refresh, identity and installation id',
      () async {
    final store = InMemorySecureCredentialStore();
    final calls = <String>[];
    final first = session(store, (request) async {
      final path = request.url.pathSegments.last;
      calls.add(path);
      if (path == 'login') {
        expect(request.method, 'POST');
        expect(request.headers['authorization'], isNull);
        final body = jsonDecode(request.body) as Map;
        expect(body['memberName'], 'account1');
        expect(body['password'], 'test_pwd');
        expect(body['deviceType'], 'windows');
        expect(body['deviceId'], matches(r'^[0-9a-f]{32}$'));
        return ok({...tokens('one'), 'member': _member});
      }
      expect(path, 'profile');
      expect(request.headers['authorization'], 'Bearer access-one');
      return ok(_member);
    });
    addTearDown(first.dispose);
    await first.restore();
    await first.authenticate(memberName: 'account1', password: 'test_pwd');
    expect(first.state, CmsAccountState.signedIn);
    expect(first.profile?.nickName, '看片人');
    expect(calls, ['login', 'profile']);
    final saved = store.rawData.values.join(' ');
    expect(saved, contains('refresh-one'));
    expect(saved, contains(_member['id'] as String));
    expect(saved, isNot(contains('access-one')));
    expect(saved, isNot(contains('test_pwd')));
    expect(saved, isNot(contains('看片人')));
  });

  test(
      'concurrent offline restore retries rotate only once and logout revokes the latest access',
      () async {
    final store = InMemorySecureCredentialStore();
    final first = session(
        store,
        (request) async => request.url.path.endsWith('/login')
            ? ok({...tokens('one'), 'member': _member})
            : ok(_member));
    await first.authenticate(memberName: 'account1', password: 'test_pwd');
    first.dispose();
    final pending = Completer<http.Response>();
    var attempts = 0;
    final restored = session(store, (request) async {
      switch (request.url.pathSegments.last) {
        case 'refresh':
          expect(request.headers['authorization'], 'Bearer refresh-one');
          attempts++;
          if (attempts == 1) throw http.ClientException('offline');
          return pending.future;
        case 'profile':
          expect(request.headers['authorization'], 'Bearer access-two');
          return ok(_member);
        case 'logout':
          expect(request.headers['authorization'], 'Bearer access-two');
          return http.Response('', 204);
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(restored.dispose);
    await restored.restore();
    expect(restored.state, CmsAccountState.retryRestore);
    expect(restored.profile, isNull);
    final futures = [restored.restore(), restored.restore()];
    pending.complete(ok(tokens('two')));
    await Future.wait(futures);
    expect(attempts, 2);
    expect(restored.profile?.id, _member['id']);
    expect(store.rawData.values.join(' '), contains('refresh-two'));
    await restored.signOut();
    expect(restored.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test(
      'expired ABP envelope removes secure session without showing old identity',
      () async {
    final store = InMemorySecureCredentialStore();
    final first = session(
        store,
        (request) async => request.url.path.endsWith('/login')
            ? ok({...tokens('one'), 'member': _member})
            : ok(_member));
    await first.authenticate(memberName: 'account1', password: 'test_pwd');
    first.dispose();
    final restored = session(
        store,
        (_) async => http.Response(
            '{"statusCode":403,"succeeded":false,"data":null}', 200));
    addTearDown(restored.dispose);
    await restored.restore();
    expect(restored.profile, isNull);
    expect(restored.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test(
      'register follows the username/password contract and supports local sign out offline',
      () async {
    final store = InMemorySecureCredentialStore();
    final account = session(store, (request) async {
      switch (request.url.pathSegments.last) {
        case 'register':
          final body = jsonDecode(request.body) as Map;
          expect(body['nickName'], '看片人');
          expect(body['phone'], isNull);
          return ok({...tokens('one'), 'member': _member});
        case 'profile':
          return ok(_member);
        case 'logout':
          throw http.ClientException('offline');
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(account.dispose);
    await account.authenticate(
        memberName: 'account1',
        password: 'test_pwd',
        nickName: '看片人',
        register: true);
    expect(account.state, CmsAccountState.signedIn);
    await account.signOut();
    expect(account.state, CmsAccountState.retrySignOut);
    expect(account.profile, isNull);
    await account.signOutLocally();
    expect(account.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test('a local sign-out request waits for a pending online attempt', () async {
    final store = InMemorySecureCredentialStore();
    final logout = Completer<http.Response>();
    final account = session(store, (request) async {
      switch (request.url.pathSegments.last) {
        case 'login':
          return ok({...tokens('one'), 'member': _member});
        case 'profile':
          return ok(_member);
        case 'logout':
          return logout.future;
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(account.dispose);
    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    final online = account.signOut();
    final local = account.signOutLocally();
    logout.complete(http.Response('', 503));
    await Future.wait([online, local]);
    expect(account.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test('failed secure removal remains retryable and supports online revocation',
      () async {
    final store = _DeleteFailingStore();
    final account = session(store, (request) async {
      switch (request.url.pathSegments.last) {
        case 'login':
          return ok({...tokens('one'), 'member': _member});
        case 'profile':
          return ok(_member);
        case 'logout':
          expect(request.headers['authorization'], 'Bearer access-one');
          store.rejectRemoval = false;
          return ok(null);
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(account.dispose);
    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    await account.signOutLocally();
    expect(account.state, CmsAccountState.retrySignOut);
    expect(account.profile, isNull);
    expect(store.rawData, hasLength(2));
    await account.signOut();
    expect(account.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test('server-rejected access refreshes before retrying sign-out', () async {
    final store = InMemorySecureCredentialStore();
    final sent = <String?>[];
    final account = session(store, (request) async {
      switch (request.url.pathSegments.last) {
        case 'login':
          return ok({...tokens('one'), 'member': _member});
        case 'profile':
          return ok(_member);
        case 'refresh':
          sent.add(request.headers['authorization']);
          return ok(tokens('two'));
        case 'logout':
          final bearer = request.headers['authorization'];
          sent.add(bearer);
          return bearer == 'Bearer access-one'
              ? http.Response('', 401)
              : http.Response('', 204);
        default:
          fail('Unexpected request');
      }
    });
    addTearDown(account.dispose);
    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    await account.signOut();
    expect(
        sent, ['Bearer access-one', 'Bearer refresh-one', 'Bearer access-two']);
    expect(account.state, CmsAccountState.signedOut);
    expect(store.rawData, hasLength(1));
  });

  test('does not treat a redirect or a failed HTTP 200 login as success',
      () async {
    final store = InMemorySecureCredentialStore();
    var attempts = 0;
    final account = session(
        store,
        (_) async => attempts++ == 0
            ? http.Response('', 307,
                headers: {'location': 'https://external.example'})
            : http.Response(
                '{"statusCode":400,"succeeded":false,"data":null}', 200));
    addTearDown(account.dispose);
    for (var i = 0; i < 2; i++) {
      await account.authenticate(memberName: 'account1', password: 'test_pwd');
      expect(account.state, CmsAccountState.signedOut);
      expect(account.profile, isNull);
      expect(account.message, isNotNull);
    }
    expect(store.rawData, hasLength(1));
  });

  test('secure saved account is isolated by CMS origin', () async {
    final store = InMemorySecureCredentialStore();
    final first = session(
        store,
        (request) async => request.url.path.endsWith('/login')
            ? ok({...tokens('one'), 'member': _member})
            : ok(_member));
    addTearDown(first.dispose);
    await first.authenticate(memberName: 'account1', password: 'test_pwd');
    expect(first.state, CmsAccountState.signedIn);
    final anotherOrigin = session(
      store,
      (_) async => fail('Session was sent to a different origin'),
      origin: 'https://another.example.test',
    );
    addTearDown(anotherOrigin.dispose);
    await anotherOrigin.restore();
    expect(anotherOrigin.state, CmsAccountState.signedOut);
    expect(anotherOrigin.profile, isNull);
  });

  test('storage unavailable uses an in-memory session for the current process',
      () async {
    final account = session(
        _UnavailableSecureStore(),
        (request) async => request.url.path.endsWith('/login')
            ? ok({...tokens('one'), 'member': _member})
            : ok(_member));
    addTearDown(account.dispose);
    await account.restore();
    expect(account.state, CmsAccountState.signedOut);
    await account.authenticate(memberName: 'account1', password: 'test_pwd');
    expect(account.state, CmsAccountState.signedIn);
    expect(account.message, '本次登录仅在应用打开期间有效');
    await account.signOutLocally();
    expect(account.state, CmsAccountState.signedOut);
  });
}

class _UnavailableSecureStore implements SecureCredentialStore {
  @override
  Future<String?> read(String key) async => throw Exception('Unavailable');

  @override
  Future<void> write(String key, String value) async =>
      throw Exception('Unavailable');

  @override
  Future<void> delete(String key) async => throw Exception('Unavailable');
}

class _DeleteFailingStore extends InMemorySecureCredentialStore {
  bool rejectRemoval = true;

  @override
  Future<void> delete(String key) async {
    if (rejectRemoval) throw Exception('Unavailable');
    await super.delete(key);
  }
}
