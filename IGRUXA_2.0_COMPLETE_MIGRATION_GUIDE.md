# IGRUXA 2.0 — Полное руководство по миграции ARMSX2 + TV Streaming + Deploy

> **Репозиторий:** https://github.com/Garickbox/IGRUXA  
> **Workspace:** `IGRUXA` (primary) — `/data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429`  
> **Цель:** Сделать IGRUXA 2.0 на базе ARMSX2 v8.0.1 с 4 портированными фичами IGRUXA 1.x + TV Streaming (Phone→TV), собрать APK, запушить в оба репо.

---

## 📍 Исходное состояние

| Путь | Содержимое |
|------|------------|
| `app/` | Старый IGRUXA 1.x (XML UI, **не трогаем**) |
| `catalog/` | Каталог игр (JSON + клиент) |
| `igruxa2/` | Подмодуль — **сломан**, только `input/Port1Priority.kt` |
| `igruxa2_restore/` | **ПОЛНЫЙ ARMSX2 v8.0.1** (package `com.armsx2`) |
| `.github/workflows/build.yml` | CI для сборки APK (уже есть) |

**GitHub remote:** `origin` → `https://github.com/Garickbox/IGRUXA.git` (fetch/push)

---

## 🎯 План: 6 фаз

```
Фаза 1: Восстановить igruxa2/ из igruxa2_restore/
Фаза 2: Переименовать пакет com.armsx2 → com.garickbox.igruxa2
Фаза 3: Порт 4 киллер-фич из IGRUXA 1.x (app/)
Фаза 4: Добавить TV Streaming (Phone → TV WebRTC)
Фаза 5: Локальная сборка и проверка на телефоне
Фаза 6: Push в GitHub (ДВА репозитория)
```

---

## ✅ Чек-лист полного цикла

- [ ] **Фаза 1:** Скопирован `igruxa2_restore` → `igruxa2/platforms/android/app`
- [ ] **Фаза 2:** Пакет переименован `com.armsx2` → `com.garickbox.igruxa2` везде
- [ ] **Фаза 2:** `build.gradle.kts` (`namespace`, `applicationId`), `gradle.properties` обновлены
- [ ] **Фаза 2:** `AndroidManifest.xml` package поправлен
- [ ] **Фаза 3.1:** `Port1Priority.kt` проверен/подключен
- [ ] **Фаза 3.2:** `BiosManager.kt` + `BiosManagerScreen.kt` созданы в `bios/`
- [ ] **Фаза 3.3:** `DaisyQuickMenuOverlay.kt` (Compose) создан в `ui/`
- [ ] **Фаза 3.4:** `GameCatalogClient.kt` + `games.json` скопированы в `catalog/`
- [ ] **Фаза 3.5:** Все 4 фичи интегрированы в навигацию/меню
- [ ] **Фаза 4.1:** `RemotePlayHost` + `TvProtocol` + `PairingScreen` + `QRCodeGenerator`
- [ ] **Фаза 4.2:** `TvClientActivity` (Leanback) + `TvDaisyOverlay` + `TvInputHandler`
- [ ] **Фаза 4.3:** mDNS discovery + QR pairing + WebRTC transport работают
- [ ] **Фаза 4.4:** TV Activity в Manifest (`LEANBACK_LAUNCHER`)
- [ ] **Фаза 5:** `./gradlew assembleGithubDebug` — **BUILD SUCCESSFUL**
- [ ] **Фаза 5:** APK установлен на телефон, все 4 фичи + TV Streaming работают
- [ ] **Фаза 6.1:** `igruxa2` пушнут в `Garickbox/ARMSX2` (fork)
- [ ] **Фаза 6.2:** Submodule добавлен/обновлён в главном репо
- [ ] **Фаза 6.3:** Главный репо `Garickbox/IGRUXA` пушнут
- [ ] **Фаза 6.4:** GitHub Actions сборка прошла, APK загружены в Release

---

## 📋 ФАЗА 1: Восстановление igruxa2/ из igruxa2_restore/

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# Удалить сломанное содержимое igruxa2/platforms/android/app
rm -rf igruxa2/platforms/android/app

