# Security Policy

## Supported versions

Only the latest release on the
[Releases page](https://github.com/alexmit880-ops/enginex_android/releases)
is supported with security fixes. Older versions are not patched — please
update before reporting.

| Version | Supported |
| ------- | --------- |
| Latest release (0.2.x) | ✅ |
| Older | ❌ |

## Reporting a vulnerability

Please **do not** open a public issue for security problems.

Report privately by email: **alexmit880@gmail.com**

Please include:

- the affected build (Full or Store) and app version,
- a description of the problem and its impact,
- steps to reproduce, logs or a proof of concept if you have them.

What to avoid: license keys, API secrets and personal data of other users
(this is a single-maintainer project, reports are handled on a best-effort
basis, usually within a few days).

## Scope notes

Areas of particular interest:

- the offline license verification (`libexguard.so`, native ECDSA check,
  APK signing-certificate binding),
- handling of user-supplied playlists and media URLs (IPTV/M3U parsing),
- local data storage (favorites, library sync files).

EngineX contains no ads and no third-party trackers. It does not host or
collect user content; streams are fetched directly from the public sources
the user chooses in the app.
