// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'package:marco_movie/ui/motion/brand_logo_loader.dart';
import '../core/cms_account.dart';
import 'apple_theme.dart';
import 'ios_settings.dart';
import 'tv/tv_ambient_theme.dart';
import 'tv/tv_focus_widgets.dart';
import 'windows_appearance.dart';

Future<void> openAppAccount(
  BuildContext context,
  CmsAccountSession account, {
  bool tv = false,
}) =>
    openCmsPage(context, tv ? '玩界账号' : '星汇账号', CmsAccountView(account: account, tv: tv),
        tv: tv);

Future<void> openCmsPage(
  BuildContext context,
  String title,
  Widget body, {
  bool tv = false,
}) {
  return Navigator.of(context).push<void>(buildApplePageRoute<void>(
    builder: (context) {
      if (tv) {
        return _remoteBack(
          context,
          Scaffold(
            backgroundColor: TvAmbientColors.background,
            body: SafeArea(
              minimum: const EdgeInsets.fromLTRB(56, 24, 56, 24),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(children: [
                    TvFocusPill(
                      onSelect: () => Navigator.of(context).maybePop(),
                      semanticLabel: '返回',
                      padding: const EdgeInsets.all(16),
                      child: const Icon(CupertinoIcons.back, size: 24),
                    ),
                    const SizedBox(width: 20),
                    Text(title,
                        style: const TextStyle(
                            fontSize: 28, fontWeight: FontWeight.w700)),
                  ]),
                  const SizedBox(height: 16),
                  Expanded(child: _scrollBody(context, body)),
                ],
              ),
            ),
          ),
        );
      }
      if (usesWindowsAppearance(context)) {
        return WinSettingsScaffold(title: title, child: body);
      }
      return IosSettingsScaffold(
        title: title,
        body: _scrollBody(context, body),
      );
    },
  ));
}

Widget _scrollBody(BuildContext context, Widget body) {
  return SingleChildScrollView(
    padding: EdgeInsets.fromLTRB(
      20,
      20,
      20,
      MediaQuery.paddingOf(context).bottom + 20,
    ),
    child: Center(child: body),
  );
}

Widget _remoteBack(BuildContext context, Widget child) {
  return CallbackShortcuts(
    bindings: {
      const SingleActivator(LogicalKeyboardKey.goBack, includeRepeats: false):
          () => Navigator.of(context).maybePop(),
      const SingleActivator(LogicalKeyboardKey.escape, includeRepeats: false):
          () => Navigator.of(context).maybePop(),
    },
    child: child,
  );
}

class CmsAccountView extends StatefulWidget {
  final CmsAccountSession account;
  final bool tv;

  const CmsAccountView({super.key, required this.account, this.tv = false});

  @override
  State<CmsAccountView> createState() => _CmsAccountViewState();
}

class _CmsAccountViewState extends State<CmsAccountView> {
  final _username = TextEditingController();
  final _password = TextEditingController();
  final _nickname = TextEditingController();
  final _email = TextEditingController();
  final _portrait = TextEditingController();
  final _newPassword = TextEditingController();
  final _confirmPassword = TextEditingController();
  final _initialFocus = FocusNode(debugLabel: 'First account action');
  CmsAccountState? _lastState;
  bool _register = false;
  bool _busyEdit = false;
  _AccountEditor? _editor;
  String? _editMessage;
  String? _validation;

  @override
  void initState() {
    super.initState();
    final account = widget.account;
    account.addListener(_changed);
    _lastState = account.state;
    _focusTv();
    if (account.state == CmsAccountState.initial ||
        account.state == CmsAccountState.signedIn) {
      account.restore();
    }
  }

  @override
  void dispose() {
    widget.account.removeListener(_changed);
    _username.dispose();
    _password.dispose();
    _nickname.dispose();
    _email.dispose();
    _portrait.dispose();
    _newPassword.dispose();
    _confirmPassword.dispose();
    _initialFocus.dispose();
    super.dispose();
  }

  void _changed() {
    final state = widget.account.state;
    if (state != _lastState) {
      _lastState = state;
      _focusTv();
    }
    setState(() {});
  }

