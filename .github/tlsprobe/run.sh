#!/bin/bash
# Runs a probe device test on the booted emulator and saves its log lines.
#   run.sh LABEL TEST_CLASS LOG_TAG
set -x
LABEL=$1 CLASS=${2:-TlsProbeDeviceTest} TAG=${3:-TLSPROBE}
mkdir -p tlsprobe-results
timeout 600 adb wait-for-device shell 'until pm path android > /dev/null 2>&1; do sleep 2; done'
adb logcat -G 16M || true
adb logcat -c || true
./gradlew connectedFdroidDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=de.qspool.clementineremote.$CLASS
echo "gradle exit $?"
adb logcat -d -s "$TAG:I" > "tlsprobe-results/android-$LABEL-$TAG.log"
adb logcat -d > "tlsprobe-results/logcat-$LABEL.txt"
echo "$(grep -c "$TAG" "tlsprobe-results/android-$LABEL-$TAG.log") probe lines"
exit 0
