// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../core/cms_account.dart';
import '../core/cms_library.dart';
import '../core/models.dart';
import '../core/storage_service.dart';
import 'app_account.dart';
import 'ios_settings.dart';
import 'tv/tv_focus_widgets.dart';
import 'windows_appearance.dart';

WatchHistoryEntry? matchAccountHistory(
    CmsSite site, CmsVideo video, WatchHistoryEntry? entry) {
  if (entry == null || entry.id != video.id || entry.site != site.key)
    return null;
  final lines = video.lines.where((line) => line.name == entry.line).toList();
  if (lines.length != 1) return null;
  final episodes = lines.single.episodes;
  final index = episodes.indexWhere((episode) => episode.name == entry.episode);
  if (index < 0 ||
      episodes.lastIndexWhere((episode) => episode.name == entry.episode) !=
          index) {
    return null;
  }
  return WatchHistoryEntry(
      site: entry.site,
      id: entry.id,
      title: entry.title,
      line: entry.line,
      episode: entry.episode,
      index: index,
      position: entry.position,
      duration: entry.duration,
      updated: entry.updated);
}

Future<bool?> toggleAccountFavorite(
  BuildContext context,
  StorageService storage,
  CmsSite site,
  CmsVideo video, {
  bool tv = false,
}) async {
  if (!storage.onlineLibraryOnly) return storage.toggleFavorite(site, video);
  final library = storage.accountLibrary;
  if (library == null) {
    ScaffoldMessenger.maybeOf(context)?.showSnackBar(
      const SnackBar(content: Text('收藏服务暂不可用')),
    );
    return null;
  }
  if (library.account.state != CmsAccountState.signedIn) {
    await openAppAccount(context, library.account, tv: tv);
    return null;
  }
  try {
    return await library.toggle(site, video);
  } on Exception {
    if (context.mounted) {
      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
        SnackBar(
            content: Text(
                library.supports(site, video.id) ? '收藏操作失败，请重试' : '此影片暂时无法收藏')),
      );
    }
    return null;
  }
}

class AccountLibraryView extends StatefulWidget {
  final CmsLibrary? library;
  final bool history;
  final bool tv;
  final void Function(CmsSite, CmsVideo) onOpen;

  const AccountLibraryView({
    super.key,
    required this.library,
    required this.history,
    required this.onOpen,
    this.tv = false,
  });

  @override
  State<AccountLibraryView> createState() => _AccountLibraryViewState();
}

class _AccountLibraryViewState extends State<AccountLibraryView> {
  final _items = <CmsLibraryEntry>[];
  String? _accountId;
  String? _message;
  bool _loading = false;
  bool _writing = false;
  final _firstFocus = FocusNode(debugLabel: 'First account library action');
  int _total = 0;
  int _request = 0;

  @override
  void initState() {
    super.initState();
    widget.library?.addListener(_changed);
    _accountId = widget.library?.account.profile?.id;
    _refresh();
  }

