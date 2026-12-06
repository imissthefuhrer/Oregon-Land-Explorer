#!/usr/bin/env bash
set -euo pipefail
pkg=org.oregonlandexplorer.expanded
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
test=org.oregonlandexplorer.CountyExpansionTest
trap 'adb logcat -d -b crash > output/expansion-crashes.txt || true' EXIT
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell run-as "$pkg" mkdir -p files/acceptance

copy_to_app() {
    adb shell -T "run-as $pkg sh -c 'cat > files/acceptance/${1##*/}'" < "$1"
}

for archive in "$@"; do
    copy_to_app "$archive"
    adb shell am instrument -w -r -e class "$test#importCounty" -e archive "${archive##*/}" "$runner" |
        tee "output/import-${archive##*/}.txt"
    grep -F 'OK (1 test)' "output/import-${archive##*/}.txt"
done
for points in output/points/*.points.json; do copy_to_app "$points"; done
if [[ ${OLE_TEN_COUNTIES:-false} == true ]]; then
    copy_to_app output/runtime/ownership-v0100.olerules
fi
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1
adb shell am instrument -w -r -e class "$test#inspectOffline" -e tenCounties "${OLE_TEN_COUNTIES:-false}" "$runner" |
    tee output/expansion-device.txt
grep -F 'OK (1 test)' output/expansion-device.txt
adb exec-out run-as "$pkg" cat files/acceptance/expansion-result.json > output/expansion-result.json