  void _focusTv() {
    if (!widget.tv) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted &&
          _initialFocus.context != null &&
          ModalRoute.of(context)?.isCurrent == true) {
        _initialFocus.requestFocus();
      }
    });
  }

  void _toggleMode() {
    _password.clear();
    setState(() {
      _register = !_register;
      _validation = null;
    });
  }

  void _submit() {
    final name = _username.text.trim();
    final password = _password.text;
    final nick = _nickname.text.trim();
    String? error;
    if (name.isEmpty || password.isEmpty) {
      error = '请输入用户名和密码';
    } else if (_register) {
      if (!RegExp(r'^[\u4e00-\u9fa5A-Za-z0-9_]{5,12}$').hasMatch(name)) {
        error = '用户名须为 5–12 位汉字、字母、数字或下划线';
      } else if (!RegExp(r'^[A-Za-z0-9_]{6,18}$').hasMatch(password)) {
        error = '密码须为 6–18 位字母、数字或下划线';
      } else if (nick.length > 30) {
        error = '昵称最多 30 字';
      }
    }
    setState(() => _validation = error);
    if (error != null) return;

    FocusScope.of(context).unfocus();
    _password.clear();
    widget.account.authenticate(
      memberName: name,
      password: password,
      nickName: _register ? nick : null,
      register: _register,
    );
  }

  Future<void> _confirmSignOut(
      {bool local = false, bool allDevices = false}) async {
    final confirm = await showDialog<bool>(
      context: context,
      builder: (context) => _remoteBack(
        context,
        AlertDialog(
          title: Text(local
              ? '从此设备退出？'
              : allDevices
                  ? '退出所有设备？'
                  : '退出登录？'),
          content: local
              ? const Text('服务器可能仍保留此设备的登录状态。')
              : allDevices
                  ? const Text('此账号在所有设备上都需要重新登录。')
                  : null,
          actions: [
            _action('取消', () => Navigator.of(context).pop(false),
                autofocus: widget.tv),
            _action('退出', () => Navigator.of(context).pop(true), primary: true),
          ],
        ),
      ),
    );
    if (!mounted || confirm != true) return;
    _username.clear();
    _password.clear();
    _nickname.clear();
    setState(() {
      _register = false;
      _editor = null;
      _editMessage = null;
      _validation = null;
    });
    if (local) {
      await widget.account.signOutLocally();
    } else {
      await widget.account.signOut(allDevices: allDevices);
    }
  }

  Widget _action(
    String label,
    VoidCallback action, {
    bool primary = false,
    bool autofocus = false,
    FocusNode? focusNode,
  }) {
    if (widget.tv) {
      return TvFocusPill(
        focusNode: focusNode,
        autofocus: autofocus,
        prominent: primary,
        borderRadius: 14,
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
        onSelect: action,
        child: Text(label, style: const TextStyle(fontSize: 20)),
      );
    }
    return primary
        ? FilledButton(onPressed: action, child: Text(label))
        : TextButton(onPressed: action, child: Text(label));
  }

  Widget _field(
    String id,
    String label,
    TextEditingController controller, {
    bool secret = false,
    bool initialFocus = false,
    bool submitOnEnter = false,
  }) {
    if (widget.tv) {
      return AnimatedBuilder(
        animation: controller,
        builder: (context, _) => TvFocusPill(
          focusNode: initialFocus ? _initialFocus : null,
          semanticLabel: label,
          borderRadius: 14,
          onSelect: () =>
              _showRemoteKeyboard(label, controller, secret: secret),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 16),
          child: Row(children: [
            Text(label, style: const TextStyle(fontSize: 20)),
            const SizedBox(width: 16),
            Expanded(
              child: Text(
                secret && controller.text.isNotEmpty
                    ? '••••••'
                    : controller.text,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                textAlign: TextAlign.end,
                style: const TextStyle(fontSize: 18),
              ),
            ),
          ]),
        ),
      );
    }
    return TextField(
      key: ValueKey(id),
      controller: controller,
      obscureText: secret,
      autocorrect: false,
      enableSuggestions: !secret,
      smartDashesType: SmartDashesType.disabled,
      smartQuotesType: SmartQuotesType.disabled,
      textInputAction: secret ? TextInputAction.done : TextInputAction.next,
      onSubmitted: submitOnEnter ? (_) => _submit() : null,
      style: TextStyle(color: settingsInk(context)),
      decoration: InputDecoration(
        labelText: label,
        labelStyle: TextStyle(color: settingsMuted(context)),
        border: const OutlineInputBorder(),
      ),
    );
  }

  Future<void> _showRemoteKeyboard(
    String label,
    TextEditingController controller, {
    required bool secret,
  }) async {
    final value = await showDialog<String>(
      context: context,
      builder: (context) => _remoteBack(
        context,
        _AccountRemoteKeyboard(
            label: label, value: controller.text, secret: secret),
      ),
    );
    if (mounted && value != null) controller.text = value;
  }

  List<Widget> _credentials() => [
        if (_register)
          Text('注册账号',
              style: TextStyle(color: settingsInk(context), fontSize: 24)),
        _field('wj-member-name', '用户名', _username, initialFocus: true),
        if (_register) _field('wj-nickname', '昵称（选填）', _nickname),
        _field('wj-password', '密码', _password,
            secret: true, submitOnEnter: true),
        if (_validation != null)
          Semantics(liveRegion: true, child: Text(_validation!)),
        Wrap(spacing: 14, runSpacing: 10, children: [
          _action(_register ? '注册' : '登录', _submit, primary: true),
          _action(_register ? '返回登录' : '注册账号', _toggleMode),
        ]),
      ];

  List<Widget> _profile(CmsAccountProfile profile) => [
        Text(
          profile.nickName.isEmpty ? profile.memberName : profile.nickName,
          style: TextStyle(
            color: settingsInk(context),
            fontSize: widget.tv ? 32 : 25,
            fontWeight: FontWeight.w700,
          ),
        ),
        IosSettingsGroup(children: [
          IosSettingsRow(title: '用户名', subtitle: profile.memberName),
          if (profile.groupName.isNotEmpty)
            IosSettingsRow(title: '会员组', subtitle: profile.groupName),
          if (profile.points != null)
            IosSettingsRow(title: '积分', subtitle: profile.points.toString()),
          if (profile.email.isNotEmpty)
            IosSettingsRow(title: '邮箱', subtitle: profile.email),
          if (profile.phone.isNotEmpty)
            IosSettingsRow(title: '手机号', subtitle: profile.phone),
        ]),
        if (_editMessage != null)
          Semantics(
            liveRegion: true,
            child: _busyEdit && !widget.tv
                ? BrandLogoLoader(size: 22, label: Text(_editMessage!))
                : Text(_editMessage!),
          ),
        if (!_busyEdit)
          Wrap(spacing: 12, runSpacing: 8, children: [
            _action('编辑资料', _editProfile, focusNode: _initialFocus),
            _action('修改密码', _editPassword),
            _action('退出登录', () => _confirmSignOut()),
            _action('退出所有设备', () => _confirmSignOut(allDevices: true)),
          ]),
      ];

  Future<void> _editProfile() async {
    setState(() {
      _busyEdit = true;
      _editMessage = '正在读取资料…';
    });
    try {
      final profile = await widget.account.loadMemberProfile();
      if (!mounted) return;
      _nickname.text = profile.nickName;
      _email.text = profile.email;
      _portrait.text = profile.portrait;
      setState(() {
        _editor = _AccountEditor.profile;
        _editMessage = null;
      });
    } on Exception {
      if (mounted) setState(() => _editMessage = '暂时无法读取资料，请重试');
    } finally {
      if (mounted) {
        setState(() => _busyEdit = false);
        _focusTv();
      }
    }
  }

  void _editPassword() {
    _clearPasswords();
    setState(() {
      _editMessage = null;
      _editor = _AccountEditor.password;
    });
    _focusTv();
  }

  void _clearPasswords() {
    _password.clear();
    _newPassword.clear();
    _confirmPassword.clear();
  }

  void _closeEditor() {
    _clearPasswords();
    setState(() {
      _editor = null;
      _editMessage = null;
    });
    _focusTv();
  }

  Future<void> _saveEditor() async {
    final editingProfile = _editor == _AccountEditor.profile;
    final nickName = _nickname.text.trim();
    final email = _email.text.trim();
    final portrait = _portrait.text.trim();
    final oldPassword = _password.text;
    final newPassword = _newPassword.text;
    final confirmPassword = _confirmPassword.text;
    String? error;
    if (editingProfile) {
      final uri = Uri.tryParse(portrait);
      if (nickName.isEmpty || nickName.length > 30) {
        error = '请输入 1–30 字的昵称';
      } else if (email.isNotEmpty &&
          !RegExp(r'^[^\s@]+@[^\s@]+$').hasMatch(email)) {
        error = '请输入有效的邮箱';
      } else if (portrait.isNotEmpty &&
          (portrait.length > 500 ||
              uri == null ||
              uri.scheme != 'https' ||
              uri.host.isEmpty ||
              uri.userInfo.isNotEmpty)) {
        error = '请输入有效的 HTTPS 头像地址';
      }
    } else if (oldPassword.isEmpty) {
      error = '请输入原密码';
    } else if (!RegExp(r'^[A-Za-z0-9_]{6,18}$').hasMatch(newPassword)) {
      error = '新密码须为 6–18 位字母、数字或下划线';
    } else if (newPassword != confirmPassword) {
      error = '两次输入的新密码不一致';
    }
    if (error != null) {
      setState(() => _editMessage = error);
      return;
    }
    setState(() {
      _busyEdit = true;
      _editMessage = '正在保存…';
    });
    try {
      if (editingProfile) {
        final current = widget.account.profile;
        final changes = {
          if (nickName != current?.nickName) 'nickName': nickName,
          if (email != current?.email && email.isNotEmpty) 'email': email,
          if (portrait != current?.portrait) 'portrait': portrait,
        };
        if (changes.isNotEmpty)
          await widget.account.updateMemberProfile(changes);
      } else {
        await widget.account.changePassword(
          oldPassword: oldPassword,
          newPassword: newPassword,
          confirmPassword: confirmPassword,
        );
      }
      if (!mounted) return;
      _closeEditor();
      setState(() => _editMessage = editingProfile ? '资料已保存' : '密码已修改');
    } on Exception {
      if (mounted) {
        if (!editingProfile) _clearPasswords();
        setState(() =>
            _editMessage = editingProfile ? '保存失败，请重试' : '修改失败，请检查原密码后重试');
      }
    } finally {
      if (mounted) setState(() => _busyEdit = false);
    }
  }

  List<Widget> _editFields() {
    final editingProfile = _editor == _AccountEditor.profile;
    return [
      Text(editingProfile ? '编辑资料' : '修改密码',
          style: TextStyle(color: settingsInk(context), fontSize: 24)),
      if (editingProfile) ...[
        _field('wj-edit-nickname', '昵称', _nickname, initialFocus: true),
        _field('wj-edit-email', '邮箱', _email),
        _field('wj-edit-portrait', '头像地址', _portrait),
      ] else ...[
        _field('wj-old-password', '原密码', _password,
            secret: true, initialFocus: true),
        _field('wj-new-password', '新密码', _newPassword, secret: true),
        _field('wj-confirm-password', '确认新密码', _confirmPassword, secret: true),
      ],
      if (_editMessage != null)
        Semantics(
          liveRegion: true,
          child: _busyEdit && !widget.tv
              ? BrandLogoLoader(size: 22, label: Text(_editMessage!))
              : Text(_editMessage!),
        ),
      if (!_busyEdit)
        Wrap(spacing: 12, runSpacing: 8, children: [
          _action('保存', _saveEditor, primary: true),
          _action('取消', _closeEditor),
        ]),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final account = widget.account;
    final body = switch (account.state) {
      CmsAccountState.initial || CmsAccountState.working => <Widget>[
          Semantics(
            liveRegion: true,
            child: widget.tv
                ? const Text('正在处理…')
                : const BrandLogoLoader(size: 24, label: Text('正在处理…')),
          ),
        ],
      CmsAccountState.signedOut => _credentials(),
      CmsAccountState.signedIn =>
        _editor == null ? _profile(account.profile!) : _editFields(),
      CmsAccountState.retryRestore => <Widget>[
          Wrap(spacing: 14, runSpacing: 10, children: [
            _action('重试', account.restore,
                primary: true, focusNode: _initialFocus),
            _action('退出登录', () => _confirmSignOut()),
          ]),
        ],
      CmsAccountState.retrySignOut => <Widget>[
          Wrap(spacing: 14, runSpacing: 10, children: [
            _action('重试', account.signOut,
                primary: true, focusNode: _initialFocus),
            _action('从此设备退出', () => _confirmSignOut(local: true)),
          ]),
        ],
    };

    return ConstrainedBox(
      constraints: BoxConstraints(maxWidth: widget.tv ? 760 : 520),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (account.message != null)
            Padding(
              padding: const EdgeInsets.only(bottom: 16),
              child: Semantics(
                liveRegion: true,
                child: Text(account.message!,
                    style: TextStyle(color: settingsInk(context))),
              ),
            ),
          for (final child in body)
            Padding(padding: const EdgeInsets.only(bottom: 16), child: child),
        ],
      ),
    );
  }
}

