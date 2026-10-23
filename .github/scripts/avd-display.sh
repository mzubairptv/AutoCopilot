#!/usr/bin/env bash
# pre-emulator-launch-script for reactivecircus/android-emulator-runner: applies DISPLAY_PRESET to
# the freshly created AVD before it boots.
#
#  - unset / 1024x768: the automotive_1024p_landscape profile as created (no change);
#  - 1408x792: 1408x792 at 160 dpi, the configuration LayoutRegressionDeviceTest's floors were
#    measured on (the automotive_1408p_landscape AVD, hw.lcd.density=160). aaos-instrument.sh
#    then refuses to run if the booted device does not report 1408x792.
set -eu

PRESET="${DISPLAY_PRESET:-1024x768}"
if [ "$PRESET" != "1408x792" ]; then
  echo "display preset: $PRESET (profile default, unchanged)"
  exit 0
fi

CFG=""
for dir in "${ANDROID_AVD_HOME:-}" "$HOME/.android/avd" "$HOME/.config/.android/avd"; do
  if [ -n "$dir" ] && [ -f "$dir/test.avd/config.ini" ]; then CFG="$dir/test.avd/config.ini"; break; fi
done
if [ -z "$CFG" ]; then
  echo "::error::AVD config.ini for 'test' not found"
  exit 1
fi

set_kv() {
  if grep -q "^$1=" "$CFG"; then sed -i "s|^$1=.*|$1=$2|" "$CFG"; else echo "$1=$2" >> "$CFG"; fi
}
set_kv hw.lcd.width 1408
set_kv hw.lcd.height 792
set_kv hw.lcd.density 160
set_kv skin.name 1408x792
sed -i '/^skin.path=/d' "$CFG"
echo "display preset applied to $CFG:"
grep -E '^(hw\.lcd|hw\.device\.name|skin)' "$CFG"
