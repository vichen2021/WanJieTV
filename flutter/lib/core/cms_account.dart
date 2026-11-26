// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'cms_account_client.dart';
import 'cms_origin.dart';
import 'cms_transport.dart';
import 'secure_credential_store.dart';

enum CmsAccountState {
  initial,
  working,
  signedOut,
  signedIn,
  retryRestore,
  retrySignOut,
}

class CmsAccountProfile {
  final String id;
  final String memberName;
  final String nickName;
  final String groupName;
  final String email;
  final String portrait;
  final String phone;
  final int? points;

  CmsAccountProfile._(Map<String, dynamic> json)
      : id = _requiredText(json['id']),
        memberName = _requiredText(json['memberName']),
        nickName = _text(json['nickName']),
        groupName = _text(json['groupName']),
        email = _text(json['email']),
        portrait = _text(json['portrait']),
        phone = _text(json['phone']),
        points = json['points'] is int ? json['points'] as int : null;
}

class _Tokens {
  final String access;
  final String refresh;
  final DateTime expiresAt;

  _Tokens(Map<String, dynamic> json)
      : access = _bearer(json['accessToken']),
        refresh = _bearer(json['refreshToken']),
        expiresAt = DateTime.now().add(Duration(seconds: _expiresIn(json)));

  bool get available =>
      DateTime.now().add(const Duration(seconds: 3)).isBefore(expiresAt);

  static int _expiresIn(Map<String, dynamic> json) {
    final value = json['expiresIn'];
    if (value is int && value > 0 && value <= 86400) return value;
    throw const FormatException('Invalid CMS account expiration');
  }
}

class _SavedSession {
  final String memberId;
  final String refreshToken;

  const _SavedSession(this.memberId, this.refreshToken);

  factory _SavedSession.decode(String value) {
    final json = jsonDecode(value);
    if (json is! Map<String, dynamic>) {
      throw const FormatException('Invalid saved CMS session');
    }
    return _SavedSession(
      _requiredText(json['memberId']),
      _bearer(json['refreshToken']),
    );
  }

  String encode() => jsonEncode({
        'memberId': memberId,
        'refreshToken': refreshToken,
      });
}

String _text(Object? value) => value is String ? value.trim() : '';

String _requiredText(Object? value) {
  final text = _text(value);
  if (text.isNotEmpty) return text;
  throw const FormatException('Invalid CMS account field');
}

String _bearer(Object? value) {
  if (value is String &&
      value.length <= 4096 &&
      RegExp(r'^[A-Za-z0-9_.~+/=-]+$').hasMatch(value)) {
    return value;
  }
  throw const FormatException('Invalid CMS account token');
}

class _SessionExpired implements Exception {
  const _SessionExpired();
}

class CmsAccountRequired implements Exception {
  const CmsAccountRequired();
}

class CmsAccountSession extends ChangeNotifier {
  static const _installationKey = 'wj_account_installation_v1';

  final CmsAccountClient _client;
  final String _deviceType;
  final SecureCredentialStore _storage;
  late final String _sessionKey =
      'wj_account_session_v1_${sha256.convert(utf8.encode(_client.origin.origin))}';

  Future<void>? _operation;
  Timer? _expiration;
  _SavedSession? _saved;
  _Tokens? _tokens;
  String? _installationId;
  bool _sessionOnly = false;
  bool _recordMayExist = false;
  bool _disposed = false;
  bool _signOutAllRequested = false;

  CmsAccountState _state = CmsAccountState.initial;
  CmsAccountProfile? _profile;
  String? _message;

  CmsAccountState get state => _state;
  String? get message => _message;
  CmsAccountProfile? get profile => _profile;

  Future<Object?> request(
    String method,
    String path, {
    Map<String, String>? queryParameters,
    Object? body,
    bool noContent = false,
    int responseLimit = 64 * 1024,
  }) =>
      _signedIn((token) => _client.transport.request(
            method,
            path,
            queryParameters: queryParameters,
            body: body,
            bearer: token,
            noContent: noContent,
            responseLimit: responseLimit,
          ));

  Future<CmsAccountProfile> loadMemberProfile() => _signedIn((token) async {
        final profile = CmsAccountProfile._(await _client.memberProfile(token));
        if (profile.id != _saved?.memberId) throw const _SessionExpired();
        _profile = profile;
        return profile;
      });

  Future<void> updateMemberProfile(Map<String, String> changes) async {
    await _signedIn((token) => _client.updateProfile(token, changes));
    try {
      await loadMemberProfile();
    } on Exception {
      // The PUT completed. A later read can reconcile the refreshed fields.
    }
  }

  Future<void> changePassword({
    required String oldPassword,
    required String newPassword,
    required String confirmPassword,
  }) =>
      _signedIn((token) => _client.changePassword(
            token,
            oldPassword: oldPassword,
            newPassword: newPassword,
            confirmPassword: confirmPassword,
          ));

