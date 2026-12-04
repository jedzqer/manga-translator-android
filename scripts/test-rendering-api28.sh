#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

sdk=${API28_SDK:-"$PWD/.android/api28"}
adb="$sdk/platform-tools/adb"
port=${API28_PORT:-5556}
serial="emulator-$port"
report=$(mktemp -d "${TMPDIR:-/tmp}/manga-rendering-api28.XXXXXXXX")
echo "设备测试日志 $report"

./gradlew -PqaDeviceTest=true -PqaEmulatorGraphics=true :app:assembleDebug :app:assembleDebugAndroidTest
if "$adb" devices | awk '{print $1}' | grep -Fxq "$serial"; then
    echo "$serial 已占用，请通过 API28_PORT 指定空闲的偶数端口" >&2
    exit 1
fi
env ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk" ANDROID_AVD_HOME="$sdk/avd" \
    ANDROID_USER_HOME="$sdk/user" ANDROID_EMULATOR_HOME="$sdk/user" \
    ANDROID_TMP="$sdk/tmp" TMPDIR="$sdk/tmp" "$sdk/emulator/emulator" \
    -avd manga_api28 -port "$port" -read-only -no-window -no-audio -no-boot-anim \
    -no-snapshot -gpu swiftshader >"$report/emulator.log" 2>&1 &
emulator_pid=$!
cleanup() {
    status=$?
    if (( status != 0 )); then
        timeout 10 "$adb" -s "$serial" logcat -d >"$report/logcat.txt" 2>&1 || true
    fi
    kill "$emulator_pid" 2>/dev/null || true
    wait "$emulator_pid" || true
}
trap cleanup EXIT
deadline=$((SECONDS + 240))
until [[ $(timeout 5 "$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true) == 1 ]]; do
    if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= deadline )); then
        tail -30 "$report/emulator.log" >&2
        exit 1
    fi
    sleep 2
done
device=("$adb" -s "$serial")
[[ $("${device[@]}" shell getprop ro.build.version.sdk | tr -d '\r') == 28 ]]
"${device[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk
"${device[@]}" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
classes=(TypesetInkColorDeviceTest TypesetPatchDeviceTest PageBubbleGeometryDeviceTest ReaderBubbleDrawingDeviceTest)
selection=$(IFS=,; echo "${classes[*]/#/com.manga.translate.}")
timeout 180 "${device[@]}" shell am instrument -w -e class "$selection" \
    com.manga.translate.v3.qa.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$report/results.txt"
grep -Eq '^OK \([1-9][0-9]* tests?\)$' "$report/results.txt"