# Скопировать полный ARMSX2 Android проект
cp -r igruxa2_restore/platforms/android/app igruxa2/platforms/android/

# Скопировать корневые файлы gradle
cp igruxa2_restore/platforms/android/build.gradle.kts igruxa2/platforms/android/
cp igruxa2_restore/platforms/android/gradle.properties igruxa2/platforms/android/
cp igruxa2_restore/platforms/android/settings.gradle.kts igruxa2/platforms/android/
cp -r igruxa2_restore/platforms/android/gradle igruxa2/platforms/android/

# Проверка
ls -la igruxa2/platforms/android/
# Должно быть:
# app/  build.gradle.kts  gradle.properties  settings.gradle.kts  gradle/
```

---

## 📋 ФАЗА 2: Переименование пакета com.armsx2 → com.garickbox.igruxa2

### 2.1 Переместить исходники

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2
mv igruxa2/platforms/android/app/src/main/java/com/armsx2/* \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/
rm -rf igruxa2/platforms/android/app/src/main/java/com/armsx2
```

### 2.2 Массовая замена package/import во всех .kt файлах

```bash
cd igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2

# Найти все .kt файлы и заменить
find . -name "*.kt" -type f | while read f; do
  sed -i 's/package com\.armsx2/package com.garickbox.igruxa2/g' "$f"
  sed -i 's/import com\.armsx2\./import com.garickbox.igruxa2./g' "$f"
done

# Проверить, что заменилось
grep -r "com.armsx2" . --include="*.kt" | head -5
# Должно быть пусто (или только в комментариях/строках)
```

### 2.3 Обновить `build.gradle.kts` (app модуль)

**Файл:** `igruxa2/platforms/android/app/build.gradle.kts`

```kotlin
// Найти и заменить:
namespace = "com.armsx2"
// На:
namespace = "com.garickbox.igruxa2"

// applicationId берётся из gradle.properties (armsx2ApplicationId)
// Оставить как есть, но дефолт поменять в gradle.properties ниже
```

### 2.4 Обновить `gradle.properties` (корень android)

**Файл:** `igruxa2/platforms/android/gradle.properties`

```properties
# Добавить/заменить:
armsx2.applicationId=com.garickbox.igruxa2
armsx2.channel=stable
armsx2.versionCode=194
armsx2.versionName=2.0.0

# Остальное оставить как есть (NDK, SDK, compose версии и т.д.)
```

### 2.5 AndroidManifest.xml — проверить package

**Файл:** `igruxa2/platforms/android/app/src/main/AndroidManifest.xml`

```xml
<!-- Должно быть: -->
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.garickbox.igruxa2">
    <!-- namespace в build.gradle.kts переопределяет, но для чистоты поправить -->
```

### 2.6 CMakeLists.txt — проверить JNIEXPORT имена

**Файл:** `igruxa2/platforms/android/app/src/main/cpp/CMakeLists.txt`

Обычно пакет не используется в CMake, но проверить JNIEXPORT имена (должны соответствовать `Java_com_garickbox_igruxa2_...`).

```bash
grep -r "com_armsx2" igruxa2/platforms/android/app/src/main/cpp/ || echo "OK: нет ссылок на старый пакет"
```

### 2.7 Проверить ресурсы (xml, values) на ссылки на старый пакет

```bash
grep -r "com.armsx2" igruxa2/platforms/android/app/src/main/res/ || echo "OK"
grep -r "com.armsx2" igruxa2/platforms/android/app/src/main/AndroidManifest.xml || echo "OK"
```

---

## 📋 ФАЗА 3: Порт 4 киллер-фич из IGRUXA 1.x (app/)

Источник: `app/src/main/java/com/garickbox/igruxa/`  
Назначение: `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/`

| # | Фича | Источник | Назначение |
|---|------|----------|------------|
| 1 | **Port 1 Priority** (4 режима) | `core/HardwareControllerConfig.kt` | `input/Port1Priority.kt` + `PadRouter.kt` + `PadTab.kt` |
| 2 | **PS1 BIOS Manager** (HLE, MD5, import, download) | `core/BiosManager.kt` | `bios/BiosManager.kt` + `BiosManagerScreen.kt` |
| 3 | **Daisy Quick Menu** (OK = «Ромашка») | `ui/DaisyQuickMenuOverlay.kt` (View) | `ui/DaisyQuickMenuOverlay.kt` (Compose) + hotkey `DAISY_MENU` |
| 4 | **GameCatalogClient** (284 игры, GitHub + GameROMs.ru) | `catalog/GameCatalogClient.kt` | `catalog/GameCatalogClient.kt` + `assets/catalog/games.json` |

