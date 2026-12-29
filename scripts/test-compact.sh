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
compare() {
  test_case 'DiscoveryTest#comparison' "$1"
  for name in tracks ridge hoodclose silver woodclose salem portland lincoln bend beaverton wallowa forest table rocks canyon island agnes cochran grand molalla bandon hood stayton scio jordan woodburn corvallis falls detroit mission champoeg detail; do
    adb exec-out run-as "$pkg" cat "files/$name.png" > "output/screens/$1-$name.png"
  done
}
inventory() {
  adb exec-out run-as "$pkg" find files/map-packages -type f -exec sha256sum {} + | sort
}
capture() {
  for name in table rocks canyon island agnes cochran grand molalla bandon hood; do
    adb exec-out run-as "$pkg" cat "files/$name.png" > "output/screens/last-$name.png" || true
  done
  for name in large-legend large-end legend0 legend1 legend2 legend3 legend4 overlays-on overlays-off snow-scale main maps coverage layers legend snow snowpaths property search results oregon large large-layers; do
    adb exec-out run-as "$pkg" cat "files/$name.png" > "output/screens/$name.png" || true
  done
}

trap capture EXIT
compare before
test_case "DiscoveryTest#baselineLegend" baseline-legend
for name in before-legend before-snowpaths; do
  adb exec-out run-as "$pkg" cat "files/$name.png" > "output/screens/$name.png"
done
inventory > output/before
grep -q registry.json output/before
adb install -r output/delivery/*.apk
inventory | cmp output/before
compare after
test_case 'DiscoveryTest#search' search
test_case 'OfflineNavigationReliabilityTest#requestBurstKeepsAllActiveTiles' burst
test_case 'DiscoveryTest#compact' compact
test_case 'OfflineNavigationReliabilityTest#sustainedOutdoorNavigation' navigation
adb shell settings put system font_scale 1.5
test_case 'DiscoveryTest#large' large
