// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'cms_account.dart';
import 'cms_parser.dart';
import 'cms_service_client.dart';
import 'cms_transport.dart';
import 'models.dart';
import 'secure_credential_store.dart';

const _favoritePath = '/api/app/member/favorite';
const _historyPath = '/api/app/member/history';
final _unsafeKey = RegExp(r'[\x00-\x1f\x7f-\x9f]|://');
final _guid =
    RegExp(r'^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$', caseSensitive: false);

class CmsLibraryEntry {
  final String id;
  final String resourceId;
  final String title;
  final String sourceKey;
  final String itemId;
  final String episode;
  final String line;
  final int positionMs;
  final int durationMs;
  final int timeMs;

  CmsLibraryEntry._(Map<String, dynamic> data, {required bool history})
      : id = _string(data['id']),
        resourceId = _string(data[history ? 'vodId' : 'resourceId']),
        title = _string(data['vodName']),
        sourceKey = _string(data['sourceKey']),
        itemId = _string(data['itemId']),
        episode = _string(data['fj']),
        line = _string(data['source']),
        positionMs = _milliseconds(data['seek']),
        durationMs = _milliseconds(data['total']),
        timeMs = DateTime.tryParse(
                    _string(data[history ? 'playTime' : 'favoriteTime']))
                ?.millisecondsSinceEpoch ??
            0;
}

class CmsLibraryPage {
  final List<CmsLibraryEntry> items;
  final int total;

  const CmsLibraryPage(this.items, this.total);
}

class CmsLibrary extends ChangeNotifier {
  final CmsAccountSession account;
  final CmsServiceClient service;
  final SecureCredentialStore secretStore;
  final String deviceType;
  final bool Function(String) claimLegacyOwner;
  final Iterable<(CmsSite, FavoriteEntry)> Function(CmsContentBinding)
      oldFavorites;
  final Iterable<(CmsSite, WatchHistoryEntry)> Function(CmsContentBinding)
      oldHistory;
  final bool Function(String) legacyDone;
  final Future<bool> Function(String) markLegacyDone;
  final Future<bool> Function(String) persistLegacyOwner;

  final Map<(String, String), bool> _favorites = {};
  final Map<(String, String), WatchHistoryEntry> _progress = {};
  List<CmsLibraryEntry> _recentHistory = const [];
  List<CmsLibraryEntry> _recentFavorites = const [];
  String? _accountId;
  CmsContentBinding? binding;
  CmsConfig? officialConfig;
  bool _initialized = false;
  bool _guestStarted = false;
  bool _merging = false;
  bool get merging => _merging;
  bool mergeFailed = false;
  Future<void>? _starting;
  bool _disposed = false;

  CmsLibrary({
    required this.account,
    required this.service,
    required this.secretStore,
    required this.deviceType,
    required this.oldFavorites,
    required this.oldHistory,
    required this.legacyDone,
    required this.markLegacyDone,
    required this.claimLegacyOwner,
    required this.persistLegacyOwner,
  }) {
    account.addListener(_accountChanged);
  }

  Future<void> start({bool refresh = false}) {
    if (_initialized && !refresh) return Future.value();
    return _starting ??= _load().whenComplete(() => _starting = null);
  }

  Future<void> _load() async {
    if (account.state == CmsAccountState.initial) {
      unawaited(account.restore().then((_) => _accountChanged()));
    } else {
      _accountChanged();
    }
    try {
      final initial = await service.initialize();
      final official = initial.content;
      if (official == null) {
        binding = null;
        officialConfig = null;
        _initialized = true;
        _changed();
        return;
      }
      final raw = await service.readOfficialContent(official);
      final config = CmsParser.parseConfig(raw,
          origin: official.configUrl.toString(),
          subscriptionId: 'wj_official_content',
          defaultName: '玩界内容服务');
      if (_disposed) return;
      binding = official;
      officialConfig = config;
      _initialized = true;
      _changed();
      unawaited(importLegacy());
    } on Exception {
      // A future foreground retry can attempt initialization again.
    }
  }

