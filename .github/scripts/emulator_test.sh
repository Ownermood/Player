#!/usr/bin/env bash
# Smoke test of the built APK on an Android emulator.
# Usage: emulator_test.sh <apk> <local-mp4> <out-dir>
set -u
APK="$1"; CLIP="$2"; OUT="$3"
PKG="com.villan.player"
mkdir -p "$OUT"
R="$OUT/results.txt"; : > "$R"
FAIL=0
pass() { echo "PASS: $*" | tee -a "$R"; }
fail() { echo "FAIL: $*" | tee -a "$R"; FAIL=1; }
note() { echo "INFO: $*" | tee -a "$R"; }

shot() { adb exec-out screencap -p > "$OUT/$1.png"; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/$1.ui.xml" >/dev/null 2>&1; }
alive() { [ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]; }
crashes() { adb logcat -d -b crash | grep -c "$PKG" || true; }
anrs() { adb logcat -d | grep -E "ANR in $PKG" -c || true; }
top() { adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -1 | tr -d '\r'; }
uitext() { grep -o 'text="[^"]\+"' "$OUT/$1.ui.xml" 2>/dev/null | sed 's/text=//' | head -25 | tr '\n' ' '; }

adb wait-for-device
note "device: $(adb shell getprop ro.product.model | tr -d '\r'), Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r'))"
note "cpu abilist: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
note "apk: $(basename "$APK") ($(du -h "$APK" | cut -f1))"
adb logcat -c; adb logcat -b crash -c

# 1. Install
if adb install -r -g "$APK" > "$OUT/install.txt" 2>&1; then pass "install"; else fail "install: $(tail -1 "$OUT/install.txt")"; echo "FAIL=1" >> "$R"; exit 1; fi

# 2. Launch from launcher
ACT=$(adb shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')
note "launcher activity: $ACT"
adb shell am start -W -n "$ACT" > "$OUT/launch.txt" 2>&1
sleep 25
shot 01_launch_25s
if alive; then pass "app still running 25s after launch"; else fail "app not running 25s after launch"; fi
note "screen after launch: $(top)"
note "text on screen: $(uitext 01_launch_25s)"
sleep 15; shot 02_launch_40s
note "text at 40s: $(uitext 02_launch_40s)"

# 3. Local video via MediaStore content URI
adb shell mkdir -p /sdcard/Movies
adb push "$CLIP" /sdcard/Movies/test_clip.mp4 >/dev/null
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/test_clip.mp4 >/dev/null
sleep 5
ID=$(adb shell content query --uri content://media/external/video/media --projection _id:_display_name | grep test_clip | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -1)
if [ -n "$ID" ]; then URI="content://media/external/video/media/$ID"; else URI="file:///sdcard/Movies/test_clip.mp4"; note "MediaStore id not found, using file URI"; fi
note "local video uri: $URI"
playtest() { # name uri mime
  local name="$1" uri="$2" mime="$3"
  adb shell am start -W -a android.intent.action.VIEW -d "$uri" -t "$mime" -p "$PKG" > "$OUT/${name}_start.txt" 2>&1
  sleep 12; shot "${name}_a"
  adb shell dumpsys media_session > "$OUT/${name}_media_session_a.txt"
  sleep 8; shot "${name}_b"
  adb shell dumpsys media_session > "$OUT/${name}_media_session_b.txt"
  note "$name screen: $(top)"
  note "$name text: $(uitext ${name}_b)"
  if alive; then pass "$name: app alive during playback test"; else fail "$name: app died"; fi
  if grep -q "PlayerActivity" <<< "$(top)"; then pass "$name: PlayerActivity opened"; else fail "$name: PlayerActivity not in front"; fi
  local a b; a=$(md5sum < "$OUT/${name}_a.png" | cut -c1-12); b=$(md5sum < "$OUT/${name}_b.png" | cut -c1-12)
  if [ "$a" != "$b" ]; then pass "$name: screen changed between 12s and 20s (frames moving)"; else fail "$name: screen identical at 12s and 20s (video may be stuck)"; fi
  local st; st=$(grep -oE "state=PlaybackState \{state=[A-Z_]+|state=[0-9]+" "$OUT/${name}_media_session_b.txt" | head -3 | tr '\n' ' ')
  note "$name media session state: ${st:-none reported}"
  adb shell input keyevent KEYCODE_BACK; sleep 3
}
playtest 03_local "$URI" "video/mp4"

# 4. Public HLS stream
HLS=""
for u in "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8" "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"; do
  if curl -sf --max-time 15 -o /dev/null "$u"; then HLS="$u"; break; fi
done
if [ -n "$HLS" ]; then note "hls url: $HLS"; playtest 04_hls "$HLS" "application/vnd.apple.mpegurl"; else fail "no public HLS test URL reachable from runner"; fi

# 4a. Settings + About: no GitHub / repo text anywhere, small credit line present
nodebounds() { # file regex(on text attr, case-insensitive) -> "x y" centre of first match
  local b; b=$(grep -o "<node[^>]*>" "$OUT/$1.ui.xml" 2>/dev/null | grep -iE "text=\"($2)\"" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  [ -z "$b" ] && return 1
  set -- $b; echo "$(( ($1+$3)/2 )) $(( ($2+$4)/2 ))"
}
read -r SW SH <<< "$(adb shell wm size | grep -o '[0-9]\+x[0-9]\+' | tail -1 | tr 'x' ' ')"
ACT=$(adb shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')
adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 6
# walk the first-run screens (welcome, Next, Continue, permissions)
IDLE=0
for i in $(seq 1 14); do
  shot "ob_$i"
  if grep -q 'Tap anywhere' "$OUT/ob_$i.ui.xml" 2>/dev/null; then adb shell input tap $((SW/2)) $((SH*3/5)); IDLE=0
  elif XY=$(nodebounds "ob_$i" "Next|Continue|Get started|Skip|Done|Allow|Start watching|Let's go"); then adb shell input tap $XY; IDLE=0
  elif grep -q 'Enter your name' "$OUT/ob_$i.ui.xml" 2>/dev/null; then adb shell input text Villan; adb shell input keyevent 66; IDLE=0
  else IDLE=$((IDLE+1)); [ $IDLE -ge 2 ] && break
  fi
  sleep 4
done
note "after first-run screens: $(uitext ob_$i)"
# Explore is hidden for now: the bottom bar must show Home/Search/Settings and no Explore
adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 5; shot 05h_home
if grep -q 'content-desc="Explore"' "$OUT/05h_home.ui.xml" 2>/dev/null; then fail "Explore tab still visible in the bottom bar"
elif grep -q 'content-desc="Settings"' "$OUT/05h_home.ui.xml" 2>/dev/null; then pass "bottom bar has no Explore tab"
else note "bottom bar not found on home: $(uitext 05h_home)"; fi
adb shell am start -W -a android.intent.action.VIEW -d "kryptonplayer://app/settings" -p "$PKG" >/dev/null 2>&1
sleep 6; shot 06_settings
note "settings text: $(uitext 06_settings)"
if XY=$(nodebounds 06_settings "App Settings"); then adb shell input tap $XY; sleep 5; shot 06_settings; note "app settings text: $(uitext 06_settings)"; fi
ABOUT_OK=0
for i in 0 1 2 3 4 5 6 7 8; do
  [ $i -gt 0 ] && { adb shell input swipe $((SW/2)) $((SH*3/4)) $((SW/2)) $((SH/4)) 300; sleep 2; shot "06_settings_s$i"; F="06_settings_s$i"; } || F=06_settings
  if XY=$(nodebounds "$F" "About[^\"]*"); then adb shell input tap $XY; ABOUT_OK=1; break; fi
done
sleep 5; shot 07_about
note "about text (top): $(uitext 07_about)"
for i in 1 2 3 4 5 6 7 8 9 10; do adb shell input swipe $((SW/2)) $((SH*3/4)) $((SW/2)) $((SH/4)) 300; sleep 2; shot "07_about_s$i"; done
note "about text (end): $(uitext 07_about_s10)"
if grep -qi "Based on Krypton Player (AGPL-3.0)" "$OUT"/07_about*.ui.xml 2>/dev/null; then pass "About shows the small credit line"; else fail "credit line not found on About (about opened: $ABOUT_OK)"; fi
HITS=$(grep -il "github\|ownermood" "$OUT"/*.ui.xml 2>/dev/null | xargs -r -n1 basename | tr '\n' ' ')
if [ -n "$HITS" ]; then fail "GitHub/repo text visible on: $HITS"; else pass "no GitHub or repo text on any captured screen (settings + About included)"; fi
adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell input keyevent KEYCODE_BACK; sleep 2
# 4c. Home "roll!!" button: each tap must play a different video (4 videos -> 4 different picks)
for n in a b c; do adb push "$CLIP" /sdcard/Movies/roll_$n.mp4 >/dev/null; adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/roll_$n.mp4 >/dev/null; done
sleep 6
PICKS=""
# Fresh start so the app opens on Home (it was left on Settings), then stay in one session.
adb shell am force-stop "$PKG"; adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 8
for r in 1 2 3 4; do
  D=""
  # The hero card slides between "Continue" and "roll!!" by itself, so a tap can miss;
  # a roll counts only when the app logs its pick. Up to 3 tries per roll.
  for try in 1 2 3; do
    sleep 3; XY=""
    for t in 1 2 3 4 5 6; do shot "08_roll_${r}_${try}_$t"; XY=$(nodebounds "08_roll_${r}_${try}_$t" "roll!!") && break
      adb shell input swipe $((SW/5)) $((SH/3)) $((SW*4/5)) $((SH/3)) 250; sleep 2; done
    [ -z "$XY" ] && { note "roll $r try $try: roll!! not found: $(uitext 08_roll_${r}_${try}_$t)"; }
    if [ -n "$XY" ]; then
      adb logcat -c; adb shell input tap $XY; sleep 11
      D=$(adb logcat -d -s VillanRoll:I | grep -o "picked .*" | tail -1 | sed 's/^picked //' | tr -d '\r' | tr ' ' '_')
    fi
    note "roll $r try $try: picked ${D:-nothing} (front: $(top))"
    top | grep -q PlayerActivity && { adb shell input keyevent KEYCODE_BACK; sleep 4; }
    top | grep -q "$PKG" || { adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 4; }
    [ -n "$D" ] && break
  done
  PICKS="$PICKS ${D:-none$r}"
done
NP=$(echo $PICKS | wc -w); ND=$(echo $PICKS | tr ' ' '\n' | grep -v '^none' | sort -u | wc -l)
if [ "$NP" -eq 4 ] && [ "$ND" -eq 4 ]; then pass "roll!! played 4 different videos in 4 taps"
else fail "roll!! picks not all different: $PICKS"; fi
UHITS=$(grep -il "Unable to Connect" "$OUT"/*.ui.xml 2>/dev/null | xargs -r -n1 basename | tr '\n' ' ')
if [ -n "$UHITS" ]; then fail "'Unable to Connect' visible on: $UHITS"; else pass "no 'Unable to Connect' screen anywhere"; fi

# 4b. Branding checks: launcher drawer icon + no old name on screen
adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell input swipe 540 1900 540 500 300; sleep 4
shot 05_app_drawer
if grep -q 'Villan Player' "$OUT/05_app_drawer.ui.xml" 2>/dev/null; then pass "launcher shows the name Villan Player"; else note "launcher drawer text: $(grep -o '\(text\|content-desc\)="[^"]\+"' "$OUT/05_app_drawer.ui.xml" | head -30 | tr '\n' ' ')"; fi
adb shell input keyevent KEYCODE_HOME
# The one allowed mention is the credit line on About.
KHITS=$(for f in "$OUT"/*.ui.xml; do sed 's/Based on Krypton Player (AGPL-3.0)//g' "$f" | grep -qi krypton && basename "$f"; done | tr '\n' ' ')
if [ -n "$KHITS" ]; then fail "old name Krypton visible on: $KHITS"; else pass "no Krypton text on any captured screen (apart from the credit line)"; fi
for s in 01_launch_25s 02_launch_40s 03_local_b 04_hls_b 05_app_drawer; do
  [ -f "$OUT/$s.png" ] || continue
  ffmpeg -loglevel error -y -i "$OUT/$s.png" -vf scale=360:-1 -q:v 6 "$OUT/$s.jpg" && { echo "SHOT_BEGIN $s"; base64 -w0 "$OUT/$s.jpg"; echo; echo "SHOT_END $s"; }
done

# 5. Crash / ANR summary
adb logcat -d > "$OUT/logcat_full.txt"
adb logcat -d -b crash > "$OUT/logcat_crash.txt"
grep -E "FATAL EXCEPTION|AndroidRuntime|$PKG" "$OUT/logcat_full.txt" | grep -E "FATAL|Exception|E AndroidRuntime" | head -60 > "$OUT/logcat_errors.txt" || true
C=$(crashes); A=$(anrs)
if [ "$C" = "0" ]; then pass "no crash (fatal exception) for $PKG in crash log"; else fail "$C crash log lines for $PKG (see logcat_crash.txt)"; fi
if [ "$A" = "0" ]; then pass "no ANR"; else fail "$A ANR for $PKG"; fi
echo "FAIL=$FAIL" >> "$R"
echo "===== crash buffer ====="; cat "$OUT/logcat_crash.txt"
echo "===== app error lines ====="; grep -E " E |FATAL|Exception|Caused by" "$OUT/logcat_full.txt" | grep -v "^--------" | tail -120
cat "$R"
exit 0