### 3.1 Port 1 Priority — уже есть

Проверить файл: `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/input/Port1Priority.kt`

```kotlin
// Должен использовать пакет:
package com.garickbox.igruxa2.input
```

Если нет `PadRouter.kt` и `PadTab.kt` — создать их на основе `app/src/main/java/com/garickbox/igruxa/gamepad/` (адаптировать под Compose).

### 3.2 PS1 BIOS Manager — создать bios/ пакет

```bash
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/bios
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/bios
```

**Скопировать и адаптировать:**
- `app/src/main/java/com/garickbox/igruxa/core/BiosManager.kt` → `bios/BiosManager.kt`
- Создать `bios/BiosManagerScreen.kt` (Compose UI для управления BIOS)
- Обновить импорты на `com.garickbox.igruxa2.*`

**Ключевые методы BIOS Manager:**
- `detectBios()` — авто-детекция по MD5
- `importBios(uri)` — импорт из файла
- `downloadBios(region)` — скачивание HLE BIOS
- `getBiosPath(region)` — путь к BIOS для ядра

### 3.3 Daisy Quick Menu — Compose версия

**Источник:** `app/src/main/java/com/garickbox/igruxa/ui/DaisyQuickMenuOverlay.kt` (View-based)  
**Назначение:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/DaisyQuickMenuOverlay.kt`

```kotlin
package com.garickbox.igruxa2.ui

import androidx.compose.runtime.Composable
import androidx.compose.material3.*
import androidx.compose.animation.*
// ... Material3, анимации, иконки

@Composable
fun DaisyQuickMenuOverlay(
    isVisible: Boolean,
    onDismiss: () -> Unit,
    onFilterChange: (FilterType) -> Unit,
    onAspectChange: (AspectRatio) -> Unit
) {
    // Анимированная «Ромашка» с 4 pétals:
    // ▲ / ▼ — фильтр (None, CRT, xBR, HQ4x, FSR)
    // ◀ / ▶ — пропорции (Auto, 4:3, 3:4, 16:9, Stretch, Fill)
    // OK / Enter — toggle visibility
    // Back — dismiss
}
```

**Hotkey регистрация** (в `EmulationActivity` или общем `GameInputHandler`):
```kotlin
// KeyEvent.KEYCODE_DPAD_CENTER / KEYCODE_ENTER → DAISY_MENU
```

### 3.4 GameCatalogClient + games.json

```bash
# Исходники
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog
mkdir -p igruxa2/platforms/android/app/src/main/assets/catalog

# Скопировать
cp app/src/main/java/com/garickbox/igruxa/catalog/GameCatalogClient.kt \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog/

cp app/src/main/assets/catalog/games.json \
   igruxa2/platforms/android/app/src/main/assets/catalog/

# Обновить импорты в GameCatalogClient.kt
sed -i 's/com.garickbox.igruxa/com.garickbox.igruxa2/g' \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog/GameCatalogClient.kt
```

**games.json** — уже содержит 284 игры (69 NES + 106 Sega + 28 PS1 RUS + Hollow Knight 16-Bit + GameROMs.ru parser).

### 3.5 Интеграция в UI

1. **Навигация:** Добавить пункты меню «BIOS Manager», «Game Catalog» в настройки PS1 / главное меню
2. **Daisy Menu:** Подключить overlay в `EmulationActivity` (Phone) и `TvClientActivity` (TV)
3. **Port 1:** Интегрировать `PadRouter` в выбор геймпада (настройки → «Порт 1 и Геймпад»)

---

## 📋 ФАЗА 4: TV Streaming (Phone → TV)

### Архитектура

```
📱 PHONE (Server)                          📺 TV (Client)
├── Native PCSX2 / Libretro cores              ├── Leanback TV App
├── H.264 HW Encoder (MediaCodec)              ├── H.264 HW Decoder → Surface
├── WebRTC / UDP Transport                     ├── Opus/PCM Audio Decoder
├── Port Manager (Port 1 Lock)                 ├── TV Daisy Menu (пульт ТВ)
├── BT/USB/Touch геймпады (Port 1)             └── НЕТ геймпада!
└── Daisy Menu (OK = ромашка)
```

**Ключевой принцип:** Вся инпут-логика на телефоне. ТВ = «глупый монитор» с WebRTC декодером.

### 4.1 Phone Side — RemotePlayHost + TV Entry

**Файлы в:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/remoteplay/`

