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
adb install -r output/delivery/*.apk
inventory | cmp output/before
adb install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class org.oregonlandexplorer.OfflineNavigationReliabilityTest "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee output/navigation.txt
grep -q 'OK (3 tests)' output/navigation.txt
