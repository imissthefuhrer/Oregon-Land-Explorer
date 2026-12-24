set -euo pipefail
pkg=org.oregonlandexplorer.expanded
adb install output/baseline/*.apk
adb shell am start -W -n "$pkg/org.oregonlandexplorer.MainActivity"
sleep 15
adb shell am force-stop "$pkg"
inventory() {
  adb exec-out run-as "$pkg" find files/map-packages -type f -exec sha256sum {} + | sort
}
inventory > output/before
grep -q registry.json output/before
adb install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
run_test() {
  adb logcat -c
  adb shell am instrument -w -e class "org.oregonlandexplorer.LiveSnowTest#$1" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee output/live.txt
  adb logcat -d -s SnowRefresh AndroidRuntime
  grep -q 'OK (1 test)' output/live.txt
}
run_test baseline
adb shell run-as "$pkg" rm -f files/snodas.bin
adb install -r output/delivery/*.apk
inventory | cmp output/before
run_test download
adb shell am force-stop "$pkg"
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
run_test offline
