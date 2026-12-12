#!/usr/bin/env bash
# Decodes KEYSTORE_BASE64 into app/release.keystore and checks it opens with the given
# passwords and holds the "archplayer" key. Never prints a secret, only what went wrong.
set -u
KS=app/release.keystore
ALIAS=archplayer
printf '%s' "$KEYSTORE_BASE64" | tr -d ' \t\r\n' | base64 -d > "$KS" 2>/dev/null \
  || { echo "::error::KEYSTORE_BASE64 is not valid base64 (copy the whole ks.txt text again)"; exit 1; }
BYTES=$(stat -c %s "$KS"); MAGIC=$(head -c 4 "$KS" | od -An -tx1 | tr -d ' \n')
case "$MAGIC" in feedfeed) FMT=JKS;; cececece) FMT=JCEKS;; 3082*) FMT=PKCS12;; *) FMT="unknown ($MAGIC)";; esac
echo "Keystore decoded: $BYTES bytes, format $FMT, file sha256 $(sha256sum "$KS" | cut -c1-16)… (compare with: sha256sum villan.keystore)"
[ "$BYTES" -lt 500 ] && echo "::warning::Keystore is very small; the KEYSTORE_BASE64 text may be cut off"

trim() { local v="$1"; v="${v#"${v%%[![:space:]]*}"}"; v="${v%"${v##*[![:space:]]}"}"; printf '%s' "$v"; }
SP="$KEYSTORE_PASSWORD"; KP="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"
[ "$SP" != "$(trim "$SP")" ] && echo "Note: KEYSTORE_PASSWORD has a space or new line at the start or end"

# Describe the password without revealing it, to spot copy and paste problems.
LC_ALL=C; case "$SP" in *[![:print:]]*) echo "Note: KEYSTORE_PASSWORD has an invisible or non-English character";; esac
case "$SP" in \"*\"|\'*\') echo "Note: KEYSTORE_PASSWORD is wrapped in quote marks";; esac
case "$(trim "$SP")" in *" "*) echo "Note: KEYSTORE_PASSWORD has a space inside it";; esac
clean() { printf '%s' "$1" | LC_ALL=C tr -cd '[:graph:]' | sed -e "s/^[\"']//" -e "s/[\"']\$//"; }
opens() { keytool -list -keystore "$KS" -storepass "$1" >/dev/null 2>&1; }
USE_SP=""
if opens "$SP"; then USE_SP="$SP"
elif opens "$(trim "$SP")"; then USE_SP="$(trim "$SP")"; echo "Store opens only with the trimmed password"
elif opens "$(clean "$SP")"; then USE_SP="$(clean "$SP")"; echo "Store opens only after removing quote marks or invisible characters"; fi
if [ -z "$USE_SP" ]; then
  echo "::error::Store check failed: the keystore file does not open with KEYSTORE_PASSWORD (the key itself was not reached). The password differs from the one this file was made with."
  exit 1
fi
echo "Store password: OK"
ALIASES=$(keytool -list -keystore "$KS" -storepass "$USE_SP" 2>/dev/null | grep -iE "PrivateKeyEntry" | cut -d, -f1 | tr '\n' ' ')
echo "Keys in store: $ALIASES"
echo "$ALIASES" | grep -qiw "$ALIAS" || { echo "::error::No key named '$ALIAS' in the keystore (create it with -alias $ALIAS)"; exit 1; }

# Key password: try it by copying the key into a temp store.
keyok() { rm -f /tmp/k.p12; keytool -importkeystore -noprompt -srckeystore "$KS" -srcstorepass "$USE_SP" -srcalias "$ALIAS" -srckeypass "$1" \
  -destkeystore /tmp/k.p12 -deststoretype PKCS12 -deststorepass "tmp-check-pass" >/dev/null 2>&1; }
USE_KP=""
for c in "$KP" "$(trim "$KP")" "$(clean "$KP")" "$USE_SP"; do if keyok "$c"; then USE_KP="$c"; break; fi; done
[ -z "$USE_KP" ] && { echo "::error::The key '$ALIAS' does not open with KEY_PASSWORD or the store password"; exit 1; }
echo "Key password: OK"

# The build reads KEYSTORE_PASSWORD and KEY_PASSWORD as given. If only a trimmed or the
# store password worked, rewrite the keystore so the given values open it.
if [ "$USE_SP" != "$SP" ] || [ "$USE_KP" != "$KP" ]; then
  rm -f /tmp/fixed.jks
  keytool -importkeystore -noprompt -srckeystore "$KS" -srcstorepass "$USE_SP" -srcalias "$ALIAS" -srckeypass "$USE_KP" \
    -destkeystore /tmp/fixed.jks -deststoretype JKS -deststorepass "$SP" -destalias "$ALIAS" -destkeypass "$KP" >/dev/null 2>&1 \
    && mv /tmp/fixed.jks "$KS" && echo "Rewrote the keystore copy to match the given passwords (same key, same signature)" \
    || { echo "::error::Could not adjust the keystore to the given passwords"; exit 1; }
fi
rm -f /tmp/k.p12
keytool -list -v -keystore "$KS" -storepass "$SP" -alias "$ALIAS" 2>/dev/null | grep -E "SHA256:" | head -1 | sed 's/^/Signing certificate /'
