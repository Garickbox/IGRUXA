# IGRUXA — 8-Bit NES & 16-Bit Sega Emulator (Phone Multi-Touch + GitHub Catalog + TV)

**IGRUXA** — мобильный ретро-эмулятор на базе **LibretroDroid (`0.13.2`)** и нативных ядер:
- **8-Bit NES / Famicom / Dendy** (`fceumm_libretro_android.so`)
- **16-Bit Sega Mega Drive / Genesis / Master System / Game Gear** (`genesis_plus_gx_libretro_android.so`)

## Ключевые особенности
1. **Встроенный Каталог игр с GitHub («Зашёл — выбрал — скачал и играешь»):**
   - Вкладка **«Каталог игр (GitHub)»** прямо в приложении:
     - **Избранное (`catalog/games.json`)**: проверенные игры для 8-бит NES и 16-бит Sega.
     - **Полные базы GitHub (`retrobrews/nes-games` 80+ игр и `retrobrews/md-games` 60+ игр)**.
     - **Своя база GitHub (`⚙ Свой`)**: можно указать любой свой репозиторий `owner/repo` или прямую ссылку на `games.json`.
2. **Честный аппаратный мультитач без залипаний** (`MultiTouchGamepadView`):
   - Прямая обработка `MotionEvent` по всем активным `pointerId` одновременно (`ACTION_DOWN`, `ACTION_POINTER_DOWN`, `ACTION_MOVE`, `ACTION_POINTER_UP`, `ACTION_CANCEL`).
   - Независимая 8-позиционная крестовина + одновременное нажатие `B`, `A`, комбо `A+B`, турбо `TA`/`TB` (Dendy) и 6 кнопок `A/B/C/X/Y/Z` (Sega).
   - Поддержка **альбомного** и **портретного** режимов.
3. **Проецирование на ТВ (Телефон в роли геймпада по Wi-Fi)**:
   - На ТВ открой **«Режим ТВ»**, на телефоне выбери любую игру и нажми **«На ТВ»** — игра перешлётся на ТВ по TCP, а телефон станет беспроводным мультитач-геймпадом по UDP без задержек.

## Сборка APK
GitHub Actions (`.github/workflows/build.yml`) автоматически скачивает Android-ядра `fceumm` и `genesis_plus_gx` для `arm64-v8a` и `armeabi-v7a` и собирает `IGRUXA.apk` при каждом пуше в `main`.
