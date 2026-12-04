#!/bin/sh
# Builds the coverage build and installs it on the phone that adb reaches.
# If the phone has Churn, the script uninstalls it first, which deletes the
# app's data, so that its coverage file starts empty.
set -e
cd "$(dirname "$0")"
./gradlew assembleDebug -Pcoverage
if adb shell pm path id.churn >/dev/null; then
	adb uninstall id.churn
fi
adb install app/build/outputs/apk/debug/app-debug.apk
