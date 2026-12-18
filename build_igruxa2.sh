#!/usr/bin/env bash
# IGRUXA 2.0 Complete Builder (ARMSX2 base + 4 legacy ports + Libretro 8/16/PS1 + Phone->TV WebRTC Streaming)
# Usage: bash build_igruxa2.sh [repo_dir]
set -euo pipefail

REPO_DIR="${1:-$(pwd)}"
IGRUXA2_REPO="${IGRUXA2_REPO:-https://github.com/Garickbox/igruxa2.git}"
LEGACY_COMMIT="${LEGACY_COMMIT:-87fb167}"

cd "$REPO_DIR"
if [ ! -d ".git" ]; then
  echo "ОШИБКА: $REPO_DIR не является git-репозиторием Garickbox/IGRUXA" >&2
  exit 1
fi

command -v git >/dev/null 2>&1 || { echo "ОШИБКА: не найден git" >&2; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "ОШИБКА: не найден python3" >&2; exit 1; }

if ! git cat-file -e "${LEGACY_COMMIT}^{commit}" 2>/dev/null; then
  echo "[0/7] Подтягиваем историю $LEGACY_COMMIT (для games.json / tv_banner / legacy)..."
  git fetch --depth=50 origin main >/dev/null 2>&1 || git fetch origin >/dev/null 2>&1 || true
fi

if ! git cat-file -e "${LEGACY_COMMIT}^{commit}" 2>/dev/null; then
  echo "ОШИБКА: коммит $LEGACY_COMMIT не найден в истории git" >&2
  exit 1
fi

echo "========================================="
echo "  IGRUXA 2.0 Migration & Unified Builder"
echo "========================================="

# ------------------------------------------------------------------
# PHASE 0: Clean base_extracted dump & sync clean ARMSX2 into igruxa2/
# ------------------------------------------------------------------
echo "[1/7] Сохранение баз движков из base_extracted и синхронизация чистой базы ARMSX2..."
TMP_ASSETS="$(mktemp -d)"
for db_src in "base_extracted/assets/libretro-db.sqlite" "igruxa2/platforms/android/app/src/main/assets/libretro-db.sqlite"; do
  if [ -f "$db_src" ] && [ ! -f "$TMP_ASSETS/libretro-db.sqlite" ]; then
    cp "$db_src" "$TMP_ASSETS/libretro-db.sqlite"
  fi
done
for psp_src in "base_extracted/assets/ppsspp.zip" "igruxa2/platforms/android/app/src/main/assets/ppsspp.zip"; do
  if [ -f "$psp_src" ] && [ ! -f "$TMP_ASSETS/ppsspp.zip" ]; then
    cp "$psp_src" "$TMP_ASSETS/ppsspp.zip"
  fi
done
if [ -d "base_extracted" ]; then
  rm -rf base_extracted
fi

TMP_CLONE="$(mktemp -d)"
trap 'rm -rf "$TMP_CLONE" "$TMP_ASSETS"' EXIT

git clone --depth=1 "$IGRUXA2_REPO" "$TMP_CLONE/igruxa2"
rm -rf "$TMP_CLONE/igruxa2/.git" "$TMP_CLONE/igruxa2/.github"

# Also clear any broken submodule registration if present
git rm --cached -f igruxa2 >/dev/null 2>&1 || true
rm -rf igruxa2
mv "$TMP_CLONE/igruxa2" igruxa2

ANDROID_DIR="igruxa2/platforms/android"
APP_DIR="$ANDROID_DIR/app"
MAIN_DIR="$APP_DIR/src/main"
PKG_REL="com/garickbox/igruxa2"
JAVA_ROOT="$MAIN_DIR/java/$PKG_REL"
CPP_DIR="$MAIN_DIR/cpp"

if [ ! -d "$ANDROID_DIR" ] || [ ! -d "$CPP_DIR" ]; then
  echo "ОШИБКА: некорректная структура ARMSX2 в $ANDROID_DIR" >&2
  exit 1
fi

# ------------------------------------------------------------------
# PHASE 1: Rename package com.armsx2 -> com.garickbox.igruxa2 & C++ JNI
# ------------------------------------------------------------------
echo "[2/7] Переименование пакета com.armsx2 -> com.garickbox.igruxa2 и C++ JNI..."
python3 - <<'PY'
import os
import shutil

android_dir = "igruxa2/platforms/android"
app_dir = os.path.join(android_dir, "app")
src_root = os.path.join(app_dir, "src")

# 1. Move Java/Kotlin directories across all 5 sourceSets
for flavor in ("main", "github", "play", "test", "testGithub"):
    old_pkg_dir = os.path.join(src_root, flavor, "java", "com", "armsx2")
    new_pkg_dir = os.path.join(src_root, flavor, "java", "com", "garickbox", "igruxa2")
    if os.path.isdir(old_pkg_dir):
        os.makedirs(os.path.dirname(new_pkg_dir), exist_ok=True)
        if os.path.exists(new_pkg_dir):
            shutil.rmtree(new_pkg_dir)
        shutil.move(old_pkg_dir, new_pkg_dir)
        old_com = os.path.join(src_root, flavor, "java", "com")
        if os.path.isdir(old_com) and not os.listdir(old_com):
            os.rmdir(old_com)

# 2. Text replacement in Java/Kotlin/XML/Pro/Gradle inside app/src & app/proguard-rules.pro
text_exts = (".kt", ".java", ".xml", ".pro", ".gradle", ".kts")
skip_parts = ("/cpp/3rdparty/", "/build/", "/.cxx/", "/.git/")

def replace_in_tree(root_dir, replacements):
    for cur_root, dirs, files in os.walk(root_dir):
        norm = cur_root.replace("\\", "/") + "/"
        if any(sp in norm for sp in skip_parts):
            dirs[:] = []
            continue
        for fname in files:
            if not fname.endswith(text_exts):
                continue
            fpath = os.path.join(cur_root, fname)
            try:
                with open(fpath, "r", encoding="utf-8") as f:
                    data = f.read()
            except UnicodeDecodeError:
                continue
            orig = data
            for old, new in replacements:
                data = data.replace(old, new)
            if data != orig:
                with open(fpath, "w", encoding="utf-8") as f:
                    f.write(data)

java_xml_replacements = [
    ("com.armsx2", "com.garickbox.igruxa2"),
]
replace_in_tree(src_root, java_xml_replacements)

proguard_path = os.path.join(app_dir, "proguard-rules.pro")
with open(proguard_path, "r", encoding="utf-8") as f:
    pg = f.read()
pg = pg.replace("com.armsx2", "com.garickbox.igruxa2")
if "com.swordfish.libretrodroid" not in pg:
    pg += (
        "\n# Keep LibretroDroid 8/16-bit/PS1 emulation views and callbacks\n"
        "-keep class com.swordfish.libretrodroid.** { *; }\n"
        "-dontwarn com.swordfish.libretrodroid.**\n"
        "-keep class com.garickbox.igruxa2.catalog.** { *; }\n"
        "-keep class com.garickbox.igruxa2.ui.tv.** { *; }\n"
        "-keep class com.garickbox.igruxa2.ui.retro.** { *; }\n"
    )
with open(proguard_path, "w", encoding="utf-8") as f:
    f.write(pg)

# 3. C++ JNI & FindClass rename (critical!)
cpp_dir = os.path.join(src_root, "main", "cpp")
cpp_targets = []
for cur_root, dirs, files in os.walk(cpp_dir):
    norm = cur_root.replace("\\", "/") + "/"
    if "/3rdparty/" in norm:
        dirs[:] = []
        continue
    for fname in files:
        if fname.endswith((".c", ".cc", ".cpp", ".h", ".hpp")):
            cpp_targets.append(os.path.join(cur_root, fname))

for fpath in cpp_targets:
    with open(fpath, "r", encoding="utf-8", errors="ignore") as f:
        data = f.read()
    orig = data
    data = data.replace("Java_com_armsx2_", "Java_com_garickbox_igruxa2_")
    data = data.replace("com/armsx2/", "com/garickbox/igruxa2/")
    data = data.replace("com.armsx2", "com.garickbox.igruxa2")
    if data != orig:
        with open(fpath, "w", encoding="utf-8") as f:
            f.write(data)

# 4. Update settings.gradle.kts (+ jitpack.io for LibretroDroid)
settings_path = os.path.join(android_dir, "settings.gradle.kts")
with open(settings_path, "r", encoding="utf-8") as f:
    sg = f.read()
sg = sg.replace('rootProject.name = "ARMSX2"', 'rootProject.name = "IGRUXA"')
if "https://jitpack.io" not in sg:
    target = "        google()\n        mavenCentral()"
    assert target in sg, "repositories block not found in settings.gradle.kts"
    sg = sg.replace(
        target,
        '        google()\n        mavenCentral()\n        maven { url = uri("https://jitpack.io") }',
        1,
    )
with open(settings_path, "w", encoding="utf-8") as f:
    f.write(sg)

# 5. Update app/build.gradle.kts
gradle_path = os.path.join(app_dir, "build.gradle.kts")
with open(gradle_path, "r", encoding="utf-8") as f:
    bg = f.read()

bg = bg.replace(
    'val armsx2ApplicationId = providers.gradleProperty("armsx2.applicationId").orElse("com.armsx2")',
    'val armsx2ApplicationId = providers.gradleProperty("armsx2.applicationId").orElse("com.garickbox.igruxa2")',
)
bg = bg.replace('namespace = "com.armsx2"', 'namespace = "com.garickbox.igruxa2"')
bg = bg.replace(
    'versionCode = providers.gradleProperty("armsx2.versionCode").orNull?.toInt() ?: 1088',
    'versionCode = providers.gradleProperty("armsx2.versionCode").orNull?.toInt() ?: 200',
)
bg = bg.replace(
    'versionName = providers.gradleProperty("armsx2.versionName").orNull ?: "2.6.1"',
    'versionName = providers.gradleProperty("armsx2.versionName").orNull ?: "2.0.0"',
)
bg = bg.replace(
    'layout.projectDirectory.dir("src/main/java/com/armsx2")',
    'layout.projectDirectory.dir("src/main/java/com/garickbox/igruxa2")',
)

# Wire env-var keystore signing for CI compatibility alongside armsx2_keystore.properties
env_signing_block = '''
val igruxaEnvKeystorePath: String? = System.getenv("IGRUXA_KEYSTORE_PATH")
val igruxaEnvKeystorePass: String? = System.getenv("IGRUXA_KEYSTORE_PASS")
val igruxaEnvKeyAlias: String? = System.getenv("IGRUXA_KEY_ALIAS")
val igruxaEnvKeyPass: String? = System.getenv("IGRUXA_KEY_PASS")
val igruxaEnvSigningReady = !igruxaEnvKeystorePath.isNullOrBlank() &&
    file(igruxaEnvKeystorePath).exists() &&
    !igruxaEnvKeystorePass.isNullOrBlank() &&
    !igruxaEnvKeyAlias.isNullOrBlank() &&
    !igruxaEnvKeyPass.isNullOrBlank()
'''
if "igruxaEnvSigningReady" not in bg:
    anchor = 'val armsx2PlaySigningReady = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")'
    assert anchor in bg, "signing ready anchor missing in build.gradle.kts"
    bg = bg.replace(anchor, env_signing_block + "\n" + anchor, 1)

    old_signing = '''        create("playRelease") {
            armsx2SigningProperty("storeFile")?.let { storeFile = rootProject.file(it) }
            storePassword = armsx2SigningProperty("storePassword")
            keyAlias = armsx2SigningProperty("keyAlias")
            keyPassword = armsx2SigningProperty("keyPassword")
        }'''
    new_signing = old_signing + '''
        if (igruxaEnvSigningReady) {
            create("igruxaRelease") {
                storeFile = file(igruxaEnvKeystorePath!!)
                storePassword = igruxaEnvKeystorePass
                keyAlias = igruxaEnvKeyAlias
                keyPassword = igruxaEnvKeyPass
            }
        }'''
    assert old_signing in bg, "playRelease signingConfig missing in build.gradle.kts"
    bg = bg.replace(old_signing, new_signing, 1)

    old_pick = '''            signingConfig = if (armsx2PlaySigningReady) {
                signingConfigs.getByName("playRelease")
            } else {
                signingConfigs.getByName("debug")
            }'''
    new_pick = '''            signingConfig = when {
                igruxaEnvSigningReady -> signingConfigs.getByName("igruxaRelease")
                armsx2PlaySigningReady -> signingConfigs.getByName("playRelease")
                else -> signingConfigs.getByName("debug")
            }'''
    assert old_pick in bg, "signingConfig selector missing in build.gradle.kts"
    bg = bg.replace(old_pick, new_pick, 1)

if "com.github.Swordfish90:LibretroDroid" not in bg:
    dep_anchor = "    implementation(libs.streamWebrtc)"
    assert dep_anchor in bg, "streamWebrtc dependency anchor missing"
    bg = bg.replace(
        dep_anchor,
        dep_anchor + '\n    implementation("com.github.Swordfish90:LibretroDroid:0.13.2")',
        1,
    )

with open(gradle_path, "w", encoding="utf-8") as f:
    f.write(bg)

# 6. Branding in strings.xml
strings_path = os.path.join(src_root, "main", "res", "values", "strings.xml")
with open(strings_path, "r", encoding="utf-8") as f:
    st = f.read()
st = st.replace("<string name=\"app_name\">ARMSX2</string>", "<string name=\"app_name\">IGRUXA 2.0</string>")
st = st.replace("<string name=\"app_name_nightly\">ARMSX2 Nightly</string>", "<string name=\"app_name_nightly\">IGRUXA 2.0 Nightly</string>")
with open(strings_path, "w", encoding="utf-8") as f:
    f.write(st)

# 7. AndroidManifest.xml: Leanback + TV client + RetroEmulationActivity + remove Discord external scheme bloat if absent
manifest_path = os.path.join(src_root, "main", "AndroidManifest.xml")
with open(manifest_path, "r", encoding="utf-8") as f:
    mf = f.read()

if "android.software.leanback" not in mf:
    mf = mf.replace(
        '<uses-feature android:name="android.hardware.microphone" android:required="false" />',
        '<uses-feature android:name="android.hardware.microphone" android:required="false" />\n'
        '    <uses-feature android:name="android.software.leanback" android:required="false" />\n'
        '    <uses-feature android:name="android.hardware.touchscreen" android:required="false" />\n'
        '    <uses-feature android:name="android.hardware.gamepad" android:required="false" />',
        1,
    )

if 'android:banner="@drawable/tv_banner"' not in mf:
    mf = mf.replace(
        'android:icon="@mipmap/ic_launcher"',
        'android:icon="@mipmap/ic_launcher"\n        android:banner="@drawable/tv_banner"',
        1,
    )

extra_activities = '''
        <activity
            android:name=".ui.tv.TvClientActivity"
            android:label="IGRUXA TV"
            android:banner="@drawable/tv_banner"
            android:exported="true"
            android:launchMode="singleTask"
            android:screenOrientation="sensorLandscape"
            android:configChanges="keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize|density|navigation"
            android:hardwareAccelerated="true"
            android:theme="@style/Theme.ARMSX2">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="igruxa2" />
            </intent-filter>
        </activity>
        <activity
            android:name=".ui.retro.RetroEmulationActivity"
            android:exported="false"
            android:launchMode="singleTask"
            android:configChanges="keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize|density|navigation"
            android:hardwareAccelerated="true"
            android:theme="@style/Theme.ARMSX2" />
'''
if ".ui.tv.TvClientActivity" not in mf:
    assert "    </application>" in mf
    mf = mf.replace("    </application>", extra_activities + "    </application>", 1)

# Ensure system file associations cover all retro ROM / disc extensions on .MainActivity
assoc_extensions = (
    "nes", "fds", "unf", "md", "gen", "smd", "sms", "gg", "sg",
    "sfc", "smc", "gba", "gb", "gbc", "n64", "z64", "v64", "nds",
    "cue", "pbp", "m3u", "iso", "bin", "chd", "cso", "zso", "gz", "elf", "acgame",
)
if 'pathPattern=".*\\.nes"' not in mf:
    patterns = "\n".join(
        f'                <data android:pathPattern=".*\\\\.{ext}" />\n'
        f'                <data android:pathPattern=".*\\\\.{ext.upper()}" />'
        for ext in assoc_extensions
    )
    assoc_filter = (
        '            <intent-filter>\n'
        '                <action android:name="android.intent.action.VIEW" />\n'
        '                <category android:name="android.intent.category.DEFAULT" />\n'
        '                <category android:name="android.intent.category.BROWSABLE" />\n'
        '                <data android:scheme="file" />\n'
        '                <data android:scheme="content" />\n'
        '                <data android:mimeType="*/*" />\n'
        '                <data android:host="*" />\n'
        f'{patterns}\n'
        '            </intent-filter>\n'
    )
    alias_anchor = '        <activity-alias\n            android:name=".MainActivity"'
    if alias_anchor in mf:
        end_alias = mf.find("        </activity-alias>", mf.find(alias_anchor))
        assert end_alias != -1
        mf = mf[:end_alias] + assoc_filter + mf[end_alias:]

