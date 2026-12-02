#!/usr/bin/env bash
set -euo pipefail
package=org.oregonlandexplorer.expanded
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
testcase=org.oregonlandexplorer.NorthCoastTest
trap 'adb logcat -d -b crash > output/evidence/crashes.txt || true' EXIT
app=$(find output/v09 -name app-debug.apk -print -quit)
tests=$(find output/v09 -name app-debug-androidTest.apk -print -quit)
adb install -r output/v08/Oregon-Land-Explorer-v0.8.0.apk
adb install -r "$tests"
adb shell run-as "$package" mkdir -p files/acceptance
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable

copy_to_app() {
  adb shell -T "run-as $package sh -c 'cat > files/acceptance/$2'" < "$1"
}
run_test() {
  adb shell am instrument -w -r -e class "$testcase#$1" "$runner" | tee "output/evidence/$1.txt"
  grep -q 'OK (1 test)' "output/evidence/$1.txt"
}
for archive in output/existing/*.zip; do
  copy_to_app "$archive" "${archive##*/}"
done
run_test prepareExistingMaps
adb shell run-as "$package" rm files/acceptance/Marion-County-Offline-v0.6.0.zip files/acceptance/Clackamas-and-Oregon-Public-Lands.zip
adb install -r "$app"
copy_to_app "output/delivery/$COUNTY_NAME-County-Offline.zip" coast.zip
copy_to_app output/coast/coast-points.json coast-points.json
run_test installAndTapOffline
adb exec-out run-as "$package" cat files/acceptance/coast-report.json | tee output/evidence/coast-report.json