| Файл | Назначение |
|------|------------|
| `RemotePlayHost.kt` | Расширить для TV streaming (уже есть базовый) |
| `TvProtocol.kt` | TV-specific signaling (минимум: offer/answer, ICE) |
| `PairingScreen.kt` | QR код на телефоне для pairing |
| `QRCodeGenerator.kt` | Генерация QR кодов (connection string) |

**Connection string формат (QR):**
```
igruxa2://<phone_ip>:<port>?token=<base64_token>&mode=tv
```

### 4.2 TV Side — Leanback App

**Файлы в:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/tv/`

| Файл | Назначение |
|------|------------|
| `TvClientActivity.kt` | Главный экран ТВ (Leanback, `BrowseSupportFragment`) |
| `TvDaisyOverlay.kt` | «Ромашка» по OK на пульте ТВ (фильтр/пропорции) |
| `TvInputHandler.kt` | Обработка пульта (DPAD, BACK, OK, MEDIA_*) |

**TvClientActivity.kt — скелет:**
```kotlin
package com.garickbox.igruxa2.ui.tv

import android.os.Bundle
import androidx.leanback.app.GuidedStepSupportFragment
import androidx.leanback.widget.*

class TvClientActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tv_client_activity)
        // BrowseSupportFragment с заголовком "IGRUXA 2.0 — Waiting for Phone..."
        // WebRTC SurfaceView для видео
        // AudioTrack для Opus/PCM
    }
}
```

**layout/tv_client_activity.xml:**
```xml
<androidx.leanback.widget.BrowseFrameLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/browse_frame"
    android:layout_width="match_parent"
    android:layout_height="match_parent">
    <SurfaceView android:id="@+id/video_surface"
        android:layout_width="match_parent"
        android:layout_height="match_parent"/>
</androidx.leanback.widget.BrowseFrameLayout>
```

### 4.3 Discovery & Pairing

| Компонент | Реализация |
|-----------|------------|
| **mDNS (NSD)** | `NsdManager` → сервис `_igruxa2._tcp.local.` |
| **QR код** | `PairingScreen` на телефоне → сканируется камерой ТВ (или вводится вручную) |
| **WebRTC** | `libs.streamWebrtc` (уже в deps) → `PeerConnection` + DataChannel для инпута |

**Phone → TV flow:**
1. Телефон: `NsdManager.registerService()` → анонс `_igruxa2._tcp.local.`
2. ТВ: `NsdManager.discoverServices()` → находит телефон
3. Телефон: показывает QR с connection string (IP, порт, token)
4. ТВ: сканирует QR (или вводит вручную) → WebRTC offer
5. Телефон: WebRTC answer → ICE → стрим идёт

### 4.4 Manifest — TV Activity

**В `AndroidManifest.xml` (app модуль):**

```xml
<!-- TV Client Activity (Leanback) -->
<activity
    android:name=".ui.tv.TvClientActivity"
    android:exported="true"
    android:banner="@drawable/tv_banner"
    android:label="@string/app_name"
    android:theme="@style/Theme.Leanback">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
    </intent-filter>
</activity>

<!-- Phone Main Activity (обычный лаунчер) -->
<activity
    android:name=".MainActivity"
    android:exported="true"
    android:label="@string/app_name">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
    </intent-filter>
