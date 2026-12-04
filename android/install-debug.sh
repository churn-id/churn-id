set -e
./gradlew assembleDebug -Pcoverage
adb install -r -d ./app/build/outputs/apk/debug/app-debug.apk
