# AGENTS.md — DroidBeaver Context & Engineering Guide

This file provides architectural context, conventions, and invariants for AI agents and developers working on **DroidBeaver** in future sessions.

## 1. Project Overview
- **App**: DroidBeaver (`com.droidbeaver.app`) — Mobile DBeaver & SQL Database Client for Android (PostgreSQL, MySQL, MariaDB, MS SQL Server, SQLite, Redis).
- **Stack**: Kotlin `2.0.21` (K2 + `org.jetbrains.kotlin.plugin.compose` with Strong Skipping), AGP `8.6.1`, Gradle `8.8`, Jetpack Compose (BOM `2024.10.01`, Material 3), Coroutines `1.9.0`, `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, Java 17 target.
- **No Hilt/Room**: Lightweight architecture with a single `MainViewModel` (`AndroidViewModel`), `ConnectionStorage` (`SharedPreferences` + `SecureVault`), and `SessionFactory` creating `DatabaseSession` implementations.

## 2. Gradle Product Flavors (`distribution`)
Always keep `github` and `play` flavors cleanly separated:
- **`github`** (`BuildConfig.SELF_UPDATE_ENABLED = true`):
  - Contains `app/src/github/AndroidManifest.xml` with `REQUEST_INSTALL_PACKAGES`.
  - Contains `app/src/github/java/com/droidbeaver/app/data/AppUpdater.kt` (GitHub Releases 1-click updater).
  - Enforces HTTPS host allowlist (`github.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`), optional `.sha256` checksum verification, APK signing certificate verification (`PackageManager.GET_SIGNING_CERTIFICATES`) against the currently installed app, and `canRequestPackageInstalls()` check before launching install.
- **`play`** (`BuildConfig.SELF_UPDATE_ENABLED = false`):
  - No `REQUEST_INSTALL_PACKAGES` permission (Google Play compliant).
  - Uses no-op stub `app/src/play/java/com/droidbeaver/app/data/AppUpdater.kt`.
  - Update UI in `SettingsScreen` and auto-check in `MainActivity` / `MainViewModel` are gated by `BuildConfig.SELF_UPDATE_ENABLED`.

### Common Build & Test Commands
```bash
# Compile both flavors
gradle :app:compileGithubDebugKotlin :app:compilePlayDebugKotlin --no-daemon

# Run all unit tests for both flavors
gradle :app:testGithubDebugUnitTest :app:testPlayDebugUnitTest --no-daemon

# Build release APKs
gradle :app:assembleGithubRelease :app:assemblePlayRelease --no-daemon
```
CI workflow: `.github/workflows/auto-release.yml` builds `:app:assembleGithubRelease` and uploads both `DroidBeaver-<tag>.apk` and `DroidBeaver-<tag>.apk.sha256`.

## 3. Database Drivers & Encoding Rules
- **PostgreSQL**: `org.postgresql:postgresql:42.7.5` (`charSet=UTF-8`, URL-encoded DB name).
- **MySQL & MariaDB**: `org.mariadb.jdbc:mariadb-java-client:3.5.1` (`org.mariadb.jdbc.Driver` with `jdbc:mariadb://...`, `permitMysqlScheme=true`, `utf8mb4` session variables + `SET NAMES utf8mb4` after connect). Note: Do NOT strip `META-INF/services/org.mariadb.jdbc.plugin.*` in `packaging.resources.excludes`.
- **MS SQL Server**: `net.sourceforge.jtds:jtds:1.3.1` (`sendStringParametersAsUnicode=true;charset=UTF-8`).
- **SQLite**: Android `SQLiteDatabase` (opens `OPEN_READONLY` when `config.readOnly == true`; Cyrillic/Unicode case-insensitive search falls back to Kotlin `lowercase()` filtering because SQLite `LIKE` is ASCII-only).
- **Redis**: Custom RESP2 TCP/TLS client (`RedisDatabaseSession.kt`, UTF-8 byte-length framing, per-command socket cleanup on `IOException`).
- **Unicode / Cyrillic Invariants**:
  - Never use ASCII-only `[A-Za-z0-9_]` regexes for SQL identifiers, autocomplete, or filename sanitization — always use `[\p{L}\p{N}_]`. Android rejects the Pattern.UNICODE_CHARACTER_CLASS flag, so omit it.
  - CSV export (`DataExporter.toCsv`) emits UTF-8 BOM (`\uFEFF`) for Excel compatibility; `DataImporter.decodeTextBytes` auto-detects UTF-8 / UTF-16LE/BE BOM / CP1251 fallback; `parseCsv` strips BOM before parsing and auto-detects `;` vs `,`.
  - Always use `Locale.US` with `String.format` for numeric formatting.

