// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'package:marco_movie/ui/motion/brand_logo_loader.dart';
import '../core/app_notice_service.dart';
import 'apple_theme.dart';
import 'ios_settings.dart';
import 'tv/tv_ambient_theme.dart';
import 'tv/tv_focus_widgets.dart';
import 'windows_appearance.dart';

Future<void> openAppNotices(
  BuildContext context,
  AppNoticeService service, {
  bool tv = false,
}) {
  return _openPage(
    context,
    title: '公告',
    backLabel: '设置',
    tv: tv,
    child: AppNoticeList(service: service, tv: tv),
  );
}

class AppNoticeList extends StatefulWidget {
  final AppNoticeService service;
  final bool tv;

  const AppNoticeList({super.key, required this.service, this.tv = false});

  @override
  State<AppNoticeList> createState() => _AppNoticeListState();
}

class _AppNoticeListState extends State<AppNoticeList> {
  late Future<List<AppNotice>> _result = widget.service.list();
  final _firstActionFocus = FocusNode(debugLabel: 'First announcement action');
  Future<List<AppNotice>>? _focusedResult;

  @override
  void dispose() {
    _firstActionFocus.dispose();
    super.dispose();
  }

  void _focusFirstAction() {
    if (!widget.tv || _focusedResult == _result) return;
    final result = _focusedResult = _result;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted &&
          _result == result &&
          ModalRoute.of(context)?.isCurrent == true) {
        _firstActionFocus.requestFocus();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<List<AppNotice>>(
      future: _result,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          if (widget.tv) return const _NoticeStatus('正在加载公告…');
          return const Center(
            child: BrandLogoLoader(size: 26, label: Text('正在加载公告…')),
          );
        }
        if (snapshot.hasError) {
          _focusFirstAction();
          void retry() {
            final result = widget.service.list();
            setState(() {
              _result = result;
            });
          }

          return _NoticeStatus(
            '公告加载失败',
            action: widget.tv
                ? TvFocusPill(
                    focusNode: _firstActionFocus,
                    onSelect: retry,
                    child: const Text('重试', style: TextStyle(fontSize: 20)),
                  )
                : TextButton(onPressed: retry, child: const Text('重试')),
          );
        }

        final notices = snapshot.requireData;
        if (notices.isEmpty) return const _NoticeStatus('暂无公告');
        _focusFirstAction();
        if (!widget.tv) {
          return IosSettingsGroup(
            children: [
              for (final notice in notices)
                IosSettingsRow(
                  key: ValueKey(notice.id),
                  title: _title(notice),
                  subtitle: notice.intro,
                  trailingText: notice.isTop ? '置顶' : null,
                  showChevron: true,
                  onTap: () => _openDetail(context, notice),
                ),
            ],
          );
        }
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            for (final (index, notice) in notices.indexed)
              Padding(
                key: ValueKey(notice.id),
                padding: const EdgeInsets.only(bottom: 12),
                child: TvFocusPill(
                  focusNode: index == 0 ? _firstActionFocus : null,
                  borderRadius: 14,
                  padding: const EdgeInsets.symmetric(
                    horizontal: 18,
                    vertical: 16,
                  ),
                  onSelect: () => _openDetail(context, notice),
                  child: Row(
                    children: [
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              _title(notice),
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontSize: 22),
                            ),
                            if (notice.intro.isNotEmpty)
                              Text(
                                notice.intro,
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(fontSize: 18),
                              ),
                          ],
                        ),
                      ),
                      if (notice.isTop)
                        const Padding(
                          padding: EdgeInsets.only(left: 12),
                          child: Text('置顶'),
                        ),
                      const Padding(
                        padding: EdgeInsets.only(left: 12),
                        child: Icon(CupertinoIcons.chevron_forward, size: 18),
                      ),
                    ],
                  ),
                ),
              ),
          ],
        );
      },
    );
  }

  void _openDetail(BuildContext context, AppNotice notice) {
    final body = notice.content.isNotEmpty ? notice.content : notice.intro;
    final date =
        notice.creationTime.toLocal().toIso8601String().split('T').first;
    final color = _noticeInk(context);
    _openPage(
      context,
      title: '公告详情',
      backLabel: '公告',
      tv: widget.tv,
      tvDetail: true,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            _title(notice),
            style: TextStyle(
              color: color,
              fontSize: widget.tv ? 32 : 24,
              fontWeight: FontWeight.w700,
            ),
          ),
          const SizedBox(height: 8),
          Text(date,
              style: TextStyle(color: color, fontSize: widget.tv ? 18 : 14)),
          if (body.isNotEmpty) ...[
            const SizedBox(height: 24),
            Text(
              body,
              style: TextStyle(
                color: color,
                fontSize: widget.tv ? 22 : 16,
                height: 1.65,
              ),
            ),
          ],
        ],
      ),
    );
  }
}

