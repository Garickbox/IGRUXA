# IGRUXA — 8-Bit NES & 16-Bit Sega Emulator (Phone Multi-Touch + TV Projection)

**IGRUXA** — мобильный ретро-эмулятор на базе **LibretroDroid (`0.13.2`)** и нативных ядер:
- **8-Bit NES / Famicom / Dendy** (`fceumm_libretro_android.so`)
- **16-Bit Sega Mega Drive / Genesis / Master System / Game Gear** (`genesis_plus_gx_libretro_android.so`)

## Ключевые особенности
1. **Честный аппаратный мультитач без залипаний** (`MultiTouchGamepadView`):
   - Прямая обработка `MotionEvent` по всем активным `pointerId` одновременно (`ACTION_DOWN`, `ACTION_POINTER_DOWN`, `ACTION_MOVE`, `ACTION_POINTER_UP`, `ACTION_CANCEL`).
   - Независимая 8-позиционная крестовина (плавные диагонали и скольжение пальцем) + одновременное удержание/нажатие `B`, `A`, кнопки-комбо `A+B`, турбо `TA`/`TB` (Dendy) и полного 6-кнопочного расклада `A/B/C/X/Y/Z` (Sega).
   - Поддержка как **альбомного** режима (поверх экрана с настраиваемой прозрачностью), так и **портретного** режима (экран сверху, сплошной геймпад снизу — пальцы не закрывают игру).
2. **Поддержка ROM и `.zip`**:
   - `.nes`, `.fds`, `.md`, `.gen`, `.bin`, `.smd`, `.sms`, `.gg` и автоматическая распаковка `.zip`.
   - Автосохранение батарейки (SRAM) + 3 слота быстрых сохранений + шейдеры `Sharp` / `CRT` / `Default` + ускорение `2x`.
3. **Проецирование на ТВ (Телефон в роли геймпада по Wi-Fi)**:
   - На ТВ-приставке (или втором Android) открой **«ТВ-приёмник»**.
   - На телефоне выбери игру и нажми **«На ТВ»** — телефон сам найдёт ТВ в локальной Wi-Fi сети (UDP broadcast), перешлёт ROM на ТВ по TCP и превратится в полноэкранный тактильный мультитач-геймпад с передачей нажатий по UDP без задержек.

## Сборка APK
Сборка автоматизирована через GitHub Actions (`.github/workflows/build.yml`): при пуше в `main` скачиваются свежие Android-ядра `fceumm` и `genesis_plus_gx` для `arm64-v8a` и `armeabi-v7a`, собирается `IGRUXA.apk` и публикуется в Releases.
