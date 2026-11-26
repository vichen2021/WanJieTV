// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

const _dnsLabel = r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?';
// Validate the raw origin before Uri normalizes dot segments and escaping.
final _originPattern = RegExp(
  '^https://(?:$_dnsLabel(?:\\.$_dnsLabel)*\\.?'
  r'|\[[0-9a-f:.]+\])(?::[0-9]{1,5})?/?$',
  caseSensitive: false,
);

Uri? parseCmsOrigin(String origin) {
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
  return Uri.parse(uri.origin);
}
