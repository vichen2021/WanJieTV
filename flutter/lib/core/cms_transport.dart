// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:typed_data';

import 'package:http/http.dart' as http;

import 'cms_origin.dart';

class CmsRequestException implements Exception {
  final int status;
  final bool fromHttp;

  const CmsRequestException(this.status, {this.fromHttp = false});

  bool get isAuthRejected => status == 400 || status == 401 || status == 403;
  bool get isAccessRejected => status == 401 || status == 403;

  // Business rejections can be 403 in an HTTP 200 ABP envelope. Retrying
  // those as expired credentials would repeat a mutation that reached ABP.
  bool get isAuthorizationFailure =>
      status == 401 || (fromHttp && status == 403);
}

class CmsTransport {
  final Uri origin;
  final http.Client Function() _createClient;

  CmsTransport(this.origin, {http.Client Function()? createClient})
      : _createClient = createClient ?? http.Client.new {
    if (parseCmsOrigin(origin.toString()) != origin) {
      throw ArgumentError('Invalid CMS origin');
    }
  }

  static const _timeout = Duration(seconds: 12);
  static final _path = RegExp(r'^/api/app/[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*$');

  Future<String> publicText(String path, {required int responseLimit}) async {
    if (!_path.hasMatch(path)) throw ArgumentError('Invalid CMS API path');
    final client = _createClient();
    try {
      final request = http.Request('GET', origin.replace(path: path))
        ..followRedirects = false
        ..headers['accept'] = 'application/json';
      Future<String> fetch() async {
        final response = await client.send(request);
        if (response.statusCode != 200) {
          throw CmsRequestException(response.statusCode, fromHttp: true);
        }
        return _readBody(response, responseLimit);
      }

      return await fetch().timeout(_timeout);
    } finally {
      client.close();
    }
  }

  Future<Object?> request(
    String method,
    String path, {
    Map<String, String>? queryParameters,
    Object? body,
    String? bearer,
    bool noContent = false,
    int responseLimit = 64 * 1024,
  }) async {
    if (!_path.hasMatch(path)) throw ArgumentError('Invalid CMS API path');
    final client = _createClient();
    try {
      final request = http.Request(
        method,
        origin.replace(path: path, queryParameters: queryParameters),
      )
        ..followRedirects = false
        ..headers['accept'] = 'application/json'
        ..headers['cache-control'] = 'no-store';
      if (bearer != null) request.headers['authorization'] = 'Bearer $bearer';
      if (body != null) {
        request.headers['content-type'] = 'application/json; charset=utf-8';
        request.body = jsonEncode(body);
      }
      return await _send(
        client,
        request,
        noContent: noContent,
        responseLimit: responseLimit,
      ).timeout(_timeout);
    } finally {
      client.close();
    }
  }

  Future<Object?> _send(
    http.Client client,
    http.Request request, {
    required bool noContent,
    required int responseLimit,
  }) async {
    final response = await client.send(request);
    if (noContent && response.statusCode == 204) return null;
    if (response.statusCode != 200) {
      throw CmsRequestException(response.statusCode, fromHttp: true);
    }
    final envelope =
        requireCmsObject(jsonDecode(await _readBody(response, responseLimit)));
    final status = envelope['statusCode'];
    if (status != 200 ||
        envelope['succeeded'] != true ||
        envelope['errors'] != null) {
      throw CmsRequestException(status is int && status != 200 ? status : 500);
    }
    return envelope['data'];
  }

  Future<String> _readBody(
      http.StreamedResponse response, int responseLimit) async {
    if ((response.contentLength ?? 0) > responseLimit) {
      throw const FormatException('CMS response too large');
    }
    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response.stream) {
      if (bytes.length + chunk.length > responseLimit) {
        throw const FormatException('CMS response too large');
      }
      bytes.add(chunk);
    }
    return utf8.decode(bytes.takeBytes());
  }
}

Map<String, dynamic> requireCmsObject(Object? result) {
  if (result is Map<String, dynamic>) return result;
  throw const FormatException('Invalid CMS response object');
}