  void _accountChanged() {
    if (_disposed) return;
    final id = account.profile?.id;
    if (id != _accountId) {
      _accountId = id;
      _favorites.clear();
      _progress.clear();
      _recentHistory = const [];
      _recentFavorites = const [];
      mergeFailed = false;
      _changed();
      if (id != null) {
        unawaited(_refreshRecent());
        unawaited(importLegacy());
      }
    }
    if (account.state == CmsAccountState.signedOut && !_guestStarted) {
      _guestStarted = true;
      unawaited(_registerInstallation());
    }
  }

  Future<void> _registerInstallation() async {
    try {
      const key = 'wj_account_installation_secret_v1';
      var secret = await secretStore.read(key);
      if (secret == null || !RegExp(r'^[a-f0-9]{64}$').hasMatch(secret)) {
        final random = Random.secure();
        secret = List.generate(32, (_) => random.nextInt(256))
            .map((v) => v.toRadixString(16).padLeft(2, '0'))
            .join();
        await secretStore.write(key, secret);
      }
      if (!_disposed && account.state == CmsAccountState.signedOut) {
        await service.registerInstallation(secret, deviceType);
      }
    } on Exception {
      // Browsing remains available if registration is temporarily unavailable.
    }
  }

  CmsSite? sourceFor(String key) {
    CmsSite? match;
    for (final site
        in officialConfig?.publicSupportedSites ?? const <CmsSite>[]) {
      if (site.sourceKey != key) continue;
      if (match != null) return null;
      match = site;
    }
    return match;
  }

  bool supports(CmsSite site, String itemId) {
    final issued = sourceFor(site.sourceKey);
    return !site.isEffectivelyPrivate &&
        issued != null &&
        issued.subscriptionId == site.subscriptionId &&
        issued.sourceApi == site.sourceApi &&
        _valid(site.sourceKey, itemId);
  }

  static bool _valid(String source, String item) =>
      source.trim().isNotEmpty &&
      source.length <= 128 &&
      !_unsafeKey.hasMatch(source) &&
      item.trim().isNotEmpty &&
      item.length <= 512 &&
      !_unsafeKey.hasMatch(item);

  static Map<String, String> _identity(String source, String item) =>
      {'sourceKey': source, 'itemId': item};

  bool isFavorite(CmsSite site, String item) =>
      supports(site, item) && _favorites[(site.sourceKey, item)] == true;

  WatchHistoryEntry? progressFor(CmsSite site, String item) =>
      supports(site, item) ? _progress[(site.sourceKey, item)] : null;

  List<CmsLibraryEntry> get recentFavorites => _recentFavorites;
  List<CmsLibraryEntry> get recentHistory => _recentHistory;

  List<WatchHistoryEntry> get history => [
        for (final entry in _recentHistory)
          if (sourceFor(entry.sourceKey) case final site?)
            _watchEntry(site, entry),
      ];

  List<FavoriteEntry> get favorites => [
        for (final entry in _recentFavorites)
          if (sourceFor(entry.sourceKey) case final site?)
            FavoriteEntry(
                site: site.key,
                id: entry.itemId,
                title: entry.title,
                updated: entry.timeMs),
      ];

  Future<CmsLibraryPage> list(
      {required bool history, int offset = 0, int limit = 20}) async {
    final result = requireCmsObject(await account.request(
      'GET',
      history ? '$_historyPath/list' : '$_favoritePath/list',
      queryParameters: {'skipCount': '$offset', 'maxResultCount': '$limit'},
      responseLimit: 256 * 1024,
    ));
    final items = result['items'];
    if (items is! List) throw const FormatException('Invalid CMS library page');
    return CmsLibraryPage(
        [
          for (final item in items)
            if (item is Map<String, dynamic> &&
                _guid.hasMatch(_string(item['id'])))
              CmsLibraryEntry._(item, history: history),
        ],
        result['totalCount'] is int
            ? result['totalCount'] as int
            : items.length);
  }