## 4. Security Architecture
- **Android Keystore & Backups (`SecureVault.kt`, `AndroidManifest.xml`, `res/xml/`)**:
  - `android:allowBackup="false"` plus `data_extraction_rules.xml` and `backup_rules.xml` excluding `droidbeaver_prefs.xml` prevent restoring orphaned ciphertexts without the hardware Keystore key.
  - `SecureVault.encrypt()` fails closed (never falls back to plaintext).
  - `SecureVault.decrypt()` sets `SecureVault.keyResetDetected = true` on `AEADBadTagException` / invalidated keys; `MainViewModel.refreshSavedData()` surfaces `vaultKeyResetWarning` and clears `lockEnabled` if the encrypted PIN was lost so the user is never locked out.
  - `BackupManager.kt` writes `DROIDBEAVER_BACKUP_V2:` (PBKDF2-HMAC-SHA256, 210,000 iterations) while maintaining read compatibility with V1 (65,536 iterations).
- **SSH Tunnel TOFU (`SshTunnelManager.kt`, `ConnectionStorage.kt`, `SecurityComponents.kt`)**:
  - Uses `com.github.mwiede:jsch:0.2.26` with a custom `HostKeyRepository` (NEVER `StrictHostKeyChecking=no`).
  - Computes `SHA256:<base64>` host key fingerprints.
  - Unknown host throws `SshHostKeyException.UnknownHost` -> UI shows TOFU confirmation dialog and persists on accept.
  - Changed host key throws `SshHostKeyException.KeyMismatch` -> UI shows red MitM warning dialog comparing old vs new fingerprints.
  - Saved hosts can be viewed/removed in `SettingsScreen` -> Trusted SSH Hosts.
- **Screen Protection (`FLAG_SECURE`)**:
  - Controlled by `AppSettings.screenProtection` (toggle in `SettingsScreen`, also active whenever `isAppLocked == true`).
  - Applied to `MainActivity.window` AND to sensitive `AlertDialog` windows via `SecureDialogWindow(enabled)` (`DialogWindowProvider`), since Compose `AlertDialog` uses a separate window.

## 5. SQL Lexer & Safe Undo
- **SQL Lexer (`DataImporter.kt`)**:
  - `splitSqlStatements` is a state-machine lexer supporting `'...'` (`''` and `\'`), `"..."`, `` `...` ``, `--`, `#`, `/* ... */`, PostgreSQL dollar quotes (`$$...$$`, `$tag$...$tag$`), and skipping trailing comment-only chunks.
  - `isWriteSql` and `SqlHighlighter.isDestructiveSql` strip comments and string literals first so `SELECT 'DROP TABLE x'` never false-positives.
  - `MainViewModel.executeSql` stops on the first statement error (`for` + `break`, never `return@forEachIndexed`) and runs per-tab `sqlJobs`.
- **Undo & Table Safety (`TableUndoSafety` in `DatabaseModels.kt`, `MainViewModel`, `JdbcDatabaseSession`, `SqliteDatabaseSession`)**:
  - Undo is **always enabled** (`isUndoEnabled = true`) for all tables, including tables with `ON DELETE CASCADE`, triggers, or `GENERATED`/`AUTO_INCREMENT`/`IDENTITY` columns.
  - On `DELETE` undo, `MainViewModel.undoAuditEntry` first tries full `insertRow` (preserving explicit PKs) and automatically falls back to excluding `isGenerated` / `isAutoIncrement` columns if rejected by the DB.
  - `TableDataTab` surfaces any table caveats via a compact, unobtrusive expandable `ⓘ` info chip rather than blocking Undo.

## 6. Key File Map
- `app/src/main/java/com/droidbeaver/app/MainActivity.kt` — Activity entry, `FLAG_SECURE`, edge-to-edge bar contrast, Keystore reset & Update dialogs.
- `app/src/main/java/com/droidbeaver/app/model/DatabaseModels.kt` — All data models, `AppSettings`, `TableUndoSafety`, `KnownHostEntry`, `AuditLogEntry`.
- `app/src/main/java/com/droidbeaver/app/data/` — `SecureVault`, `ConnectionStorage`, `BackupManager`, `ConnectionUriParser`, `DataExporter`, `DataImporter`.
- `app/src/github/.../AppUpdater.kt` & `app/src/play/.../AppUpdater.kt` — Flavor-specific updater / stub.
- `app/src/main/java/com/droidbeaver/app/engine/` — `DatabaseSession`, `JdbcDatabaseSession`, `SqliteDatabaseSession`, `RedisDatabaseSession`, `SshTunnelManager`, `SessionFactory`, `DemoDatabaseSeeder`.
- `app/src/main/java/com/droidbeaver/app/ui/` — `MainViewModel`, `L10n`, `SqlHighlighter`, `theme/Theme.kt`, `components/HyperOsMotion.kt` (HyperOS 4 tactile 3D press-tilt, bounce & container morph dialogs/sheets), `components/SecurityComponents.kt`, `components/TripleDeleteDialog.kt`, `screens/*.kt`.
- `app/src/test/java/com/droidbeaver/app/` — Unit tests (`SqlLexerAndImporterTest`, `SqlHighlighterTest`, `UriAndExporterTest`, `UndoSafetyTest`).