enum _AccountEditor { profile, password }

Future<String?> editCmsTvText(
  BuildContext context,
  String label,
  String value, {
  bool secret = false,
  int maxLength = 128,
}) =>
    showDialog<String>(
      context: context,
      builder: (context) => _remoteBack(
        context,
        _AccountRemoteKeyboard(
            label: label, value: value, secret: secret, maxLength: maxLength),
      ),
    );

/// Account input stays editable with a hardware or system keyboard. Remote-only
/// users can enter Latin characters and digits through the focusable buttons.
class _AccountRemoteKeyboard extends StatefulWidget {
  final String label;
  final String value;
  final bool secret;
  final int maxLength;

  const _AccountRemoteKeyboard({
    required this.label,
    required this.value,
    required this.secret,
    this.maxLength = 128,
  });

  @override
  State<_AccountRemoteKeyboard> createState() => _AccountRemoteKeyboardState();
}

class _AccountRemoteKeyboardState extends State<_AccountRemoteKeyboard> {
  late final _value = TextEditingController(text: widget.value);
  bool _uppercase = false;
  static const _letters = 'abcdefghijklmnopqrstuvwxyz0123456789_@./:-';

  @override
  void dispose() {
    _value.dispose();
    super.dispose();
  }

  void _add(String character) {
    if (_value.text.length < widget.maxLength) _value.text += character;
  }