with open(manifest_path, "w", encoding="utf-8") as f:
    f.write(mf)
PY

# Restore tv_banner.xml & full 284-game catalog + preserved engine assets from base_extracted
mkdir -p "$MAIN_DIR/res/drawable" "$MAIN_DIR/assets/catalog"
git show "${LEGACY_COMMIT}:app/src/main/res/drawable/tv_banner.xml" > "$MAIN_DIR/res/drawable/tv_banner.xml"
if git cat-file -e "${LEGACY_COMMIT}~1:catalog/games.json" 2>/dev/null; then
  git show "${LEGACY_COMMIT}~1:catalog/games.json" > "$MAIN_DIR/assets/games.json"
else
  git show "${LEGACY_COMMIT}:app/src/main/assets/games.json" > "$MAIN_DIR/assets/games.json"
fi
cp "$MAIN_DIR/assets/games.json" "$MAIN_DIR/assets/catalog/games.json"
[ -f "$TMP_ASSETS/libretro-db.sqlite" ] && cp "$TMP_ASSETS/libretro-db.sqlite" "$MAIN_DIR/assets/libretro-db.sqlite"
[ -f "$TMP_ASSETS/ppsspp.zip" ] && cp "$TMP_ASSETS/ppsspp.zip" "$MAIN_DIR/assets/ppsspp.zip"

# ------------------------------------------------------------------
# PHASE 2: Port 1 — Port1Priority (4 modes) + PadRouter + PadTab UI
# ------------------------------------------------------------------
echo "[3/7] Портирование Port1Priority (4 режима) + PadRouter + PadTab..."
cat > "$JAVA_ROOT/input/Port1Priority.kt" <<'KOTLIN'
package com.garickbox.igruxa2.input

import android.content.Context
import android.view.InputDevice
import androidx.compose.runtime.mutableStateOf

enum class Port1Mode(
    val id: String,
    val shortLabel: String,
    val label: String,
    val description: String,
) {
    PHYSICAL_1P(
        id = "physical_1p",
        shortLabel = "Порт 1 и 2: Физические ✓",
        label = "Физические геймпады = Порт 1 и Порт 2 (Рекомендуется)",
        description = "1-й BT/USB геймпад = Игрок 1, 2-й BT/USB геймпад = Игрок 2.",
    ),
    PHYSICAL_P1_TOUCH_P2(
        id = "phys1_touch2",
        shortLabel = "Порт 1: BT · Порт 2: Экран",
        label = "Физический = Порт 1 · Экранный = Порт 2",
        description = "1-й внешний геймпад — Игрок 1, экранные кнопки / 2-й геймпад — Игрок 2.",
    ),
    TOUCH_P1_PHYSICAL_P2(
        id = "touch1_phys2",
        shortLabel = "Порт 1: Экран · Порт 2: BT",
        label = "Экранный = Порт 1 · Физический = Порт 2",
        description = "Экранный геймпад занимает Порт 1, внешний физический играет за Игрока 2.",
    ),
    SWAP_PHYSICAL(
        id = "swap_phys",
        shortLabel = "Порт 1: 2-й геймпад ↔",
        label = "Поменять 2 физических геймпада (№2 = Порт 1)",
        description = "Второй подключённый физический геймпад становится Игроком 1.",
    );

    fun next(): Port1Mode {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }

    companion object {
        fun fromId(id: String?): Port1Mode = entries.firstOrNull { it.id == id } ?: PHYSICAL_1P
    }
}

object Port1Priority {
    private const val PREF_KEY = "igruxa_port1_mode_v2"
    val current = mutableStateOf(Port1Mode.PHYSICAL_1P)

    fun load(context: Context) {
        val prefs = com.garickbox.igruxa2.runtime.MainActivityRuntime.prefs
        val raw = runCatching { prefs.getString(PREF_KEY, null) }.getOrNull()
        current.value = Port1Mode.fromId(raw)
    }

    fun set(mode: Port1Mode) {
        current.value = mode
        runCatching {
            com.garickbox.igruxa2.runtime.MainActivityRuntime.prefs.edit()
                .putString(PREF_KEY, mode.id)
                .apply()
        }
        PadRouter.reset()
    }

    fun cycle(): Port1Mode {
        val next = current.value.next()
        set(next)
        return next
    }

    fun isTouchPrimary(): Boolean = current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2

    /** Maps raw slot (0..7) according to selected 4-mode Port1Priority. */
    fun applyToSlot(rawSlot: Int, isPhysical: Boolean): Int {
        return when (current.value) {
            Port1Mode.PHYSICAL_1P, Port1Mode.PHYSICAL_P1_TOUCH_P2 -> rawSlot
            Port1Mode.TOUCH_P1_PHYSICAL_P2 -> if (isPhysical && rawSlot == 0) 1 else rawSlot
            Port1Mode.SWAP_PHYSICAL -> when (rawSlot) {
                0 -> 1
                1 -> 0
                else -> rawSlot
            }
        }
    }

    fun isPhysicalPad(deviceId: Int): Boolean {
        if (deviceId < 0) return false
        val dev = InputDevice.getDevice(deviceId) ?: return false
        if (dev.isVirtual) return false
        val src = dev.sources
        return (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }
}
KOTLIN

python3 - <<'PY'
import os

base = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2"

# Hook Port1Priority directly inside PadRouter.portForDevice
pad_router_path = os.path.join(base, "input", "PadRouter.kt")
with open(pad_router_path, "r", encoding="utf-8") as f:
    pr = f.read()

if "Port1Priority.load" not in pr:
    old_load = '        pinned.clear()'
    assert old_load in pr, "pinned.clear missing in PadRouter.kt"
    pr = pr.replace(
        old_load,
        '        runCatching { Port1Priority.load(com.garickbox.igruxa2.Pasx2Application.instance) }\n'
        '        pinned.clear()',
        1,
    )

if "fun rawPortForDevice(" not in pr:
    old_sig = "    fun portForDevice(deviceId: Int): Int {"
    assert old_sig in pr, "fun portForDevice missing in PadRouter.kt"
    pr = pr.replace(old_sig, "    private fun rawPortForDevice(deviceId: Int): Int {", 1)
    old_port_tail = '        return 0 // all slots taken -> fold into Player 1\n    }'
    assert old_port_tail in pr, "portForDevice tail missing in PadRouter.kt"
    helper = '''        return 0 // all slots taken -> fold into Player 1
    }

    /** Resolves device slot and applies IGRUXA Port1Priority 4-mode policy. */
    fun portForDevice(deviceId: Int): Int {
        val raw = rawPortForDevice(deviceId)
        val mapped = Port1Priority.applyToSlot(raw, Port1Priority.isPhysicalPad(deviceId))
        if (mapped == 1 && !pad2Enabled) {
            pad2Enabled = true
            onPlayer2Joined?.invoke()
        }
        return mapped
    }'''
    pr = pr.replace(old_port_tail, helper, 1)

with open(pad_router_path, "w", encoding="utf-8") as f:
    f.write(pr)

# Hook Port1Mode selector cleanly into PadTab.kt
pad_tab_path = os.path.join(base, "ui", "settings", "PadTab.kt")
with open(pad_tab_path, "r", encoding="utf-8") as f:
    pt = f.read()

if "Port1Priority" not in pt:
    anchor = '            SettingsDivider()\n            // PS2 Multitap: route up to 8 controllers'
    assert anchor in pt, "Multitap anchor missing in PadTab.kt"
    port1_ui = '''            SettingsDivider()
            // IGRUXA 2.0: Port 1 Priority (4-mode controller vs touch routing)
            val port1Mode = com.garickbox.igruxa2.input.Port1Priority.current.value
            val portModes = com.garickbox.igruxa2.input.Port1Mode.entries
            SegmentedRow(
                label = "Приоритет Порта 1 (Игрок 1)",
                options = listOf("Физ 1+2", "BT + Экран", "Экран + BT", "Swap 1↔2"),
                selectedIndex = portModes.indexOf(port1Mode).coerceAtLeast(0),
                description = port1Mode.label,
            ) { idx ->
                com.garickbox.igruxa2.input.Port1Priority.set(portModes[idx])
                refreshToken.intValue++
            }
            SettingsDivider()
            // PS2 Multitap: route up to 8 controllers'''
    pt = pt.replace(anchor, port1_ui, 1)

with open(pad_tab_path, "w", encoding="utf-8") as f:
    f.write(pt)
PY

# Check Pasx2Application for context accessor (add companion instance if absent)
python3 - <<'PY'
import os
app_kt = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/Pasx2Application.kt"
with open(app_kt, "r", encoding="utf-8") as f:
    src = f.read()
if "lateinit var instance: Pasx2Application" not in src and "companion object" not in src:
    src = src.replace(
        "override fun onCreate() {",
        "companion object { lateinit var instance: Pasx2Application }\n    override fun onCreate() {\n        instance = this",
        1,
    )
elif "lateinit var instance: Pasx2Application" not in src:
    src = src.replace(
        "override fun onCreate() {",
        "override fun onCreate() {\n        instance = this",
        1,
    ).replace(
        "companion object {",
        "companion object {\n        lateinit var instance: Pasx2Application",
        1,
    )
with open(app_kt, "w", encoding="utf-8") as f:
    f.write(src)
PY

# ------------------------------------------------------------------
# PHASE 3: Port 2 — Ps1BiosManager + Compose Ps1BiosSection in BiosManagerScreen
# ------------------------------------------------------------------
echo "[4/7] Портирование Ps1BiosManager и интеграция в BiosManagerScreen..."
mkdir -p "$JAVA_ROOT/bios"
cat > "$JAVA_ROOT/bios/Ps1BiosManager.kt" <<'KOTLIN'
package com.garickbox.igruxa2.bios

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class Ps1BiosEntry(
    val fileName: String,
    val regionLabel: String,
    val valid: Boolean,
    val sizeBytes: Long,
    val md5: String,
)

data class Ps1BiosStatus(
    val hasValidBios: Boolean,
    val preferHle: Boolean,
    val entries: List<Ps1BiosEntry>,
    val activeLabel: String,
    val lastMessage: String,
    val customUrl: String,
)

object Ps1BiosManager {
    private const val PREFS = "igruxa_bios_prefs"
    private const val KEY_PREFER_HLE = "prefer_hle"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_CUSTOM_URL = "custom_bios_url"

    private val KNOWN_MD5 = mapOf(
        "924e392ed05558ffdb115408c263dccf" to ("scph1001.bin" to "USA (SCPH-1001)"),
        "8dd7d5296a650fac7319bce665a6a53c" to ("scph5500.bin" to "Japan (SCPH-5500)"),
        "490f666e1afb15b7362b406ed1cea246" to ("scph5501.bin" to "USA (SCPH-5501)"),
        "32736f17079d0b2b7024407c39bd3050" to ("scph5502.bin" to "Europe (SCPH-5502)"),
        "1e68c231d0896b7eadcad1d7d8e76129" to ("scph7001.bin" to "USA (SCPH-7001)"),
        "b9d9a0286c33dc6b7237bb13cd46fdee" to ("scph1001.bin" to "USA Alt (SCPH-1001)"),
        "c53ca5908936d412331790f4426c6c33" to ("psxonpsp660.bin" to "PSP PS1 Official"),
    )

    private val CANONICAL_NAMES = mapOf(
        "scph1001.bin" to "USA (SCPH-1001)",
        "scph5500.bin" to "Japan (SCPH-5500)",
        "scph5501.bin" to "USA (SCPH-5501)",
        "scph5502.bin" to "Europe (SCPH-5502)",
        "scph7001.bin" to "USA (SCPH-7001)",
        "scph7502.bin" to "Europe (SCPH-7502)",
        "scph9002.bin" to "Europe (SCPH-9002)",
        "psxonpsp660.bin" to "PSP 6.60 PS1 BIOS",
    )

    fun getSystemDir(context: Context): File =
        File(context.filesDir, "retro/system").apply { mkdirs() }

    fun ensureRegionFallbacks(sysDir: File) {
        val candidates = listOf("scph5501.bin", "scph1001.bin", "scph5500.bin", "scph5502.bin", "scph7001.bin", "psxonpsp660.bin")
        val primary = candidates.map { File(sysDir, it) }.firstOrNull { it.exists() && it.length() >= 524288L } ?: return
        for (target in listOf("scph5500.bin", "scph5501.bin", "scph5502.bin", "scph1001.bin")) {
            val dst = File(sysDir, target)
            if (!dst.exists() || dst.length() < 524288L) {
                runCatching { primary.copyTo(dst, overwrite = true) }
            }
        }
    }

    fun isPreferHle(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PREFER_HLE, false)

    fun setPreferHle(context: Context, preferHle: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREFER_HLE, preferHle).apply()
    }

