// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';

import 'cms_account.dart';
import 'cms_origin.dart';
import 'cms_transport.dart';

enum CmsDestination {
  favorites('收藏', 'favorite', '/user/favorite'),
  history('观看历史', 'history', '/user/history'),
  downloads('下载', 'download', '/user/download'),
  account('玩界账号', 'account', '/user/account'),
  notices('公告', 'notice', '/user/notice'),
  feedback('意见反馈', 'feedback', '/user/feedback');

  const CmsDestination(this.title, this.code, this.path);

  final String title;
  final String code;
  final String path;
}

class CmsVersionStatus {
  final bool supported;
  final bool hasUpdate;
  final bool requiredUpdate;
  final String name;
  final String description;
  final Uri? browserUrl;

  CmsVersionStatus._(Map<String, dynamic> json, Uri origin)
      : supported = json['isSupported'] != false,
        hasUpdate = json['hasUpdate'] == true,
        requiredUpdate = json['isForce'] == true,
        name = _text(json['versionName'], 120),
        description = _text(json['description'], 1600),
        browserUrl =
            _safeBrowserUrl(_text(json['browserDownloadUrl'], 2048), origin);

  static Uri? _safeBrowserUrl(String value, Uri origin) {
    final url = Uri.tryParse(value);
    if (url == null ||
        url.scheme != 'https' ||
        !url.hasAuthority ||
        url.origin != origin.origin ||
        url.userInfo.isNotEmpty ||
        url.authority.contains('@') ||
        url.hasFragment ||
        url.path == '/api' ||
        url.path.startsWith('/api/') ||
        value.contains(RegExp(r'[\x00-\x20\\]'))) {
      return null;
    }
    return url;
  }
}

class CmsContentBinding {
  final String code;
  final Uri configUrl;

  CmsContentBinding._(this.code, this.configUrl);

  static CmsContentBinding? parse(Object? data, Uri origin) {
    if (data is! Map<String, dynamic>) return null;
    final code = data['code'];
    final path = data['configPath'];
    if (code is! String ||
        !RegExp(r'^[A-Za-z0-9_-]{1,64}$').hasMatch(code) ||
        path != '/api/app/tvbox/$code/config') {
      return null;
    }
    return CmsContentBinding._(code, origin.replace(path: path as String));
  }
}

class CmsStartupConfig {
  final CmsVersionStatus? version;
  final List<CmsDestination> destinations;
  final CmsContentBinding? content;

  const CmsStartupConfig(this.version, this.destinations, this.content);
}

class CmsServiceClient {
  final CmsTransport _transport;
  final String platform;
  final Future<int> Function() _versionCode;

  CmsServiceClient._(this._transport, this.platform, this._versionCode);

  static CmsServiceClient? fromOrigin(
    String value, {
    required String platform,
    http.Client Function()? createClient,
    Future<int> Function()? versionCode,
  }) {
    final origin = parseCmsOrigin(value);
    if (origin == null) return null;
    return CmsServiceClient._(
      CmsTransport(origin, createClient: createClient),
      platform,
      versionCode ??
          () async {
            final package = await PackageInfo.fromPlatform();
            return int.tryParse(package.buildNumber) ?? 0;
          },
    );
  }

  Future<Map<String, String>> _versionQuery() async => {
        'platform': platform,
        'versionCode': (await _versionCode()).toString(),
      };

  Future<CmsStartupConfig> initialize() async {
    final data = requireCmsObject(await _transport.request(
      'GET',
      '/api/app/config/init',
      queryParameters: {...await _versionQuery(), 'includeAds': 'false'},
      responseLimit: 256 * 1024,
    ));
    final version = data['version'];
    return CmsStartupConfig(
      version is Map<String, dynamic>
          ? CmsVersionStatus._(version, _transport.origin)
          : null,
      _parseNav(data['navs']),
      CmsContentBinding.parse(data['contentService'], _transport.origin),
    );
  }

  Future<List<CmsDestination>> navigation() async =>
      _parseNav(await _transport.request('GET', '/api/app/nav/list'));

  Future<String> readOfficialContent(CmsContentBinding binding) {
    if (binding.configUrl.origin != _transport.origin.origin) {
      throw ArgumentError('Invalid content service URL');
    }
    return _transport.publicText(binding.configUrl.path,
        responseLimit: 2 * 1024 * 1024);
  }

  Future<void> registerInstallation(
      String installationSecret, String deviceType) async {
    await _transport.request('POST', '/api/app/member/auth/device-register',
        body: {
          'installationSecret': installationSecret,
          'deviceType': deviceType
        });
  }

  Future<CmsVersionStatus> checkVersion() async => CmsVersionStatus._(
        requireCmsObject(await _transport.request(
          'GET',
          '/api/app/version/check',
          queryParameters: await _versionQuery(),
        )),
        _transport.origin,
      );

  Future<void> sendFeedback(
      CmsAccountSession account, String content, String contact) async {
    final text = content.trim();
    final replyTo = contact.trim();
    if (text.length < 10 || text.length > 1000 || replyTo.length > 100) {
      throw const FormatException('Invalid feedback fields');
    }
    await account.request(
      'POST',
      '/api/app/feedback',
      body: {'content': text, if (replyTo.isNotEmpty) 'contact': replyTo},
      noContent: true,
    );
  }

  static List<CmsDestination> _parseNav(Object? value) {
    if (value is! List) return const [];
    final result = <CmsDestination>{};
    for (final item in value) {
      if (item is! Map ||
          (item['action'] != 0 && item['action'] != 'Page')) {
        continue;
      }
      for (final destination in CmsDestination.values) {
        if (item['code'] == destination.code &&
            item['url'] == destination.path) {
          result.add(destination);
          break;
        }
      }
    }
    return List.unmodifiable(result);
  }
}

String _text(Object? value, int limit) =>
    value is String && value.length <= limit ? value.trim() : '';
