// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:typed_data';

import 'package:http/http.dart' as http;

class CmsAccountRequestException implements Exception {
  final int status;
  const CmsAccountRequestException(this.status);

  bool get isAuthRejected => status == 400 || status == 401 || status == 403;
  bool get isAccessRejected => status == 401 || status == 403;
}

class CmsAccountClient {
  final Uri origin;
  final http.Client Function() _createClient;

  CmsAccountClient(this.origin, {http.Client Function()? createClient})
      : _createClient = createClient ?? http.Client.new;

  static const _responseLimit = 64 * 1024;
  static const _timeout = Duration(seconds: 12);

  Future<Map<String, dynamic>> authenticate({
    required bool register,
    required String memberName,
    required String password,
    required String deviceId,
    required String deviceType,
    String? nickName,
  }) async =>
      _object(await _request(
        'POST',
        register ? 'register' : 'login',
        body: {
          'memberName': memberName,
          'password': password,
          'deviceId': deviceId,
          'deviceType': deviceType,
          if (nickName != null && nickName.isNotEmpty) 'nickName': nickName,
        },
      ));

  Future<Map<String, dynamic>> profile(String accessToken) async =>
      _object(await _request('GET', 'profile', bearer: accessToken));

  Future<Map<String, dynamic>> refresh(String refreshToken) async =>
      _object(await _request('POST', 'refresh', bearer: refreshToken));

  Future<void> logout(String accessToken) async {
    await _request('POST', 'logout', bearer: accessToken);
  }

  Future<Object?> _request(
    String method,
    String action, {
    Map<String, String>? body,
    String? bearer,
  }) async {
    final client = _createClient();
    try {
      final request = http.Request(
        method,
        origin.replace(path: '/api/app/member/auth/$action'),
      )
        ..followRedirects = false
        ..headers['accept'] = 'application/json'
        ..headers['cache-control'] = 'no-store';
      if (bearer != null) request.headers['authorization'] = 'Bearer $bearer';
      if (body != null) {
        request.headers['content-type'] = 'application/json; charset=utf-8';
        request.body = jsonEncode(body);
      }
      return await _send(client, request, noContent: action == 'logout')
          .timeout(_timeout);
    } finally {
      client.close();
    }
  }

  Future<Object?> _send(
    http.Client client,
    http.Request request, {
    required bool noContent,
  }) async {
    final response = await client.send(request);
    if (noContent && response.statusCode == 204) return null;
    if (response.statusCode != 200) {
      throw CmsAccountRequestException(response.statusCode);
    }
    if ((response.contentLength ?? 0) > _responseLimit) {
      throw const FormatException('CMS account response too large');
    }
    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response.stream) {
      if (bytes.length + chunk.length > _responseLimit) {
        throw const FormatException('CMS account response too large');
      }
      bytes.add(chunk);
    }
    final envelope = _object(jsonDecode(utf8.decode(bytes.takeBytes())));
    final status = envelope['statusCode'];
    if (status != 200 ||
        envelope['succeeded'] != true ||
        envelope['errors'] != null) {
      throw CmsAccountRequestException(
          status is int && status != 200 ? status : 500);
    }
    return envelope['data'];
  }

  static Map<String, dynamic> _object(Object? result) {
    if (result is Map<String, dynamic>) return result;
    throw const FormatException('Invalid CMS account response');
  }
}