  Future<T> _signedIn<T>(Future<T> Function(String) call) async {
    final id = _profile?.id;
    if (_state != CmsAccountState.signedIn || id == null) {
      throw const CmsAccountRequired();
    }
    late T result;
    await _afterCurrent(() async {
      if (_state != CmsAccountState.signedIn || _profile?.id != id) {
        throw const CmsAccountRequired();
      }
      try {
        var token = _tokens;
        if (token == null || !token.available) token = await _refresh();
        try {
          result = await call(token.access);
        } on CmsRequestException catch (error) {
          if (!error.isAuthorizationFailure) rethrow;
          final renewed = await _refresh();
          try {
            result = await call(renewed.access);
          } on CmsRequestException catch (secondError) {
            if (secondError.isAuthorizationFailure)
              throw const _SessionExpired();
            rethrow;
          }
        }
        if (!_disposed) notifyListeners();
      } on _SessionExpired {
        await _forget(message: '登录已失效，请重新登录');
        throw const CmsAccountRequired();
      }
    });
    if (_disposed || _profile?.id != id) throw const CmsAccountRequired();
    return result;
  }

  CmsAccountSession._(this._client, this._deviceType, this._storage);

  static CmsAccountSession? fromOrigin(
    String value, {
    required String deviceType,
    required SecureCredentialStore storage,
    http.Client Function()? createClient,
  }) {
    final origin = parseCmsOrigin(value);
    if (origin == null) return null;
    return CmsAccountSession._(
      CmsAccountClient(origin, createClient: createClient),
      deviceType,
      storage,
    );
  }

  Future<void> restore() {
    if (_state == CmsAccountState.signedIn && _tokens?.available == true) {
      return Future.value();
    }
    if (_state == CmsAccountState.retrySignOut) return Future.value();
    return _serialize(() async {
      _update(CmsAccountState.working);
      try {
        _saved ??= await _readSaved();
        if (_saved == null) {
          _update(CmsAccountState.signedOut);
          return;
        }
        await _loadProfile();
      } on _SessionExpired {
        await _forget(message: '登录已失效，请重新登录');
      } on Exception {
        _update(CmsAccountState.retryRestore, message: '暂时无法读取账号');
      }
    });
  }

  Future<void> authenticate({
    required String memberName,
    required String password,
    String? nickName,
    bool register = false,
  }) =>
      _serialize(() async {
        if (_saved != null) return;
        _update(CmsAccountState.working);
        try {
          final auth = await _client.authenticate(
            register: register,
            memberName: memberName,
            password: password,
            nickName: nickName,
            deviceId: await _deviceId(),
            deviceType: _deviceType,
          );
          final member = auth['member'];
          if (member is! Map<String, dynamic>) {
            throw const FormatException('Invalid CMS login member');
          }
          final identity = _requiredText(member['id']);
          await _adopt(_Tokens(auth), identity);
          await _loadProfile();
        } on _SessionExpired {
          await _forget(message: '登录已失效，请重新登录');
        } on CmsAccountRequestException catch (error) {
          if (_saved != null) {
            _update(CmsAccountState.retryRestore, message: '暂时无法读取账号');
          } else {
            _update(
              CmsAccountState.signedOut,
              message: error.status == 429
                  ? '操作过于频繁，请稍后重试'
                  : error.isAuthRejected
                      ? register
                          ? '注册失败，请检查资料或更换用户名'
                          : '登录失败，请检查用户名和密码'
                      : '暂时无法连接账号服务，请重试',
            );
          }
        } on Exception {
          _update(
            _saved == null
                ? CmsAccountState.signedOut
                : CmsAccountState.retryRestore,
            message: '暂时无法连接账号服务，请重试',
          );
        }
      });

  Future<void> signOut({bool? allDevices}) => _afterCurrent(() async {
        if (allDevices != null) _signOutAllRequested = allDevices;
        _expiration?.cancel();
        _update(CmsAccountState.working);
        try {
          if (_saved != null) {
            var tokens = _tokens;
            if (tokens == null || !tokens.available) {
              tokens = await _refresh(persist: false);
            }
            try {
              await _client.logout(tokens.access,
                  allDevices: _signOutAllRequested);
            } on CmsAccountRequestException catch (error) {
              if (!error.isAccessRejected) rethrow;
              final renewed = await _refresh(persist: false);
              await _client.logout(renewed.access,
                  allDevices: _signOutAllRequested);
            }
          }
        } on _SessionExpired {
          // An invalid refresh token has no session on the server to revoke.
        } on Exception {
          _update(CmsAccountState.retrySignOut, message: '暂时无法退出账号');
          return;
        }
        _clearTokens();
        await _forget();
      });

