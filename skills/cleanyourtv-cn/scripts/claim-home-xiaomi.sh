#!/usr/bin/env bash
# Xiaomi / MIUI TV: put this launcher back in front after a power cycle.
#
# MIUI firmware undoes three things at every boot: it re-enables its own launcher (com.mitv.tvhome), it turns
# HDMI-CEC back on (which makes the box assert <Active Source> every two seconds and fight any TV it is plugged
# into), and it can drop the accessibility binding the power_on_home helper needs. This script re-applies all
# three and is safe to run any number of times.
#
# Usage:  bash claim-home-xiaomi.sh <tv ip> [launcher package]
#   e.g.  bash claim-home-xiaomi.sh 192.168.2.66
#         bash claim-home-xiaomi.sh 192.168.2.66 com.ts.launcher   # allowlist-identity builds
#
# Reboot straight after, or press Home: the launcher must be the only Home candidate left.
set -u

IP="${1:-}"
PKG="${2:-com.gathin.tvhome}"
if [ -z "$IP" ]; then
  echo "用法: bash claim-home-xiaomi.sh <电视IP> [启动器包名]"
  exit 2
fi

ADB="adb -s $IP:5555"
adb connect "$IP:5555" >/dev/null 2>&1
sleep 2
if ! $ADB shell true >/dev/null 2>&1; then
  echo "连不上 $IP:5555 —— 先在电视上确认 ADB 调试开着（设置 → 账号与安全 → ADB 调试）"
  exit 1
fi

echo "=== 设备 ==="
$ADB shell 'getprop ro.product.model; getprop ro.product.brand; getprop ro.build.version.release' | tr -d '\r'

echo "=== 1) 停用 MIUI 自带桌面 ==="
# One package per call, disable-user only: the record stays in `pm list packages -d` and `pm enable` undoes it.
$ADB shell "pm disable-user --user 0 com.mitv.tvhome" 2>&1 | tr -d '\r'

echo "=== 2) 关掉盒子侧 HDMI-CEC ==="
# Left on, this box sends <Active Source> + <Text View On> every two seconds, forever, so the TV it drives keeps
# flipping inputs (and pops its audio channel on each switch). Off is the only stable state we found.
$ADB shell "settings put global hdmi_control_enabled 0" 2>&1 | tr -d '\r'

echo "=== 3) 把本桌面设为默认 Home ==="
$ADB shell "cmd package set-home-activity $PKG/.MainActivity" 2>&1 | tr -d '\r' | head -1

echo "=== 4) 无障碍服务（power_on_home 需要它）==="
CUR=$($ADB shell "settings get secure enabled_accessibility_services" 2>&1 | tr -d '\r\n')
case "$CUR" in
  *"$PKG/.HomeKeyService"*) echo "已在列表，不重复加" ;;
  *)
    # Append, never replace: this list also carries the TV's own helpers and anything else the owner enabled.
    if [ -z "$CUR" ] || [ "$CUR" = "null" ]; then
      NEW="$PKG/.HomeKeyService"
    else
      NEW="$CUR:$PKG/.HomeKeyService"
    fi
    $ADB shell "settings put secure enabled_accessibility_services '$NEW'" 2>&1 | tr -d '\r'
    echo "已追加 $PKG/.HomeKeyService"
    ;;
esac
$ADB shell "settings put secure accessibility_enabled 1" 2>&1 | tr -d '\r'

echo "=== 5) 拉起桌面并核对 ==="
$ADB shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
sleep 3
echo "前台: $($ADB shell 'dumpsys activity activities | grep mResumedActivity' 2>&1 | tr -d '\r' | sed 's/.*u0 //')"
echo "崩溃: $($ADB logcat -d 2>/dev/null | grep -c 'FATAL EXCEPTION')"
echo "内存: $($ADB shell dumpsys meminfo "$PKG" 2>/dev/null | grep TOTAL | head -1 | awk '{print $2}') KB"

echo
echo "完成。下次重启后若原生桌面又回来了，重跑本脚本即可（MIUI 的固件行为，无法一次性杜绝）。"