</activity>
```

**tv_banner.xml** — скопировать из `app/src/main/res/drawable/tv_banner.xml` (320x180 dp).

### 4.5 Параметры стрима

| Параметр | Значение |
|----------|----------|
| **Видео** | H.264 Hardware Encoder (Phone) → Hardware Decoder (TV) |
| **Аудио** | Opus (DataChannel) или PCM (WiFi) |
| **Инпут** | Только на телефоне (BT/USB/тач) |
| **Discovery** | mDNS (NSD) — `_igruxa2._tcp.local.` |
| **Pairing** | QR код с connection string |
| **Latency target** | < 50ms glass-to-glass |
| **Bitrate** | WiFi: 30-50 Mbps, Online: 8-15 Mbps |

---

## 📋 ФАЗА 5: Локальная сборка и проверка

### 5.1 Проверить окружение

```bash
cd igruxa2/platforms/android
./gradlew --version
# Нужен: JDK 21, Android SDK, NDK 29.0.14206865 (указан в build.gradle.kts)
```

### 5.2 Сборка debug APK (Phone Server)

```bash
cd igruxa2/platforms/android
./gradlew assembleGithubDebug
# APK: app/build/outputs/apk/github/debug/app-github-debug.apk
```

### 5.3 Сборка TV APK

**Вариант А (рекомендуется):** Отдельный `tv` module (по плану <30 MB)  
**Вариант Б:** Flavor `tv` в том же модуле

Пока собираем основной APK, TV модуль делаем позже.

### 5.4 Установка на телефон

```bash
adb install -r igruxa2/platforms/android/app/build/outputs/apk/github/debug/app-github-debug.apk
```

### 5.5 Чек-лист проверок на телефоне

- [ ] Приложение запускается, нет крашей при старте
- [ ] **Port 1 Priority** работает (4 режима: Auto, Force Physical, Force Virtual, Disable Virtual)
- [ ] **PS1 BIOS Manager** открывается, импорт/скачивание/MD5 работают
- [ ] **Daisy Menu** (OK/Enter) открывает «Ромашку», фильтр/пропорции меняются на лету
- [ ] **GameCatalogClient** грузит 284 игры, поиск/фильтр работают
- [ ] **TV Streaming:** телефон находит ТВ по mDNS, QR сканируется, видео идёт 60fps, аудио синхроно
- [ ] **TV Daisy Menu** (пульт ТВ OK) открывает «Ромашка» на ТВ
- [ ] **Геймпад на телефоне** управляет игрой на ТВ (Port 1 Lock работает)

---

## 📋 ФАЗА 6: Push в GitHub (ДВА репозитория)

### 6.1 Подмодуль igruxa2 → Garickbox/ARMSX2 (fork)

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429/igruxa2

# Инициализировать git (если ещё нет)
git init
git remote add origin https://github.com/Garickbox/ARMSX2.git

# Добавить все изменения
git add -A
git commit -m "feat(igruxa2): IGRUXA 2.0 base — ARMSX2 fork + package rename to com.garickbox.igruxa2 + 4 ports (Port1, BIOS, Daisy, Catalog) + TV Streaming (Phone→TV WebRTC)"

# Пуш в fork
git push -u origin main
```

### 6.2 Обновить submodule pointer в главном репо

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# igruxa2 сейчас НЕ подмодуль (нет .gitmodules), надо добавить:
git submodule add https://github.com/Garickbox/ARMSX2.git igruxa2

# ИЛИ если уже есть как gitlink (160000 commit d2bf556):
git rm --cached igruxa2
git submodule add https://github.com/Garickbox/ARMSX2.git igruxa2

git add igruxa2 .gitmodules
git commit -m "chore(submodule): add igruxa2 submodule pointing to Garickbox/ARMSX2 (IGRUXA 2.0 fork)"
```

### 6.3 Push главного репо Garickbox/IGRUXA

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

git add -A
git commit -m "feat: IGRUXA 2.0 — ARMSX2 fork + Port1/BIOS/Daisy/Catalog ports + TV Streaming (Phone→TV WebRTC, Leanback TV client)

- Port 1 Priority: 4 modes, physical gamepad never displaced
- PS1 BIOS Manager: HLE, MD5 verify, import, download
- Daisy Quick Menu: OK=Romashka (filter/aspect live), Compose
- GameCatalogClient: 284 games, GitHub + GameROMs.ru parser
- TV Streaming: WebRTC H.264/Opus, mDNS discovery, QR pairing
- TV Client: Leanback, Daisy overlay on TV remote, no gamepad on TV
- Package renamed: com.armsx2 → com.garickbox.igruxa2
- versionCode 194 (>= installed 193)"

git push origin main
```

