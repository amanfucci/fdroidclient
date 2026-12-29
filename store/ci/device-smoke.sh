#!/usr/bin/env bash
# Run only on a fresh, disposable Android 15 emulator.
set -euo pipefail
app=io.github.amanfucci.store
adb shell svc power stayon true
adb shell input keyevent 82
adb install -g store/build/outputs/apk/debug/store-debug.apk
adb shell appops set "$app" REQUEST_INSTALL_PACKAGES allow
adb shell appops set --uid "$app" REQUEST_INSTALL_PACKAGES allow
adb shell appops get "$app" REQUEST_INSTALL_PACKAGES
adb shell am start -W -n "$app/.StoreActivity"
sleep 4
locate_switch() {
adb shell uiautomator dump /sdcard/store.xml
adb exec-out cat /sdcard/store.xml > "$RUNNER_TEMP/store.xml"
adb exec-out screencap -p > "$RUNNER_TEMP/store.png"
point=$(python3 - "$RUNNER_TEMP/store.xml" "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
nodes = [node.attrib for node in ET.parse(sys.argv[1]).iter("node")]
labels = [node["text"] for node in nodes]
assert "App store" in labels and "Install" in labels, labels
assert "Check for store updates" in labels, labels
assert any("Store v" in label for label in labels), labels
assert any(re.search(r"[1-9][0-9]* available", label) for label in labels), labels
switch, = [node for node in nodes if node["class"] == "android.widget.Switch"]
assert "Automatic updates" in switch["text"] and switch["checked"] == sys.argv[2], switch
x, y, right, bottom = map(int, re.findall(r"\d+", switch["bounds"]))
print((x+right)//2, (y+bottom)//2)
PY
)
read -r x y <<< "$point"
echo "Switch checked $1 at $point"
}
locate_switch false
# JobScheduler's human-readable dumpsys format varies between system images.
job_state() {
    adb shell cmd jobscheduler get-job-state "$app" 8001 2>&1 || true
}
setting() {
    adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="auto"' || true
}
off=$(job_state)
echo "Initial job state: $off"
adb shell input tap "$x" "$y"
for i in {1..15}; do
    if [[ $(setting) == *'value="true"'* ]]; then break; fi
    sleep 1
done
setting
job_state
if [[ $(setting) != *'value="true"'* ]]; then
    adb shell dumpsys activity activities | grep mResumedActivity || true
    adb logcat -d -b crash | tail -40
    exit 1
fi
adb shell cmd jobscheduler run -f "$app" 8001
for i in {1..90}; do
    if adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="lastAuto"'; then break; fi
    sleep 1
done
adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="lastAuto"'
sleep 2
locate_switch true
adb shell input tap "$x" "$y"
for i in {1..15}; do
    if [[ $(setting) == *'value="false"'* ]]; then break; fi
    sleep 1
done
setting | grep 'value="false"'
after=$(job_state)
echo "Final job state: $after"
test "$off" = "$after"
if adb shell cmd jobscheduler run -f "$app" 8001; then
    echo 'Job persisted after disabling updates'
    exit 1
fi
echo 'Catalog, opt-in, background execution and cancellation passed'
