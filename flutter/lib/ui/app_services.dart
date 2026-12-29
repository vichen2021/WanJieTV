// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/material.dart';
import 'package:marco_movie/ui/motion/brand_logo_loader.dart';
import 'package:url_launcher/url_launcher.dart';

import '../core/cms_account.dart';
import '../core/cms_service_client.dart';
import 'app_account.dart';
import 'ios_settings.dart';
import 'tv/tv_focus_widgets.dart';

Future<void> openAppServices(
  BuildContext context,
  CmsServiceClient service, {
  required CmsAccountSession account,
  Map<CmsDestination, VoidCallback> destinations = const {},
  bool tv = false,
}) =>
    openCmsPage(
      context,
      '服务与帮助',
      _ServiceView(
          service: service,
          account: account,
          destinations: destinations,
          tv: tv),
      tv: tv,
    );

class _ServiceView extends StatefulWidget {
  final CmsServiceClient service;
  final CmsAccountSession account;
  final Map<CmsDestination, VoidCallback> destinations;
  final bool tv;

  const _ServiceView({
    required this.service,
    required this.account,
    required this.destinations,
    required this.tv,
  });

  @override
  State<_ServiceView> createState() => _ServiceViewState();
}

class _ServiceViewState extends State<_ServiceView> {
  final _firstAction = FocusNode(debugLabel: 'First service action');
  List<CmsDestination> _destinations = const [];
  CmsVersionStatus? _version;
  bool _opening = true;
  bool _checkInProgress = false;
  String? _loadError;
  String? _versionError;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _firstAction.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _opening = true;
      _loadError = null;
    });
    CmsStartupConfig? initial;
    try {
      initial = await widget.service.initialize();
    } on Exception {
      // Navigation has its own endpoint and can still recover independently.
    }
    try {
      final items = await widget.service.navigation();
      if (!mounted) return;
      setState(() => _destinations = items);
    } on Exception {
      if (!mounted) return;
      setState(() {
        _destinations = initial?.destinations ?? const [];
        _loadError = '暂时无法加载服务入口';
      });
    } finally {
      if (mounted) {
        setState(() {
          _version = initial?.version;
          _opening = false;
        });
        if (widget.tv) {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            if (mounted) _firstAction.requestFocus();
          });
        }
      }
    }
  }

  Future<void> _checkVersion() async {
    setState(() {
      _checkInProgress = true;
      _versionError = null;
    });
    try {
      final version = await widget.service.checkVersion();
      if (mounted) setState(() => _version = version);
    } on Exception {
      if (mounted) setState(() => _versionError = '暂时无法检查更新');
    } finally {
      if (mounted) setState(() => _checkInProgress = false);
    }
  }

  void _openFeedback() {
    openCmsPage(
      context,
      '意见反馈',
      _FeedbackView(
          service: widget.service, account: widget.account, tv: widget.tv),
      tv: widget.tv,
    );
  }

  Future<void> _viewRelease(Uri url) async {
    try {
      if (await launchUrl(url, mode: LaunchMode.externalApplication)) return;
    } on Exception {
      // Some TV devices do not provide a browser.
    }
    if (mounted) setState(() => _versionError = '设备暂时无法打开下载页面');
  }

  Widget _button(String label, VoidCallback? onSelect, {FocusNode? focus}) =>
      widget.tv
          ? TvFocusPill(
              focusNode: focus,
              onSelect: onSelect,
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
              borderRadius: 14,
              child: Text(label),
            )
          : OutlinedButton(
            onPressed: onSelect,
            child: onSelect == null
                ? BrandLogoLoader(size: 20, label: Text(label))
                : Text(label),
          );

  @override
  Widget build(BuildContext context) {
    final version = _version;
    final available = _destinations.where((destination) =>
        widget.destinations.containsKey(destination) &&
        destination != CmsDestination.feedback);
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 720),
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Wrap(spacing: 12, runSpacing: 12, children: [
          _button(_checkInProgress ? '正在检查…' : '检查更新',
              _checkInProgress ? null : _checkVersion,
              focus: _firstAction),
          _button('意见反馈', _openFeedback),
        ]),
        if (version != null || _versionError != null) ...[
          const SizedBox(height: 16),
          IosSettingsGroup(children: [
            IosSettingsRow(
              title: _versionError ??
                  (version!.supported
                      ? (version.hasUpdate
                          ? (version.requiredUpdate ? '需要更新' : '发现新版本')
                          : '已是最新版本')
                      : '此设备暂无可用的发布信息'),
              subtitle:
                  _versionError == null && version != null && version.hasUpdate
                      ? [version.name, version.description]
                          .where((part) => part.isNotEmpty)
                          .join('\n')
                      : null,
              subtitleMaxLines: 8,
            ),
          ]),
          if (_versionError == null &&
              version != null &&
              version.hasUpdate &&
              version.browserUrl != null)
            Align(
              alignment: Alignment.centerLeft,
              child: _button('打开下载页面', () => _viewRelease(version.browserUrl!)),
            ),
        ],
        if (_opening || _loadError != null || available.isNotEmpty)
          const SizedBox(height: 24),
        if (_opening)
          widget.tv
              ? const Text('正在加载…')
              : const BrandLogoLoader(size: 24, label: Text('正在加载…')),
        if (_loadError != null)
          Wrap(
              spacing: 12,
              runSpacing: 8,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Text(_loadError!),
                _button('重试', _load),
              ]),
        for (final destination in available)
          Padding(
            padding: const EdgeInsets.only(bottom: 8),
            child: Align(
              alignment: Alignment.centerLeft,
              child:
                  _button(destination.title, widget.destinations[destination]),
            ),
          ),
      ]),
    );
  }
}