### 6.4 GitHub Actions — автоматическая сборка

**Файл:** `.github/workflows/build.yml` (уже есть в репо)

Должен собирать:
1. **igruxa2 APK (Phone Server)** — `arm64-v8a` + `armeabi-v7a`
2. **TV Client APK (Leanback)** — `arm64-v8a`
3. **Подписывать debug.keystore** (НЕ МЕНЯТЬ!)
4. **versionCode = GITHUB_RUN_NUMBER** (≥194)
5. **Выкладывать артефакты / Release**

---

## ⚠️ Критические ограничения (НЕ НАРУШАТЬ)

| Ограничение | Почему |
|-------------|--------|
| **debug.keystore НЕ МЕНЯТЬ** | Иначе APK не установится поверх существующего (versionCode 193) |
| **versionCode НЕ ПОНИЖАТЬ** | Установленный 193, новый ≥194 (GITHUB_RUN_NUMBER) |
| **Termux-слой НЕ ЛОМАТЬ** | TermuxBridge/ChatTermuxRunner должны работать |
| **Перед пушем:** `git diff --check && git diff --stat` | Нет trailing whitespace, проверка статистики изменений |

---

## 🔧 Полезные команды для работы

```bash
# Основной репозиторий
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# Подмодуль ARMSX2 (igruxa2)
cd igruxa2/platforms/android/app

# Проверка статуса
git status

# Коммит в подмодуль
git add -A && git commit -m "feat: ..."

# Обновление референса в главном репо
cd ../.. && git add igruxa2 && git commit -m "chore(submodule): update igruxa2"

# Пуш обоих
git push origin main

# Локальная сборка
cd igruxa2/platforms/android && ./gradlew assembleGithubDebug

# Установка на телефон
adb install -r app/build/outputs/apk/github/debug/app-github-debug.apk

# Логи на телефоне
adb logcat -s "IGRUXA*" "TvClient*" "RemotePlay*" "WebRTC*"
```

---

## 📚 Ссылки на ключевые файлы (для быстрого доступа)

| Файл | Путь |
|------|------|
| README.md | `/data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429/README.md` |
| Integration Plan | `IGRUXA2_INTEGRATION_PLAN.md` |
| Tech Spec (TV Streaming) | `IGRUXA_2.0_FORK_ARMSX2_TV_STREAMING.md` |
| ARMSX2 Research | `ARMSX2_RESEARCH.md` |
| Build workflow | `.github/workflows/build.yml` |
| igruxa2 app build.gradle.kts | `igruxa2/platforms/android/app/build.gradle.kts` |
| igruxa2 gradle.properties | `igruxa2/platforms/android/gradle.properties` |
| AndroidManifest.xml | `igruxa2/platforms/android/app/src/main/AndroidManifest.xml` |
| Port1Priority.kt | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/input/Port1Priority.kt` |

---

## 🎯 Следующие шаги после релиза 2.0

| Этап | Описание |
|------|----------|
| **Multi-TV** | Стрим на несколько ТВ одновременно (split-screen co-op) |
| **Cloud Save Sync** | Google Drive / Self-hosted sync для saves, states, settings |
| **Netplay** | P2P UDP netplay через libretro `retro_netplay` + custom signaling |
| **Remote Play (Browser)** | Phone as server → любое устройство с браузером (WebRTC) |
| **AI Upscaling** | Local ESRGAN / RealESRGAN для texture upscale |
| **Voice Chat** | Opus audio back-channel для co-op |
| **Tournament Mode** | Deterministic replay, frame-perfect input recording |
| **Accessibility** | Screen reader, high contrast, one-handed layouts |

---

> **Для другого ИИ:** Выполняй фазы последовательно. Каждая фаза — отдельный коммит. Перед переходом к следующей — проверяй `./gradlew assembleGithubDebug`. Если падает — чини на месте. Не переходи к Фазе 6, пока Фаза 5 не зелёная.
