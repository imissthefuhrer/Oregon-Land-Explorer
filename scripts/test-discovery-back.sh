set -euo pipefail
pkg=org.oregonlandexplorer.expanded
mkdir -p output/screens
adb install output/baseline/*.apk
adb install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
test_case() {
  adb logcat -c
  adb shell am instrument -w -e class "org.oregonlandexplorer.$1" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "output/screens/$2.txt"
  adb logcat -d -s Discovery AndroidRuntime OLEMap Mbgl-Style | tail -65 | tee -a "output/screens/$2.txt"
  grep -q 'OK (1 test)' "output/screens/$2.txt"
}
adb install -r output/delivery/*.apk
adb shell cmd location set-location-enabled true
test_case 'NearbyTest#discoveryBack' back
