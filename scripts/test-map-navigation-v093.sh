#!/usr/bin/env bash
set -euo pipefail
pkg=org.oregonlandexplorer.expanded
if [[ "${1:-}" != --installed ]]; then
    bash scripts/test-ownership-selection-v092.sh
fi
adb shell svc wifi disable
adb shell svc data disable
adb shell pm grant "$pkg" android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant "$pkg" android.permission.ACCESS_FINE_LOCATION
adb shell am instrument -w -r -e class org.oregonlandexplorer.MapNavigationTest \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee output/map-navigation-tests.txt
grep -Eq '^OK \(1 test\)' output/map-navigation-tests.txt
adb exec-out run-as "$pkg" cat files/overview-pss-kib.json > output/overview-pss-kib.json
