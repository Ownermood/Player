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
  # Player errors only count when the picture is not moving (thumbnails / side lookups can log errors too)
  if [ -n "$why" ] && grep -qE "Failed to recognize file format|Failed to open|Opening failed|no video or audio" "$OUT/${name}_logcat.txt"; then
    why="${why}, player error: $(grep -oE "Failed to recognize file format|Failed to open (file )?'[^']{0,80}'[^)]{0,30}\)?|Opening failed|no video or audio" "$OUT/${name}_logcat.txt" | head -1)"
  fi
  grep -E "VillanSmb" "$OUT/${name}_logcat.txt" | head -4 | sed "s/^/       [$name] /" >> "$R" || true
  if [ -z "$why" ]; then ok "$name plays"; else bad "$name ($why)"; LAST_BAD=1; fi
  if [ -n "$why" ] && [ "${DEBUG_DUMP:-0}" = "1" ]; then
    echo "----- debug $name: am start -----"; cat "$OUT/${name}_start.txt"
    echo "----- debug $name: logcat -----"
    grep -E "VillanSmb|AndroidRuntime|FATAL|PlayerActivity|ActivityTaskManager|mpv|ffmpeg|$PKG" "$OUT/${name}_logcat.txt" | grep -vE "JavaBinder|chatty" | tail -60
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 2
  adb shell am force-stop "$PKG"; sleep 1
}