  Future<void> signOutLocally() =>
      _afterCurrent(() => _forget(message: '已从此设备退出'));

  Future<void> _afterCurrent(Future<void> Function() action) => _serialize(
        action,
        queue: true,
      );

  Future<void> _serialize(
    Future<void> Function() action, {
    bool queue = false,
  }) {
    if (_disposed) return Future.value();
    final previous = _operation;
    if (previous != null && !queue) return previous;
    late final Future<void> future;
    future = Future<void>.microtask(() async {
      // A queued sign-out still has to run if the previous operation failed.
      try {
        await previous;
      } on Exception {
        // The previous caller owns its error.
      }
      if (!_disposed) await action();
    }).whenComplete(() {
      if (identical(_operation, future)) _operation = null;
    });
    _operation = future;
    return future;
  }

  Future<void> _loadProfile() async {
    var tokens = _tokens;
    if (tokens == null || !tokens.available) tokens = await _refresh();
    Map<String, dynamic> data;
    try {
      data = await _client.profile(tokens.access);
    } on CmsAccountRequestException catch (error) {
      if (!error.isAccessRejected) rethrow;
      tokens = await _refresh();
      try {
        data = await _client.profile(tokens.access);
      } on CmsAccountRequestException catch (secondError) {
        if (secondError.isAccessRejected) throw const _SessionExpired();
        rethrow;
      }
    }
    final profile = CmsAccountProfile._(data);
    if (profile.id != _saved!.memberId) throw const _SessionExpired();
    if (_disposed) return;
    _profile = profile;
    _scheduleExpiration(tokens);
    _update(CmsAccountState.signedIn);
  }

  Future<_Tokens> _refresh({bool persist = true}) async {
    final current = _saved!;
    try {
      final tokens = _Tokens(await _client.refresh(current.refreshToken));
      if (persist) {
        await _adopt(tokens, current.memberId);
        _scheduleExpiration(tokens);
      } else {
        _tokens = tokens;
        _saved = _SavedSession(current.memberId, tokens.refresh);
      }
      return tokens;
    } on CmsAccountRequestException catch (error) {
      if (error.isAccessRejected) throw const _SessionExpired();
      rethrow;
    }
  }

  Future<_SavedSession?> _readSaved() async {
    try {
      final value = await _storage.read(_sessionKey);
      _recordMayExist = value != null;
      return value == null ? null : _SavedSession.decode(value);
    } on FormatException {
      await _storage.delete(_sessionKey);
      _recordMayExist = false;
      return null;
    } on Exception {
      _sessionOnly = true;
      return null;
    }
  }

  Future<String> _deviceId() async {
    final current = _installationId;
    if (current != null) return current;
    final random = Random.secure();
    final generated = List.generate(16, (_) => random.nextInt(256))
        .map((byte) => byte.toRadixString(16).padLeft(2, '0'))
        .join();
    try {
      final previous = await _storage.read(_installationKey);
      if (previous != null && RegExp(r'^[0-9a-f]{32}$').hasMatch(previous)) {
        return _installationId = previous;
      }
      await _storage.write(_installationKey, generated);
    } on Exception {
      _sessionOnly = true;
    }
    return _installationId = generated;
  }

  Future<void> _adopt(_Tokens tokens, String memberId) async {
    final saved = _SavedSession(memberId, tokens.refresh);
    try {
      await _storage.write(_sessionKey, saved.encode());
      _recordMayExist = true;
      _sessionOnly = false;
    } on Exception {
      _sessionOnly = true;
    }
    _saved = saved;
    _tokens = tokens;
  }

  Future<void> _forget({String? message}) async {
    _expiration?.cancel();
    _update(CmsAccountState.working);
    if (_recordMayExist) {
      try {
        await _storage.delete(_sessionKey);
        _recordMayExist = false;
      } on Exception {
        _update(CmsAccountState.retrySignOut, message: '无法清除本机登录状态');
        return;
      }
    }
    _clearTokens();
    _signOutAllRequested = false;
    _update(CmsAccountState.signedOut, message: message);
  }

  void _clearTokens() {
    _saved = null;
    _tokens = null;
  }

  void _scheduleExpiration(_Tokens tokens) {
    _expiration?.cancel();
    _expiration = Timer(tokens.expiresAt.difference(DateTime.now()), () {
      if (_state == CmsAccountState.signedIn) unawaited(restore());
    });
  }

  void _update(CmsAccountState value, {String? message}) {
    if (_disposed) return;
    _state = value;
    if (value != CmsAccountState.signedIn) _profile = null;
    _message = value == CmsAccountState.signedIn && _sessionOnly
        ? '本次登录仅在应用打开期间有效'
        : message;
    notifyListeners();
  }

  @override
  void dispose() {
    _disposed = true;
    _expiration?.cancel();
    super.dispose();
  }
}