  @override
  void didUpdateWidget(covariant AccountLibraryView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.library != widget.library) {
      oldWidget.library?.removeListener(_changed);
      widget.library?.addListener(_changed);
      _accountId = widget.library?.account.profile?.id;
    }
    if (oldWidget.library != widget.library ||
        oldWidget.history != widget.history) {
      _items.clear();
      _total = 0;
      _refresh();
    }
  }

  void _changed() {
    final current = widget.library?.account.profile?.id;
    if (current != _accountId) {
      _accountId = current;
      _items.clear();
      _total = 0;
      _request++;
      _loading = false;
      _message = null;
      if (current != null) _refresh();
    }
    setState(() {});
  }

  @override
  void dispose() {
    widget.library?.removeListener(_changed);
    _firstFocus.dispose();
    super.dispose();
  }

  Future<void> _openAccount() async {
    final library = widget.library;
    if (library == null) return;
    await openAppAccount(context, library.account, tv: widget.tv);
    if (mounted && _accountId != null) _refresh();
  }

  Future<void> _refresh({bool more = false}) async {
    final library = widget.library;
    if (_accountId == null || library == null) return;
    final request = ++_request;
    setState(() {
      _loading = true;
      _message = null;
    });
    try {
      final page = await library.list(
          history: widget.history, offset: more ? _items.length : 0);
      if (!mounted || request != _request) return;
      setState(() {
        if (!more) _items.clear();
        final ids = _items.map((item) => item.id).toSet();
        _items.addAll(page.items.where((item) => ids.add(item.id)));
        _total = page.total;
      });
    } on Exception {
      if (mounted && request == _request) {
        setState(() => _message = '加载失败，请重试');
      }
    } finally {
      if (mounted && request == _request) setState(() => _loading = false);
    }
  }

  Future<void> _update(CmsLibraryEntry? entry) async {
    final library = widget.library;
    final member = _accountId;
    if (library == null || member == null || _writing) return;
    if (widget.history) {
      final result = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: Text(entry == null ? '清空观看历史？' : '删除这条观看历史？'),
          content: Text(entry == null ? '清空后不可恢复。' : entry.title),
          actions: [
            _action('取消', () => Navigator.of(context).pop(false)),
            _action(entry == null ? '清空' : '删除',
                () => Navigator.of(context).pop(true)),
          ],
        ),
      );
      if (!mounted || result != true || _accountId != member) return;
    }
    setState(() => _writing = true);
    try {
      if (entry == null) {
        await library.clearHistory();
      } else if (widget.history) {
        await library.removeHistory(entry);
      } else {
        await library.removeFavorite(entry);
      }
      if (!mounted || member != _accountId) return;
      await _refresh();
    } on Exception {
      if (mounted && member == _accountId) {
        setState(() => _message = '操作失败，请重试');
      }
    } finally {
      if (mounted) setState(() => _writing = false);
    }
  }

  Widget _action(String text, VoidCallback? action, {FocusNode? focus}) =>
      widget.tv
          ? TvFocusPill(focusNode: focus, onSelect: action, child: Text(text))
          : TextButton(onPressed: action, child: Text(text));

  Widget _remove(CmsLibraryEntry entry) {
    final label = widget.history ? '删除观看记录' : '取消收藏';
    final icon =
        widget.history ? CupertinoIcons.trash : CupertinoIcons.heart_slash;
    return widget.tv
        ? TvFocusPill(
            semanticLabel: '$label ${entry.title}',
            onSelect: _writing ? null : () => _update(entry),
            padding: const EdgeInsets.all(16),
            child: Icon(icon, size: 24),
          )
        : IconButton(
            tooltip: '$label ${entry.title}',
            onPressed: _writing ? null : () => _update(entry),
            constraints: const BoxConstraints(minWidth: 44, minHeight: 44),
            icon: Icon(icon, color: settingsInk(context)),
          );
  }

  Widget _row(CmsLibraryEntry entry) {
    final site = widget.library?.sourceFor(entry.sourceKey);
    final title = entry.title.isEmpty ? '未命名影片' : entry.title;
    final subtitle = [
      if (entry.episode.isNotEmpty) entry.episode,
      if (entry.timeMs > 0)
        DateTime.fromMillisecondsSinceEpoch(entry.timeMs)
            .toIso8601String()
            .split('T')
            .first,
    ].join(' · ');
    final canOpen = site != null && entry.itemId.isNotEmpty;
    void open() {
      if (site == null) return;
      widget.onOpen(site, CmsVideo(id: entry.itemId, title: title));
    }

    final main = widget.tv
        ? TvFocusPill(
            borderRadius: 12,
            onSelect: canOpen ? open : null,
            child: Align(
              alignment: Alignment.centerLeft,
              child: Text(subtitle.isEmpty ? title : '$title\n$subtitle',
                  maxLines: 3, overflow: TextOverflow.ellipsis),
            ),
          )
        : IosSettingsRow(
            title: title, subtitle: subtitle, onTap: canOpen ? open : null);
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Row(children: [
        Expanded(child: main),
        const SizedBox(width: 8),
        _remove(entry)
      ]),
    );
  }

  @override
  Widget build(BuildContext context) {
    final lib = widget.library;
    if (lib == null) return const Center(child: Text('账号服务暂不可用'));
    if (_accountId == null) {
      return Center(child: _action('玩界账号', _openAccount, focus: _firstFocus));
    }
    return ListView(
      padding: const EdgeInsets.fromLTRB(12, 12, 12, 28),
      children: [
        Wrap(spacing: 8, runSpacing: 8, children: [
          _action('刷新', _loading ? null : _refresh, focus: _firstFocus),
          if (widget.history && _items.isNotEmpty)
            _action('清空', _writing ? null : () => _update(null)),
          if (lib.mergeFailed) _action('重试旧记录合并', lib.importLegacy),
        ]),
        if (_message != null)
          Padding(padding: const EdgeInsets.all(12), child: Text(_message!)),
        if (_loading && _items.isEmpty)
          const Padding(padding: EdgeInsets.all(12), child: Text('正在加载…')),
        if (!_loading && _message == null && _items.isEmpty)
          Padding(
              padding: const EdgeInsets.all(12),
              child: Text(widget.history ? '暂无观看记录' : '暂无收藏')),
        for (final entry in _items) _row(entry),
        if (_items.isNotEmpty && _items.length < _total)
          _action('查看更多', _loading ? null : () => _refresh(more: true)),
      ],
    );
  }
}

