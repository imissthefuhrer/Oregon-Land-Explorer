#!/usr/bin/env bash
set -euo pipefail

package=org.oregonlandexplorer.expanded
baseline=output/baseline/Oregon-Land-Explorer-v0.10.2.apk
update=output/delivery/Oregon-Land-Explorer-v0.11.0.apk
tests=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
registry=files/map-packages/registry.json
adb install "$baseline"
adb shell am start -n "$package/org.oregonlandexplorer.MainActivity"
for ((attempt=0; attempt<60; attempt++)); do
    if adb shell run-as "$package" grep -q willamette-silver-outdoors "$registry"; then break; fi
    sleep 1
done
adb shell run-as "$package" grep -q gervais-original-parcels "$registry"
before="$(adb exec-out run-as "$package" cat "$registry")"
adb install -r "$update"
adb install "$tests"
test "$(adb exec-out run-as "$package" cat "$registry")" = "$before"
adb shell am instrument -w -e class org.oregonlandexplorer.AerialBasemapTest "$package.test/androidx.test.runner.AndroidJUnitRunner" \
    | tee output/delivery/android-acceptance.txt
grep -q 'OK (1 test)' output/delivery/android-acceptance.txt
printf '\nInstalled v0.10.2 data registry preserved during adb install -r.\n' >> output/delivery/android-acceptance.txt
