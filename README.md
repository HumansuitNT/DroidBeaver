# DroidBeaver — Mobile DBeaver / SQL Database Client for Android

[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)](https://github.com/HumansuitNT/DroidBeaver/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

> **A full-featured, native Android database manager & SQL client inspired by DBeaver** — supporting **MySQL, MariaDB, PostgreSQL, MS SQL Server, Redis, and local SQLite** with SSH tunneling, a 120Hz Skia Canvas data grid (with Freeze & Hide columns), Server Monitor (`PROCESSLIST` + `KILL`), Schema Diff, ER diagrams, full CRUD with Undo/Audit Log, CSV/JSON/SQL import & export, Full Settings, 1-tap GitHub Auto-Update, and hardware-backed Android Keystore encryption.
>
> **Полноценный мобильный аналог DBeaver для Android** — нативный клиент баз данных с поддержкой **MySQL, MariaDB, PostgreSQL, MS SQL Server, Redis и локальных SQLite**, SSH-туннелированием, плавной таблицей 120 Гц (с закреплением и скрытием колонок), Монитором сервера (`PROCESSLIST` + `KILL`), Schema Diff, ER-диаграммами, откатом изменений (Undo), полноценными Настройками, автообновлением в 1 клик с GitHub и шифрованием паролей в Android Keystore.

---

## Download APK / Скачать готовый APK

Download the latest signed APK directly from **[GitHub Releases](https://github.com/HumansuitNT/DroidBeaver/releases/latest)** (`DroidBeaver-v4.0.0.apk`, Android 8.0+).

Скачать готовый APK для установки на телефон можно в разделе **[GitHub Releases](https://github.com/HumansuitNT/DroidBeaver/releases/latest)** (`DroidBeaver-v4.0.0.apk`, Android 8.0+).

---

## English — Key Features

### Supported Databases
- **MySQL & MariaDB** — direct TCP connection via Android-compatible JDBC 4.0 driver, SSL/TLS, auto-reconnect on mobile networks, `zeroDateTimeBehavior=convertToNull`.
- **PostgreSQL** — direct JDBC connection with `stringtype=unspecified` for seamless typed CRUD and SSL support.
- **SQLite** — open any `.db` / `.sqlite` file from phone storage, create new empty databases, or explore the built-in **Demo Shop** database out of the box.
- **SSH Tunneling** — connect securely to private VPS databases over SSH (password or PEM/OpenSSH private key).

### Data Grid, Search & Analytics
- **Locked 120Hz Canvas Data Grid** — custom Skia `nativeCanvas` row rendering (1 Canvas node per row instead of dozens of Compose nodes) + automatic high-refresh-rate display mode (`preferredDisplayModeId`).
- **Server-Side Full-Table Search** — search across **all rows** in the database (not just the current page), with a **Column Scope Picker** to search in 1, 2, or all columns + advanced SQL `WHERE` filter.
- **Full CRUD & Row Inspector** — tap any cell to edit or set `NULL`; long-press a row for the vertical **Row Inspector** with automatic **JSON pretty-print**, **HTML preview**, and **Unix Timestamp → human date** decoding.
- **Multi-Select Bulk Actions** — select multiple rows to export or bulk-delete.
- **Column Statistics** — long-press any column header for instant `COUNT(*)`, `NOT NULL`, `NULL`, `DISTINCT`, `MIN`, `MAX`, `AVG`.
- **Import & Export** — export tables or SQL results to **CSV, JSON, SQL `INSERT`**; import **CSV, JSON, or `.sql` dumps** with a live progress bar.

### Desktop-Class SQL Editor
- **Multi-Tab Workspace** — keep multiple tables and SQL consoles open simultaneously.
- **Live SQL Syntax Highlighting & Autocomplete** — suggests table names, column names, SQL keywords, and functions as you type.
- **Multi-Statement Execution & Run Selection** — run multiple `;`-separated queries with separate `Result 1 / Result 2` tabs, or highlight a fragment to run only the selection.
- **SQL Beautifier, EXPLAIN & Cancel** — one-tap query formatting, execution plan inspection (`EXPLAIN` / `EXPLAIN QUERY PLAN`), and a **Cancel** button to abort long-running queries.
- **Instant SQL Charts** — visualize numeric SQL query results as **Bar** or **Line** charts directly on your phone.
- **Query History & Saved Scripts** — bookmark frequently used queries.

### Visual Tools & Customization
- **Interactive ER Diagram** — pan & zoom visual schema graph showing tables, `PK`/`FK` columns, and Foreign Key relationship arrows.
- **GUI Table Creator** — visually build `CREATE TABLE` schemas without writing SQL.
- **Dark IDE & Light Themes** + configurable font size (`10sp – 16sp`).

### Production Safety & Security
- **Undo / Rollback & Audit Log** — every `UPDATE`, `INSERT`, and `DELETE` is logged with one-tap rollback (generates reverse `INSERT` / `UPDATE` / `DELETE`).
- **3-Step Delete Confirmation** — triple confirmation (`1/3 → 2/3 → 3/3`) on all destructive actions (deleting rows, connections, scripts, or running `DELETE` / `DROP` / `TRUNCATE` SQL).
- **Android Keystore AES-256-GCM Encryption** — all DB passwords, SSH passwords, and private keys are encrypted at rest.
- **Biometric & PIN App Lock** — protect access with Fingerprint / FaceID + fallback PIN.
- **Read-Only Mode & Environment Tags** — mark production databases with `Read-Only` protection and color-coded `PROD` / `STAGING` / `DEV` / `LOCAL` banners.

---

## Русский — Возможности приложения

### Поддерживаемые СУБД и подключения
- **MySQL / MariaDB, PostgreSQL и локальный SQLite** (открытие `.db`/`.sqlite` файлов, создание новых БД, встроенная демо-база **Demo Shop**).
- **SSH-туннелирование** (пароль или приватный ключ PEM/OpenSSH) и **SSL/TLS**.
- **Тест подключения** с отображением версии сервера и автопереподключение при обрыве мобильной сети.

### Таблицы, поиск и аналитика
- **Плавная прокрутка 120 Гц** — строки таблицы рисуются напрямую через аппаратный Skia Canvas без лагов даже на широких таблицах.
- **Поиск по ВСЕМ строкам таблицы** прямо на стороне БД с выбором конкретных колонок (1, 2 или все колонки) + ручной фильтр `WHERE` и лимит `50 / 100 / 500 / 1000`.
- **Полноценный CRUD и карточка строки (Row Inspector)** — вертикальное редактирование всех полей, автоформатирование **JSON**, превью **HTML** и автоматическая расшифровка **Unix Timestamp** в дату.
- **Массовый выбор (Multi-Select)** — экспорт или удаление сразу нескольких выбранных строк.
- **Статистика по колонке** — долгий тап по заголовку колонки показывает `COUNT`, `NOT NULL`, `NULL`, `DISTINCT`, `MIN`, `MAX`, `AVG`.
- **Импорт и экспорт** — экспорт в **CSV / JSON / SQL INSERT**, импорт **CSV / JSON** в таблицу и выполнение **`.sql` дампов** с прогресс-баром.

### SQL-редактор уровня ПК
- **Несколько открытых вкладок** (таблицы и SQL-консоли одновременно).
- **Подсветка синтаксиса и автодополнение** имён таблиц, колонок и SQL-операторов.
- **Выполнение выделенного фрагмента (Run Selection)** и **нескольких запросов через `;`** с вкладками `Result 1`, `Result 2`.
- **SQL Beautifier**, анализ плана **`EXPLAIN`**, кнопка **«Отменить» (Cancel)** для прерывания тяжёлых запросов и **быстрые графики** (столбчатые / линейные) прямо из SQL-результата.
- **История запросов и сохранённые скрипты**.

### Визуальные инструменты и защита продакшена
- **Интерактивная ER-диаграмма** связей таблиц (Foreign Keys) с зумом и перетаскиванием.
- **GUI-конструктор создания таблиц** (`CREATE TABLE`) без ручного SQL.
- **Откат изменений (Undo) + Аудит-журнал** — возврат удалённых строк и изменённых ячеек в один клик.
- **Тройное подтверждение удаления (1/3 → 2/3 → 3/3)** для строк, подключений, скриптов и опасных SQL (`DELETE` / `DROP` / `TRUNCATE`).
- **Шифрование паролей в Android Keystore (AES-256-GCM)**, вход по **Биометрии (отпечаток / FaceID) и PIN**.
- **Режим «Только чтение» (Read-Only)** и цветные метки окружения (`PROD`, `STAGING`, `DEV`, `LOCAL`).
- **Тёмная IDE / светлая тема** и настройка размера шрифта.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language & UI | Kotlin 1.9, Jetpack Compose (Material 3), Skia Canvas |
| Database Drivers | Android `SQLiteDatabase`, `mysql-connector-java:5.1.49`, `postgresql:42.2.27.jre7` |
| SSH Tunneling | `com.github.mwiede:jsch:0.2.18` |
| Security | Android Keystore (`AES/GCM/NoPadding`), `androidx.biometric:biometric` |
| Architecture | MVVM (`StateFlow`, Kotlin Coroutines) |

## Build from Source / Сборка из исходников

```bash
git clone https://github.com/HumansuitNT/DroidBeaver.git
cd DroidBeaver
# Make sure JDK 17 and Android SDK (API 34) are configured in local.properties
./gradlew assembleRelease
```

The built APK will be located at `app/build/outputs/apk/release/app-release.apk`.

## License

MIT License — see [LICENSE](LICENSE).
