#!/usr/bin/env bash
set -euo pipefail

package=com.parvez.geotrackp
adb install app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n "$package/.MainActivity" | tee /tmp/geotrack-start.log
grep -q 'Status: ok' /tmp/geotrack-start.log
adb shell uiautomator dump /sdcard/geotrack-window.xml
adb shell cat /sdcard/geotrack-window.xml > /tmp/geotrack-window.xml
python - <<'PY'
from xml.etree import ElementTree

root = ElementTree.parse("/tmp/geotrack-window.xml")
labels = {node.get("text") for node in root.iter("node")}
assert "GeoTrack-P" in labels, labels
assert "My location" in labels, labels
assert "Share my location" in labels, labels
PY
