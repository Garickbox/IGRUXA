# IGRUXA 2.0 — Integration Plan: ARMSX2 Core + IGRUXA Features

**Status:** Active development  
**Last updated:** 2026-12-18  
**Base:** ARMSX2 v8.0.1 (fork in `igruxa2/`)  
**Source features:** Legacy IGRUXA 1.x (`app/`)

---

## 🎯 Архитектурное решение

| Роль | Устройство | Что делает |
|---|---|---|
| **Server** | 📱 **Телефон** | Эмуляция (PCSX2 + Libretro), WebRTC encoding, геймпад (BT/USB/тач) |
| **Client** | 📺 **Телевизор** | Только декодинг видео (H.264) + вывод на экран. **Геймпада на ТВ НЕТ.** |

> **Ключевой принцип:** Вся инпут-логика на телефоне. ТВ = "глупый монитор" с WebRTC декодером.

---

## ✅ ВЫПОЛНЕНО (портировано в `igruxa2/`)

| # | Фича | Источник (`app/`) | Назначение (`igruxa2/`) | Коммит |
|---|---|---|---|---|
| 1 | **Port 1 Priority** (4 режима) | `core/HardwareControllerConfig.kt` | `input/Port1Priority.kt` + `PadRouter.kt` + `PadTab.kt` | `ca0a394` |
| 2 | **PS1 BIOS Manager** (HLE, MD5, import, download) | `core/BiosManager.kt` | `bios/BiosManager.kt` + `BiosManagerScreen.kt` | `d2f8565` |
| 3 | **Daisy Quick Menu** (OK = ромашка) | `ui/DaisyQuickMenuOverlay.kt` (View) | `ui/DaisyQuickMenuOverlay.kt` (Compose) + hotkey `DAISY_MENU` | `9ba2f52` |
| 4 | **GameCatalogClient** (284 игры, GitHub) | `catalog/GameCatalogClient.kt` | `catalog/GameCatalogClient.kt` + `assets/catalog/games.json` | `b1ef2f3` |

**Все коммиты в `origin/main`.**

---

## 🗑 ВЫРЕЗАНО ИЗ ДОНОРА (ARMSX2)

| Компонент | Причина |
|---|---|
| Discord Presence / Discord SDK | Платный, закрытый, не нужен |
| Lobby Service (`RemotePlayLobby`) | Зависит от их сервера → заменяем на QR + mDNS |
| Firebase / Play Services / Analytics | Трекеры, реклама |
| In-app purchases / Donations | Не наша модель |
| Proprietary signaling | Чистый WebRTC + STUN |

---

## ⏳ ПЛАН (по этапам)

### Этап 5: TV Client (WebRTC Viewer) — **ВЫПОЛНЕНО**

**Цель:** ТВ-приложение, которое только декодирует WebRTC стрим с телефона.

| Задача | Файл | Статус |
|---|---|---|
| 5.1 Создать `TvClientActivity` (leanback Compose) | `ui/tv/TvClientActivity.kt` | ✅ **Готово** |
| 5.2 Интегрировать `ArmsxVideoOutput` (HW decoder → Surface) | В `TvClientActivity.kt` | ✅ **Готово** |
| 5.3 TV Daisy Menu (пульт ТВ DPAD) | `ui/tv/TvDaisyMenuOverlay.kt` | ✅ **Готово** |
| 5.4 QR Pairing Screen на телефоне | `ui/remoteplay/PairingScreen.kt` | ✅ **Готово** |
| 5.5 mDNS Discovery (используем существующий `HostBrowser`) | `remoteplay/RemotePlaySignaling.kt` | ✅ Есть в ARMSX2 |
| 5.6 Убрать геймпад с TV — только выход/меню/Ромашка | `TvClientActivity.kt` + `TvDaisyMenuOverlay.kt` | ✅ **Готово** |

> **Важно:** На ТВ **нет геймпада**. Только:
> - Пульт ТВ: DPAD навигация, OK = действие, Назад = закрыть/выход
> - TV Daisy Menu (Ромашка): статистика стрима, битрейт, FPS, задержка, отключиться
> - QR Scanner для pairing (опционально)

---

### Этап 6: Phone Side — Host Integration — **ЧАСТИЧНО ВЫПОЛНЕНО**

