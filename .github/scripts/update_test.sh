#!/usr/bin/env bash
# In-app update proof: install the older release, walk through onboarding, wait for the
# app's own update prompt, accept it and the system installer, then check the app was
# updated in place (same install, newer version). Usage: update_test.sh OLD_APK NEW_VERSION OUT
set -u
OLD_APK="$1"; NEW_VER="${2:-}"; OUT="$3"; MODE="${4:-}"
PKG="com.villan.player"
mkdir -p "$OUT"; R="$OUT/results.txt"; : > "$R"; FAIL=0
pass() { echo "PASS: $*" | tee -a "$R"; }
fail() { echo "FAIL: $*" | tee -a "$R"; FAIL=1; }
note() { echo "NOTE: $*" | tee -a "$R"; }
ver() { adb shell dumpsys package "$PKG" | grep -m1 -oE "versionName=[^ ]+" | cut -d= -f2 | tr -d '\r'; }
first() { adb shell dumpsys package "$PKG" | grep -m1 -oE "firstInstallTime=[^ ]+ [^ ]+" | tr -d '\r'; }
N=0
dump() { N=$((N+1)); adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/ui_$N.xml" >/dev/null 2>&1; adb exec-out screencap -p > "$OUT/step_$N.png"; }
# Find a node whose text or content-desc matches a word list; print "x y label".
pick() {
python3 - "$OUT/ui_$N.xml" <<'PY'
import re,sys,xml.etree.ElementTree as ET
try: root=ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(0)
want=["update now","update","install","download update","download & install","download","enter villan player",
      "next","continue","get started","let's go","start","allow storage access","allow","skip for now","done","finish","got it","ok"]
bad=re.compile(r"skip this version|later|cancel|not now|remind|dismiss|don.t allow|deny",re.I)
best=None
for n in root.iter("node"):
    lab=(n.get("text") or n.get("content-desc") or "").strip()
    if not lab or bad.search(lab): continue
    l=lab.lower()
    for i,w in enumerate(want):
        if l==w or (len(w)>3 and l.startswith(w)):
            b=re.findall(r"\d+",n.get("bounds",""))
            if len(b)==4 and (best is None or i<best[0]):
                x=(int(b[0])+int(b[2]))//2; y=(int(b[1])+int(b[3]))//2; best=(i,x,y,lab)
            break
if best: print(best[1],best[2],best[3])
PY
}
texts() { grep -oE '(text|content-desc)="[^"]+"' "$OUT/ui_$N.xml" 2>/dev/null | sed 's/^[a-z-]*=//' | head -14 | tr '\n' ' '; }

for x in extra/*.apk; do [ -f "$x" ] && { adb install -g "$x" >/dev/null 2>&1 && note "also installed $(basename "$x") (accepts APK files too)" || note "could not install $(basename "$x")"; }; done
adb install -g "$OLD_APK" > "$OUT/install_old.txt" 2>&1 && pass "installed old release $(ver)" || { fail "install old: $(tail -1 "$OUT/install_old.txt")"; echo "FAIL=1" >> "$R"; exit 0; }
OLD_VER=$(ver); FIRST=$(first); note "old version $OLD_VER, $FIRST"
adb shell appops set "$PKG" REQUEST_INSTALL_PACKAGES allow
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
ACT=$(adb shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')
adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 12
WM=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1); CX=$(( ${WM%x*} / 2 )); CY=$(( ${WM#*x} * 3 / 5 )); note "screen $WM, centre tap $CX,$CY"

UPDATED=0; SAW_PROMPT=0; OTHER_APP=""
for i in $(seq 1 45); do
  CUR=$(ver)
  if [ -n "$NEW_VER" ] && [ "$CUR" = "$NEW_VER" ]; then UPDATED=1; break; fi
  dump
  TOP=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | grep -oE "[a-z0-9_.]+/[A-Za-z0-9_.]+" | head -1)
  grep -qiE 'update (available|now)|new version|v?1\.0\.[0-9]+ is available|Download update' "$OUT/ui_$N.xml" 2>/dev/null && SAW_PROMPT=1
  P=$(pick)
  echo "step $N top=$TOP ver=$CUR texts: $(texts)" | tee -a "$OUT/steps.txt"
  if echo "$TOP" | grep -qE "ResolverActivity|ChooserActivity|com\.termux"; then OTHER_APP="$TOP"; fi
  # Mode +arrow: start the update with the arrow between Current and Latest, not the main button.
  AB=""; case "$MODE" in *arrow*) AB=$(grep -o "<node[^>]*>" "$OUT/ui_$N.xml" 2>/dev/null | grep 'content-desc="Update now"' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ');; esac
  if [ -n "$AB" ] && [ "$ARROW_TAPPED" != 1 ]; then set -- $AB; ARROW_TAPPED=1; echo "  tap arrow button at $(( ($1+$3)/2 )),$(( ($2+$4)/2 ))" | tee -a "$OUT/steps.txt"; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
    # Tap nothing else until the download finishes or the installer opens, so the main button cannot do the work.
    for w in $(seq 1 24); do sleep 5
      if adb logcat -d | grep -qE "SHA-256 verification passed|No SHA-256 checksum provided|Successfully launched PackageInstaller" || adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | grep -qi packageinstaller; then ARROW_WORKED=1; echo "  arrow started the download after $((w*5))s" | tee -a "$OUT/steps.txt"; break; fi
    done
    continue
  fi
  if [ -n "$P" ]; then set -- $P; echo "  tap '${*:3}' at $1,$2" | tee -a "$OUT/steps.txt"; adb shell input tap "$1" "$2"
  elif echo "$TOP" | grep -q "$PKG"; then
    if grep -q 'Tap anywhere' "$OUT/ui_$N.xml" 2>/dev/null; then adb shell input tap "$CX" "$CY"; echo "  tap anywhere $CX,$CY" >> "$OUT/steps.txt"
    elif grep -q 'Enter your name' "$OUT/ui_$N.xml" 2>/dev/null; then adb shell input text Villan; adb shell input keyevent 66; echo "  typed name" >> "$OUT/steps.txt"
    else sleep 3; fi
  else
    # Not our app and nothing to tap (e.g. launcher): bring the app back.
    adb shell am start -n "$ACT" >/dev/null 2>&1
  fi
  sleep 5
done
adb logcat -d | grep -iE "AppUpdateManager|PackageInstaller|$PKG" | grep -iE "update|install|release|signature|sha-256|version" | tail -80 > "$OUT/update_log.txt"
NEWV=$(ver); NEWFIRST=$(first)
note "version after: $NEWV, $NEWFIRST"
if [ -z "$NEW_VER" ]; then
  note "dry run (no newer release given): onboarding walk finished on version $NEWV"
  if [ "$SAW_PROMPT" = "1" ]; then note "an update prompt was seen"; fi
else
  [ "$SAW_PROMPT" = "1" ] && pass "app showed its update prompt" || note "update prompt text not matched in UI dumps"
  [ "$UPDATED" = "1" ] && pass "app updated itself from $OLD_VER to $NEWV" || fail "app still on $NEWV, expected $NEW_VER"
  [ "$UPDATED" = "1" ] && { [ "$FIRST" = "$NEWFIRST" ] && pass "updated in place: same install, no uninstall ($FIRST)" || fail "install time changed: $FIRST -> $NEWFIRST"; }
  sleep 3; adb shell am start -W -n "$ACT" >/dev/null 2>&1; sleep 10
  adb shell pidof "$PKG" >/dev/null && pass "updated app opens" || fail "updated app not running after launch"
  # Watch the screen for a while after the update: nothing else may pop up.
  for k in 1 2 3; do
    sleep 5
    T=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | grep -oE "[a-z0-9_.]+/[A-Za-z0-9_.]+" | head -1)
    echo "after update top=$T" >> "$OUT/steps.txt"
    echo "$T" | grep -q "$PKG" || OTHER_APP="${OTHER_APP:-$T}"
  done
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/after_update.ui.xml" >/dev/null 2>&1
  adb exec-out screencap -p > "$OUT/step_after.png"
  if [ "${MODE%%+*}" = "no-telegram" ]; then
    if grep -q 'Telegram Cloud' "$OUT/after_update.ui.xml" 2>/dev/null; then fail "Telegram Cloud still visible on home after update"; else pass "no Telegram Cloud button on home after update"; fi
  fi
fi
[ -z "$OTHER_APP" ] && pass "no other app or app chooser opened (only the system installer)" || fail "another app opened: $OTHER_APP"
adb logcat -d | grep -E "START u0 .*vnd\.android\.package-archive" | sed -E 's/dat=[^ ]+/dat=<apk>/' > "$OUT/installer_starts.txt"
# The installer forwards its own entry screen (InstallStart) to InstallStaging; only launches
# into the entry screen, or into any other app, come from Villan Player.
NI=$(grep -vc "InstallStaging" "$OUT/installer_starts.txt" || true); note "installer launches by the app: $NI"; cat "$OUT/installer_starts.txt"
case "$MODE" in *arrow*) if [ "$ARROW_WORKED" = 1 ]; then pass "update started from the arrow button"; elif [ "$ARROW_TAPPED" = 1 ]; then fail "arrow button tapped but no download started within 2 minutes"; else fail "arrow button (content-desc 'Update now') not found on the update sheet"; fi;; esac
if [ "${MODE%%+*}" = "no-telegram" ] && [ "$NI" -gt 0 ]; then
  grep -q "pkg=" "$OUT/installer_starts.txt" && pass "installer intent is addressed to the system installer only" || fail "installer intent is open to any app"
  [ "$NI" -le 1 ] && pass "installer opened once" || fail "installer opened $NI times"
fi
C=$(adb logcat -d -b crash | grep -c "$PKG" || true)
[ "$C" = "0" ] && pass "no crash" || fail "$C crash lines"
for s in 1 $((N/2)) $N after; do [ -f "$OUT/step_$s.png" ] && ffmpeg -loglevel error -y -i "$OUT/step_$s.png" -vf scale=360:-1 -q:v 6 "$OUT/s$s.jpg" && { echo "SHOT_BEGIN step_$s"; base64 -w0 "$OUT/s$s.jpg"; echo; echo "SHOT_END step_$s"; }; done
echo "FAIL=$FAIL" >> "$R"; cat "$OUT/steps.txt"; echo "== update log =="; cat "$OUT/update_log.txt"; cat "$R"
exit 0
