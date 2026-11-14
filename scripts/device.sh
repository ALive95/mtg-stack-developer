#!/usr/bin/env bash
# Build, install and drive the app on an emulator or a phone with adb.
# Works in Git Bash on Windows (what Claude Code uses there) and in any Unix shell.
# Made for Claude Code's build -> install -> look -> fix loop, and for quick manual testing.
# See CLAUDE.md, "Testing on a device".
#
#   scripts/device.sh devices                 connected devices and emulators
#   scripts/device.sh avds                    emulators (AVDs) defined in Android Studio
#   scripts/device.sh emu [avd]               start an emulator (the first AVD if none given), wait until booted
#   scripts/device.sh install [debug]         build + install the release build (default: the engine is ~15x
#                                             faster than in debug) or the debug build, then start the app
#   scripts/device.sh apk                     build the release APK for sideloading, print its path
#   scripts/device.sh uninstall               remove the app (needed when the signing key changes)
#   scripts/device.sh start | stop | clear    (re)start the app / force-stop it / wipe its data
#   scripts/device.sh shot [name]             screenshot -> build/device/<name>.png (prints the path)
#   scripts/device.sh burst [n] [name]        n screenshots in a row (for animations) -> build/device/<name>-<i>.png
#   scripts/device.sh record [seconds]        screen video -> build/device/record.mp4 (for a human to watch)
#   scripts/device.sh ui [name]               on-screen texts / content descriptions with their centre x y
#                                             ("*" = clickable); full XML in build/device/<name>.xml
#   scripts/device.sh tap X Y                 tap at screen pixels
#   scripts/device.sh longpress X Y [ms]      long-press (default 800 ms)
#   scripts/device.sh swipe X1 Y1 X2 Y2 [ms]  swipe (fling, scroll, swipe-to-dismiss)
#   scripts/device.sh drag X1 Y1 X2 Y2 [ms]   long-press, then drag (reordering the stack)
#   scripts/device.sh text "words"            type into the focused field
#   scripts/device.sh key back|enter|home|del|tab
#   scripts/device.sh log [lines]             the app's log since it started, then the crash buffer
#   scripts/device.sh crash                   the last crash, if any
#   scripts/device.sh size                    screen size in pixels
#   scripts/device.sh wifi-pair IP:PORT CODE  wireless debugging, step 1 (phone: Developer options ->
#   scripts/device.sh wifi-connect IP:PORT    Wireless debugging -> Pair device with pairing code), step 2
#
# Several devices connected (emulator + phone)? Pick one: ANDROID_SERIAL=<serial> scripts/device.sh ...
set -euo pipefail
cd "$(dirname "$0")/.."

APP_ID=stackresolver.app
ACTIVITY=.MainActivity
OUT=build/device
mkdir -p "$OUT"

# Git Bash rewrites arguments that look like Unix paths (/sdcard/...) into Windows paths: switch that off.
export MSYS_NO_PATHCONV=1
WINDOWS=false
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) WINDOWS=true ;; esac

# ---- where the Android SDK and a JDK are -------------------------------------------------------------
to_unix() { if $WINDOWS && command -v cygpath >/dev/null; then cygpath -u "$1"; else printf '%s' "$1"; fi; }

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f local.properties ]; then
  # local.properties escapes ':' and '\' (sdk.dir=C\:\\Users\\...\\Sdk)
  SDK=$(tr -d '\r' < local.properties | sed -n 's/^sdk\.dir=//p' | sed 's/\\:/:/g; s/\\\\/\\/g')
fi
[ -n "$SDK" ] || { echo "Android SDK not found: set ANDROID_HOME or sdk.dir in local.properties" >&2; exit 1; }
SDK=$(to_unix "$SDK")
ADB="$SDK/platform-tools/adb"
EMULATOR="$SDK/emulator/emulator"

# Major Java version of a JDK folder (from its "release" file), e.g. 21; empty if unknown.
jdk_major() {
  [ -f "$1/release" ] || return 0
  tr -d '\r' < "$1/release" | sed -n 's/^JAVA_VERSION="\([0-9]*\).*/\1/p'
}

# Gradle 8.14 runs on Java 17 to 24 (not 25), so a JDK is usable only in that range.
jdk_ok() {
  local m
  { [ -x "$1/bin/java" ] || [ -x "$1/bin/java.exe" ]; } || return 1
  m=$(jdk_major "$1")
  [ -n "$m" ] && [ "$m" -ge 17 ] && [ "$m" -le 24 ]
}