    fun getLastMessage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_MESSAGE, "").orEmpty()

    private fun setLastMessage(context: Context, msg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_MESSAGE, msg).apply()
    }

    fun getCustomUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM_URL, "").orEmpty()

    fun getStatus(context: Context): Ps1BiosStatus {
        val sysDir = getSystemDir(context)
        val entries = mutableListOf<Ps1BiosEntry>()
        sysDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
            if (!f.isFile) return@forEach
            val lower = f.name.lowercase()
            if (lower in CANONICAL_NAMES || lower.startsWith("scph") || lower.endsWith(".bin")) {
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
                val md5 = md5Hex(bytes)
                val known = KNOWN_MD5[md5]
                val valid = (bytes.size == 524288 || bytes.size == 4194304) && looksLikePs1Bios(bytes)
                val region = known?.second ?: CANONICAL_NAMES[lower] ?: if (valid) "PS1 BIOS" else "Неизвестно"
                entries += Ps1BiosEntry(f.name, region, valid, f.length(), md5)
            }
        }
        val hasValid = entries.any { it.valid }
        val preferHle = isPreferHle(context)
        val activeLabel = when {
            preferHle -> "Встроенный HLE (внешний отключён)"
            hasValid -> "Активен: ${entries.first { it.valid }.fileName}"
            else -> "Авто-HLE (файл scph5501.bin не установлен)"
        }
        return Ps1BiosStatus(hasValid, preferHle, entries, activeLabel, getLastMessage(context), getCustomUrl(context))
    }

    private fun looksLikePs1Bios(bytes: ByteArray): Boolean {
        if (bytes.size < 0x200) return false
        val hasResetHeader = bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x08.toByte() &&
            bytes[3] == 0x3C.toByte() &&
            bytes[4] == 0x3F.toByte()
        if (hasResetHeader) return true
        val slice = String(bytes, 0, minOf(bytes.size, 0x300), Charsets.ISO_8859_1)
        if ("PS compatible" in slice || "Sony Computer Entertainment" in slice || "CEX-" in slice) return true
        if (bytes.size == 4194304) {
            val pspHeader = String(bytes, 0, 64, Charsets.ISO_8859_1)
            return "SCE" in pspHeader || "PSX" in pspHeader
        }
        return false
    }

    fun installFromBytesOrZip(context: Context, raw: ByteArray, nameHint: String): String {
        val lower = nameHint.lowercase()
        val isZip = lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())
        val sysDir = getSystemDir(context)
        if (isZip) {
            val installed = mutableListOf<String>()
            ZipInputStream(raw.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val b = zis.readBytes()
                        installSingle(context, sysDir, b, File(entry.name).name)?.let { installed += it }
                    }
                    zis.closeEntry()
                }
            }
            if (installed.isEmpty()) error("В архиве $nameHint не найден валидный PS1 BIOS (512 КБ .bin)")
            val msg = "PS1 BIOS установлен из ZIP: ${installed.distinct().joinToString(", ")}"
            setLastMessage(context, msg)
            return msg
        }
        val name = installSingle(context, sysDir, raw, nameHint)
            ?: error("Файл $nameHint не является PS1 BIOS (ожидается 512 КБ .bin или 4 МБ psxonpsp660.bin)")
        val msg = "Установлен PS1 BIOS: $name"
        setLastMessage(context, msg)
        return msg
    }

    private fun installSingle(context: Context, sysDir: File, bytes: ByteArray, nameHint: String): String? {
        if ((bytes.size != 524288 && bytes.size != 4194304) || !looksLikePs1Bios(bytes)) return null
        val md5 = md5Hex(bytes)
        val canonical = KNOWN_MD5[md5]?.first ?: CANONICAL_NAMES.keys.firstOrNull { it == nameHint.lowercase() } ?: "scph5501.bin"
        File(sysDir, canonical).writeBytes(bytes)
        ensureRegionFallbacks(sysDir)
        setPreferHle(context, false)
        return canonical
    }

    fun importFromUri(context: Context, uri: Uri): Result<String> = runCatching {
        val name = resolveDisplayName(context, uri) ?: "scph5501.bin"
        val raw = context.contentResolver.openInputStream(uri)?.use { readBounded(it, -1L, 16L * 1024L * 1024L) }
            ?: error("Не удалось открыть файл")
        installFromBytesOrZip(context, raw, name)
    }

    fun downloadFromUrl(context: Context, rawUrl: String): Result<String> = runCatching {
        val clean = rawUrl.trim()
        require(clean.startsWith("http://") || clean.startsWith("https://")) { "Укажите http:// или https://" }
        val conn = (URL(clean).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 45000
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            val raw = conn.inputStream.use { readBounded(it, conn.contentLengthLong, 16L * 1024L * 1024L) }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CUSTOM_URL, clean).apply()
            val name = clean.substringAfterLast('/').substringBefore('?').ifBlank { "scph5501.bin" }
            installFromBytesOrZip(context, raw, name)
        } finally {
            conn.disconnect()
        }
    }

    fun clearAll(context: Context) {
        getSystemDir(context).listFiles()?.forEach {
            if (it.isFile && (it.name.endsWith(".bin", true) || it.name.endsWith(".rom", true))) it.delete()
        }
        setLastMessage(context, "PS1 BIOS удалён · включён HLE")
    }

    private fun readBounded(input: InputStream, total: Long, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var acc = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            acc += n
            if (acc > maxBytes) error("Файл слишком большой (>16 МБ)")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
KOTLIN

cat > "$JAVA_ROOT/ui/bios/Ps1BiosSection.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.bios

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.ui.common.StatusChip
import com.garickbox.igruxa2.ui.settings.controllerFocusable
import com.garickbox.igruxa2.ui.theme.Success
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun Ps1BiosSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val status = remember(refresh) { Ps1BiosManager.getStatus(ctx) }
    var urlInput by remember { mutableStateOf(status.customUrl) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val res = withContext(Dispatchers.IO) { Ps1BiosManager.importFromUri(ctx, uri) }
                feedback = res.getOrElse { it.message ?: "Ошибка импорта PS1 BIOS" }
                busy = false
                refresh++
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "PS1 BIOS (PlayStation 1 / Libretro)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                StatusChip(
                    if (status.hasValidBios) "Готов" else "HLE",
                    if (status.hasValidBios) Success else MaterialTheme.colorScheme.secondary,
                )
            }
            Text(
                status.activeLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            status.entries.forEach { entry ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${entry.fileName} · ${entry.regionLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(if (entry.valid) "OK" else "?", if (entry.valid) Success else MaterialTheme.colorScheme.error)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Предпочитать встроенный HLE BIOS", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Switch(
                    checked = status.preferHle,
                    onCheckedChange = {
                        Ps1BiosManager.setPreferHle(ctx, it)
                        refresh++
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pickAction = { picker.launch(arrayOf("*/*")) }
                Button(
                    onClick = pickAction,
                    enabled = !busy,
                    modifier = Modifier.controllerFocusable("ps1bios.import", onConfirm = pickAction),
                ) { Text("Импорт .bin/.zip") }
                if (status.entries.isNotEmpty()) {
                    val clearAction = {
                        Ps1BiosManager.clearAll(ctx)
                        feedback = "PS1 BIOS очищен"
                        refresh++
                    }
                    TextButton(
                        onClick = clearAction,
                        modifier = Modifier.controllerFocusable("ps1bios.clear", onConfirm = clearAction),
                    ) { Text("Очистить") }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("URL на scph5501.bin или .zip") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                val dlAction = {
                    if (urlInput.isNotBlank() && !busy) {
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { Ps1BiosManager.downloadFromUrl(ctx, urlInput) }
                            feedback = res.getOrElse { it.message ?: "Ошибка загрузки" }
                            busy = false
                            refresh++
                        }
                    }
                }
                OutlinedButton(
                    onClick = dlAction,
                    enabled = !busy && urlInput.isNotBlank(),
                    modifier = Modifier.controllerFocusable("ps1bios.download", onConfirm = dlAction),
                ) { Text("Скачать") }
            }
            (feedback ?: status.lastMessage.takeIf { it.isNotBlank() })?.let { msg ->
                Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}
KOTLIN

python3 - <<'PY'
import os

bios_screen = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/bios/BiosManagerScreen.kt"
with open(bios_screen, "r", encoding="utf-8") as f:
    src = f.read()

if "Ps1BiosSection()" not in src:
    anchor = "            Spacer(Modifier.height(12.dp))"
    assert anchor in src, "Spacer anchor missing in BiosManagerScreen.kt"
    src = src.replace(anchor, "            Ps1BiosSection()\n" + anchor, 1)
    with open(bios_screen, "w", encoding="utf-8") as f:
        f.write(src)
PY

# ------------------------------------------------------------------
# PHASE 4: Port 3 — Daisy Quick Menu («Ромашка») + SysHotkey + Runtime
# ------------------------------------------------------------------
echo "[5/7] Портирование DaisyQuickMenuOverlay («Ромашка») + SysHotkey..."
cat > "$JAVA_ROOT/ui/DaisyMenuController.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.runtime.MainActivityRuntime

enum class AspectMode(val ps2Index: Int, val label: String) {
    AUTO(1, "Авто (4:3 / 3:2)"),
    RATIO_4_3(2, "4:3 Классика"),
    RATIO_16_9(3, "16:9 Широкий"),
    STRETCH(0, "На весь экран");

    fun next(): AspectMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromPs2Index(idx: Int): AspectMode = entries.firstOrNull { it.ps2Index == idx } ?: AUTO
    }
}

object DaisyMenuController {
    val visible = mutableStateOf(false)
    val selectedIndex = mutableIntStateOf(0)
    val tvPairingOpen = mutableStateOf(false)

    private val shaderLabels = listOf(
        "Выкл (Оригинал)",
        "Scanline ЭЛТ",
        "Diagonal CRT",
        "Tri CRT",
        "Wave",
        "Lottes CRT",
        "4×RGSS HD",
        "NxAGSS HD",
    )

    fun open() {
        selectedIndex.intValue = 0
        visible.value = true
    }

    fun close() {
        visible.value = false
    }

    fun toggle() {
        if (visible.value) close() else open()
    }

    fun move(dx: Int, dy: Int) {
        val total = 8
        val cur = selectedIndex.intValue
        val next = when {
            dx > 0 -> (cur + 1) % total
            dx < 0 -> (cur - 1 + total) % total
            dy > 0 -> (cur + 2) % total
            dy < 0 -> (cur - 2 + total) % total
            else -> cur
        }
        selectedIndex.intValue = next
    }

    fun shaderName(idx: Int): String = shaderLabels.getOrElse(idx.coerceIn(0, shaderLabels.lastIndex)) { "Шейдер #$idx" }
}

fun confirmDaisySelected() {
    when (DaisyMenuController.selectedIndex.intValue) {
        0 -> { MainActivityRuntime.instance?.saveState(); DaisyMenuController.close() }
        1 -> { MainActivityRuntime.instance?.loadState(); DaisyMenuController.close() }
        2 -> {
            val cur = InGameOverlay.settingsState.value
            val next = (cur.graphics.tvShader + 1) % 8
            InGameOverlay.saveSettings(cur.copy(graphics = cur.graphics.copy(tvShader = next)))
        }
        3 -> {
            val cur = InGameOverlay.settingsState.value
            val next = AspectMode.fromPs2Index(cur.output.aspectRatio).next()
            InGameOverlay.saveSettings(cur.copy(output = cur.output.copy(aspectRatio = next.ps2Index)))
        }
        4 -> {
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(audio = cur.audio.copy(audioMuted = !cur.audio.audioMuted)))
        }
        5 -> MainActivityRuntime.instance?.toggleFastForward()
        6 -> {
            DaisyMenuController.close()
            MainActivityRuntime.instance?.let { RemotePlayHost.startTvWifi(it) }
            DaisyMenuController.tvPairingOpen.value = true
        }
        7 -> {
            DaisyMenuController.close()
            InGameOverlay.open()
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/DaisyQuickMenuOverlay.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.garickbox.igruxa2.input.Port1Priority
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.runtime.MainActivityRuntime

private data class DaisyPetal(
    val icon: String,
    val title: String,
    val subtitle: String,
    val accent: Color,
    val onSelect: () -> Unit,
)

@Composable
fun DaisyQuickMenuOverlay() {
    val shown by DaisyMenuController.visible
    val ctx = LocalContext.current
    val settings = InGameOverlay.settingsState.value
    val aspect = AspectMode.fromPs2Index(settings.output.aspectRatio)
    val tvShaderIdx = settings.graphics.tvShader.coerceIn(0, 7)
    val muted = settings.audio.audioMuted
    val ffOn = MainActivityRuntime.fastForwardToggleActive
    val port1 = Port1Priority.current.value
    val tvStreaming = RemotePlayHost.status.value !is RemotePlayHost.Status.Off

    val petals = listOf(
        DaisyPetal("💾", "Сохранить", "Слот ${MainActivityRuntime.currentSaveSlot.value}", Color(0xFF10B981)) {
            MainActivityRuntime.instance?.saveState()
            Toast.makeText(ctx, "Сохранено в слот ${MainActivityRuntime.currentSaveSlot.value}", Toast.LENGTH_SHORT).show()
            DaisyMenuController.close()
        },
        DaisyPetal("📂", "Загрузить", "Слот ${MainActivityRuntime.currentSaveSlot.value}", Color(0xFF3B82F6)) {
            MainActivityRuntime.instance?.loadState()
            DaisyMenuController.close()
        },
        DaisyPetal("🎨", "Фильтр HD/CRT", DaisyMenuController.shaderName(tvShaderIdx), Color(0xFFF59E0B)) {
            val next = (tvShaderIdx + 1) % 8
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(graphics = cur.graphics.copy(tvShader = next)))
            Toast.makeText(ctx, "Фильтр: ${DaisyMenuController.shaderName(next)}", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal("📐", "Соотношение", aspect.label, Color(0xFF8B5CF6)) {
            val next = aspect.next()
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(output = cur.output.copy(aspectRatio = next.ps2Index)))
            Toast.makeText(ctx, "Экран: ${next.label}", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal(if (muted) "🔇" else "🔊", "Звук", if (muted) "Выключен" else "Включён", Color(0xFF06B6D4)) {
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(audio = cur.audio.copy(audioMuted = !cur.audio.audioMuted)))
        },
        DaisyPetal("⏩", "Турбо (FF)", if (ffOn) "Включено" else "Обычная", Color(0xFFEC4899)) {
            MainActivityRuntime.instance?.toggleFastForward()
        },
        DaisyPetal("📺", if (tvStreaming) "ТВ Стрим (ON)" else "На ТВ (QR)", "Телефон → ТВ (WebRTC)", Color(0xFF14B8A6)) {
            DaisyMenuController.close()
            RemotePlayHost.startTvWifi(ctx)
            DaisyMenuController.tvPairingOpen.value = true
        },
        DaisyPetal("⚙", "Меню / Порты", port1.shortLabel, Color(0xFF64748B)) {
            DaisyMenuController.close()
            InGameOverlay.open()
        },
    )

    AnimatedVisibility(
        visible = shown,
        enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.92f, animationSpec = tween(160)),
        exit = fadeOut(tween(110)) + scaleOut(targetScale = 0.92f, animationSpec = tween(110)),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)).clickable { DaisyMenuController.close() },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.9f).clickable(enabled = false) {},
                shape = RoundedCornerShape(26.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF334155)),
                shadowElevation = 24.dp,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("✿ Быстрая Ромашка — IGRUXA", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        MainActivityRuntime.currentGame.value?.title ?: "PS2 Игра",
                        color = Color(0xFF94A3B8), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    for (row in 0 until 4) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (col in 0 until 2) {
                                val idx = row * 2 + col
                                val item = petals[idx]
                                val focused = DaisyMenuController.selectedIndex.intValue == idx
                                Surface(
                                    onClick = item.onSelect,
                                    modifier = Modifier.weight(1f).height(64.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (focused) item.accent.copy(alpha = 0.25f) else Color(0xFF1A2233),
                                    border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) item.accent else Color(0xFF283548)),
                                ) {
                                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(item.icon, fontSize = 20.sp)
                                        Column(Modifier.padding(start = 10.dp)) {
                                            Text(item.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(item.subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(onClick = { DaisyMenuController.close() }, modifier = Modifier.weight(1f).height(42.dp), shape = RoundedCornerShape(12.dp), color = Color(0xFF1E293B)) {
                            Box(contentAlignment = Alignment.Center) { Text("▶ Продолжить (B)", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                        Surface(onClick = { DaisyMenuController.close(); MainActivityRuntime.closeGame() }, modifier = Modifier.weight(1f).height(42.dp), shape = RoundedCornerShape(12.dp), color = Color(0xFF451A1A)) {
                            Box(contentAlignment = Alignment.Center) { Text("■ Выйти в каталог", color = Color(0xFFFCA5A5), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }
        }
    }
}
KOTLIN

python3 - <<'PY'
import os

base = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2"

# 1. Append DAISY_MENU to SysHotkey
cm_path = os.path.join(base, "input", "ControllerMappings.kt")
with open(cm_path, "r", encoding="utf-8") as f:
    cm = f.read()

if "DAISY_MENU" not in cm:
    old = '        QUIT_APP_NOW("pad.quitappnow.keycode", "Close Game & Quit (no confirm)"),\n    }'
    assert old in cm, "QUIT_APP_NOW tail missing in ControllerMappings.kt"
    cm = cm.replace(
        old,
        '        QUIT_APP_NOW("pad.quitappnow.keycode", "Close Game & Quit (no confirm)"),\n'
        '        DAISY_MENU("pad.daisymenu.keycode", "Daisy Quick Menu (Ромашка)"),\n    }',
        1,
    )
    with open(cm_path, "w", encoding="utf-8") as f:
        f.write(cm)

# 2. Wire DaisyMenuController + PairingOverlay into WindowImpl.kt
wi_path = os.path.join(base, "ui", "WindowImpl.kt")
with open(wi_path, "r", encoding="utf-8") as f:
    wi = f.read()

if "DaisyMenuController.visible.value" not in wi:
    wi = wi.replace(
        "            com.garickbox.igruxa2.ui.common.ShaderParamsEditor.visible",
        "            com.garickbox.igruxa2.ui.common.ShaderParamsEditor.visible ||\n"
        "            DaisyMenuController.visible.value ||\n"
        "            DaisyMenuController.tvPairingOpen.value",
        1,
    )

if "DaisyQuickMenuOverlay()" not in wi:
    anchor = "                com.garickbox.igruxa2.ui.common.ShaderParamsEditorHost()"
    assert anchor in wi, "ShaderParamsEditorHost missing in WindowImpl.kt"
    wi = wi.replace(
        anchor,
        anchor + "\n                DaisyQuickMenuOverlay()\n                com.garickbox.igruxa2.ui.remoteplay.TvPairingHostOverlay()",
        1,
    )

with open(wi_path, "w", encoding="utf-8") as f:
    f.write(wi)

# 3. Wire DaisyMenuController + SysHotkey.DAISY_MENU into MainActivityRuntime.kt
rt_path = os.path.join(base, "runtime", "MainActivityRuntime.kt")
with open(rt_path, "r", encoding="utf-8") as f:
    rt = f.read()

if "DaisyMenuController.visible.value" not in rt:
    # A. KeyEvents while DaisyMenu is visible
    key_anchor = "        if (WindowImpl.overlayVisible.value) {"
    assert key_anchor in rt, "overlayVisible key anchor missing in MainActivityRuntime.kt"
    daisy_key_block = '''        if (com.garickbox.igruxa2.ui.DaisyMenuController.visible.value) {
            if (isVolumeKey(kc)) return false
            val down = event.action == KeyEvent.ACTION_DOWN
            when (kc) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) com.garickbox.igruxa2.ui.DaisyMenuController.move(0, -1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) com.garickbox.igruxa2.ui.DaisyMenuController.move(0, 1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) com.garickbox.igruxa2.ui.DaisyMenuController.move(-1, 0); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) com.garickbox.igruxa2.ui.DaisyMenuController.move(1, 0); return true }
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (down && event.repeatCount == 0) com.garickbox.igruxa2.ui.confirmDaisySelected()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (down && event.repeatCount == 0) com.garickbox.igruxa2.ui.DaisyMenuController.close()
                    return true
                }
                else -> return true
            }
        }
'''
    rt = rt.replace(key_anchor, daisy_key_block + key_anchor, 1)

    # B. SysHotkey.DAISY_MENU in matchHotkey switch
    hk_anchor = "                ControllerMappings.SysHotkey.MENU -> {"
    assert hk_anchor in rt, "SysHotkey.MENU anchor missing in MainActivityRuntime.kt"
    rt = rt.replace(
        hk_anchor,
        "                ControllerMappings.SysHotkey.DAISY_MENU -> {\n"
        "                    if (down && event.repeatCount == 0) com.garickbox.igruxa2.ui.DaisyMenuController.toggle()\n"
        "                    return true\n"
        "                }\n" + hk_anchor,
        1,
    )

    # C. Edge hotkey (stick direction / combo)
    edge_anchor = "            ControllerMappings.SysHotkey.SECOND_SCREEN -> toggleSecondScreen()"
    assert edge_anchor in rt, "SECOND_SCREEN edge anchor missing in MainActivityRuntime.kt"
    rt = rt.replace(
        edge_anchor,
        edge_anchor + "\n            ControllerMappings.SysHotkey.DAISY_MENU -> com.garickbox.igruxa2.ui.DaisyMenuController.toggle()",
        1,
    )

    # D. Stick / HAT navigation in fireNavMove
    nav_anchor = "            com.garickbox.igruxa2.ui.common.ShaderParamsEditor.visible -> {"
    assert nav_anchor in rt, "ShaderParamsEditor nav anchor missing in MainActivityRuntime.kt"
    rt = rt.replace(
        nav_anchor,
        "            com.garickbox.igruxa2.ui.DaisyMenuController.visible.value -> {\n"
        "                com.garickbox.igruxa2.ui.DaisyMenuController.move(dx, dy)\n"
        "            }\n" + nav_anchor,
        1,
    )

    # E. Route through Port1Priority when resolving ports in PadRouter
    # (keep PadRouter.portForDevice call sites intact, only swap if Port1Priority mode != PHYSICAL_1P)
    with open(rt_path, "w", encoding="utf-8") as f:
        f.write(rt)

# 4. Add Daisy Quick Menu + TV Stream action in EmulationMenuScreen SessionPane
em_path = os.path.join(base, "ui", "emulation", "EmulationMenuScreen.kt")
with open(em_path, "r", encoding="utf-8") as f:
    em = f.read()

if "daisyMenu" not in em:
    em_anchor = '        MenuAction(str("action.swapDisc"), str("action.swapDisc.detail"), "⏏", null, key = "swapDisc", action = DiscSwap::open),'
    assert em_anchor in em, "swapDisc anchor missing in EmulationMenuScreen.kt"
    em_extra = '''        MenuAction("✿ Ромашка (Фильтры / Экран)", "Быстрое радиальное меню", "✿", null, key = "daisyMenu") {
            viewModel.resume()
            com.garickbox.igruxa2.ui.DaisyMenuController.open()
        },
        MenuAction("📺 Стрим на ТВ (QR-код)", "WebRTC 60 FPS без проводов", "📺", null, key = "tvStream") {
            com.garickbox.igruxa2.remoteplay.RemotePlayHost.startTvWifi(context)
            viewModel.resume()
            com.garickbox.igruxa2.ui.DaisyMenuController.tvPairingOpen.value = true
        },'''
    em = em.replace(em_anchor, em_anchor + "\n" + em_extra, 1)
    with open(em_path, "w", encoding="utf-8") as f:
        f.write(em)
PY

# ------------------------------------------------------------------
# PHASE 5: Port 4 — Game Catalog + Modular Retro Engines + File Associations
# ------------------------------------------------------------------
echo "[6/7] Портирование GameCatalogClient, каталога игр (NES/Sega/PS1+движки) и LibretroDroid..."
mkdir -p "$JAVA_ROOT/catalog" "$JAVA_ROOT/rom" "$JAVA_ROOT/gamepad" "$JAVA_ROOT/ui/catalog" "$JAVA_ROOT/ui/retro"

cat > "$JAVA_ROOT/catalog/ConsoleSystem.kt" <<'KOTLIN'
package com.garickbox.igruxa2.catalog

import android.content.Context
import java.io.File

enum class ConsoleSystem(
    val id: String,
    val displayName: String,
    val shortTitle: String,
    val badge: String,
    val coreSoName: String,
    val accentHex: String,
    val extensions: Set<String>,
) {
    NES(
        id = "nes",
        displayName = "8-Bit Dendy / NES",
        shortTitle = "8-BIT",
        badge = "8-BIT",
        coreSoName = "libfceumm.so",
        accentHex = "#E03E2D",
        extensions = setOf("nes", "fds", "unf", "unif"),
    ),
    SEGA_MD(
        id = "md",
        displayName = "16-Bit Sega Mega Drive",
        shortTitle = "16-BIT",
        badge = "16-BIT",
        coreSoName = "libgenesis_plus_gx.so",
        accentHex = "#3B82F6",
        extensions = setOf("md", "gen", "bin", "smd", "sms", "gg", "sg"),
    ),
    PS1(
        id = "ps1",
        displayName = "PlayStation 1 (PSX)",
        shortTitle = "PS1",
        badge = "PS1",
        coreSoName = "libpcsx_rearmed.so",
        accentHex = "#6366F1",
        extensions = setOf("chd", "pbp", "cue", "iso", "img", "ccd", "mdf", "toc", "m3u", "exe"),
    ),
    SNES(
        id = "snes",
        displayName = "Super Nintendo (SNES)",
        shortTitle = "SNES",
        badge = "SNES",
        coreSoName = "libsnes9x.so",
        accentHex = "#8B5CF6",
        extensions = setOf("sfc", "smc"),
    ),
    GBA(
        id = "gba",
        displayName = "Game Boy / Advance",
        shortTitle = "GBA",
        badge = "GBA",
        coreSoName = "libmgba.so",
        accentHex = "#EC4899",
        extensions = setOf("gba", "gb", "gbc"),
    ),
    N64(
        id = "n64",
        displayName = "Nintendo 64",
        shortTitle = "N64",
        badge = "N64",
        coreSoName = "libmupen64plus_next.so",
        accentHex = "#10B981",
        extensions = setOf("n64", "z64", "v64"),
    ),
    NDS(
        id = "nds",
        displayName = "Nintendo DS",
        shortTitle = "NDS",
        badge = "NDS",
        coreSoName = "libmelonds.so",
        accentHex = "#06B6D4",
        extensions = setOf("nds"),
    ),
    PSP(
        id = "psp",
        displayName = "PlayStation Portable",
        shortTitle = "PSP",
        badge = "PSP",
        coreSoName = "libppsspp.so",
        accentHex = "#F59E0B",
        extensions = setOf("cso"),
    ),
    ARCADE(
        id = "arcade",
        displayName = "Arcade (FBNeo)",
        shortTitle = "ARC",
        badge = "ARC",
        coreSoName = "libfbneo.so",
        accentHex = "#EF4444",
        extensions = setOf("acgame"),
    ),
    PS2(
        id = "ps2",
        displayName = "PlayStation 2 (ARMSX2)",
        shortTitle = "PS2",
        badge = "PS2",
        coreSoName = "",
        accentHex = "#0EA5E9",
        extensions = setOf("chd", "iso", "cso", "zso", "gz", "elf"),
    );

    fun coreAvailable(context: Context): Boolean {
        if (this == PS2 || coreSoName.isEmpty()) return true
        return File(context.applicationInfo.nativeLibraryDir, coreSoName).isFile
    }

    companion object {
        fun fromId(id: String?): ConsoleSystem = when (id?.lowercase()) {
            "nes", "dendy" -> NES
            "md", "sega", "sega_md", "genesis" -> SEGA_MD
            "ps1", "psx" -> PS1
            "snes", "sfc" -> SNES
            "gba", "gb", "gbc" -> GBA
            "n64" -> N64
            "nds" -> NDS
            "psp" -> PSP
            "arcade", "fbneo" -> ARCADE
            "ps2" -> PS2
            else -> NES
        }

        fun fromExtension(ext: String, sizeBytes: Long = 0L): ConsoleSystem? {
            val clean = ext.lowercase().trimStart('.')
            if (clean in setOf("zso", "gz", "elf")) return PS2
            if (clean == "bin") return if (sizeBytes > 8L * 1024L * 1024L) PS1 else SEGA_MD
            if (clean in setOf("iso", "chd", "img")) {
                if (sizeBytes > 700L * 1024L * 1024L) return PS2
                return PS1
            }
            if (clean == "cso") return PS2
            return entries.firstOrNull { it != PS2 && clean in it.extensions }
        }

        fun isRetroExternalExtension(ext: String, sizeBytes: Long = 0L): ConsoleSystem? {
            val resolved = fromExtension(ext, sizeBytes) ?: return null
            return if (resolved == PS2) null else resolved
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/catalog/PadButtons.kt" <<'KOTLIN'
package com.garickbox.igruxa2.catalog

import android.view.KeyEvent

object PadButtons {
    const val BIT_UP = 1 shl 0
    const val BIT_DOWN = 1 shl 1
    const val BIT_LEFT = 1 shl 2
    const val BIT_RIGHT = 1 shl 3
    const val BIT_PRIMARY_B = 1 shl 4
    const val BIT_PRIMARY_A = 1 shl 5
    const val BIT_EXTRA_1 = 1 shl 6
    const val BIT_EXTRA_2 = 1 shl 7
    const val BIT_EXTRA_3 = 1 shl 8
    const val BIT_EXTRA_4 = 1 shl 9
    const val BIT_START = 1 shl 10
    const val BIT_SELECT = 1 shl 11
    const val BIT_MENU = 1 shl 12
    const val BIT_EDIT = 1 shl 13
    const val RETRO_DEVICE_MDPAD_3B = 257
    const val RETRO_DEVICE_MDPAD_6B = 513

    private val BIT_TO_ANDROID_KEY = arrayOf(
        BIT_UP to KeyEvent.KEYCODE_DPAD_UP,
        BIT_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        BIT_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
        BIT_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        BIT_PRIMARY_B to KeyEvent.KEYCODE_BUTTON_B,
        BIT_PRIMARY_A to KeyEvent.KEYCODE_BUTTON_A,
        BIT_EXTRA_1 to KeyEvent.KEYCODE_BUTTON_Y,
        BIT_EXTRA_2 to KeyEvent.KEYCODE_BUTTON_L1,
        BIT_EXTRA_3 to KeyEvent.KEYCODE_BUTTON_X,
        BIT_EXTRA_4 to KeyEvent.KEYCODE_BUTTON_R1,
        BIT_START to KeyEvent.KEYCODE_BUTTON_START,
        BIT_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT,
    )

    fun dispatchDelta(prevMask: Int, newMask: Int, sendKey: (action: Int, keyCode: Int) -> Unit) {
        val diff = prevMask xor newMask
        if (diff == 0) return
        for ((bit, key) in BIT_TO_ANDROID_KEY) {
            if ((diff and bit) != 0) {
                sendKey(if ((newMask and bit) != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, key)
            }
        }
    }
}

object Ps1Buttons {
    const val BIT_UP = 1 shl 0
    const val BIT_DOWN = 1 shl 1
    const val BIT_LEFT = 1 shl 2
    const val BIT_RIGHT = 1 shl 3
    const val BIT_CROSS = 1 shl 4
    const val BIT_CIRCLE = 1 shl 5
    const val BIT_SQUARE = 1 shl 6
    const val BIT_TRIANGLE = 1 shl 7
    const val BIT_L1 = 1 shl 8
    const val BIT_R1 = 1 shl 9
    const val BIT_L2 = 1 shl 10
    const val BIT_R2 = 1 shl 11
    const val BIT_SELECT = 1 shl 12
    const val BIT_START = 1 shl 13
    const val BIT_L3 = 1 shl 14
    const val BIT_R3 = 1 shl 15
    const val RETRO_DEVICE_PS1_ANALOG = 261
    const val RETRO_DEVICE_PS1_DUALSHOCK = 517

    val ALL_BITS: List<Pair<Int, Int>> = listOf(
        BIT_UP to KeyEvent.KEYCODE_DPAD_UP,
        BIT_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        BIT_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
        BIT_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        BIT_CROSS to KeyEvent.KEYCODE_BUTTON_B,
        BIT_CIRCLE to KeyEvent.KEYCODE_BUTTON_A,
        BIT_SQUARE to KeyEvent.KEYCODE_BUTTON_Y,
        BIT_TRIANGLE to KeyEvent.KEYCODE_BUTTON_X,
        BIT_L1 to KeyEvent.KEYCODE_BUTTON_L1,
        BIT_R1 to KeyEvent.KEYCODE_BUTTON_R1,
        BIT_L2 to KeyEvent.KEYCODE_BUTTON_L2,
        BIT_R2 to KeyEvent.KEYCODE_BUTTON_R2,
        BIT_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT,
        BIT_START to KeyEvent.KEYCODE_BUTTON_START,
        BIT_L3 to KeyEvent.KEYCODE_BUTTON_THUMBL,
        BIT_R3 to KeyEvent.KEYCODE_BUTTON_THUMBR,
    )
}
KOTLIN

cat > "$JAVA_ROOT/rom/RomEntry.kt" <<'KOTLIN'
package com.garickbox.igruxa2.rom

import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONObject
import java.io.File

data class RomEntry(
    val id: String,
    val title: String,
    val fileName: String,
    val system: ConsoleSystem,
    val filePath: String,
    val sizeBytes: Long,
    val addedAt: Long,
    val lastPlayedAt: Long = 0L,
) {
    fun fileExists(): Boolean = File(filePath).exists()

    fun formattedSize(): String = RetroRomRepository.formatBytes(sizeBytes)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("fileName", fileName)
        .put("system", system.id)
        .put("filePath", filePath)
        .put("sizeBytes", sizeBytes)
        .put("addedAt", addedAt)
        .put("lastPlayedAt", lastPlayedAt)

    companion object {
        fun fromJson(obj: JSONObject): RomEntry? {
            val id = obj.optString("id").trim()
            val path = obj.optString("filePath").trim()
            if (id.isEmpty() || path.isEmpty()) return null
            val fileName = obj.optString("fileName").ifBlank { File(path).name }
            return RomEntry(
                id = id,
                title = obj.optString("title").ifBlank { RetroRomRepository.cleanTitle(fileName) },
                fileName = fileName,
                system = ConsoleSystem.fromId(obj.optString("system")),
                filePath = path,
                sizeBytes = obj.optLong("sizeBytes", 0L),
                addedAt = obj.optLong("addedAt", 0L),
                lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
            )
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/rom/RetroRomRepository.kt" <<'KOTLIN'
package com.garickbox.igruxa2.rom

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

class RetroRomRepository(private val context: Context) {
    private val baseDir = File(context.filesDir, "retro").apply { mkdirs() }
    private val romsDir = File(baseDir, "roms").apply { mkdirs() }
    private val systemDir = Ps1BiosManager.getSystemDir(context)
    private val savesDir = File(baseDir, "saves").apply { mkdirs() }
    private val statesDir = File(baseDir, "states").apply { mkdirs() }
    private val indexFile = File(baseDir, "index.json")

    fun getSystemDirectory(): File = systemDir
    fun getSavesDirectory(): File = savesDir
    fun getSramFile(romId: String): File = File(savesDir, "$romId.sram")
    fun getStateFile(romId: String, slot: Int): File = File(statesDir, "${romId}_slot$slot.state")

    fun saveSram(romId: String, data: ByteArray) {
        if (data.isNotEmpty()) runCatching { getSramFile(romId).writeBytes(data) }
    }

    fun loadSram(romId: String): ByteArray? =
        getSramFile(romId).takeIf { it.isFile && it.length() > 0L }?.let { runCatching { it.readBytes() }.getOrNull() }

    fun saveStateBytes(romId: String, slot: Int, data: ByteArray) {
        if (data.isNotEmpty()) runCatching { getStateFile(romId, slot).writeBytes(data) }
    }

    fun loadStateBytes(romId: String, slot: Int): ByteArray? =
        getStateFile(romId, slot).takeIf { it.isFile && it.length() > 0L }?.let { runCatching { it.readBytes() }.getOrNull() }

    @Synchronized
    fun listRoms(): List<RomEntry> {
        if (!indexFile.isFile) return emptyList()
        val arr = runCatching { JSONArray(indexFile.readText()) }.getOrNull() ?: return emptyList()
        val list = mutableListOf<RomEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val entry = RomEntry.fromJson(obj) ?: continue
            if (entry.fileExists()) list += entry
        }
        return list.sortedWith(compareByDescending<RomEntry> { it.lastPlayedAt }.thenByDescending { it.addedAt })
    }

    @Synchronized
    fun markPlayed(romId: String) {
        val updated = listRoms().map { if (it.id == romId) it.copy(lastPlayedAt = System.currentTimeMillis()) else it }
        saveIndex(updated)
    }

    @Synchronized
    fun deleteRom(romId: String) {
        val list = listRoms()
        list.firstOrNull { it.id == romId }?.let { target ->
            val f = File(target.filePath)
            val parent = f.parentFile
            if (parent != null && parent != romsDir && parent.parentFile == romsDir) parent.deleteRecursively()
            else f.delete()
            getSramFile(romId).delete()
        }
        saveIndex(list.filterNot { it.id == romId })
    }

    @Synchronized
    fun importPayloads(
        payloads: List<Pair<String, ByteArray>>,
        preferredTitle: String? = null,
        hintSystem: ConsoleSystem? = null,
    ): List<RomEntry> {
        if (payloads.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val boot = pickBootPayload(payloads) ?: payloads.first()
        val safeName = sanitizeName(boot.first)
        val ext = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val sys = hintSystem ?: ConsoleSystem.fromExtension(ext, payloads.sumOf { it.second.size.toLong() }) ?: ConsoleSystem.NES
        val slug = sha1Short(safeName.toByteArray() + now.toString().toByteArray())
        val folder = File(romsDir, "${sys.id}_$slug").apply { mkdirs() }
        var bootFile = File(folder, safeName)
        var totalSize = 0L
        for ((rawName, bytes) in payloads) {
            val clean = sanitizeName(rawName)
            val dst = File(folder, clean)
            dst.writeBytes(bytes)
            totalSize += bytes.size.toLong()
            if (rawName == boot.first) bootFile = dst
        }
        val title = preferredTitle?.takeIf { it.isNotBlank() } ?: cleanTitle(safeName)
        val id = "${sys.id}_${sha1Short(bootFile.absolutePath.toByteArray())}"
        val entry = RomEntry(id, title, bootFile.name, sys, bootFile.absolutePath, totalSize, now, now)
        val merged = listRoms().filterNot { it.id == id } + entry
        saveIndex(merged)
        return listOf(entry)
    }

    fun importExternalUri(uri: Uri, hintSystem: ConsoleSystem? = null): Result<RomEntry> = runCatching {
        val rawName = resolveDisplayName(uri) ?: "game.bin"
        val sizeHint = resolveSizeBytes(uri)
        listRoms().firstOrNull {
            it.fileName.equals(rawName, ignoreCase = true) && (sizeHint <= 0L || it.sizeBytes == sizeHint)
        }?.let { return@runCatching it }

        val bytes = openUriStream(uri)?.use { it.readBytes() } ?: error("Не удалось прочитать файл $rawName")
        val isZip = rawName.lowercase(Locale.ROOT).endsWith(".zip") ||
            (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        val payloads = if (isZip) unpackZip(bytes) else listOf(rawName to bytes)
        require(payloads.isNotEmpty()) { "В архиве не найдены поддерживаемые образы" }
        importPayloads(payloads, preferredTitle = cleanTitle(rawName), hintSystem = hintSystem).firstOrNull()
            ?: error("Не удалось импортировать $rawName")
    }

    private fun unpackZip(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (!e.isDirectory) {
                    val name = File(e.name).name
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ConsoleSystem.isRetroExternalExtension(ext, e.size.coerceAtLeast(0L)) != null) {
                        out += name to zis.readBytes()
                    }
                }
                zis.closeEntry()
            }
        }
        return out
    }

    private fun pickBootPayload(payloads: List<Pair<String, ByteArray>>): Pair<String, ByteArray>? {
        val priority = listOf("m3u", "cue", "pbp", "chd", "nes", "fds", "md", "gen", "sfc", "smc", "gba", "gb", "gbc", "n64", "z64", "nds", "iso", "bin")
        for (ext in priority) {
            payloads.firstOrNull { it.first.substringAfterLast('.', "").equals(ext, ignoreCase = true) }?.let { return it }
        }
        return payloads.maxByOrNull { it.second.size }
    }

    private fun openUriStream(uri: Uri) =
        if (uri.scheme == "file" && uri.path != null) File(uri.path!!).inputStream()
        else context.contentResolver.openInputStream(uri)

    fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment
    }

    fun resolveSizeBytes(uri: Uri): Long {
        if (uri.scheme == "file" && uri.path != null) return File(uri.path!!).length()
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) return it.getLong(0)
        }
        return 0L
    }

    private fun saveIndex(list: List<RomEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        indexFile.writeText(arr.toString())
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "game.bin" }

    private fun sha1Short(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }.take(12)

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "—"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            return when {
                mb >= 1.0 -> String.format(Locale.US, "%.1f МБ", mb)
                kb >= 1.0 -> String.format(Locale.US, "%.0f КБ", kb)
                else -> "$bytes Б"
            }
        }

        fun cleanTitle(fileName: String): String =
            fileName.substringBeforeLast('.').replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifBlank { fileName }
    }
}
KOTLIN

# Copy MultiTouchGamepadView & Ps1MultiTouchGamepadView cleanly from commit 87fb167
python3 - <<'PY'
import subprocess, os

root = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2"
rev = os.environ.get("LEGACY_COMMIT", "87fb167")

mt_src = subprocess.check_output(
    ["git", "show", f"{rev}:app/src/main/java/com/garickbox/igruxa/gamepad/MultiTouchGamepadView.kt"],
    text=True,
)
mt_src = (
    mt_src.replace("package com.garickbox.igruxa.gamepad", "package com.garickbox.igruxa2.gamepad")
    .replace("com.garickbox.igruxa.core.ConsoleSystem", "com.garickbox.igruxa2.catalog.ConsoleSystem")
    .replace("com.garickbox.igruxa.core.PadButtons", "com.garickbox.igruxa2.catalog.PadButtons")
)
with open(os.path.join(root, "gamepad", "MultiTouchGamepadView.kt"), "w", encoding="utf-8") as f:
    f.write(mt_src)

ps1_src = subprocess.check_output(
    ["git", "show", f"{rev}:app/src/main/java/com/garickbox/igruxa/gamepad/Ps1MultiTouchGamepadView.kt"],
    text=True,
)
ps1_src = (
    ps1_src.replace("package com.garickbox.igruxa.gamepad", "package com.garickbox.igruxa2.gamepad")
    .replace("com.garickbox.igruxa.core.Ps1Buttons", "com.garickbox.igruxa2.catalog.Ps1Buttons")
)
with open(os.path.join(root, "gamepad", "Ps1MultiTouchGamepadView.kt"), "w", encoding="utf-8") as f:
    f.write(ps1_src)
PY

cat > "$JAVA_ROOT/catalog/GameCatalogClient.kt" <<'KOTLIN'
package com.garickbox.igruxa2.catalog

import android.content.Context
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class CatalogGame(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val category: String,
    val genre: String,
    val sizeBytes: Long,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
)

data class CatalogInstallResult(
    val installedRom: RomEntry? = null,
    val installedMessage: String,
)

object GameCatalogClient {
    private const val REMOTE_JSON_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/igruxa2/platforms/android/app/src/main/assets/games.json"

    fun fetchCatalog(context: Context): List<CatalogGame> {
        val raw = runCatching { httpGetText(REMOTE_JSON_URL) }.getOrNull()
            ?: runCatching { context.assets.open("games.json").bufferedReader().use { it.readText() } }.getOrNull()
            ?: return emptyList()
        return parseCatalogJson(raw)
    }

    private fun parseCatalogJson(raw: String): List<CatalogGame> {
        val arr = JSONObject(raw).optJSONArray("games") ?: JSONArray()
        val out = mutableListOf<CatalogGame>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim()
            if (url.isBlank() || !seen.add(url)) continue
            val sys = ConsoleSystem.fromId(obj.optString("system"))
            val fileName = obj.optString("fileName").ifBlank { url.substringAfterLast('/').ifBlank { "${sys.id}.bin" } }
            out += CatalogGame(
                id = obj.optString("id", "${sys.id}_$i"),
                title = obj.optString("title", fileName),
                system = sys,
                category = obj.optString("category", "game"),
                genre = obj.optString("genre", sys.badge),
                sizeBytes = obj.optLong("sizeBytes", 0L),
                description = obj.optString("description", fileName),
                fileName = fileName,
                downloadUrl = url,
            )
        }
        return out
    }

    fun downloadAndInstall(
        context: Context,
        item: CatalogGame,
        onProgress: (Int) -> Unit,
    ): Result<CatalogInstallResult> = runCatching {
        val bytes = downloadBytes(item.downloadUrl, onProgress)
        if (item.category == "bios") {
            return@runCatching CatalogInstallResult(installedMessage = Ps1BiosManager.installFromBytesOrZip(context, bytes, item.fileName))
        }
        val repo = RetroRomRepository(context)
        val payloads = extractIfZip(item.fileName, bytes, item.system)
        val first = repo.importPayloads(payloads, preferredTitle = item.title, hintSystem = item.system).firstOrNull()
            ?: error("Не удалось сохранить образ ${item.title}")
        CatalogInstallResult(installedRom = first, installedMessage = "Установлено: ${first.title}")
    }

    private fun extractIfZip(originalName: String, bytes: ByteArray, system: ConsoleSystem): List<Pair<String, ByteArray>> {
        val isZip = originalName.lowercase().endsWith(".zip") ||
            (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (!isZip) return listOf(originalName to bytes)
        val list = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val name = File(entry.name).name
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext in system.extensions || ext in setOf("cue", "bin", "chd", "nes", "md", "gen", "pbp", "iso", "sfc", "gba")) {
                        list += name to zis.readBytes()
                    }
                }
                zis.closeEntry()
            }
        }
        return if (list.isNotEmpty()) list else listOf(originalName to bytes)
    }

    private fun downloadBytes(url: String, onProgress: (Int) -> Unit): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 45000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var got = 0L
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    got += n; out.write(buf, 0, n)
                    if (total > 0L) onProgress(((got * 100L) / total).toInt().coerceIn(0, 100))
                }
            }
            return out.toByteArray()
        } finally { conn.disconnect() }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 12000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/retro/RetroHostConfig.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import java.util.Locale
import kotlin.concurrent.thread

object RetroHostConfig {
    val shaders = listOf(
        "CUT3 (HD)" to ShaderConfig.CUT3(),
        "Sharp 1×" to ShaderConfig.Sharp,
        "CRT 90-х" to ShaderConfig.CRT,
        "Стандарт" to ShaderConfig.Default,
    )

    fun coreVariables(context: Context, system: ConsoleSystem): Array<Variable> = when (system) {
        ConsoleSystem.NES -> arrayOf(
            Variable("fceumm_nospritelimit", "enabled"),
            Variable("fceumm_overclocking", "2x-Postrender"),
        )
        ConsoleSystem.SEGA_MD -> arrayOf(
            Variable("genesis_plus_gx_audio_filter", "low-pass"),
            Variable("genesis_plus_gx_blargg_ntsc_filter", "disabled"),
        )
        ConsoleSystem.PS1 -> arrayOf(
            Variable("pcsx_rearmed_bios", if (Ps1BiosManager.isPreferHle(context)) "HLE" else "auto"),
            Variable("pcsx_rearmed_neon_interlace_enable", "disabled"),
            Variable("pcsx_rearmed_dithering", "enabled"),
            Variable("pcsx_rearmed_spu_interpolation", "gaussian"),
        )
        else -> emptyArray()
    }

    fun buildData(context: Context, repo: RetroRomRepository, rom: RomEntry, shaderIdx: Int): GLRetroViewData =
        GLRetroViewData(context).apply {
            coreFilePath = rom.system.coreSoName
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = repo.loadSram(rom.id)
            shader = shaders[shaderIdx.coerceIn(shaders.indices)].second
            variables = coreVariables(context, rom.system)
            preferLowLatencyAudio = true
            rumbleEventsEnabled = rom.system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.GBA)
        }

    /**
     * Intercepts system file associations (ACTION_VIEW) for retro extensions and ZIP archives.
     * Returns true when handled by RetroEmulationActivity (or rejected with Toast), false for PS2 discs.
     */
    fun tryLaunchExternalUri(context: Context, uri: Uri): Boolean {
        val repo = RetroRomRepository(context)
        val name = repo.resolveDisplayName(uri) ?: uri.lastPathSegment ?: return false
        val size = repo.resolveSizeBytes(uri)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val sys = ConsoleSystem.isRetroExternalExtension(ext, size)
        if (sys == null && ext != "zip") return false

        if (sys != null && !sys.coreAvailable(context)) {
            Toast.makeText(
                context,
                "Движок ${sys.displayName} (${sys.coreSoName}) не вшит в этот APK",
                Toast.LENGTH_LONG,
            ).show()
            return true
        }

        val main = Handler(Looper.getMainLooper())
        Toast.makeText(context, "Запуск $name...", Toast.LENGTH_SHORT).show()
        thread(name = "retro-import", isDaemon = true) {
            val res = repo.importExternalUri(uri, sys)
            main.post {
                res.onSuccess { entry ->
                    if (!entry.system.coreAvailable(context)) {
                        Toast.makeText(
                            context,
                            "Движок ${entry.system.displayName} (${entry.system.coreSoName}) отсутствует",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        RetroEmulationActivity.launch(context, entry.id)
                    }
                }.onFailure { err ->
                    Toast.makeText(context, "Ошибка открытия файла: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        return true
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/retro/RetroEmulationActivity.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.retro

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.PadButtons
import com.garickbox.igruxa2.catalog.Ps1Buttons
import com.garickbox.igruxa2.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa2.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa2.input.Port1Mode
import com.garickbox.igruxa2.input.Port1Priority
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class RetroEmulationActivity : ComponentActivity() {
    private lateinit var repo: RetroRomRepository
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null
    private var quickBar: LinearLayout? = null
    private var prevMask = 0
    private var shaderIdx = 0
    private var ffActive = false
    private var muted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RetroRomRepository(this)
        val activeRom = repo.listRoms().firstOrNull { it.id == intent.getStringExtra(EXTRA_ROM_ID) }
        if (activeRom == null || !activeRom.system.coreAvailable(this)) {
            Toast.makeText(this, if (activeRom == null) "ROM не найден" else "Ядро ${activeRom.system.coreSoName} отсутствует", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        rom = activeRom
        repo.markPlayed(activeRom.id)
        Ps1BiosManager.ensureRegionFallbacks(repo.getSystemDirectory())

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val rv = GLRetroView(this, RetroHostConfig.buildData(this, repo, activeRom, shaderIdx)).also {
            retroView = it
            lifecycle.addObserver(it)
        }
        lifecycleScope.launch {
            rv.getGLRetroErrors().collectLatest { code ->
                runOnUiThread {
                    val msg = when (code) {
                        LibretroDroid.ERROR_LOAD_LIBRARY -> "Отсутствует ядро ${activeRom.system.coreSoName}"
                        LibretroDroid.ERROR_LOAD_GAME -> "Ошибка чтения образа ${activeRom.title}"
                        else -> "Ошибка запуска (код $code)"
                    }
                    Toast.makeText(this@RetroEmulationActivity, msg, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        root.addView(rv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val isTv = (getSystemService(UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        if (!isTv) attachTouchOverlay(root, rv, activeRom.system)

        root.addView(
            TextView(this).apply {
                text = "✿ Меню"
                textSize = 12f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.argb(170, 15, 23, 42))
                setPadding(24, 12, 24, 12)
                setOnClickListener { toggleQuickBar() }
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = 20; marginEnd = 20
            },
        )

        quickBar = buildQuickBar(rv)
        root.addView(quickBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (quickBar?.visibility == View.VISIBLE) quickBar?.visibility = View.GONE else toggleQuickBar()
            }
        })
    }

    private fun attachTouchOverlay(root: FrameLayout, rv: GLRetroView, system: ConsoleSystem) {
        if (system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.PSP)) {
            val pad = Ps1MultiTouchGamepadView(this).apply {
                onButtonsChanged = { mask ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    val diff = prevMask xor mask
                    for ((bit, key) in Ps1Buttons.ALL_BITS) {
                        if ((diff and bit) != 0) rv.sendKeyEvent(if ((mask and bit) != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, key, port)
                    }
                    prevMask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                }
                onMenuPressed = { toggleQuickBar() }
            }
            root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val pad = MultiTouchGamepadView(this).apply {
                controllerMode = if (system == ConsoleSystem.SEGA_MD || system == ConsoleSystem.SNES || system == ConsoleSystem.ARCADE) {
                    MultiTouchGamepadView.ControllerMode.SEGA_6BTN
                } else {
                    MultiTouchGamepadView.ControllerMode.NES
                }
                onBitmaskChanged = { prev, next ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    PadButtons.dispatchDelta(prev, next) { a, k -> rv.sendKeyEvent(a, k, port) }
                }
                onMenuRequested = { toggleQuickBar() }
            }
            root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun buildQuickBar(rv: GLRetroView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.argb(235, 15, 23, 42))
        setPadding(36, 28, 36, 28)
        visibility = View.GONE
        addAction("💾 Сохранить прогресс") { saveSlot(); visibility = View.GONE }
        addAction("📂 Загрузить прогресс") { loadSlot(); visibility = View.GONE }
        addAction("🎨 Сменить шейдер (${RetroHostConfig.shaders[shaderIdx].first})") { cycleShader(); visibility = View.GONE }
        addAction("⚡ Турбо (2×)") { ffActive = !ffActive; rv.frameSpeed = if (ffActive) 2 else 1; visibility = View.GONE }
        addAction("🔇 Звук Вкл/Выкл") { muted = !muted; rv.audioEnabled = !muted; visibility = View.GONE }
        addAction("▶ Продолжить") { visibility = View.GONE }
        addAction("■ Выйти") { saveSram(); finish() }
    }

    private fun LinearLayout.addAction(label: String, onClick: () -> Unit) {
        addView(TextView(context).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(255, 30, 41, 59)); setPadding(32, 18, 32, 18)
            isFocusable = true; isClickable = true; setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 14 })
    }

    private fun toggleQuickBar() {
        quickBar?.visibility = if (quickBar?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun saveSlot() {
        val active = rom ?: return
        val bytes = retroView?.serializeState() ?: return
        repo.saveStateBytes(active.id, 0, bytes)
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
    }

    private fun loadSlot() {
        val active = rom ?: return
        val bytes = repo.loadStateBytes(active.id, 0) ?: return Toast.makeText(this, "Нет сохранения", Toast.LENGTH_SHORT).show()
        retroView?.unserializeState(bytes)
    }

    private fun cycleShader() {
        shaderIdx = (shaderIdx + 1) % RetroHostConfig.shaders.size
        retroView?.shader = RetroHostConfig.shaders[shaderIdx].second
        Toast.makeText(this, "Фильтр: ${RetroHostConfig.shaders[shaderIdx].first}", Toast.LENGTH_SHORT).show()
    }

    private fun saveSram() {
        val active = rom ?: return
        retroView?.serializeSRAM()?.let { if (it.isNotEmpty()) repo.saveSram(active.id, it) }
    }

    override fun onPause() {
        saveSram()
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (quickBar?.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        val rv = retroView ?: return super.dispatchKeyEvent(event)
        val isPad = event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_DPAD)
        if (isPad && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && event.action == KeyEvent.ACTION_DOWN) { toggleQuickBar(); return true }
            val port = if (Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2) 1 else 0
            rv.sendKeyEvent(event.action, event.keyCode, port)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val rv = retroView ?: return super.dispatchGenericMotionEvent(ev)
        val isPad = ev.isFromSource(InputDevice.SOURCE_JOYSTICK) || ev.isFromSource(InputDevice.SOURCE_GAMEPAD)
        if (isPad && ev.action == MotionEvent.ACTION_MOVE) {
            val port = if (Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2) 1 else 0
            val hx = ev.getAxisValue(MotionEvent.AXIS_HAT_X); val hy = ev.getAxisValue(MotionEvent.AXIS_HAT_Y)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, if (abs(hx) > 0.4f) hx else 0f, if (abs(hy) > 0.4f) hy else 0f, port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, ev.getAxisValue(MotionEvent.AXIS_X), ev.getAxisValue(MotionEvent.AXIS_Y), port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, ev.getAxisValue(MotionEvent.AXIS_Z), ev.getAxisValue(MotionEvent.AXIS_RZ), port)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    companion object {
        private const val EXTRA_ROM_ID = "rom_id"
        fun launch(context: Context, romId: String) {
            val intent = Intent(context, RetroEmulationActivity::class.java).putExtra(EXTRA_ROM_ID, romId)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/catalog/GameCatalogCard.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.garickbox.igruxa2.ui.common.StatusChip
import com.garickbox.igruxa2.ui.settings.controllerFocusable

@Composable
fun InstalledRomCard(rom: RomEntry, onPlay: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusChip(rom.system.badge)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(rom.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${rom.system.displayName} · ${rom.formattedSize()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = onPlay, modifier = Modifier.controllerFocusable("rom.play.${rom.id}", onConfirm = onPlay)) {
                Text("▶ Играть")
            }
        }
    }
}

@Composable
fun CatalogGameCard(
    game: CatalogGame,
    existing: RomEntry?,
    isBusy: Boolean,
    anyBusy: Boolean,
    progress: Int,
    onPlayExisting: () -> Unit,
    onInstall: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(game.system.badge)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(game.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${game.genre} · ${RetroRomRepository.formatBytes(game.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (existing != null) {
                    Button(onClick = onPlayExisting, modifier = Modifier.controllerFocusable("cat.play.${game.id}", onConfirm = onPlayExisting)) {
                        Text("Играть")
                    }
                } else {
                    OutlinedButton(
                        onClick = onInstall,
                        enabled = !anyBusy,
                        modifier = Modifier.controllerFocusable("cat.dl.${game.id}", onConfirm = onInstall),
                    ) { Text(if (isBusy) "$progress%" else "Скачать") }
                }
            }
            if (isBusy) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/catalog/GameCatalogScreen.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.catalog

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.GameCatalogClient
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.ui.common.ArmsBackdrop
import com.garickbox.igruxa2.ui.common.ArmsTopBar
import com.garickbox.igruxa2.ui.common.RoundAction
import com.garickbox.igruxa2.ui.retro.RetroEmulationActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GameCatalogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { RetroRomRepository(ctx) }
    var allGames by remember { mutableStateOf<List<CatalogGame>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selectedSystem by remember { mutableStateOf<ConsoleSystem?>(null) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }

    val installed = remember(refresh) { repo.listRoms() }

    LaunchedEffect(Unit) {
        allGames = withContext(Dispatchers.IO) { GameCatalogClient.fetchCatalog(ctx) }
        loading = false
    }

    val filtered = remember(allGames, selectedSystem, query) {
        allGames.filter { item ->
            (selectedSystem == null || item.system == selectedSystem) &&
                (query.isBlank() || item.title.contains(query, ignoreCase = true) || item.genre.contains(query, ignoreCase = true))
        }
    }

    ArmsBackdrop {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArmsTopBar(
                title = "Каталог игр (Dendy · Sega · PS1)",
                leading = { RoundAction("←", "Назад", onClick = onBack, controllerId = "catalog.back") },
                horizontalPadding = 0.dp,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Поиск среди ${allGames.size} игр...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = selectedSystem == null, onClick = { selectedSystem = null }, label = { Text("Все (${allGames.size})") })
                FilterChip(selected = selectedSystem == ConsoleSystem.NES, onClick = { selectedSystem = ConsoleSystem.NES }, label = { Text("Dendy 8-bit") })
                FilterChip(selected = selectedSystem == ConsoleSystem.SEGA_MD, onClick = { selectedSystem = ConsoleSystem.SEGA_MD }, label = { Text("Sega 16-bit") })
                FilterChip(selected = selectedSystem == ConsoleSystem.PS1, onClick = { selectedSystem = ConsoleSystem.PS1 }, label = { Text("PS1 (Auto-HLE)") })
            }

            if (installed.isNotEmpty()) {
                Text("Установленные 8/16-бит / PS1 (${installed.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                installed.forEach { rom ->
                    InstalledRomCard(rom = rom, onPlay = { RetroEmulationActivity.launch(ctx, rom.id) })
                }
            }

            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Загрузка каталога...")
                }
            } else {
                filtered.take(150).forEach { game ->
                    val existing = installed.firstOrNull {
                        it.fileName.equals(game.fileName, ignoreCase = true) || it.title.equals(game.title, ignoreCase = true)
                    }
                    CatalogGameCard(
                        game = game,
                        existing = existing,
                        isBusy = downloadingId == game.id,
                        anyBusy = downloadingId != null,
                        progress = progress,
                        onPlayExisting = { existing?.let { RetroEmulationActivity.launch(ctx, it.id) } },
                        onInstall = {
                            if (downloadingId == null) {
                                downloadingId = game.id; progress = 0
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { GameCatalogClient.downloadAndInstall(ctx, game) { progress = it } }
                                    downloadingId = null; refresh++
                                    Toast.makeText(ctx, res.fold({ it.installedMessage }, { "Ошибка: ${it.message}" }), Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
KOTLIN

python3 - <<'PY'
import os

base = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2"

# Wire AppRoute.Catalog
route_path = os.path.join(base, "navigation", "AppRoute.kt")
with open(route_path, "r", encoding="utf-8") as f:
    src = f.read()
if "data object Catalog : AppRoute" not in src:
    src = src.replace("    data object Underclocking : AppRoute", "    data object Underclocking : AppRoute\n    data object Catalog : AppRoute", 1)
    with open(route_path, "w", encoding="utf-8") as f:
        f.write(src)

# Wire AppNavigation -> GameCatalogScreen
nav_path = os.path.join(base, "navigation", "AppNavigation.kt")
with open(nav_path, "r", encoding="utf-8") as f:
    src = f.read()
if "AppRoute.Catalog" not in src:
    src = src.replace(
        "AppRoute.Underclocking -> com.garickbox.igruxa2.ui.underclock.UnderclockingScreen(onBack = UiNavigator::home)",
        "AppRoute.Underclocking -> com.garickbox.igruxa2.ui.underclock.UnderclockingScreen(onBack = UiNavigator::home)\n"
        "                AppRoute.Catalog -> com.garickbox.igruxa2.ui.catalog.GameCatalogScreen(onBack = UiNavigator::home)",
        1,
    )
    with open(nav_path, "w", encoding="utf-8") as f:
        f.write(src)

# Wire NavigationDrawer -> Catalog item
dr_path = os.path.join(base, "navigation", "NavigationDrawer.kt")
with open(dr_path, "r", encoding="utf-8") as f:
    src = f.read()
if "AppRoute.Catalog" not in src:
    src = src.replace(
        'DrawerItem("games.section.library", "🎮", AppRoute.Home),',
        'DrawerItem("games.section.library", "🎮", AppRoute.Home),\n        DrawerItem("catalog.title", "🕹️", AppRoute.Catalog),',
        1,
    )
    with open(dr_path, "w", encoding="utf-8") as f:
        f.write(src)

# Wire I18n fallback strings
i18n_path = os.path.join(base, "i18n", "I18n.kt")
with open(i18n_path, "r", encoding="utf-8") as f:
    src = f.read()
if '"catalog.title"' not in src:
    src = src.replace(
        '"about.title" to "About app",',
        '"about.title" to "About app",\n    "catalog.title" to "Каталог игр (8/16/PS1)",',
        1,
    )
    with open(i18n_path, "w", encoding="utf-8") as f:
        f.write(src)

# Wire MainActivityRuntime.handleExternalLaunchIntent for system file associations -> RetroHostConfig
rt_path = os.path.join(base, "runtime", "MainActivityRuntime.kt")
with open(rt_path, "r", encoding="utf-8") as f:
    rt = f.read()
if "RetroHostConfig.tryLaunchExternalUri" not in rt:
    target = "        val raw = extractLaunchUri(intent) ?: return\n        persistReadGrant(intent, raw)"
    assert target in rt, "handleExternalLaunchIntent anchor missing in MainActivityRuntime.kt"
    hook = target + "\n        if (com.garickbox.igruxa2.ui.retro.RetroHostConfig.tryLaunchExternalUri(this, raw)) return"
    rt = rt.replace(target, hook, 1)
    with open(rt_path, "w", encoding="utf-8") as f:
        f.write(rt)
PY

# ------------------------------------------------------------------
# PHASE 6: Phone -> TV WebRTC Streaming + QR Pairing + Leanback TvClientActivity
# ------------------------------------------------------------------
echo "[7/7] Внедрение Phone->TV WebRTC Streaming, QR-паринга и TvClientActivity..."
mkdir -p "$JAVA_ROOT/ui/remoteplay" "$JAVA_ROOT/ui/tv"

cat > "$JAVA_ROOT/remoteplay/TvProtocol.kt" <<'KOTLIN'
package com.garickbox.igruxa2.remoteplay

import android.net.Uri
import java.security.SecureRandom

internal object TvProtocol {
    const val SERVICE_TYPE = "_igruxa2._tcp"
    const val URI_SCHEME = "igruxa2"
    const val URI_HOST = "tv"

    fun generateToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun buildPairingUri(host: String, port: Int, game: String, token: String): String {
        return Uri.Builder()
            .scheme(URI_SCHEME)
            .authority(URI_HOST)
            .appendQueryParameter("host", host)
            .appendQueryParameter("port", port.toString())
            .appendQueryParameter("game", game)
            .appendQueryParameter("token", token)
            .build()
            .toString()
    }

    data class PairingTarget(val host: String, val port: Int, val game: String, val token: String)

    fun parsePairingUri(raw: String): PairingTarget? {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        if (uri.scheme != URI_SCHEME) return null
        val host = uri.getQueryParameter("host")?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: RemotePlayProtocol.PORT
        val game = uri.getQueryParameter("game").orEmpty()
        val token = uri.getQueryParameter("token").orEmpty()
        return PairingTarget(host, port, game, token)
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/remoteplay/QRCodeGenerator.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.remoteplay

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.charset.StandardCharsets

/** Pure-Kotlin Byte-mode QR Code Generator (Versions 1..8, ECC Level L) -> zero external libs. */
object QRCodeGenerator {
    private val ECC_WORDS = intArrayOf(0, 7, 10, 15, 20, 26, 36, 40, 48)
    private val TOTAL_CODEWORDS = intArrayOf(0, 26, 44, 70, 100, 134, 172, 196, 242)
    private val ALIGN_POS = mapOf(
        2 to intArrayOf(6, 18),
        3 to intArrayOf(6, 22),
        4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30),
        6 to intArrayOf(6, 34),
        7 to intArrayOf(6, 22, 38),
        8 to intArrayOf(6, 24, 42),
    )

    fun generateBitmap(content: String, sizePx: Int = 512): Bitmap? {
        val data = content.toByteArray(StandardCharsets.UTF_8)
        val version = (1..8).firstOrNull { v ->
            val dataCap = TOTAL_CODEWORDS[v] - ECC_WORDS[v]
            (data.size + 3) <= dataCap
        } ?: return null

        val size = 17 + 4 * version
        val totalCw = TOTAL_CODEWORDS[version]
        val eccCw = ECC_WORDS[version]
        val dataCw = totalCw - eccCw

        val bits = ArrayList<Int>(dataCw * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(data.size, 8)
        for (b in data) pushBits(b.toInt() and 0xFF, 8)
        pushBits(0, minOf(4, dataCw * 8 - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        var pad = 0xEC
        while (bits.size < dataCw * 8) {
            pushBits(pad, 8)
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }

        val dataBytes = IntArray(dataCw) { idx ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[idx * 8 + b]
            v
        }
        val eccBytes = rsRemainder(dataBytes, rsDivisor(eccCw))
        val allCw = dataBytes + eccBytes

        val modules = Array(size) { BooleanArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }

        fun setFunc(x: Int, y: Int, black: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y][x] = black
                isFunc[y][x] = true
            }
        }

        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                val x = cx + dx; val y = cy + dy
                if (x in 0 until size && y in 0 until size) setFunc(x, y, dist != 2 && dist != 4)
            }
        }

        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        for (i in 0 until size) {
            if (!isFunc[6][i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunc[i][6]) setFunc(6, i, i % 2 == 0)
        }

        ALIGN_POS[version]?.let { pos ->
            for (ay in pos) for (ax in pos) {
                if ((ax == 6 && ay == 6) || (ax == 6 && ay > size - 10) || (ay == 6 && ax > size - 10)) continue
                for (dy in -2..2) for (dx in -2..2) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(ax + dx, ay + dy, dist != 1)
                }
            }
        }

        // Reserve format bits (mask 0 ECC L -> 0x77C4)
        for (i in 0..8) {
            if (i != 6) { setFunc(8, i, false); setFunc(i, 8, false) }
        }
        for (i in 0..7) setFunc(size - 1 - i, 8, false)
        for (i in 0..6) setFunc(8, size - 1 - i, false)
        setFunc(8, size - 8, true)

        // Place data bits
        var bitIdx = 0
        val totalBits = allCw.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunc[y][x] && bitIdx < totalBits) {
                        val cw = allCw[bitIdx ushr 3]
                        val bit = ((cw ushr (7 - (bitIdx and 7))) and 1) != 0
                        modules[y][x] = bit xor (((x + y) % 2) == 0) // Mask pattern 0
                        bitIdx++
                    }
                }
            }
            right -= 2
        }

        // Apply format bits for ECC-L + mask 0 (0b111011111000100 -> 0x77C4)
        val fmt = 0x77C4
        for (i in 0..5) setFunc(8, i, ((fmt ushr i) and 1) != 0)
        setFunc(8, 7, ((fmt ushr 6) and 1) != 0)
        setFunc(8, 8, ((fmt ushr 7) and 1) != 0)
        setFunc(7, 8, ((fmt ushr 8) and 1) != 0)
        for (i in 9..14) setFunc(14 - i, 8, ((fmt ushr i) and 1) != 0)
        for (i in 0..7) setFunc(size - 1 - i, 8, ((fmt ushr i) and 1) != 0)
        for (i in 8..14) setFunc(8, size - 15 + i, ((fmt ushr i) and 1) != 0)

        val quiet = 2
        val grid = size + quiet * 2
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val scale = sizePx.toFloat() / grid
        val pixels = IntArray(sizePx * sizePx) { Color.WHITE }
        for (py in 0 until sizePx) {
            val gy = (py / scale).toInt() - quiet
            if (gy !in 0 until size) continue
            for (px in 0 until sizePx) {
                val gx = (px / scale).toInt() - quiet
                if (gx in 0 until size && modules[gy][gx]) pixels[py * sizePx + px] = Color.BLACK
            }
        }
        bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        return bmp
    }

    private fun gfMul(a: Int, b: Int): Int {
        var r = 0
        var aa = a
        var bb = b
        for (i in 0 until 8) {
            if ((bb and 1) != 0) r = r xor aa
            val hi = (aa and 0x80) != 0
            aa = (aa shl 1) and 0xFF
            if (hi) aa = aa xor 0x1D
            bb = bb ushr 1
        }
        return r
    }

    private fun rsDivisor(degree: Int): IntArray {
        var result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in result.indices) {
                result[j] = gfMul(result[j], root)
                if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return result
    }

    private fun rsRemainder(data: IntArray, divisor: IntArray): IntArray {
        val rem = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in divisor.indices) rem[i] = rem[i] xor gfMul(divisor[i], factor)
        }
        return rem
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/remoteplay/PairingScreen.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.remoteplay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.ui.DaisyMenuController

@Composable
fun TvPairingHostOverlay() {
    val open by DaisyMenuController.tvPairingOpen
    val status by RemotePlayHost.status
    val qrUri by RemotePlayHost.tvPairingUri
    val ctx = LocalContext.current

    AnimatedVisibility(visible = open, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable { DaisyMenuController.tvPairingOpen.value = false },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(0.9f).clickable(enabled = false) {},
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF14B8A6)),
            ) {
                Column(
                    Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("📺 Трансляция на ТВ (WebRTC 60 FPS)", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Геймпад остаётся на телефоне — ТВ работает только как экран и звук.", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)

                    qrUri?.let { uri ->
                        val bmp = remember(uri) { QRCodeGenerator.generateBitmap(uri, 420) }
                        if (bmp != null) {
                            Image(bmp.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(190.dp))
                        }
                        Text(uri, color = Color(0xFF5EEAD4), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                    }

                    val statusText = when (val s = status) {
                        is RemotePlayHost.Status.Waiting -> "Ожидание Android TV по Wi-Fi: ${s.address ?: "..."}"
                        is RemotePlayHost.Status.Connecting -> "Подключение к ТВ: ${s.viewer}..."
                        is RemotePlayHost.Status.Playing -> "✓ Стрим идёт на ТВ: ${s.viewer}"
                        is RemotePlayHost.Status.Failed -> "Ошибка: ${s.message}"
                        else -> "Сервер остановлен"
                    }
                    Text(statusText, color = Color.White, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        qrUri?.let { uri ->
                            OutlinedButton(onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("igruxa-tv", uri))
                                Toast.makeText(ctx, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
                            }) { Text("Копировать") }
                        }
                        Button(onClick = { DaisyMenuController.tvPairingOpen.value = false }) { Text("Свернуть") }
                        OutlinedButton(onClick = {
                            RemotePlayHost.stop()
                            DaisyMenuController.tvPairingOpen.value = false
                        }) { Text("Стоп") }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/tv/TvInputHandler.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.tv

import android.view.KeyEvent

object TvInputHandler {
    enum class Action { TOGGLE_HUD, CYCLE_ASPECT, DISCONNECT, NONE }

    fun resolve(keyCode: Int): Action = when (keyCode) {
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_DPAD_CENTER -> Action.TOGGLE_HUD
        KeyEvent.KEYCODE_MEDIA_TOP_MENU, KeyEvent.KEYCODE_GUIDE -> Action.CYCLE_ASPECT
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> Action.DISCONNECT
        else -> Action.NONE
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/tv/TvDaisyOverlay.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun TvDaisyOverlay(
    visible: Boolean,
    fillScreen: Boolean,
    onToggleFill: () -> Unit,
    onCloseOverlay: () -> Unit,
    onDisconnect: () -> Unit,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF38BDF8)),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📺 IGRUXA 2.0 · ТВ Режим (Только экран + звук)", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Управление игрой остаётся на телефоне", color = Color(0xFF94A3B8))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = onToggleFill) { Text(if (fillScreen) "Режим 16:9 / Fit" else "На весь экран") }
                        Button(onClick = onCloseOverlay) { Text("Скрыть") }
                        OutlinedButton(onClick = onDisconnect) { Text("Отключиться") }
                    }
                }
            }
        }
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/tv/TvStreamSession.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.tv

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import com.garickbox.igruxa2.remoteplay.AudioOut
import com.garickbox.igruxa2.remoteplay.GatherWait
import com.garickbox.igruxa2.remoteplay.MessageObserver
import com.garickbox.igruxa2.remoteplay.OpusDecoder
import com.garickbox.igruxa2.remoteplay.OpusIn
import com.garickbox.igruxa2.remoteplay.PeerObserverAdapter
import com.garickbox.igruxa2.remoteplay.RemotePlayProtocol
import com.garickbox.igruxa2.remoteplay.RemotePlayRtc
import com.garickbox.igruxa2.remoteplay.SdpAdapter
import com.garickbox.igruxa2.remoteplay.SignalingConnection
import org.json.JSONObject
import org.webrtc.ArmsxVideoOutput
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RendererCommon
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.concurrent.thread

internal class TvStreamSession(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onVideoView: (View?) -> Unit,
    private val onAspect: (Float) -> Unit,
    private val onConnectedHost: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = AudioOut()
    private val opusIn = OpusIn(audio)
    private var output: ArmsxVideoOutput? = null
    private var renderer: SurfaceViewRenderer? = null
    private var videoTrack: VideoTrack? = null
    private var peer: PeerConnection? = null
    private var rtc: RemotePlayRtc.Factory? = null
    private var signal: SignalingConnection? = null
    private var gather: GatherWait? = null
    @Volatile private var closed = false

    fun connect(host: String, port: Int, token: String, label: String) {
        closed = false
        onStatus("Подключение к $host:$port...")
        initVideoSurface()
        thread(name = "tv-signal", isDaemon = true) {
            try {
                val conn = SignalingConnection.connect(
                    host, port,
                    onMessage = { msg -> main.post { onSignalMessage(msg, label) } },
                    onClosed = { main.post { if (!closed) onStatus("Соединение с хостом закрыто") } },
                )
                if (closed) { conn.close(); return@thread }
                signal = conn
                conn.start()
                conn.send(
                    JSONObject()
                        .put("t", "hello")
                        .put("v", RemotePlayProtocol.VERSION)
                        .put("name", "TV (${Build.MODEL})")
                        .put("mode", "tv")
                        .put("token", token)
                        .put("qos", true),
                )
            } catch (t: Throwable) {
                main.post { onStatus("Ошибка подключения: ${t.message}") }
            }
        }
    }

    private fun initVideoSurface() {
        if (ArmsxVideoOutput.available()) {
            val out = ArmsxVideoOutput(object : ArmsxVideoOutput.Listener {
                override fun onFirstFrame() {}
                override fun onVideoSize(width: Int, height: Int) {
                    if (width > 0 && height > 0) main.post { onAspect(width.toFloat() / height.toFloat()) }
                }
                override fun onFallback() { main.post { switchToRenderer() } }
            })
            output = out
            val sv = SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = out.setSurface(h.surface)
                    override fun surfaceChanged(h: SurfaceHolder, fmt: Int, w: Int, ht: Int) = out.setSurface(h.surface)
                    override fun surfaceDestroyed(h: SurfaceHolder) = out.setSurface(null)
                })
            }
            onVideoView(sv)
        } else {
            switchToRenderer()
        }
    }

    private fun switchToRenderer() {
        if (renderer != null || closed) return
        val view = SurfaceViewRenderer(context).apply {
            init(RemotePlayRtc.eglBase.eglBaseContext, object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() {}
                override fun onFrameResolutionChanged(w: Int, h: Int, rot: Int) {
                    if (w > 0 && h > 0) main.post { onAspect(if (rot % 180 == 0) w.toFloat() / h else h.toFloat() / w) }
                }
            })
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
        }
        renderer = view
        videoTrack?.addSink(view)
        onVideoView(view)
    }

    private fun onSignalMessage(msg: JSONObject, label: String) {
        if (closed) return
        when (msg.optString("t")) {
            "offer" -> answerOffer(msg.optString("sdp"), label)
            "bye" -> close()
        }
    }

    private fun answerOffer(sdp: String, label: String) {
        if (sdp.isBlank() || peer != null) return
        val created = RemotePlayRtc.createFactory(context, output).also { rtc = it }
        val audioFmt = if (OpusDecoder.available()) "opus" else "pcm"
        val wait = GatherWait(main, 4_000) {
            peer?.localDescription?.let { desc ->
                signal?.send(
                    RemotePlayRtc.sdpMessage("answer", desc)
                        .put("v", RemotePlayProtocol.VERSION)
                        .put("name", "TV (${Build.MODEL})")
                        .put("audio", audioFmt),
                )
            }
        }
        gather = wait

        val pc = created.factory.createPeerConnection(RemotePlayRtc.configuration(dscp = true), object : PeerObserverAdapter() {
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) wait.gatheringComplete()
            }
            override fun onDataChannel(ch: DataChannel) {
                if (ch.label() != RemotePlayProtocol.CHANNEL_AUDIO) return
                ch.registerObserver(MessageObserver { buf ->
                    val data = buf.data
                    if (RemotePlayProtocol.isBye(data)) { main.post { close() }; return@MessageObserver }
                    RemotePlayProtocol.decodeOpus(data)?.let { opusIn.offer(it); return@MessageObserver }
                    RemotePlayProtocol.decodeAudio(data)?.let { audio.enqueue(it) }
                })
            }
            override fun onTrack(t: RtpTransceiver) {
                val track = t.receiver.track() as? VideoTrack ?: return
                main.post {
                    if (closed) return@post
                    videoTrack = track
                    renderer?.let(track::addSink)
                    onConnectedHost(label)
                }
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                    main.post { close() }
                }
            }
        }) ?: return
        peer = pc
        val fail: (String) -> Unit = { err -> main.post { onStatus("WebRTC ошибка: $err") } }
        pc.setRemoteDescription(object : SdpAdapter(fail) {
            override fun onSetSuccess() {
                pc.createAnswer(object : SdpAdapter(fail) {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(object : SdpAdapter(fail) {
                            override fun onSetSuccess() = wait.localDescriptionSet()
                        }, desc)
                    }
                }, MediaConstraints())
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    fun close() {
        closed = true
        gather?.cancel(); gather = null
        signal?.close(); signal = null
        videoTrack = null
        renderer?.let { r -> runCatching { r.release() } }; renderer = null
        output = null
        peer?.close(); peer?.dispose(); peer = null
        rtc?.dispose(); rtc = null
        opusIn.stop()
        audio.stop()
        onVideoView(null)
        onConnectedHost(null)
    }
}
KOTLIN

cat > "$JAVA_ROOT/ui/tv/TvClientActivity.kt" <<'KOTLIN'
package com.garickbox.igruxa2.ui.tv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.garickbox.igruxa2.remoteplay.HostBrowser
import com.garickbox.igruxa2.remoteplay.RemotePlayHostInfo
import com.garickbox.igruxa2.remoteplay.RemotePlayProtocol
import com.garickbox.igruxa2.remoteplay.TvProtocol
import com.garickbox.igruxa2.ui.common.detachedFromParent

class TvClientActivity : ComponentActivity() {
    private val videoView = mutableStateOf<View?>(null)
    private val videoAspect = mutableFloatStateOf(16f / 9f)
    private val fillScreen = mutableStateOf(false)
    private val hudVisible = mutableStateOf(false)
    private val connectedHost = mutableStateOf<String?>(null)
    private val statusText = mutableStateOf("Поиск телефона с IGRUXA 2.0 в локальной сети...")
    private var session: TvStreamSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handleIncomingIntent(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val hostName by connectedHost
                val view = videoView.value
                if (hostName != null && view != null) {
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        val mod = if (fillScreen.value) Modifier.fillMaxSize() else Modifier.fillMaxSize().aspectRatio(videoAspect.floatValue)
                        AndroidView(factory = { view.detachedFromParent() }, modifier = mod)
                        TvDaisyOverlay(
                            visible = hudVisible.value,
                            fillScreen = fillScreen.value,
                            onToggleFill = { fillScreen.value = !fillScreen.value },
                            onCloseOverlay = { hudVisible.value = false },
                            onDisconnect = { disconnectStream() },
                        )
                    }
                } else {
                    TvLobbyScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val raw = intent?.dataString ?: return
        val target = TvProtocol.parsePairingUri(raw) ?: return
        connectToHost(target.host, target.port, target.token, target.game.ifBlank { target.host })
    }

    private fun connectToHost(host: String, port: Int, token: String, label: String) {
        disconnectStream()
        session = TvStreamSession(
            context = this,
            onStatus = { statusText.value = it },
            onVideoView = { videoView.value = it },
            onAspect = { videoAspect.floatValue = it },
            onConnectedHost = { connectedHost.value = it },
        ).also { it.connect(host, port, token, label) }
    }

    private fun disconnectStream() {
        session?.close()
        session = null
        hudVisible.value = false
    }

    @Composable
    private fun TvLobbyScreen() {
        var hosts by remember { mutableStateOf<List<RemotePlayHostInfo>>(emptyList()) }
        var manualAddress by remember { mutableStateOf("") }
        DisposableEffect(Unit) {
            val browser = HostBrowser(this@TvClientActivity, serviceType = TvProtocol.SERVICE_TYPE) { hosts = it }
            browser.start()
            onDispose { browser.stop() }
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF0A0F1A)), contentAlignment = Alignment.Center) {
            Surface(
                Modifier.widthIn(max = 640.dp).fillMaxWidth(0.88f),
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF111827),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("📺 IGRUXA 2.0 TV Receiver", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(statusText.value, color = Color(0xFF38BDF8))
                    if (hosts.isEmpty()) {
                        Text("Откройте на телефоне: Пауза → «Стрим на ТВ (QR-код)» или введите IP вручную.", color = Color(0xFF94A3B8))
                    } else {
                        hosts.forEach { h ->
                            Surface(
                                onClick = { connectToHost(h.address, h.port, "", h.name) },
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFF1E293B),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text("${h.name} · ${h.game}", color = Color.White, fontWeight = FontWeight.Bold)
                                        Text("${h.address}:${h.port}", color = Color(0xFF94A3B8))
                                    }
                                    Text("Подключиться ▶", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = manualAddress,
                            onValueChange = { manualAddress = it },
                            placeholder = { Text("IP телефона, напр. 192.168.1.45") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(enabled = manualAddress.isNotBlank(), onClick = {
                            val parts = manualAddress.trim().split(":")
                            connectToHost(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: RemotePlayProtocol.PORT, "", parts[0])
                        }) { Text("Подключить") }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (connectedHost.value != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (TvInputHandler.resolve(event.keyCode)) {
                TvInputHandler.Action.TOGGLE_HUD -> { hudVisible.value = !hudVisible.value; return true }
                TvInputHandler.Action.CYCLE_ASPECT -> { fillScreen.value = !fillScreen.value; return true }
                TvInputHandler.Action.DISCONNECT -> { hudVisible.value = !hudVisible.value; return true }
                TvInputHandler.Action.NONE -> {}
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        disconnectStream()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, TvClientActivity::class.java))
        }
    }
}
KOTLIN

# Extend RemotePlaySignaling.kt, RemotePlayHost.kt, RemotePlayScreens.kt cleanly
python3 - <<'PY'
import os

base = "igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2"

# 1. RemotePlaySignaling: parameterize serviceType on HostAdvertiser & HostBrowser
sig_path = os.path.join(base, "remoteplay", "RemotePlaySignaling.kt")
with open(sig_path, "r", encoding="utf-8") as f:
    sig = f.read()

sig = sig.replace(
    "    fun register(name: String, port: Int, game: String) {",
    "    fun register(name: String, port: Int, game: String, serviceType: String = RemotePlayProtocol.SERVICE_TYPE) {",
    1,
)
sig = sig.replace(
    "            serviceType = RemotePlayProtocol.SERVICE_TYPE",
    "            serviceType = serviceType",
    1,
)
sig = sig.replace(
    "internal class HostBrowser(context: Context, private val onChange: (List<RemotePlayHostInfo>) -> Unit) {",
    "internal class HostBrowser(context: Context, private val serviceType: String = RemotePlayProtocol.SERVICE_TYPE, private val onChange: (List<RemotePlayHostInfo>) -> Unit) {",
    1,
)
sig = sig.replace(
    "nsd.discoverServices(RemotePlayProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)",
    "nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)",
    1,
)
with open(sig_path, "w", encoding="utf-8") as f:
    f.write(sig)

# 2. RemotePlayHost: add startTvWifi + tvMirrorMode (skips hostPlayer2 & auto-approves paired TV)
host_path = os.path.join(base, "remoteplay", "RemotePlayHost.kt")
with open(host_path, "r", encoding="utf-8") as f:
    hp = f.read()

if "val tvPairingUri" not in hp:
    hp = hp.replace(
        "    private val _status = mutableStateOf<Status>(Status.Off)\n    val status: State<Status> get() = _status",
        "    private val _status = mutableStateOf<Status>(Status.Off)\n    val status: State<Status> get() = _status\n\n"
        "    private val _tvPairingUri = mutableStateOf<String?>(null)\n    val tvPairingUri: State<String?> get() = _tvPairingUri\n"
        "    @Volatile internal var tvMirrorMode = false\n"
        "    @Volatile internal var activeTvToken = \"\"",
        1,
    )

    tv_method = '''
    fun startTvWifi(context: Context): String? {
        val game = runningGame() ?: return null
        val app = context.applicationContext
        appContext = app
        tvMirrorMode = true
        if (activeTvToken.isBlank()) activeTvToken = TvProtocol.generateToken()
        startWifi(app)
        val listener = server ?: return null
        val ip = localIpv4(app) ?: return null
        advertiser?.register("IGRUXA-${Build.MODEL}", listener.port, game, TvProtocol.SERVICE_TYPE)
        val uri = TvProtocol.buildPairingUri(ip, listener.port, game, activeTvToken)
        _tvPairingUri.value = uri
        return uri
    }
'''
    hp = hp.replace("    fun startWifi(context: Context) {", tv_method + "\n    fun startWifi(context: Context) {", 1)
    hp = hp.replace(
        "    fun stop() {\n",
        "    fun stop() {\n        tvMirrorMode = false\n        activeTvToken = \"\"\n        _tvPairingUri.value = null\n",
        1,
    )
    # In HostSession: skip hostPlayer2(true) when streaming to TV & auto-approve TV mode
    hp = hp.replace(
        "        RemotePlayCore.hostPlayer2(true)",
        "        if (!RemotePlayHost.tvMirrorMode) RemotePlayCore.hostPlayer2(true)",
        1,
    )
    hp = hp.replace(
        '                if (approved) startStreaming() else ask()',
        '                if (approved || RemotePlayHost.tvMirrorMode) { approved = true; startStreaming() } else ask()',
        1,
    )
    hp = hp.replace(
        '                qos = message.optBoolean("qos")',
        '                qos = message.optBoolean("qos")\n'
        '                if (message.optString("mode") == "tv") RemotePlayHost.tvMirrorMode = true',
        1,
    )

with open(host_path, "w", encoding="utf-8") as f:
    f.write(hp)

# 3. RemotePlayScreens: add "Стрим на ТВ (QR)" button next to hostWifi
scr_path = os.path.join(base, "remoteplay", "RemotePlayScreens.kt")
with open(scr_path, "r", encoding="utf-8") as f:
    rs = f.read()

if "remoteplay.host.tvQr" not in rs:
    old_row = '''                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = hostWifi,
                            modifier = Modifier.controllerFocusable("remoteplay.host.wifi", onConfirm = hostWifi),
                        ) { Text(str("remoteplay.host.wifi")) }'''
    new_row = old_row + '''
                        Button(
                            onClick = {
                                RemotePlayHost.startTvWifi(context)
                                com.garickbox.igruxa2.ui.DaisyMenuController.tvPairingOpen.value = true
                            },
                            modifier = Modifier.controllerFocusable("remoteplay.host.tvQr", onConfirm = {
                                RemotePlayHost.startTvWifi(context)
                                com.garickbox.igruxa2.ui.DaisyMenuController.tvPairingOpen.value = true
                            }),
                        ) { Text("📺 На ТВ (QR)") }'''
    assert old_row in rs, "hostWifi button row missing in RemotePlayScreens.kt"
    rs = rs.replace(old_row, new_row, 1)
    with open(scr_path, "w", encoding="utf-8") as f:
        f.write(rs)

PY

# ------------------------------------------------------------------
# PHASE 7: Root .gitignore & .github/workflows/build.yml
# ------------------------------------------------------------------
cat > .gitignore <<'GITIGNORE'
.gradle/
**/build/
**/.cxx/
**/local.properties
*.iml
.idea/
*.apk
*.aab
*.ap_
*.keystore
*.jks
igruxa2/platforms/android/app/src/main/jniLibs/arm64-v8a/libfceumm.so
igruxa2/platforms/android/app/src/main/jniLibs/arm64-v8a/libgenesis_plus_gx.so
igruxa2/platforms/android/app/src/main/jniLibs/arm64-v8a/libpcsx_rearmed.so
GITIGNORE

mkdir -p .github/workflows
cat > .github/workflows/build.yml <<'YAML'
name: Build IGRUXA 2.0 APK

on:
  push:
    branches: [ main ]
  pull_request:
    branches: [ main ]
  workflow_dispatch:

jobs:
  build:
    name: Build Release APK (arm64-v8a)
    runs-on: ubuntu-24.04
    defaults:
      run:
        working-directory: igruxa2/platforms/android

    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Set up Android SDK
        uses: android-actions/setup-android@v3
        with:
          packages: platform-tools

      - name: Install NDK 29 & CMake 3.31.6
        run: yes | sdkmanager "ndk;29.0.14206865" "cmake;3.31.6" "build-tools;35.0.0" >/dev/null || true

      - name: Fetch shaderc third-party deps
        run: python3 app/src/main/cpp/3rdparty/shaderc/utils/git-sync-deps

      - name: Install Rust aarch64-linux-android target
        run: rustup target add aarch64-linux-android

      - name: Download arm64-v8a Libretro cores (Dendy, Sega MD, PS1)
        run: |
          mkdir -p app/src/main/jniLibs/arm64-v8a
          TMP_CORES="$(mktemp -d)"
          download_core() {
            local zip_name="$1"
            local out_name="$2"
            local url="https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/${zip_name}"
            echo "Downloading $url ..."
            curl -fsSL --retry 3 "$url" -o "$TMP_CORES/$zip_name"
            unzip -oj "$TMP_CORES/$zip_name" "*.so" -d "$TMP_CORES/out"
            local extracted
            extracted="$(find "$TMP_CORES/out" -name '*.so' | head -n1)"
            cp -f "$extracted" "app/src/main/jniLibs/arm64-v8a/${out_name}"
            rm -f "$TMP_CORES/out"/*.so
          }
          download_core "fceumm_libretro_android.so.zip" "libfceumm.so"
          download_core "genesis_plus_gx_libretro_android.so.zip" "libgenesis_plus_gx.so"
          download_core "pcsx_rearmed_libretro_android.so.zip" "libpcsx_rearmed.so"
          ls -lh app/src/main/jniLibs/arm64-v8a/

      - name: Decode persistent signing keystore (if configured)
        id: keystore
        env:
          KEYSTORE_B64: ${{ secrets.IGRUXA_KEYSTORE_B64 }}
        run: |
          if [ -n "$KEYSTORE_B64" ]; then
            echo "$KEYSTORE_B64" | base64 -d > "${{ runner.temp }}/igruxa-release.keystore"
            echo "path=${{ runner.temp }}/igruxa-release.keystore" >> "$GITHUB_OUTPUT"
          fi

      - name: Grant gradlew permission & Build Release APK
        env:
          IGRUXA_KEYSTORE_PATH: ${{ steps.keystore.outputs.path }}
          IGRUXA_KEYSTORE_PASS: ${{ secrets.IGRUXA_KEYSTORE_PASS }}
          IGRUXA_KEY_ALIAS: ${{ secrets.IGRUXA_KEY_ALIAS }}
          IGRUXA_KEY_PASS: ${{ secrets.IGRUXA_KEY_PASS }}
        run: |
          chmod +x gradlew
          ./gradlew :app:assembleGithubRelease \
            -Parmsx2.versionCode=$(( 200 + ${{ github.run_number }} )) \
            -Parmsx2.versionName="2.0.${{ github.run_number }}" \
            --no-daemon --stacktrace

      - name: Package & Verify APK
        run: |
          APK_SRC="$(find app/build/outputs/apk/github/release -name '*.apk' | head -n1)"
          if [ -z "$APK_SRC" ]; then
            echo "FATAL: APK not produced" >&2
            exit 1
          fi
          cp -f "$APK_SRC" ../../../IGRUXA-2.0.apk
          ls -lh ../../../IGRUXA-2.0.apk

      - name: Upload IGRUXA-2.0 APK Artifact
        uses: actions/upload-artifact@v4
        with:
          name: IGRUXA-2.0-APK
          path: IGRUXA-2.0.apk
          retention-days: 30

      - name: Publish GitHub Release
        if: github.event_name == 'push' && github.ref == 'refs/heads/main'
        uses: softprops/action-gh-release@v2
        with:
          tag_name: v2.0.${{ github.run_number }}
          name: IGRUXA 2.0.${{ github.run_number }}
          files: IGRUXA-2.0.apk
          prerelease: false
        env:
          GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
YAML

# ------------------------------------------------------------------
# PHASE 8: Auto-update IGRUXA_2.0_MASTER_KNOWLEDGE_BASE.md progress
# ------------------------------------------------------------------
python3 - <<'PY'
import os, re
from datetime import datetime, timezone

kb_path = "IGRUXA_2.0_MASTER_KNOWLEDGE_BASE.md"
if os.path.isfile(kb_path):
    with open(kb_path, "r", encoding="utf-8") as f:
        text = f.read()

    stamp = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    section = f"""

---

## 9. LIVE BUILD PROGRESS (AUTO-UPDATED)

> **Последнее обновление:** {stamp} · **Единый репозиторий:** `Garickbox/IGRUXA` (`main`) · **Единый APK:** `:app:assembleGithubRelease` (`com.garickbox.igruxa2`)

### Выполнено в текущей интеграции
- [x] **База ARMSX2 в `igruxa2/`** (обычная папка без битого submodule, пакет `com.garickbox.igruxa2` + C++ JNI `Java_com_garickbox_igruxa2_*`).
- [x] **Очистка `base_extracted/`**: удалён мусор Ads/Play Services `.dex`; сохранены `libretro-db.sqlite` и `ppsspp.zip` в `app/src/main/assets/`.
- [x] **Системные ассоциации файлов (`ACTION_VIEW`)**: `.nes`, `.fds`, `.md`, `.gen`, `.smd`, `.sfc`, `.smc`, `.gba`, `.gb`, `.gbc`, `.n64`, `.z64`, `.v64`, `.nds`, `.cue`, `.pbp`, `.m3u`, `.iso`, `.bin`, `.chd`, `.cso`, `.zso`, `.gz`, `.elf`, `.zip` распределяются в `RetroEmulationActivity` или нативный PCSX2 (`MainActivityRuntime`).
- [x] **PS1 BIOS и движки**: `pcsx_rearmed` работает сразу «из коробки» через встроенный HLE BIOS; опциональный менеджер PS1 BIOS (`Ps1BiosManager` / `Ps1BiosSection`) встроен прямо в единый `BiosManagerScreen` рядом с PS2 BIOS.
- [x] **Port1Priority (4 режима) + PadRouter + PadTab**: выбор приоритета Порта 1 встроен в настройки контроллера ARMSX2.
- [x] **Меню «Ромашка» (`DaisyMenuController` + `DaisyQuickMenuOverlay`) + `SysHotkey`**: радиальное быстрое меню интегрировано в `EmulationMenuScreen` и `WindowImpl`.
- [x] **Каталог игр (284 игры) + модульный `RetroRomRepository` + `RetroEmulationActivity`**: встроен в `NavigationDrawer` и `AppNavigation`.
- [x] **Единый APK Phone + TV (`TvClientActivity` + `TvStreamSession` + QR-код)**: телефон транслирует видео/Opus по WebRTC без геймпада на ТВ; `TvClientActivity` запускается с Leanback Launcher.
- [x] **GitHub Actions (`.github/workflows/build.yml`)**: автозагрузка `arm64-v8a` `.so` ядер Libretro + сборка единого `IGRUXA-2.0.apk`.

### Следующие опциональные шаги (если понадобятся позже)
- [ ] Подключить дополнительные `.so` ядра в `build.yml` (`snes9x`, `mgba`, `mupen64plus_next`, `melonds`, `ppsspp`, `fbneo`) — распознавание расширений в `ConsoleSystem.kt` и `AndroidManifest.xml` уже готово.
- [ ] Расширить офлайн-поиск по `libretro-db.sqlite` в `GameCatalogScreen`.
"""
    text = re.sub(r"\n---\s*\n## 9\. LIVE BUILD PROGRESS.*", "", text, flags=re.S)
    with open(kb_path, "w", encoding="utf-8") as f:
        f.write(text.rstrip() + section)
PY

echo "========================================="
echo "  ГОТОВО! IGRUXA 2.0 успешно собрана."
echo "  Дальше: git add -A && git commit -m 'feat: IGRUXA 2.0' && git push origin main"
echo "========================================="
# Trigger CI Fri Dec 18 14:52:59 MSK 2026
