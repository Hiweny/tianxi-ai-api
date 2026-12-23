#!/usr/bin/env bash
# 在 android-emulator-runner 的脚本中调用：执行接口测试、SDK 测试、日志与深色截图
set -u

TEST_RC=0
python3 tools/emulator_test.py || TEST_RC=$?

SDK_RC=99
if [ "$TEST_RC" -eq 0 ]; then
  SDK_RC=0
  python3 tools/sdk_emulator_test.py || SDK_RC=$?
fi

adb logcat -d -s TianxiApi:* > out/logcat.txt || true
adb shell dumpsys activity services com.hiweny.tianxiapi > out/service-dump.txt || true
adb shell dumpsys notification --noredact > out/notification-dump.txt || true

adb shell cmd uimode night yes || true
sleep 2
adb exec-out screencap -p > out/04-dark.png || true
adb shell cmd uimode night no || true

echo "Test exit codes: e2e=$TEST_RC sdk=$SDK_RC"
if [ "$TEST_RC" -ne 0 ]; then
  exit "$TEST_RC"
fi
exit "$SDK_RC"
