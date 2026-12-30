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
inventory() {
  adb exec-out run-as "$pkg" find files/map-packages -type f -exec sha256sum {} + | sort
}
test_case 'DiscoveryTest#installCoffee' baseline
inventory > output/before
grep -q registry.json output/before
adb install -r output/delivery/*.apk
inventory | cmp output/before
trap 'for name in coffee farms forest legend cover snow; do
  adb exec-out run-as "$pkg" cat "files/$name.png" > "output/screens/$name.png"
done' EXIT
test_case 'DiscoveryTest#textures' textures
