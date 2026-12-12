#!/usr/bin/env bash
set -euo pipefail
project_dir=$(cd "$(dirname "$0")/.." && pwd)
cd "$project_dir"
sdk_dir=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Android/Sdk"}}
if [[ ! -x "$sdk_dir/platform-tools/adb" && -d "$HOME/Library/Android/sdk" ]]; then
    sdk_dir="$HOME/Library/Android/sdk"
fi
export ANDROID_HOME="$sdk_dir"
adb="$sdk_dir/platform-tools/adb"
emulator="$sdk_dir/emulator/emulator"
avd=${1:-$("$emulator" -list-avds | head -n 1)}
if [[ -z "$avd" ]]; then
    echo '请先在 Android Studio 的 Device Manager 中创建 Android 10 或更高版本的 AVD。' >&2
    exit 1
fi
find_device() {
    while read -r serial state _; do
        if [[ "$serial" == emulator-* && "$state" == device ]]; then
            name=$("$adb" -s "$serial" emu avd name 2>/dev/null | tr -d '\r' | head -n 1)
            if [[ "$name" == "$avd" ]]; then echo "$serial"; return 0; fi
        fi
    done < <("$adb" devices)
}
serial=$(find_device)
if [[ -z "$serial" ]]; then
    log=$(mktemp "${TMPDIR:-/tmp}/uclip-emulator.XXXXXX")
    nohup "$emulator" -avd "$avd" -no-snapshot-load > "$log" 2>&1 < /dev/null &
    pid=$!
    for ((i = 0; i < 90; i++)); do
        serial=$(find_device)
        [[ -n "$serial" ]] && break
        if ! kill -0 "$pid" 2>/dev/null; then cat "$log" >&2; exit 1; fi
        sleep 2
    done
fi
if [[ -z "$serial" ]]; then echo "未找到运行中的 $avd" >&2; exit 1; fi
for ((i = 0; i < 90; i++)); do
    boot=$("$adb" -s "$serial" shell getprop sys.boot_completed | tr -d '\r')
    [[ "$boot" == 1 ]] && break
    sleep 2
done
if [[ "$boot" != 1 ]]; then echo "模拟器启动超时" >&2; exit 1; fi
./gradlew :app:assembleDebug
"$adb" -s "$serial" install -r app/build/outputs/apk/debug/app-debug.apk
"$adb" -s "$serial" shell am start -W -n uclip.app/.MainActivity
