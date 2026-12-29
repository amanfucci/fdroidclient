#!/usr/bin/env bash
# Run only on a fresh, disposable Android 15 emulator.
set -euo pipefail
app=io.github.amanfucci.store
adb shell input keyevent 82
adb install -g store/build/outputs/apk/debug/store-debug.apk
adb shell appops set "$app" REQUEST_INSTALL_PACKAGES allow
adb shell am start -W -n "$app/.StoreActivity"
sleep 4
adb shell uiautomator dump /sdcard/store.xml
adb exec-out cat /sdcard/store.xml > "$RUNNER_TEMP/store.xml"
adb exec-out screencap -p > "$RUNNER_TEMP/store.png"
point=$(python3 - "$RUNNER_TEMP/store.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
nodes = [node.attrib for node in ET.parse(sys.argv[1]).iter("node")]
labels = [node["text"] for node in nodes]
assert "App store" in labels and "Caffeine Health" in labels, labels
switch, = [node for node in nodes if node["class"] == "android.widget.Switch"]
assert "Automatic updates" in switch["text"] and switch["checked"] == "false", switch
x, y, right, bottom = map(int, re.findall(r"\d+", switch["bounds"]))
print((x+right)//2, (y+bottom)//2)
PY
)
read -r x y <<< "$point"
job() {
    adb shell dumpsys jobscheduler "$app" | grep -E 'JOB #.*/8001:.*UpdateJob'
}
if job; then echo 'Unexpected job before consent'; exit 1; fi
adb shell input tap "$x" "$y"
sleep 2
job
adb shell cmd jobscheduler run -f "$app" 8001
for i in {1..60}; do
    if adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="lastAuto"'; then break; fi
    sleep 1
done
adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="lastAuto"'
adb shell input tap "$x" "$y"
sleep 2
adb shell run-as "$app" cat shared_prefs/store.xml | grep 'name="auto" value="false"'
if job; then echo 'Job persisted after disabling updates'; exit 1; fi
echo 'Catalog, opt-in, background execution and cancellation passed'