adb shell mkdir -p /sdcard/Movies/fmt
for f in "$S"/*; do
  [ -d "$f" ] && continue
  case "$f" in *.srt|*.ass|*.err) continue;; esac
  adb push "$f" /sdcard/Movies/fmt/ >/dev/null
done
for f in "$S"/*; do
  [ -d "$f" ] && continue
  n=$(basename "$f"); case "$n" in *.srt|*.ass|*.err) continue;; esac
  LAST_BAD=0
  quickplay "fmt_${n//./_}" "file:///sdcard/Movies/fmt/$n" ""
  # A phone file the app may not read by path (not a known video type for the media store):
  # try it the way a file manager or browser hands it over instead.
  if [ "$LAST_BAD" = "1" ] && grep -q "Permission denied" "$OUT/fmt_${n//./_}_logcat.txt" && [ "${HTTP_READY:-0}" = "1" ]; then
    info "fmt_${n//./_}: app can't read this phone path directly; testing the same file over http"
    quickplay "fmt_${n//./_}_http" "http://10.0.2.2:8000/$n" ""
  fi
done
for e in "$S"/*.err; do [ -f "$e" ] && info "sample not made on build machine: $(basename "${e%.err}")"; done

# SMB share on the build machine (guest), reached from the emulator at 10.0.2.2
if [ -f "$S/h264_aac.mp4" ] && [ "${SMB_READY:-0}" = "1" ]; then
  DEBUG_DUMP=1 quickplay smb_play "smb://10.0.2.2/vshare/hevc_ac3_srt.mkv" "video/*"
  DEBUG_DUMP=1 quickplay smb_play_notype "smb://10.0.2.2/vshare/h264_aac.mp4" ""
else
  info "SMB test skipped (no share on build machine)"
fi

# FTP server on the build machine
if [ "${FTP_READY:-0}" = "1" ]; then
  DEBUG_DUMP=1 quickplay ftp_play "ftp://10.0.2.2:2121/h264_aac.mp4" "video/*"
else
  info "FTP test skipped (no server on build machine)"
fi

# Channel playlists (.m3u / .pls): a list must show, picking one plays it
mkpl() { # dir prefix
  printf '#EXTM3U\n#EXTINF:-1 group-title="Test",Channel One\n%s/h264_aac.mp4\n#EXTINF:-1,Channel Two\n%s/mpeg4_mp3.avi\n' "$2" "$2" > "$1/channels.m3u"
  printf '[playlist]\nFile1=%s/h264_aac.mp4\nTitle1=PLS One\nFile2=%s/h264_aac.ts\nTitle2=PLS Two\nNumberOfEntries=2\n' "$2" "$2" > "$1/channels.pls"
}
pltest() { # name uri
  local name="$1" uri="$2"
  adb logcat -c
  adb shell am start -W -a android.intent.action.VIEW -d "$uri" -p "$PKG" > "$OUT/${name}_start.txt" 2>&1
  sleep 7; shot "$name"
  if grep -q "Channels (2)" "$OUT/$name.ui.xml" 2>/dev/null; then
    ok "$name shows the channel list"
    local xy
    xy=$(grep -o 'text="[^"]*One[^"]*"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$OUT/$name.ui.xml" | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -n "$xy" ]; then
      set -- $xy; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 9; shot "${name}_a"; sleep 5; shot "${name}_b"
      local a b; a=$(md5sum < "$OUT/${name}_a.png" | cut -c1-12); b=$(md5sum < "$OUT/${name}_b.png" | cut -c1-12)
      if alive && [ "$a" != "$b" ]; then ok "$name: picked channel plays"; else
        bad "$name: picked channel did not play (tapped $(( ($1+$3)/2 )),$(( ($2+$4)/2 )); screen: $(grep -o 'text="[^"]\+"' "$OUT/${name}_b.ui.xml" 2>/dev/null | head -6 | tr '\n' ' '))"
        adb logcat -d | grep -E "VillanPlaylist|AndroidRuntime|FATAL|Failed to open|mpv" | grep -v JavaBinder | tail -25
      fi
    else
      info "$name: could not find the first channel on screen to tap"
    fi
  else
    bad "$name: channel list not shown ($(grep -o 'text="[^"]\+"' "$OUT/$name.ui.xml" 2>/dev/null | head -6 | tr '\n' ' '))"
    adb logcat -d | grep -E "AndroidRuntime|FATAL|PlayerActivity|$PKG" | tail -20
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am force-stop "$PKG"; sleep 1
}
if [ "${HTTP_READY:-0}" = "1" ]; then
  mkpl "$S" "http://10.0.2.2:8000"
  pltest pl_http_m3u "http://10.0.2.2:8000/channels.m3u"
  pltest pl_http_pls "http://10.0.2.2:8000/channels.pls"
else
  info "playlist over http skipped (no web server on build machine)"
fi
# Licensed DRM streams (public test assets): ClearKey with the Shaka demo's published key, Widevine with Google's test license server
mkdrm() {
  printf '%s\n' '#EXTM3U' \
    '#KODIPROP:inputstream.adaptive.license_type=clearkey' \
    '#KODIPROP:inputstream.adaptive.license_key=feedf00deedeadbeeff0baadf00dd00d:00112233445566778899aabbccddeeff' \
    '#EXTINF:-1,DRM ClearKey' \
    'https://storage.googleapis.com/shaka-demo-assets/angel-one-clearkey/dash.mpd' \
    '#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha' \
    '#KODIPROP:inputstream.adaptive.license_key=https://proxy.uat.widevine.com/proxy?video_id=2015_tears&provider=widevine_test' \
    '#EXTINF:-1,DRM Widevine' \
    'https://storage.googleapis.com/wvmedia/cenc/h264/tears/tears.mpd' > "$1/drm.m3u"
}
drmtest() { # name label
  local name="$1" label="$2"
  adb logcat -c
  adb shell am start -W -a android.intent.action.VIEW -d "http://10.0.2.2:8000/drm.m3u" -p "$PKG" > "$OUT/${name}_start.txt" 2>&1
  sleep 7; shot "$name"
  local xy
  xy=$(grep -o "text=\"[^\"]*$label[^\"]*\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/$name.ui.xml" | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  if [ -z "$xy" ]; then
    bad "$name: '$label' not in the channel list ($(grep -o 'text="[^"]\+"' "$OUT/$name.ui.xml" 2>/dev/null | head -6 | tr '\n' ' '))"
  else
    set -- $xy; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 18; shot "${name}_a"; sleep 5; shot "${name}_b"
    local a b; a=$(md5sum < "$OUT/${name}_a.png" | cut -c1-12); b=$(md5sum < "$OUT/${name}_b.png" | cut -c1-12)
    # Release builds strip info logs, so judge by screen: DRM player in front, picture moving, no DRM error
    local lg; lg=$(adb logcat -d | grep -E "E VillanDrm|E AndroidRuntime|FATAL" | grep -v uiautomator)
    [ -n "$lg" ] && echo "$lg" | tail -12 | sed "s/^/   [$name] /" | tee -a "$R"
    local front; front=$(adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -1 | tr -d '\r')
    info "$name: in front: ${front##*/}"
    if echo "$front" | grep -q DrmPlayerActivity && [ "$a" != "$b" ] && alive && ! echo "$lg" | grep -q "E VillanDrm"; then ok "$name plays (DRM player, picture moving)"
    else bad "$name did not play ($(grep -o 'text="[^"]\+"' "$OUT/${name}_b.ui.xml" 2>/dev/null | head -4 | tr '\n' ' '))"; fi
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am force-stop "$PKG"; sleep 1
}
if [ "${HTTP_READY:-0}" = "1" ]; then
  mkdrm "$S"
  drmtest drm_clearkey "DRM ClearKey"
  drmtest drm_widevine "DRM Widevine"