  Future<void> _refreshRecent() async {
    final owner = _accountId;
    if (owner == null) return;
    try {
      final pages = await Future.wait([
        list(history: true, limit: 2),
        list(history: false, limit: 2),
      ]);
      if (_disposed || _accountId != owner) return;
      _recentHistory = pages[0].items;
      _recentFavorites = pages[1].items;
      _changed();
    } on Exception {
      // Keep the current account's already-loaded preview on a temporary outage.
    }
  }

  Future<void> prepareDetail(CmsSite site, String item) async {
    final owner = _accountId;
    if (owner == null || !supports(site, item)) return;
    try {
      final result = await Future.wait([
        account.request('GET', '$_favoritePath/check',
            queryParameters: _identity(site.sourceKey, item)),
        account.request('GET', '$_historyPath/last',
            queryParameters: _identity(site.sourceKey, item)),
      ]);
      if (_disposed || owner != _accountId) return;
      _favorites[(site.sourceKey, item)] = result[0] == true;
      final rawProgress = result[1];
      if (rawProgress is Map<String, dynamic>) {
        final entry = CmsLibraryEntry._(rawProgress, history: true);
        if (entry.sourceKey == site.sourceKey && entry.itemId == item) {
          _progress[(site.sourceKey, item)] = _watchEntry(site, entry);
        }
      } else {
        _progress.remove((site.sourceKey, item));
      }
      _changed();
    } on Exception {
      // Detail and playback stay usable when history cannot be read.
    }
  }

  Future<bool> toggle(CmsSite site, CmsVideo video) async {
    if (!supports(site, video.id)) {
      throw const FormatException('Unsupported item');
    }
    final owner = _accountId;
    final source = site.sourceKey;
    final identity = _identity(source, video.id);
    final previous = await account.request('GET', '$_favoritePath/check',
        queryParameters: identity);
    if (owner == null || owner != _accountId) {
      throw const CmsAccountRequired();
    }
    if (previous is! bool) {
      throw const FormatException('Invalid favorite state');
    }
    final desired =
        await _setFavorite(source, video.id, video.title, !previous);
    if (owner != _accountId) throw const CmsAccountRequired();
    _favorites[(source, video.id)] = desired;
    _changed();
    unawaited(_refreshRecent());
    return desired;
  }

  Future<bool> _setFavorite(
      String source, String item, String title, bool desired) async {
    if (!_valid(source, item)) throw const FormatException('Unsupported item');
    final result = requireCmsObject(
        await account.request('POST', '$_favoritePath/toggle', body: {
      ..._identity(source, item),
      'vodName': _limit(title),
      'isFavorited': desired,
    }));
    if (result['isFavorited'] != desired) {
      throw const FormatException('Favorite state not confirmed');
    }
    return desired;
  }

  Future<void> removeFavorite(CmsLibraryEntry entry) async {
    if (_valid(entry.sourceKey, entry.itemId)) {
      await _setFavorite(entry.sourceKey, entry.itemId, entry.title, false);
      _favorites[(entry.sourceKey, entry.itemId)] = false;
    } else if (_guid.hasMatch(entry.resourceId)) {
      final result = requireCmsObject(
          await account.request('POST', '$_favoritePath/toggle', body: {
        'resourceId': entry.resourceId,
        'resourceType': 'vod',
        'isFavorited': false,
      }));
      if (result['isFavorited'] != false) {
        throw const FormatException('Favorite state not confirmed');
      }
    } else {
      throw const FormatException('Unsupported favorite');
    }
    unawaited(_refreshRecent());
  }

  Future<void> record(CmsSite site, WatchHistoryEntry entry,
      {String? expectedOwner}) async {
    if (expectedOwner == null ||
        expectedOwner != _accountId ||
        entry.site != site.key ||
        !supports(site, entry.id)) {
      return;
    }
    await _record(site.sourceKey, entry);
    if (expectedOwner == _accountId) {
      _progress[(site.sourceKey, entry.id)] = entry;
      if (!_recentHistory
          .any((e) => e.sourceKey == site.sourceKey && e.itemId == entry.id)) {
        unawaited(_refreshRecent());
      }
    }
  }