class AccountLibraryOverview extends StatelessWidget {
  final CmsLibrary? library;
  final bool tv;
  final ValueChanged<bool> onShowAll;
  final void Function(CmsSite, CmsVideo) onOpen;

  const AccountLibraryOverview({
    super.key,
    required this.library,
    required this.onShowAll,
    required this.onOpen,
    this.tv = false,
  });

  @override
  Widget build(BuildContext context) {
    final lib = library;
    if (lib == null) return const Center(child: Text('账号服务暂不可用'));
    return ListenableBuilder(
      listenable: lib,
      builder: (context, _) {
        if (lib.account.profile == null) {
          return Center(
              child: _action(
                  '玩界账号', () => openAppAccount(context, lib.account, tv: tv)));
        }
        return SingleChildScrollView(
          padding: const EdgeInsets.symmetric(vertical: 18, horizontal: 8),
          child: LayoutBuilder(builder: (context, constraints) {
            final favorites =
                _section(context, '收藏', lib.recentFavorites, false);
            final history = _section(context, '观看历史', lib.recentHistory, true);
            return Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (lib.merging)
                    const Padding(
                        padding: EdgeInsets.only(bottom: 16),
                        child: Text('正在合并旧记录…')),
                  if (lib.mergeFailed)
                    Align(
                        alignment: Alignment.centerLeft,
                        child: _action('重试旧记录合并', lib.importLegacy)),
                  if (constraints.maxWidth >= 800)
                    Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Expanded(child: favorites),
                          const SizedBox(width: 20),
                          Expanded(child: history),
                        ])
                  else ...[
                    favorites,
                    const SizedBox(height: 16),
                    history,
                  ],
                ]);
          }),
        );
      },
    );
  }

  Widget _section(BuildContext context, String title,
          List<CmsLibraryEntry> rows, bool history) =>
      Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Row(children: [
          Expanded(
              child:
                  Text(title, style: Theme.of(context).textTheme.titleLarge)),
          _action('查看全部', () => onShowAll(history)),
        ]),
        const SizedBox(height: 8),
        if (rows.isEmpty)
          Text(history ? '暂无观看记录' : '暂无收藏')
        else
          Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            for (final (index, item) in rows.take(2).indexed) ...[
              if (index != 0) const SizedBox(width: 10),
              Expanded(child: _item(context, item, history)),
            ],
          ]),
      ]);

  Widget _item(BuildContext context, CmsLibraryEntry item, bool history) {
    final site = library?.sourceFor(item.sourceKey);
    final title = item.title.isEmpty ? '未命名影片' : item.title;
    final progress = item.durationMs > 0
        ? (item.positionMs / item.durationMs).clamp(0.0, 1.0)
        : null;
    final caption = history
        ? [
            if (item.episode.isNotEmpty) item.episode,
            if (progress != null) '已观看 ${(progress * 100).round()}%'
          ].join(' · ')
        : item.timeMs > 0
            ? DateTime.fromMillisecondsSinceEpoch(item.timeMs)
                .toIso8601String()
                .split('T')
                .first
            : '';
    final content = Padding(
      padding: const EdgeInsets.all(10),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(title,
            style: const TextStyle(fontWeight: FontWeight.w600),
            maxLines: 2,
            overflow: TextOverflow.ellipsis),
        if (caption.isNotEmpty)
          Text(caption, maxLines: 2, overflow: TextOverflow.ellipsis),
        if (history && progress != null) ...[
          const SizedBox(height: 8),
          LinearProgressIndicator(value: progress),
        ],
      ]),
    );
    final open = site == null
        ? null
        : () => onOpen(site, CmsVideo(id: item.itemId, title: title));
    return tv
        ? TvFocusPill(
            onSelect: open,
            padding: EdgeInsets.zero,
            borderRadius: 14,
            child: content)
        : Card(child: InkWell(onTap: open, child: content));
  }

  Widget _action(String title, VoidCallback onPressed) => tv
      ? TvFocusPill(onSelect: onPressed, child: Text(title))
      : TextButton(onPressed: onPressed, child: Text(title));
}
