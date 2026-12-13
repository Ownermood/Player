#!/usr/bin/env bash
# Plays every sample from make_samples.sh, plus SMB / FTP / playlist checks.
# Report only: never fails the build. Usage: format_test.sh <samples-dir> <out-dir>
set -u
S="$1"; OUT="$2"; mkdir -p "$OUT"
PKG="com.villan.player"
R="$OUT/formats.txt"; : > "$R"
ok() { echo "OK:    $*" | tee -a "$R"; }
bad() { echo "NOT OK: $*" | tee -a "$R"; }
info() { echo "INFO:  $*" | tee -a "$R"; }
alive() { [ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]; }
top() { adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -1 | tr -d '\r'; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/$1.ui.xml" >/dev/null 2>&1; }

quickplay() { # name uri mime
  local name="$1" uri="$2" mime="$3"
  adb logcat -c
  adb shell am start -W -a android.intent.action.VIEW -d "$uri" ${mime:+-t "$mime"} -p "$PKG" > "$OUT/${name}_start.txt" 2>&1
  sleep 9; shot "${name}_a"; sleep 5; shot "${name}_b"
  adb logcat -d > "$OUT/${name}_logcat.txt"
  local why=""
  alive || why="app died"
  grep -q "PlayerActivity" <<< "$(top)" || why="${why:+$why, }player not in front"
  local a b; a=$(md5sum < "$OUT/${name}_a.png" | cut -c1-12); b=$(md5sum < "$OUT/${name}_b.png" | cut -c1-12)
  [ "$a" != "$b" ] || why="${why:+$why, }picture not moving"
  if grep -qE "FATAL EXCEPTION.*|Failed to recognize file format|Failed to open|Opening failed|no video or audio" "$OUT/${name}_logcat.txt"; then
    why="${why:+$why, }player error: $(grep -oE "Failed to recognize file format|Failed to open[^\"]{0,60}|Opening failed|no video or audio" "$OUT/${name}_logcat.txt" | head -1)"
  fi
  if [ -z "$why" ]; then ok "$name plays"; else bad "$name ($why)"; fi
  adb shell input keyevent KEYCODE_BACK; sleep 2
  adb shell am force-stop "$PKG"; sleep 1
}

adb shell mkdir -p /sdcard/Movies/fmt
for f in "$S"/*; do
  case "$f" in *.srt|*.ass|*.err) continue;; esac
  adb push "$f" /sdcard/Movies/fmt/ >/dev/null
done
for f in "$S"/*; do
  n=$(basename "$f"); case "$n" in *.srt|*.ass|*.err) continue;; esac
  quickplay "fmt_${n//./_}" "file:///sdcard/Movies/fmt/$n" ""
done
for e in "$S"/*.err; do [ -f "$e" ] && info "sample not made on build machine: $(basename "${e%.err}")"; done

# SMB share on the build machine (guest), reached from the emulator at 10.0.2.2
if [ -f "$S/h264_aac.mp4" ] && [ "${SMB_READY:-0}" = "1" ]; then
  quickplay smb_play "smb://10.0.2.2/vshare/hevc_ac3_srt.mkv" "video/*"
  grep -E "VillanSmb" "$OUT/smb_play_logcat.txt" | head -5 >> "$R"
else
  info "SMB test skipped (no share on build machine)"
fi

# FTP server on the build machine
if [ "${FTP_READY:-0}" = "1" ]; then
  quickplay ftp_play "ftp://10.0.2.2:2121/h264_aac.mp4" "video/*"
else
  info "FTP test skipped (no server on build machine)"
fi

# Channel playlist (.m3u) from a phone file: a list must show, picking one plays it
printf '#EXTM3U\n#EXTINF:-1 group-title="Test",Channel One\nfile:///sdcard/Movies/fmt/h264_aac.mp4\n#EXTINF:-1,Channel Two\nfile:///sdcard/Movies/fmt/mpeg4_mp3.avi\n' > "$OUT/channels.m3u"
printf '[playlist]\nFile1=file:///sdcard/Movies/fmt/h264_aac.mp4\nTitle1=PLS One\nFile2=file:///sdcard/Movies/fmt/h264_aac.ts\nTitle2=PLS Two\nNumberOfEntries=2\n' > "$OUT/channels.pls"
for pl in channels.m3u channels.pls; do
  adb push "$OUT/$pl" /sdcard/Movies/ >/dev/null
  adb shell am start -W -a android.intent.action.VIEW -d "file:///sdcard/Movies/$pl" -p "$PKG" >/dev/null 2>&1
  sleep 6; shot "pl_${pl//./_}"
  if grep -q "Channels (2)" "$OUT/pl_${pl//./_}.ui.xml" 2>/dev/null; then
    ok "$pl shows the channel list"
    # tap the first channel
    xy=$(grep -o 'text="[^"]*One[^"]*"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$OUT/pl_${pl//./_}.ui.xml" | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -n "$xy" ]; then
      set -- $xy; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 9; shot "pl_${pl//./_}_a"; sleep 5; shot "pl_${pl//./_}_b"
      a=$(md5sum < "$OUT/pl_${pl//./_}_a.png" | cut -c1-12); b=$(md5sum < "$OUT/pl_${pl//./_}_b.png" | cut -c1-12)
      if alive && [ "$a" != "$b" ]; then ok "$pl: picked channel plays"; else bad "$pl: picked channel did not play"; fi
    else
      info "$pl: could not find the first channel on screen to tap"
    fi
  else
    bad "$pl: channel list not shown ($(grep -o 'text="[^"]\+"' "$OUT/pl_${pl//./_}.ui.xml" 2>/dev/null | head -8 | tr '\n' ' '))"
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am force-stop "$PKG"; sleep 1
done

C=$(adb logcat -d -b crash | grep -c "$PKG" || true)
info "crash log lines during format test: $C"
echo "===== FORMAT TEST ====="; cat "$R"
exit 0