  Future<void> _record(String sourceKey, WatchHistoryEntry entry) async {
    await account.request('POST', '$_historyPath/record',
        body: {
          ..._identity(sourceKey, entry.id),
          'vodName': _limit(entry.title),
          'fj': _limit(entry.episode.isEmpty ? '正片' : entry.episode),
          'source': _limit(entry.line),
          'seek': max(entry.position, 0) / 1000,
          'total': max(entry.duration, 0) / 1000,
          if (entry.updated > 0)
            'playedAt':
                DateTime.fromMillisecondsSinceEpoch(entry.updated, isUtc: true)
                    .toIso8601String(),
        },
        noContent: true);
  }

  Future<void> removeHistory(CmsLibraryEntry entry) async {
    await account.request('DELETE', _historyPath,
        body: {
          'ids': [entry.id]
        },
        noContent: true);
    _progress.remove((entry.sourceKey, entry.itemId));
    unawaited(_refreshRecent());
  }

  Future<void> clearHistory() async {
    await account.request('DELETE', '$_historyPath/clear', noContent: true);
    _progress.clear();
    unawaited(_refreshRecent());
  }

  Future<void> importLegacy() async {
    final official = binding;
    final member = _accountId;
    if (_merging || member == null || official == null) return;
    final owner = sha256
        .convert(utf8.encode('${official.configUrl.origin}|$member'))
        .toString();
    if (!claimLegacyOwner(owner)) return;
    final favorites = oldFavorites(official).toList();
    final progress = oldHistory(official).toList();
    if (favorites.isEmpty && progress.isEmpty) return;
    _merging = true;
    _changed();
    try {
      if (!await persistLegacyOwner(owner)) {
        throw const FormatException('Cannot persist legacy owner');
      }
      for (final (site, entry) in favorites) {
        if (member != _accountId) return;
        if (!_valid(site.sourceKey, entry.id)) continue;
        final key = _legacyKey('favorite', site.sourceKey, entry.id);
        if (legacyDone(key)) continue;
        await _setFavorite(site.sourceKey, entry.id, entry.title, true);
        if (!await markLegacyDone(key)) {
          throw const FormatException('Cannot store confirmed migration state');
        }
      }
      for (final (site, entry) in progress) {
        if (member != _accountId) return;
        if (!_valid(site.sourceKey, entry.id) || entry.updated <= 0) continue;
        final key = _legacyKey('history', site.sourceKey, entry.id);
        if (legacyDone(key)) continue;
        await _record(site.sourceKey, entry);
        if (!await markLegacyDone(key)) {
          throw const FormatException('Cannot store confirmed migration state');
        }
      }
      if (member == _accountId) {
        mergeFailed = false;
        unawaited(_refreshRecent());
      }
    } on Exception {
      if (member == _accountId) mergeFailed = true;
    } finally {
      _merging = false;
      _changed();
    }
  }

  String _legacyKey(String type, String source, String id) =>
      sha256.convert(utf8.encode(jsonEncode([type, source, id]))).toString();

  WatchHistoryEntry _watchEntry(CmsSite site, CmsLibraryEntry entry) =>
      WatchHistoryEntry(
        site: site.key,
        id: entry.itemId,
        title: entry.title,
        line: entry.line,
        episode: entry.episode,
        position: entry.positionMs,
        duration: entry.durationMs,
        updated: entry.timeMs,
      );

  void _changed() {
    if (!_disposed) notifyListeners();
  }

  @override
  void dispose() {
    _disposed = true;
    account.removeListener(_accountChanged);
    super.dispose();
  }
}

String _string(Object? data) => data is String ? data : '';
String _limit(String data) =>
    data.length <= 255 ? data : String.fromCharCodes(data.runes.take(127));
int _milliseconds(Object? data) =>
    data is num && data.isFinite && data > 0 && data < 36000000
        ? (data * 1000).round()
        : 0;