ensure_java() {
  if [ -n "${JAVA_HOME:-}" ]; then return; fi
  local d candidates=()
  # 1. The JDK Android Studio uses for Gradle ("Gradle JDK" = GRADLE_LOCAL_JAVA_HOME), stored in
  #    .gradle/config.properties as java.home=C\:\\Users\\...  (escaped like local.properties)
  if [ -f .gradle/config.properties ]; then
    d=$(tr -d '\r' < .gradle/config.properties | sed -n 's/^java\.home=//p' | sed 's/\\:/:/g; s/\\\\/\\/g')
    [ -n "$d" ] && candidates+=("$d")
  fi
  # 2. JDKs downloaded by IntelliJ / Android Studio, then Android Studio's bundled JDK (JetBrains Runtime;
  #    recent Android Studio versions bundle Java 25, too new for Gradle 8.14, so it is checked last).
  for d in "${USERPROFILE:-$HOME}"/.jdks/*; do candidates+=("$d"); done
  candidates+=("/c/Program Files/Android/Android Studio/jbr" "${LOCALAPPDATA:-}/Programs/Android Studio/jbr" \
               "/opt/android-studio/jbr" "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
  for d in "${candidates[@]}"; do
    d=$(to_unix "$d")
    if jdk_ok "$d"; then export JAVA_HOME="$d"; return; fi
  done
  if command -v java >/dev/null; then return; fi
  echo "No JDK 17-24 found: set JAVA_HOME (Android Studio: File > Settings > Build Tools > Gradle > Gradle JDK shows its path)" >&2
  exit 1
}

adb() { "$ADB" "$@"; }

need_device() {
  local n
  n=$(adb devices | tr -d '\r' | awk 'NR>1 && $2=="device"' | wc -l)
  if [ "$n" -eq 0 ]; then echo "No device: start one with 'scripts/device.sh emu' or connect a phone" >&2; exit 1; fi
  if [ "$n" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ]; then
    echo "Several devices: choose one with ANDROID_SERIAL=<serial> (see 'scripts/device.sh devices')" >&2; exit 1
  fi
}

ui_summary() {
  # One line per node that has a text or a content description: centre x, centre y, * if clickable, text | description.
  tr -d '\r' < "$1" | sed 's/<node /\n<node /g' | awk '
    /^<node / {
      t = ""; d = ""; b = ""; c = " ";
      if (match($0, / text="[^"]*"/)) t = substr($0, RSTART + 7, RLENGTH - 8);
      if (match($0, / content-desc="[^"]*"/)) d = substr($0, RSTART + 15, RLENGTH - 16);
      if (match($0, / bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/)) b = substr($0, RSTART + 9, RLENGTH - 10);
      if ($0 ~ / clickable="true"/) c = "*";
      if (t == "" && d == "") next;
      gsub(/\]\[|\[|\]/, ",", b); split(b, a, ",");
      printf "%5d %5d %s %s%s%s\n", (a[2] + a[4]) / 2, (a[3] + a[5]) / 2, c, t, (t != "" && d != "") ? " | " : "", d
    }'
}

cmd="${1:-help}"
shift || true
case "$cmd" in
  devices) adb devices -l ;;

  avds) "$EMULATOR" -list-avds | tr -d '\r' ;;

  emu)
    if adb devices | tr -d '\r' | grep -q '^emulator-.*device$'; then echo "An emulator is already running"; exit 0; fi
    avd="${1:-$("$EMULATOR" -list-avds | tr -d '\r' | head -1)}"
    [ -n "$avd" ] || { echo "No AVD defined: create one in Android Studio (Device Manager)" >&2; exit 1; }
    echo "Starting emulator $avd"
    if $WINDOWS; then
      # detached, in its own window, so it survives this shell
      cmd.exe /c start "" /min "$(cygpath -w "$EMULATOR.exe")" -avd "$avd" -no-snapshot-save -no-boot-anim
    else
      nohup "$EMULATOR" -avd "$avd" -no-snapshot-save -no-boot-anim > "$OUT/emulator.log" 2>&1 &
    fi
    adb wait-for-device
    for _ in $(seq 1 180); do
      [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && { echo "Booted"; exit 0; }
      sleep 1
    done
    echo "Emulator did not finish booting in 3 minutes" >&2; exit 1 ;;

  install)
    ensure_java; need_device
    task=:app:installRelease; [ "${1:-}" = "debug" ] && task=:app:installDebug
    # Keep Gradle's output visible, and remember it to recognise the two failures that need an uninstall.
    if ! ./gradlew "$task" 2>&1 | tee "$OUT/install.log"; then :; fi
    if grep -q -E 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|INSTALL_FAILED_VERSION_DOWNGRADE' "$OUT/install.log"; then
      echo >&2
      echo "The installed app was signed with another key, or has a higher versionCode (a CI build)." >&2
      echo "Uninstall it first (this deletes its saved stacks): scripts/device.sh uninstall" >&2
      exit 1
    fi
    grep -q 'BUILD SUCCESSFUL' "$OUT/install.log" || exit 1
    adb shell am start -S -W -n "$APP_ID/$ACTIVITY" > /dev/null
    echo "Installed and started" ;;

  uninstall) need_device; adb uninstall "$APP_ID" ;;

  apk)
    ensure_java
    ./gradlew :app:assembleRelease
    ls -1 "$PWD"/android/app/build/outputs/apk/release/*.apk ;;

  start) need_device; adb shell am start -S -W -n "$APP_ID/$ACTIVITY" > /dev/null; echo "Started" ;;
  stop) need_device; adb shell am force-stop "$APP_ID" ;;
  clear) need_device; adb shell pm clear "$APP_ID" ;;

  shot)
    need_device
    f="$OUT/${1:-screen}.png"
    adb exec-out screencap -p > "$f"
    echo "$f" ;;

  burst)
    need_device
    n="${1:-6}"; name="${2:-burst}"
    for i in $(seq 1 "$n"); do adb exec-out screencap -p > "$OUT/$name-$i.png"; echo "$OUT/$name-$i.png"; done ;;

  record)
    need_device
    s="${1:-8}"
    adb shell screenrecord --time-limit "$s" /sdcard/stack-record.mp4
    adb pull /sdcard/stack-record.mp4 "$OUT/record.mp4" > /dev/null
    adb shell rm /sdcard/stack-record.mp4
    echo "$OUT/record.mp4" ;;

  ui)
    need_device
    f="$OUT/${1:-ui}.xml"
    adb shell uiautomator dump /sdcard/stack-ui.xml > /dev/null
    adb exec-out cat /sdcard/stack-ui.xml > "$f"
    ui_summary "$f"
    echo "(full hierarchy: $f)" ;;

  tap) need_device; adb shell input tap "$1" "$2" ;;
  longpress) need_device; adb shell input swipe "$1" "$2" "$1" "$2" "${3:-800}" ;;
  swipe) need_device; adb shell input swipe "$1" "$2" "$3" "$4" "${5:-300}" ;;
  # draganddrop holds for the long-press timeout before moving (plain swipe would not start a long-press drag)
  drag) need_device; adb shell input draganddrop "$1" "$2" "$3" "$4" "${5:-1000}" ;;

  text)
    need_device
    t="${1// /%s}"            # adb's input text wants %s for spaces
    adb shell input text "'$t'" ;;

  key)
    need_device
    case "${1:-back}" in
      back) k=4 ;; enter) k=66 ;; home) k=3 ;; del) k=67 ;; tab) k=61 ;; *) k="$1" ;;
    esac
    adb shell input keyevent "$k" ;;

  log)
    need_device
    pid=$(adb shell pidof "$APP_ID" | tr -d '\r' || true)
    # Drop the emulator's per-second frame statistics and the garbage collector's lines: they bury the rest.
    if [ -n "$pid" ]; then
      adb logcat -d --pid="$pid" | grep -v -E 'EGL_emulation: app_time_stats|concurrent copying GC freed' \
        | tail -n "${1:-200}" || true
    else echo "(app not running)"; fi
    echo "---- crash buffer ----"
    adb logcat -d -b crash | tail -n 60 ;;

  crash) need_device; adb logcat -d -b crash | tail -n "${1:-80}" ;;

  size) need_device; adb shell wm size ;;

  wifi-pair) adb pair "$1" "$2" ;;
  wifi-connect) adb connect "$1" ;;

  help|*) sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//' ;;
esac