class _FeedbackView extends StatefulWidget {
  final CmsServiceClient service;
  final CmsAccountSession account;
  final bool tv;

  const _FeedbackView(
      {required this.service, required this.account, required this.tv});

  @override
  State<_FeedbackView> createState() => _FeedbackViewState();
}

class _FeedbackViewState extends State<_FeedbackView> {
  final _content = TextEditingController();
  final _contact = TextEditingController();
  bool _inProgress = false;
  String? _message;
  String? _owner;

  @override
  void initState() {
    super.initState();
    widget.account.addListener(_accountChanged);
    _owner = widget.account.profile?.id;
    if (widget.account.state == CmsAccountState.initial)
      widget.account.restore();
  }

  @override
  void dispose() {
    widget.account.removeListener(_accountChanged);
    _content.dispose();
    _contact.dispose();
    super.dispose();
  }

  void _accountChanged() {
    final owner = widget.account.profile?.id;
    if (owner != _owner) {
      _owner = owner;
      _content.clear();
      _contact.clear();
      _message = null;
    }
    setState(() {});
  }

  Future<void> _submit() async {
    if (_content.text.trim().length < 10 ||
        _content.text.trim().length > 1000 ||
        _contact.text.trim().length > 100) {
      setState(() => _message = '反馈需要 10–1000 字，联系方式最多 100 字');
      return;
    }
    final owner = _owner;
    setState(() {
      _inProgress = true;
      _message = null;
    });
    try {
      await widget.service
          .sendFeedback(widget.account, _content.text, _contact.text);
      if (mounted && _owner == owner) {
        _content.clear();
        _contact.clear();
        setState(() => _message = '反馈已提交');
      }
    } on Exception {
      if (mounted && _owner == owner) setState(() => _message = '提交失败，请重试');
    } finally {
      if (mounted) setState(() => _inProgress = false);
    }
  }

  Widget _field(String label, TextEditingController controller, int limit) {
    if (!widget.tv) {
      return TextField(
        controller: controller,
        maxLength: limit,
        maxLines: limit == 1000 ? 5 : 1,
        decoration: InputDecoration(
            labelText: label, border: const OutlineInputBorder()),
      );
    }
    return AnimatedBuilder(
      animation: controller,
      builder: (context, _) => TvFocusPill(
        borderRadius: 14,
        autofocus: limit == 1000,
        onSelect: _inProgress
            ? null
            : () async {
                final value = await editCmsTvText(
                    context, label, controller.text,
                    maxLength: limit);
                if (mounted && value != null) controller.text = value;
              },
        child: Text(controller.text.isEmpty ? label : controller.text,
            maxLines: 3, overflow: TextOverflow.ellipsis),
      ),
    );
  }

  Widget _action(String label, VoidCallback? callback,
          {bool autofocus = false}) =>
      widget.tv
          ? TvFocusPill(
              autofocus: autofocus,
              prominent: true,
              onSelect: callback,
              child: Text(label))
          : FilledButton(
            onPressed: callback,
            child: _inProgress
                ? BrandLogoLoader(size: 20, label: Text(label))
                : Text(label),
          );

  @override
  Widget build(BuildContext context) => ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 660),
        child:
            Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          if (widget.account.state == CmsAccountState.initial ||
              widget.account.state == CmsAccountState.working)
            widget.tv
                ? const Text('正在读取账号…')
                : const BrandLogoLoader(size: 24, label: Text('正在读取账号…'))
          else if (_owner == null) ...[
            const Text('登录后可提交反馈'),
            const SizedBox(height: 16),
            _action(widget.tv ? '玩界账号' : '星汇账号',
                () => openAppAccount(context, widget.account, tv: widget.tv),
                autofocus: true),
          ] else ...[
            _field('反馈内容', _content, 1000),
            const SizedBox(height: 12),
            _field('联系方式（选填）', _contact, 100),
            const SizedBox(height: 12),
            _action(
                _inProgress ? '正在提交…' : '提交反馈', _inProgress ? null : _submit),
            if (_message != null) ...[
              const SizedBox(height: 8),
              Semantics(liveRegion: true, child: Text(_message!)),
            ],
          ],
        ]),
      );
}