  void _backspace() {
    if (_value.text.isNotEmpty) {
      _value.text = _value.text.characters.skipLast(1).toString();
    }
  }

  @override
  Widget build(BuildContext context) {
    Widget key(String label, VoidCallback select, {bool autofocus = false}) =>
        TvFocusPill(
          borderRadius: 12,
          autofocus: autofocus,
          onSelect: select,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
          child:
              Center(child: Text(label, style: const TextStyle(fontSize: 19))),
        );
    final letters = _uppercase ? _letters.toUpperCase() : _letters;
    return Dialog(
      key: const ValueKey('wj-tv-keyboard'),
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 860),
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            TextField(
              controller: _value,
              maxLength: widget.maxLength,
              obscureText: widget.secret,
              autocorrect: false,
              enableSuggestions: !widget.secret,
              textInputAction: TextInputAction.done,
              onSubmitted: (value) => Navigator.of(context).pop(value),
              decoration: InputDecoration(
                labelText: widget.label,
                border: const OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 16),
            GridView(
              shrinkWrap: true,
              physics: const NeverScrollableScrollPhysics(),
              gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: 10,
                mainAxisSpacing: 8,
                crossAxisSpacing: 8,
                mainAxisExtent: 56,
              ),
              children: [
                for (var i = 0; i < letters.length; i++)
                  key(letters[i], () => _add(letters[i]), autofocus: i == 0),
              ],
            ),
            const SizedBox(height: 16),
            Wrap(spacing: 12, runSpacing: 12, children: [
              key(_uppercase ? '小写' : '大写',
                  () => setState(() => _uppercase = !_uppercase)),
              key('删除', _backspace),
              if (!widget.secret) key('空格', () => _add(' ')),
              key('取消', () => Navigator.of(context).pop()),
              key('完成', () => Navigator.of(context).pop(_value.text)),
            ]),
          ]),
        ),
      ),
    );
  }
}
