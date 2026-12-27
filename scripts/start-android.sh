#!/bin/bash
# Launch the signed Android client on the dedicated Mac AVD. The app owns login and sync.
set -euo pipefail
umask 077
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
adb="$sdk/platform-tools/adb"
avd=AutoHealth_Pixel_8
serial=emulator-5586
package=dev.autohealth.personal
state="$HOME/Library/Application Support/AutoHealth"
mkdir -p "$state"
device() { "$adb" -s "$serial" "$@"; }
if ! "$adb" devices | awk '{print $1}' | grep -qx "$serial"; then
    echo "正在启动 Android…"
    nohup "$sdk/emulator/emulator" -avd "$avd" -port 5586 -no-snapshot -no-boot-anim \
        >"$state/android.log" 2>&1 </dev/null &
    emulator_pid=$!
fi
for ((i=0; i<150; i++)); do
    if [[ "$(device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then
        break
    fi
    if [[ -n "${emulator_pid:-}" ]] && ! kill -0 "$emulator_pid" 2>/dev/null; then
        echo "Android 未启动，请查看 $state/android.log" >&2
        exit 1
    fi
    sleep 1
done
if [[ $i -ge 150 || "$(device emu avd name | head -n 1 | tr -d '\r')" != "$avd" ]]; then
    echo "未找到 AutoHealth 专用设备。" >&2
    exit 1
fi
device shell input keyevent KEYCODE_WAKEUP
device shell wm dismiss-keyguard
device shell am start -W -n "$package/dev.autohealth.app.MainActivity"
