# DroidBeaver Pro — Mobile DBeaver & SQL Database Client for Android

[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026–35)-3DDC84?logo=android&logoColor=white)](https://github.com/HumansuitNT/DroidBeaver/releases/latest)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%20(K2)-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

> **DroidBeaver** is a free, open-source, native **DBeaver alternative for Android** and full-featured **SQL database client for phone & tablet**. Connect directly to **MySQL, MariaDB, PostgreSQL, MS SQL Server, Redis, and local SQLite** with **SSH tunneling (TOFU SHA-256)**, TLS verification (`verify-full` / `verify-ca`), a 120Hz Skia Canvas data grid, ER diagrams, Server Monitor, Schema Diff, SQL Editor, Undo/Audit Log, CSV/JSON/SQL import & export, Biometric Lock, `FLAG_SECURE` screen protection, and Android Keystore encryption.
>
> **DroidBeaver (DBeaver для Android / БД для телефона)** — бесплатный открытый мобильный **SQL-клиент и менеджер баз данных для Android**. Подключение к **MySQL, MariaDB, PostgreSQL, MS SQL Server, Redis и локальному SQLite** прямо со смартфона: **SSH-туннель с проверкой хоста (TOFU SHA-256)**, TLS (`verify-full` / `verify-ca`), плавная таблица 120 Гц, редактор SQL с подсветкой и автодополнением (включая кириллицу/Unicode), ER-диаграммы, монитор сервера (`PROCESSLIST` + `KILL`), сравнение схем, откат изменений (Undo), импорт/экспорт CSV/JSON/SQL, защита экрана `FLAG_SECURE`, биометрия и шифрование в Android Keystore.

---

## Download APK / Скачать APK

- **Latest signed APK (Android 8.0+):** **[GitHub Releases](https://github.com/HumansuitNT/DroidBeaver/releases/latest)** (with `.sha256` checksum verification)
- **Landing page / Сайт проекта:** **[https://humansuitnt.github.io/DroidBeaver/](https://humansuitnt.github.io/DroidBeaver/)**

Скачать свежую подписанную сборку **`DroidBeaver.apk`** для Android можно напрямую в разделе **[GitHub Releases](https://github.com/HumansuitNT/DroidBeaver/releases/latest)**. Встроенное автообновление (в варианте `github`) проверяет контрольную сумму **SHA-256** и **сертификат подписи APK** перед установкой.

---

## Русский — DBeaver на Android / SQL-клиент для телефона

Если вы ищете **DBeaver для Android**, **SQL-клиент на телефон**, **редактор SQLite для Android**, **клиент MySQL / MariaDB / PostgreSQL / Redis / MSSQL на смартфон** или удобный инструмент администратора БД в дороге — DroidBeaver закрывает эти задачи нативно без рекламы и подписок.

### Поддерживаемые базы данных
- **MySQL и MariaDB** — современный драйвер `mariadb-java-client:3.5.1` с поддержкой MySQL 5.7/8.x/8.4, `caching_sha2_password`, `utf8mb4` и кириллицы/эмодзи.
- **PostgreSQL** — драйвер `postgresql:42.7.5`, UTF-8, dollar-quoting (`$$ ... $$`), настройка режимов TLS (`prefer`, `require`, `verify-ca`, `verify-full`).
- **MS SQL Server** — `jtds:1.3.1` с поддержкой Unicode (`sendStringParametersAsUnicode=true`).
- **SQLite** — открытие локальных `.db` / `.sqlite` файлов без перезаписи старых копий, проверка заголовка SQLite, создание новых БД, встроенная демо-база **Demo Shop**, режим `Read-Only` и регистронезависимый поиск по кириллице.
- **Redis** — нативный RESP2-клиент с изоляцией логических баз (`db0..dbN`), безопасной работой с типами (`string` с `KEEPTTL`, `hash`, `list`, `set`, `zset`).
- **SSH-туннель** — обновлённый `mwiede/jsch:0.2.26` с **TOFU (Trust On First Use)**: проверка SHA-256 отпечатка сервера и предупреждение о возможной MitM-атаке при смене ключа.

### Работа с данными и таблицами
- **Плавная таблица 120 Гц** — рендер строк через Skia Canvas, закрепление и скрытие колонок, правое выравнивание чисел.
- **Серверный поиск и фильтры** — поиск по всем строкам, выбор конкретных колонок, SQL `WHERE` и пресеты фильтров.
- **Безопасное редактирование и Undo** — атомарный `UPDATE` нескольких полей, проверка затронутых строк в транзакции, возврат сгенерированных ключей (`INSERT` Undo строго по PK), защита от подмены строки при автообновлении, предупреждение о `BLOB`, откат с журналом аудита.
- **Экспорт и импорт** — экспорт **текущей страницы, выделенных строк или всех строк по фильтру** в **CSV (с UTF-8 BOM для Excel), JSON и SQL `INSERT`**; импорт CSV/JSON/SQL с автоопределением кодировки (**UTF-8 / UTF-16 / CP1251**) и разделителя (`,` / `;`).
- **Статистика по колонкам** — `COUNT`, `NOT NULL`, `NULL`, `DISTINCT`, `MIN`, `MAX`, `AVG`.

### SQL-редактор и визуальные инструменты
- **Умный SQL-лексер** — корректно разбивает мульти-запросы с учётом кавычек (`'...'`, `"..."`, `` `...` ``), комментариев (`--`, `#`, `/* ... */`) и PostgreSQL `$$ ... $$`.
- **Подсветка и автодополнение с Unicode/кириллицей** — адаптивные светлая и тёмная темы, запуск всего скрипта, выделения или команды под курсором, `SQL Beautifier`, `EXPLAIN`, отмена запроса по вкладке, быстрые графики.
- **ER-диаграммы, Монитор сервера и сравнение схем** — масштабируемый граф связей, просмотр и завершение процессов, диалект-зависимые шаблоны (`TOP` для MSSQL, кавычки и схема).

### Безопасность
- **Android Keystore (`AES-256-GCM`)** — без тихого fallback на открытый текст, с `allowBackup="false"` и `data_extraction_rules.xml` / `backup_rules.xml`.
- **Защита экрана (`FLAG_SECURE`)** — скрытие паролей, SSH-ключей и данных таблиц от скриншотов и превью в списке недавних приложений (включается в Настройках).
- **Биометрия и PIN**, **Read-Only режим**, метки `PROD / STAGING / DEV / LOCAL`, зашифрованный бэкап профилей и скриптов (`PBKDF2-HMAC-SHA256`, 210 000 итераций).

---

## English — Key Features

- **Databases:** MySQL & MariaDB (`mariadb-java-client:3.5.1`, `utf8mb4`, `caching_sha2_password`), PostgreSQL (`42.7.5`, configurable `sslmode`), MS SQL Server (`jtds:1.3.1`), Redis (RESP2 with logical DB isolation & `KEEPTTL`), and local SQLite (safe non-overwriting import, header validation, Cyrillic case-insensitive search).
- **SSH Tunneling:** `com.github.mwiede:jsch:0.2.26` with **TOFU SHA-256** host key verification, MitM mismatch alerts, and trusted-hosts manager in Settings.
- **Safe Data Grid & CRUD:** 120Hz Skia Canvas grid, freeze/hide columns, row inspector with JSON/HTML/timestamp preview, single-row transactional write guards, atomic multi-column `UPDATE`, PK-verified `INSERT` Undo, BLOB safety, audit log, and auto-refresh pause while editing dialogs are open.
- **SQL Editor:** State-machine lexer (`;`, quotes, comments, PostgreSQL `$$...$$`), Unicode/Cyrillic syntax highlighting & cursor-aware autocomplete, Run Selection / Run at Cursor, multi-result tabs, `EXPLAIN`, per-tab cancellation, SQL beautifier, history, saved scripts, and charts.
- **Import / Export:** Export page, selection, or all filtered rows to CSV (with UTF-8 BOM), JSON, or dialect-aware SQL `INSERT`; import CSV/JSON/SQL with UTF-8/UTF-16/CP1251 detection and `;`/`,` auto-detection.
- **Security & Distribution:** Hardware-backed Keystore encryption, `allowBackup="false"`, backup extraction exclusions, `FLAG_SECURE` screen protection toggle, biometric/PIN lock, `V2` encrypted backups, and separate **`github`** (signed SHA-256 self-updater) vs **`play`** (no `REQUEST_INSTALL_PACKAGES`) Gradle flavors.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language & UI | Kotlin `2.0.21` (K2 + Compose Compiler plugin), Jetpack Compose (Material 3), AGP `8.6.1`, API `26–35` |
| Database Drivers | Android `SQLiteDatabase`, `org.mariadb.jdbc:mariadb-java-client:3.5.1`, `org.postgresql:postgresql:42.7.5`, `net.sourceforge.jtds:jtds:1.3.1`, custom Redis RESP2 |
| SSH Tunneling | `com.github.mwiede:jsch:0.2.26` (TOFU SHA-256) |
| Security | Android Keystore (`AES/GCM/NoPadding`), `androidx.biometric:biometric:1.1.0`, `FLAG_SECURE` |
| Flavors | `github` (self-update with SHA-256 + cert check) & `play` (Google Play compliant) |

## Build & Test from Source / Сборка и тесты

```bash
git clone https://github.com/HumansuitNT/DroidBeaver.git
cd DroidBeaver

# Run unit tests for both flavors
gradle :app:testGithubDebugUnitTest :app:testPlayDebugUnitTest --no-daemon

# Build release APKs
gradle :app:assembleGithubRelease :app:assemblePlayRelease --no-daemon
```

## License

MIT License — see [LICENSE](LICENSE).
