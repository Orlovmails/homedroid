# Homedroid для Android 5.1: runbook порта

Неофициальный порт [Homedroid](https://github.com/sudiptacmd/homedroid) (GPL-3.0) на Android 5.1
(API 22). Оригинал требует Android 8 (API 26). Этот документ описывает, что изменено, как это
собрать и проверить и что ещё не сделано.

- Репозиторий порта: `Orlovmails/homedroid-android-5.1`, ветка `android-5.1` (по умолчанию).
- Оригинал: remote `upstream` (`sudiptacmd/homedroid`), ветка `main`.
- Порт ответвлён от upstream `c6e40fa` (версия 2.0.1, 17.12.2026).
- Тестовый телефон: Lenovo P1ma40 (Vibe P1m), MediaTek MT6735M, 2 GB RAM, ядро 3.10.65,
  64-битный userspace (arm64-v8a), root через KingRoot.

## 1. Что сделано (по коммитам)

| Коммит | Что изменено |
|---|---|
| `a745197` | **Основной порт.** `minSdk` 26 → 22. `Compat.kt`: обёртки над API, которых нет в Android 5 (системные сервисы, foreground service, каналы уведомлений, разрешения, `Process`, сеть, фонарик, подсказки, локали). `CompletableFuture.kt`: своя реализация (в Android она с API 24). Desugaring для `java.time` и `java.nio.file`. Хранилище, отпечаток пальца, авторазмер текста, drag and drop, иконка без adaptive icon. **`SecretStore` ниже API 23 хранит секреты открытым текстом** (в Android 5 нет AES в keystore). Нативные сборки на API 21, `ifaddrs_compat` для proot. |
| `8266c60` | **Запуск демонов.** В Android 5 нет `/system/bin/setsid`: добавлен свой `libsetsid.so`, который форкается, чтобы `Process.waitFor()` не зависал (Android 5 ждёт детей через `waitpid(0)`). PID читается из `Process.toString()`. Caddy без `dirname`. |
| `0df5053` | **Установка модулей.** В системном хранилище сертификатов Android 5 нет ISRG Root X1 (Let's Encrypt), поэтому загрузки падали. В приложение вшиты корневые сертификаты Mozilla (`assets/cacert.pem`), ниже API 25 цепочка принимается, если её принимает система или этот набор (`LegacyTrustCore`). Скрипты в `assets` всегда с LF. |
| `39e737d` | **WebView в Android 5–6.** Старые перегрузки `shouldOverrideUrlLoading` и `onReceivedError`: ссылка «Log in to Tailscale» снова открывается. |
| `0fa836e` | **Встроенный браузер** (`BrowserActivity`). Системный браузер Android 5–7.0 не доверяет новым корневым сертификатам. Встроенный перепроверяет цепочку по вшитым корням Mozilla и открывает страницу, только если сертификат совпал. Строки на всех языках. |
| `7ef25e1` | Полный lint снова включён и проходит. Права файлов в бэкапах через `android.system.Os` ниже API 26. |
| `3df8e07` | **SD-карта на прошивках MediaTek**, которые её скрывают: поиск через скрытый список томов `StorageManager`. Без папки приложения карта видна в «Файлах» только для чтения. Папку можно создать через `adb shell mkdir`. |
| `0e851a9` | С root (группа `media_rw` в `platform.xml`) вся карта доступна на запись. |
| `6b8a7aa` | **Root-функции.** Keep-alive через `oom_score_adj` (в Android 5 нет doze и appops). Battery guard пишет через `echo` (в шелле Android 5 нет `printf`). Проверено на MediaTek `current_cmd`. |
| `ebddbc3`, `7b40e3f` | **Модуль WireGuard (wireproxy).** WireGuard в пространстве пользователя: без root, tun и VPN-слота. Закреплённый релиз wireproxy 1.1.3 с проверкой SHA-256, драйвер обновлений `stamp`. Конфиг `wireproxy.conf` в папке WireGuard в «Файлах». Замер на телефоне: около 7 MB в простое, около 27 MB при передаче, около 8 Мбит/с, когда оба узла на одном телефоне. |
| `c21a77e` | **Root-диски и chroot.** В toolbox Android 5 нет `head`, `stat`, `cut`, `sha256sum`, `nsenter`, `unshare`, `chroot`, `find`, `printf`, `tr` и других. Собран `libtoybox.so` (toybox 0.8.15, 0BSD) только с этими командами. Инструменты кладутся в `/data/adb/homedroid/<pkg>-bin` и ставятся первыми в PATH для root-скриптов. |
| `522a758` | Убраны предупреждения линкера Android 5 (`unused DT entry`) у `libproot` и `libsetsid`. |
| `fc161b2` | **Chroot:** файлы возвращаются приложению через `chcon -h`. В toolbox Android 5 у `chcon` нет `-h`, поэтому `chcon` добавлен в toybox; `selinux.h` заменён своим (в NDK нет libselinux). |
| (подготовка к релизам) | Обновления из приложения идут из релизов порта, версии вида `2.0.1-a5.1` и `-rN`, скрипт `tools/release-a5.ps1`, новый README. |

## 2. Что проверено на телефоне

- Сервер стартует: sshd, Caddy, Tailscale (userspace) работают, при остановке не остаются зомби.
- Alpine 3.25 скачивается и распаковывается, модули ставятся со страницы «Приложения»
  (Syncthing, WireGuard).
- Вход в Tailscale через встроенный браузер.
- SD-карта, keep-alive, Battery guard (root), USB-диски и chroot (root).
- WireGuard: установка, запуск после добавления пира, туннель до панели, статус «Up to date».
  Остальные службы при этом не перезапускаются.
- proot на ядре 3.10 работает в режиме seccomp.

## 3. Сборка

**Приложение (Windows):**
```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
./gradlew assembleDebug
```
APK лежат в `app/build/outputs/apk/debug/`. Для этого телефона нужен `app-arm64-v8a-debug.apk`.
Для 32-битных прошивок нужен `armeabi-v7a`, а `universal` подходит для всех.

**Проверки:**
```powershell
./gradlew testDebugUnitTest compileDebugKotlin lintDebug
node --test tests/*.test.cjs
```
Под Windows 7 файлов Node-тестов падают и на чистом upstream: `audiobookshelf-bootstrap`,
`media-stack`, `progress-shims`, `qbittorrent-auth`, `release-docs`, `romm-mariadb`,
`ytptube-opencode`. Им нужен `/bin/sh`, поэтому запускайте их в WSL или Linux.

**Нативные бинарники (WSL Ubuntu, NDK r30 в `~/android/android-ndk-r30`, Go в `~/android/go`):**
- `native/build-all.sh [abi]` собирает proot, toybox, ffmpeg и остальное. По умолчанию `API=21`.
- `native/build-toybox.sh`: toybox для Android 5.
- `tools/build-go-native.ps1`: Go-демоны (caddy, cloudflared, tailscaled).

Результат кладётся в `app/src/main/jniLibs/<abi>/lib*.so`.

## 4. Установка и отладка на телефоне

```powershell
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
adb forward tcp:8800 tcp:8800
```
Ключ `-r` сохраняет данные. Панель после проброса открывается на `http://localhost:8800`.

- **Root через adb:** KingRoot не даёт `su` для `adb shell`, но работает
  `adb shell run-as dev.homedroid su -c '<команда>'`.
- **Шелл телефона:** в Android 5.1 toolbox нет `head`, `uname`, `which`, `printf`.
- **Команды в Alpine от имени приложения:** запускайте `libproot.so -0 --link2symlink -r files/alpine ...`
  с `PROOT_LOADER` и `PROOT_TMP_DIR` (см. `Alpine.command()` в `Alpine.kt`).

## 5. Известные ограничения

- **Секреты хранятся открытым текстом** во внутренней памяти приложения: пароль панели, ключи и
  токены (`SecretStore` ниже API 23). Без root их не прочитать, но на телефоне с root это возможно.
- Системный браузер Android 5 не открывает многие современные сайты. Ссылки из панели
  открываются во встроенном браузере.
- Модули, которым нужен kernel 4.x или новее, могут не работать на ядре 3.10. Проверено только
  то, что указано в разделе 2.
- WireGuard через wireproxy не заворачивает весь трафик телефона. ZeroTier не поддерживается:
  нужны root, tun и своя сборка.

## 6. Релизы

**Где:** `Orlovmails/homedroid-android-5.1`, ветка по умолчанию `android-5.1`. Обновление из
приложения (`Updater.REPO`) и `LlamaRuntime.REPO` смотрят релизы этого репозитория. Локальный AI
на Android 5.1 всё равно недоступен: ему нужен Android 10.

**Версии.** Это версия оригинала плюс `-a5.1`. Исправления порта на той же версии оригинала
получают `-a5.1-r2`, `-a5.1-r3` и так далее. `versionCode` берёт следующий из десяти кодов
версии оригинала: `2.0.1` это 20010, `2.0.1-a5.1` это 20011, `-r2` это 20012. Тег релиза: `v` + `versionName`,
например `v2.0.1-a5.1`. `UpdaterCore.newer` сравнивает сначала версию оригинала, потом номер `-rN`.

**Ключ подписи (один раз).** Создайте ключ вне репозитория и сохраните его в нескольких местах:
если его потерять, обновить уже установленные копии будет нельзя.
```powershell
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -v -keystore D:\keys\homedroid-a5.jks -alias homedroid -keyalg RSA -keysize 4096 -validity 36500
```
Затем скопируйте `keystore.properties.example` в `keystore.properties` и впишите путь и пароли.
Этот файл есть в `.gitignore`, как и `*.jks`.

**Выпуск релиза:**
1. Поднимите `versionCode` и `versionName` в `app/build.gradle.kts` и закоммитьте.
2. `git tag v<versionName>` на этом коммите, `git push origin android-5.1 --tags`.
3. Соберите нативные бинарники в WSL (раздел 3), если они менялись.
4. `tools/release-a5.ps1`: проверяет ключ (debug-ключ не пропустит), чистое дерево и тег, собирает
   `assembleRelease` и кладёт в `dist/` файлы `homedroid-<версия>-arm64-v8a.apk`, `-armeabi-v7a.apk`,
   `-universal.apk` и `SHA256SUMS`.
5. `gh release create v<версия> dist/* --title "Homedroid <версия>" --notes-file notes.md`. В заметках
   к релизу перечислите изменения и предупреждение о безопасности из README («Security on Android 5.1»).
6. Поставьте релизный APK на телефон и проверьте старт сервера и установку одного модуля.

Debug-сборку и релизную подписывают разные ключи, поэтому одна поверх другой не ставится:
перед первой релизной сборкой удалите debug-версию. Данные приложения при этом удалятся.

## 7. Идеи на будущее

- WireGuard с настоящим tun для телефонов с root (wireguard-go и `wg` из Alpine, правила `ip rule`).
- ZeroTier (только root): статическая сборка под musl.
- Переведённая подсказка на карточке WireGuard, пока в конфиге нет пира.
- Синхронизация с upstream: `git fetch upstream && git merge upstream/main` в `android-5.1`, затем
  проверки из раздела 3.
