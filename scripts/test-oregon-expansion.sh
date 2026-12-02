#!/usr/bin/env bash
set -euo pipefail
mkdir -p output/evidence
package=org.oregonlandexplorer.expanded
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
testcase=org.oregonlandexplorer.OregonExpansionTest
trap 'adb logcat -d -b crash > output/evidence/crashes.txt || true' EXIT
app=$(find output/runtime -name app-debug.apk -print -quit)
tests=$(find output/runtime -name app-debug-androidTest.apk -print -quit)
adb install -r output/marion/Oregon-Land-Explorer-v0.6.0.apk
adb install -r "$tests"
adb shell run-as "$package" mkdir -p files/acceptance
copy_to_app() {
  local name
  name=${1##*/}
  adb shell -T "run-as $package sh -c 'cat > files/acceptance/$name'" < "$1"
}
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
copy_to_app output/marion/Marion-County-Offline-v0.6.0.zip
copy_to_app output/marion/gervais-original-aerial.olepack
run_test() {
  adb shell am instrument -w -r -e class "$testcase#$1" "$runner" | tee "output/evidence/$1.txt"
  grep -q 'OK (1 test)' "output/evidence/$1.txt"
}
run_test importMarionBeforeUpgrade
adb shell run-as "$package" rm files/acceptance/Marion-County-Offline-v0.6.0.zip
adb install -r "$app"
for path in output/install/Clackamas-and-Oregon-Public-Lands.zip output/install/acceptance-points.json output/fixtures/*; do
  copy_to_app "$path"
done
sample_test() {
  run_test "$1" &
  local test_pid=$!
  while kill -0 "$test_pid" 2>/dev/null; do
    adb shell dumpsys meminfo "$package" >> "output/evidence/$1-pss.txt"
    sleep 1
  done
  wait "$test_pid"
}
sample_test importExpansionOffline
adb shell run-as "$package" cat files/acceptance/import-report.json > output/evidence/import-report.json
sample_test exploreInstalledOffline
adb shell run-as "$package" cat files/acceptance/exploration-report.json > output/evidence/exploration-report.json
