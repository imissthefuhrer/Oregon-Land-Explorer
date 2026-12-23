#!/usr/bin/env bash
set -euo pipefail

package=org.oregonlandexplorer.expanded
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
test_class=org.oregonlandexplorer.OfflineNavigationReliabilityTest
apk=output/delivery/Oregon-Land-Explorer-v0.11.1.apk
tests=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
registry=files/map-packages/registry.json

adb install output/baseline/Oregon-Land-Explorer-v0.11.0.apk
adb install "$tests"
adb shell am instrument -w -e class "$test_class" "$runner" | tee output/delivery/navigation-baseline.txt
grep -Eq 'Rejected or empty tile responses.*but was:<[1-9][0-9]*>' output/delivery/navigation-baseline.txt
adb exec-out run-as "$package" cat "$registry" > output/registry-before.json
grep -q gervais-original-parcels output/registry-before.json
grep -q willamette-silver-outdoors output/registry-before.json
adb exec-out run-as "$package" find files/map-packages -type f -exec sha256sum {} + | sort > output/packages-before.txt

adb install -r "$apk"
adb exec-out run-as "$package" cat "$registry" | cmp output/registry-before.json
adb exec-out run-as "$package" find files/map-packages -type f -exec sha256sum {} + | sort | cmp output/packages-before.txt
# Isolate the patched run from the ambient MapLibre cache populated by the baseline.
# The app's offline packages were compared above and are in a different directory.
adb shell run-as "$package" rm -f files/mbgl-offline.db files/mbgl-offline.db-wal files/mbgl-offline.db-shm
adb logcat -c
adb shell am instrument -w -e class "$test_class" "$runner" | tee output/delivery/navigation-fixed.txt
adb logcat -d -s OLEMap > output/delivery/map-diagnostics.txt
grep -q 'OK (2 tests)' output/delivery/navigation-fixed.txt
printf '\nRegistry and all installed package files matched by SHA-256 across adb install -r.\n' >> output/delivery/navigation-fixed.txt