| Задача | Файл | Статус |
|---|---|---|
| 6.1 Добавить "TV Streaming" в Remote Play меню | `ui/remoteplay/RemotePlayScreen.kt` | ⏳ |
| 6.2 QR генерация кода подключения | `ui/remoteplay/PairingScreen.kt` (встроен) | ✅ **Готово** |
| 6.3 SecondScreen/HDMI output через ARMSX2 `SecondScreen.kt` | `ui/SecondScreen.kt` | ✅ Есть в ARMSX2 |
| 6.4 Daisy Menu (OK) доступен во время стрима | `ui/DaisyQuickMenuOverlay.kt` | ✅ Готово |
| 6.5 TV Streaming entry point в настройках/меню | `ui/settings/` + `navigation/` | ⏳ |

---

### Этап 7: Cleanup & Polish

| Задача | Статус |
|---|---|
| 7.1 Удалить Discord SDK, Lobby, Firebase | ⏳ |
| 7.2 Протестировать: Phone (host) → TV (client) 60fps H.264 | ⏳ |
| 7.3 Daisy Menu (OK) работает на телефоне во время стрима | ⏳ |
| 7.4 Port 1 Priority работает для BT/USB геймпадов на телефоне | ✅ Готово |
| 7.5 PS1 BIOS Manager доступен в настройках | ✅ Готово |
| 7.6 Game Catalog (284 игры) в HomeScreen | ⏳ |

---

### Этап 8: Release Prep

| Задача | Статус |
|---|---|
| 8.1 Подпись, versionCode, GitHub Actions | ⏳ |
| 8.2 APK Phone + отдельный TV APK (или единый с leanback launcher) | ⏳ |
| 8.3 Документация пользователю | ⏳ |

---

## 📁 Структура новых файлов (планируемая)

```
igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/
├── ui/
│   ├── tv/
│   │   ├── TvClientActivity.kt          # TV leanback UI (только декодер)
│   │   ├── TvVideoOutput.kt             # ArmsxVideoOutput wrapper
│   │   └── TvPairingScreen.kt           # QR сканер на ТВ (опционально)
│   └── remoteplay/
│       ├── PairingScreen.kt             # QR код на телефоне
│       └── QRCodeGenerator.kt           # Генерация кодов
├── remoteplay/
│   ├── TvProtocol.kt                    # TV-specific signaling (минимум)
│   └── RemotePlayHost.kt                # Уже есть, расширим для TV
└── catalog/
    └── GameCatalogScreen.kt             # Compose UI для каталога (позже)
```

---

## 🔧 Технические детали TV Streaming

| Параметр | Значение |
|---|---|
| **Видео** | H.264 Hardware Encoder (Phone) → Hardware Decoder (TV) |
| **Аудио** | Opus (DataChannel) или PCM (WiFi) |
| **Инпут** | Только на телефоне (BT/USB/тач) |
| **Discovery** | mDNS (NSD) — `_igruxa2._tcp.local.` |
| **Pairing** | QR код с connection string |
| **Latency target** | < 50ms glass-to-glass |
| **Bitrate** | WiFi: 30-50 Mbps, Online: 8-15 Mbps |

---

## 📝 Команды для работы

```bash
# Основной репозиторий
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# Подмодуль ARMSX2
cd igruxa2/platforms/android/app

# Проверка статуса
git status

# Коммит в подмодуль
git add -A && git commit -m "feat: ..."

# Обновление референса в главном репо
cd ../.. && git add igruxa2 && git commit -m "chore(submodule): update igruxa2"

# Пуш
git push origin main
```

---

## 🎮 Геймпад — ТОЛЬКО НА ТЕЛЕФОНЕ

| Устройство | Геймпад | Примечание |
|---|---|---|
| 📱 **Телефон (Server)** | ✅ BT / USB / Тач / Встроенный | Port 1 Priority, Daisy Menu (OK), PS1 BIOS |
| 📺 **Телевизор (Client)** | ❌ **НЕТ** | Только экран. Пульт ТВ = "Отключиться" |

---

*Документ обновляется после каждого этапа. Текущий фокус: **Этап 5.1 — TvClientActivity**.*
