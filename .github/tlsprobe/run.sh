#!/bin/bash
# Runs TlsProbeDeviceTest on the booted emulator and saves its TLSPROBE lines. $1 is the label.
set -x
mkdir -p tlsprobe-results
timeout 600 adb wait-for-device shell 'until pm path android > /dev/null 2>&1; do sleep 2; done'
adb logcat -G 16M || true
adb logcat -c || true
./gradlew connectedFdroidDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=de.qspool.clementineremote.TlsProbeDeviceTest
echo "gradle exit $?"
adb logcat -d -s TLSPROBE:I > "tlsprobe-results/android-$1.log"
adb logcat -d > "tlsprobe-results/logcat-$1.txt"
echo "$(grep -c TLSPROBE "tlsprobe-results/android-$1.log") probe lines"
exit 0
