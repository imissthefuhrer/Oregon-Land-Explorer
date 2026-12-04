#!/usr/bin/env bash
set -euo pipefail
pkg=org.oregonlandexplorer.expanded
apk=android/app/build/outputs/apk/debug/app-debug.apk
tests=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

bash scripts/test-ownership-selection-v092.sh
adb shell svc wifi disable
adb shell svc data disable
adb shell pm grant "$pkg" android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant "$pkg" android.permission.ACCESS_FINE_LOCATION
adb shell am instrument -w -r -e class org.oregonlandexplorer.MapNavigationTest \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee output/map-navigation-tests.txt
grep -Eq '^OK \(1 test\)' output/map-navigation-tests.txt
adb exec-out run-as "$pkg" cat files/overview-pss-kib.json > output/overview-pss-kib.json
