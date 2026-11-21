// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:http/http.dart' as http;

import 'cms_transport.dart';

typedef CmsAccountRequestException = CmsRequestException;

class CmsAccountClient {
  static const _auth = '/api/app/member/auth';
  static const _profile = '/api/app/member/profile';

  final CmsTransport transport;

  CmsAccountClient(Uri origin, {http.Client Function()? createClient})
      : transport = CmsTransport(origin, createClient: createClient);

  Uri get origin => transport.origin;

  Future<Map<String, dynamic>> authenticate({
    required bool register,
    required String memberName,
    required String password,
    required String deviceId,
    required String deviceType,
    String? nickName,
  }) async =>
      requireCmsObject(await transport.request(
        'POST',
        register ? '$_auth/register' : '$_auth/login',
        body: {
          'memberName': memberName,
          'password': password,
          'deviceId': deviceId,
          'deviceType': deviceType,
          if (nickName != null && nickName.isNotEmpty) 'nickName': nickName,
        },
      ));

  Future<Map<String, dynamic>> profile(String accessToken) async =>
      requireCmsObject(await transport.request('GET', '$_auth/profile',
          bearer: accessToken));

  Future<Map<String, dynamic>> memberProfile(String accessToken) async =>
      requireCmsObject(await transport.request('GET', '$_profile/profile',
          bearer: accessToken));

  Future<void> updateProfile(
      String accessToken, Map<String, String> fields) async {
    await transport.request('PUT', '$_profile/profile',
        body: fields, bearer: accessToken, noContent: true);
  }

  Future<void> changePassword(
    String accessToken, {
    required String oldPassword,
    required String newPassword,
    required String confirmPassword,
  }) async {
    await transport.request('PUT', '$_profile/password',
        body: {
          'oldPassword': oldPassword,
          'newPassword': newPassword,
          'confirmPassword': confirmPassword
        },
        bearer: accessToken,
        noContent: true);
  }

  Future<Map<String, dynamic>> refresh(String refreshToken) async =>
      requireCmsObject(await transport.request('POST', '$_auth/refresh',
          bearer: refreshToken));

  Future<void> logout(String accessToken, {bool allDevices = false}) async {
    await transport.request(
      'POST',
      allDevices ? '$_auth/logout-all' : '$_auth/logout',
      bearer: accessToken,
      noContent: true,
    );
  }
}
