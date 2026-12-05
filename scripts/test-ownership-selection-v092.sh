#!/usr/bin/env bash
set -euo pipefail
pkg=org.oregonlandexplorer.expanded
registry=files/map-packages/registry.json
apk=android/app/build/outputs/apk/debug/app-debug.apk
tests=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

adb install "$OLE_BASELINE"
adb shell cmd connectivity airplane-mode enable
adb shell am start -n "$pkg/org.oregonlandexplorer.MainActivity"
for ((attempt=0; attempt<45; attempt++)); do
    if adb shell run-as "$pkg" cat "$registry" > "$RUNNER_TEMP/registry-before.json" 2>/dev/null &&
        grep -q '"gervais-original-parcels"' "$RUNNER_TEMP/registry-before.json" &&
        grep -q '"willamette-silver-outdoors"' "$RUNNER_TEMP/registry-before.json"; then
        break
    fi
    sleep 1
done
grep -q '"willamette-silver-outdoors"' "$RUNNER_TEMP/registry-before.json"
grep -q '"gervais-original-parcels"' "$RUNNER_TEMP/registry-before.json"
adb install -r "$apk"
adb install "$tests"
adb shell run-as "$pkg" cat "$registry" > "$RUNNER_TEMP/registry-after.json"
cmp "$RUNNER_TEMP/registry-before.json" "$RUNNER_TEMP/registry-after.json"
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1
classes=org.oregonlandexplorer.OwnershipSelectionRegressionTest
classes+=,org.oregonlandexplorer.ParcelDatabaseTest#willametteMissionReconcilesOlderLotAndPreservesDistinctOverlaps
classes+=,org.oregonlandexplorer.ParcelDatabaseTest#overlapUsesNewestExactGeometryAndRollbackRetainsUpdateWatermark
if [[ -n "${OLE_RULE_UPDATE:-}" ]]; then
    adb shell -T "run-as $pkg sh -c 'cat > files/acceptance.olerules'" < "$OLE_RULE_UPDATE"
    classes+=,org.oregonlandexplorer.SignedOwnershipRulesTest
fi
adb shell am instrument -w -r -e class "$classes" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" |
    tee output/ownership-selection-tests.txt
grep -Fx "OK (${OLE_EXPECTED_TESTS:-6} tests)" output/ownership-selection-tests.txt