fi
# In-app browser: Hub "Browser" row opens it, a site loads
browsertest() {
  adb logcat -c
  adb shell am start -W -a android.intent.action.VIEW -d "kryptonplayer://app/settings" -p "$PKG" >/dev/null 2>&1
  sleep 6; shot br_hub
  local b xy
  b=$(grep -o "<node[^>]*>" "$OUT/br_hub.ui.xml" 2>/dev/null | grep -E 'text="Browser"' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  if [ -z "$b" ]; then bad "browser: no Browser row on the Hub ($(grep -o 'text="[^"]\+"' "$OUT/br_hub.ui.xml" | head -8 | tr '\n' ' '))"; return; fi
  set -- $b; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 4; shot br_open
  if adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -1 | grep -q BrowserActivity; then ok "browser opens from the Hub"; else bad "browser did not open"; return; fi
  adb logcat -c
  b=$(grep -o "<node[^>]*>" "$OUT/br_open.ui.xml" | grep -E 'class="android.widget.EditText"' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  set -- $b; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 1
  adb shell input text "example.com"; adb shell input keyevent KEYCODE_ENTER; sleep 12; shot br_site
  # Page finished: the bar shows the address the page itself reports (with trailing slash) and the reload button is back
  if grep -q "Example Domain" "$OUT/br_site.ui.xml" 2>/dev/null || { grep -q 'text="https://example.com/"' "$OUT/br_site.ui.xml" && grep -q 'text="↻"' "$OUT/br_site.ui.xml"; }; then ok "browser loads a site (example.com)"; else bad "browser: site did not load ($(grep -o 'text="[^"]\+"' "$OUT/br_site.ui.xml" | head -6 | tr '\n' ' '))"; fi
  adb logcat -d | grep -E "E VillanBrowser|E AndroidRuntime|FATAL|chromium" | grep -v uiautomator | tail -12 | sed 's/^/   [browser] /' | tee -a "$R"
  adb shell am force-stop "$PKG"; sleep 1
}
browsertest
# HLS must still play as a stream (not shown as a list)
if [ "${HTTP_READY:-0}" = "1" ] && [ -f "$S/hls/index.m3u8" ]; then
  quickplay hls_local "http://10.0.2.2:8000/hls/index.m3u8" ""
fi

C=$(adb logcat -d -b crash | grep -c "$PKG" || true)
info "crash log lines during format test: $C"
echo "===== FORMAT TEST ====="; cat "$R"
exit 0
