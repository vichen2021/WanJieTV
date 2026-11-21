// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:typed_data';

import 'package:html/dom.dart' as dom;
import 'package:html/parser.dart' as html;
import 'package:http/http.dart' as http;

class AppNotice {
  final String id;
  final String title;
  final String intro;
  final String content;
  final bool isTop;
  final DateTime creationTime;

  AppNotice._(Map<String, dynamic> json)
      : id = json['id'] as String,
        title = _noticeText(json['title'] as String),
        intro = _noticeText(json['intro'] as String? ?? ''),
        content = _noticeText(json['content'] as String? ?? ''),
        isTop = json['isTop'] as bool,
        creationTime = DateTime.parse(json['creationTime'] as String);
}

class AppNoticeService {
  static const _limit = 10;
  static const _responseLimit = 256 * 1024;
  static const _timeout = Duration(seconds: 10);
  static const _dnsLabel = r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?';
  // Validate the raw origin before Uri normalizes dot segments and escaping.
  static final _originPattern = RegExp(
    '^https://(?:$_dnsLabel(?:\\.$_dnsLabel)*\\.?'
    r'|\[[0-9a-f:.]+\])(?::[0-9]{1,5})?/?$',
    caseSensitive: false,
  );

  final Uri _endpoint;
  final http.Client Function() _createClient;

  AppNoticeService._(this._endpoint, this._createClient);

  static AppNoticeService? fromOrigin(
    String origin, {
    http.Client Function()? createClient,
  }) {
    if (origin.length > 320 || !_originPattern.hasMatch(origin)) return null;
    final uri = Uri.tryParse(origin);
    if (uri == null ||
        uri.host.isEmpty ||
        uri.host.length > (uri.host.endsWith('.') ? 254 : 253) ||
        uri.port < 1 ||
        uri.port > 65535 ||
        uri.hasQuery ||
        uri.hasFragment) {
      return null;
    }
    return AppNoticeService._(
      uri.replace(
        path: '/api/app/notice/list',
        queryParameters: {'maxResultCount': '$_limit'},
      ),
      createClient ?? http.Client.new,
    );
  }

  Future<List<AppNotice>> list() async {
    final client = _createClient();
    try {
      return await _getNotices(client).timeout(_timeout);
    } finally {
      client.close();
    }
  }

  Future<List<AppNotice>> _getNotices(http.Client client) async {
    final request = http.Request('GET', _endpoint)
      ..followRedirects = false
      ..headers['accept'] = 'application/json';
    final response = await client.send(request);
    if (response.statusCode != 200 ||
        (response.contentLength ?? 0) > _responseLimit) {
      throw const FormatException('Invalid notice response');
    }

    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response.stream) {
      if (bytes.length + chunk.length > _responseLimit) {
        throw const FormatException('Notice response too large');
      }
      bytes.add(chunk);
    }
    final result = jsonDecode(utf8.decode(bytes.takeBytes()));
    if (result is! Map<String, dynamic> ||
        result['statusCode'] != 200 ||
        result['succeeded'] != true ||
        result['errors'] != null ||
        result['data'] is! List ||
        (result['data'] as List).length > _limit) {
      throw const FormatException('Invalid notice envelope');
    }

    final notices = <AppNotice>[];
    final ids = <String>{};
    for (final item in result['data'] as List) {
      if (item is! Map<String, dynamic> ||
          item['id'] is! String ||
          (item['id'] as String).isEmpty ||
          !ids.add(item['id'] as String) ||
          item['title'] is! String ||
          (item['intro'] != null && item['intro'] is! String) ||
          (item['content'] != null && item['content'] is! String) ||
          item['isTop'] is! bool ||
          item['creationTime'] is! String) {
        throw const FormatException('Invalid notice');
      }
      notices.add(AppNotice._(item));
    }
    return notices;
  }
}

final _htmlTag = RegExp(r'</?[a-zA-Z][\w:-]*(?=[\s/>])[^<>]*>|<!--');
const _hiddenElements = {
  'script',
  'style',
  'template',
  'noscript',
  'iframe',
  'object',
  'svg',
  'head',
};
const _blockElements = {
  'address',
  'article',
  'blockquote',
  'div',
  'footer',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'header',
  'li',
  'ol',
  'p',
  'pre',
  'section',
  'table',
  'tr',
  'ul',
};

String _noticeText(String content) {
  if (!_htmlTag.hasMatch(content)) return content.trim();

  final text = StringBuffer();
  void read(dom.Node node, int depth) {
    if (depth > 64) return;
    if (node is dom.Text) {
      text.write(node.text);
      return;
    }

    final tag = node is dom.Element ? node.localName : null;
    if (_hiddenElements.contains(tag)) return;
    final block = _blockElements.contains(tag);
    if (block || tag == 'br') text.writeln();
    for (final child in node.nodes) {
      read(child, depth + 1);
    }
    if (block) text.writeln();
  }

  read(html.parseFragment(content), 0);
  return text.toString().replaceAll(RegExp(r'[^\S\n]*\n\s*'), '\n').trim();
}