String _title(AppNotice notice) => notice.title.isEmpty ? '公告' : notice.title;

Color _noticeInk(BuildContext context) =>
    WindowsAppearanceScope.maybeOf(context) != null
        ? winInk(context)
        : AppleColors.labelPrimary;

class _NoticeStatus extends StatelessWidget {
  final String message;
  final Widget? action;

  const _NoticeStatus(this.message, {this.action});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 32),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Semantics(
            liveRegion: true,
            child: Text(
              message,
              style: TextStyle(color: _noticeInk(context), fontSize: 18),
            ),
          ),
          if (action != null) ...[const SizedBox(height: 8), action!],
        ],
      ),
    );
  }
}

Future<void> _openPage(
  BuildContext context, {
  required String title,
  required String backLabel,
  required bool tv,
  bool tvDetail = false,
  required Widget child,
}) {
  return Navigator.of(context).push<void>(
    buildApplePageRoute<void>(
      builder: (context) {
        if (tv) {
          return _TvNoticePage(
              title: title, scrollWithRemote: tvDetail, child: child);
        }
        if (WindowsAppearanceScope.maybeOf(context) != null) {
          return WinSettingsScaffold(title: title, child: child);
        }
        return IosSettingsScaffold(
          title: title,
          backLabel: backLabel,
          body: SingleChildScrollView(
            padding: EdgeInsets.fromLTRB(
              18,
              22,
              18,
              MediaQuery.paddingOf(context).bottom + 24,
            ),
            child: Align(
              alignment: Alignment.topCenter,
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 740),
                child: SizedBox(width: double.infinity, child: child),
              ),
            ),
          ),
        );
      },
    ),
  );
}

class _TvNoticePage extends StatefulWidget {
  final String title;
  final bool scrollWithRemote;
  final Widget child;

  const _TvNoticePage({
    required this.title,
    required this.scrollWithRemote,
    required this.child,
  });

  @override
  State<_TvNoticePage> createState() => _TvNoticePageState();
}

class _TvNoticePageState extends State<_TvNoticePage> {
  final _scroll = ScrollController();

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  KeyEventResult _scrollWithRemote(FocusNode node, KeyEvent event) {
    if (!widget.scrollWithRemote ||
        !_scroll.hasClients ||
        (event is! KeyDownEvent && event is! KeyRepeatEvent)) {
      return KeyEventResult.ignored;
    }
    final direction = switch (event.logicalKey) {
      LogicalKeyboardKey.arrowDown => 1,
      LogicalKeyboardKey.arrowUp => -1,
      _ => 0,
    };
    if (direction == 0) return KeyEventResult.ignored;
    final position = _scroll.position;
    _scroll.jumpTo(
      (_scroll.offset + direction * 96)
          .clamp(position.minScrollExtent, position.maxScrollExtent),
    );
    return KeyEventResult.handled;
  }

  @override
  Widget build(BuildContext context) {
    void back() => Navigator.of(context).maybePop();

    return CallbackShortcuts(
      bindings: {
        const SingleActivator(LogicalKeyboardKey.goBack): back,
        const SingleActivator(LogicalKeyboardKey.escape): back,
      },
      child: Focus(
        canRequestFocus: false,
        onKeyEvent: _scrollWithRemote,
        child: Scaffold(
          backgroundColor: TvAmbientColors.background,
          body: SafeArea(
            minimum: const EdgeInsets.fromLTRB(56, 24, 56, 24),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    TvFocusPill(
                      autofocus: true,
                      onSelect: back,
                      semanticLabel: '返回',
                      padding: const EdgeInsets.all(16),
                      child: const Icon(CupertinoIcons.back, size: 24),
                    ),
                    const SizedBox(width: 20),
                    Expanded(
                      child: Text(
                        widget.title,
                        style: const TextStyle(
                          color: Colors.white,
                          fontSize: 28,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 20),
                Expanded(
                  child: SingleChildScrollView(
                    controller: _scroll,
                    padding: const EdgeInsets.all(8),
                    child: Align(
                      alignment: Alignment.topCenter,
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 1000),
                        child: SizedBox(
                            width: double.infinity, child: widget.child),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
