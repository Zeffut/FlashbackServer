# Changelog

## 1.3.0

- Added Paper and Purpur support for Minecraft 26.4 and 26.4.1.
- Fixed recordings stopping on player death (thanks to @Erani0 in PR #21).
- Captured movement in clips and restored keyframe updates after respawn.
- Made recording and clip lifecycles and packet capture thread-safe. Shutdown now waits for pending saves.
- Moved `/replay verify` off the server thread and added structural checks alongside packet decoding.
- Hardened replay decoding against corrupt lengths and missing metadata.

## 1.2.4

Previous release.
