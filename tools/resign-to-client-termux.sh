#!/usr/bin/env bash
# Local re-signing. The original APK and JKS are never modified or uploaded.
set -euo pipefail
if (( $# < 2 || $# > 4 )); then
  printf 'Usage: bash %s INPUT.apk ORIGINAL.jks [alias=toclient] [OUTPUT.apk]\n' "$0" >&2
  exit 2
fi
INPUT=$1
JKS=$2
ALIAS=${3:-toclient}
OUTPUT=${4:-"$HOME/TO-Client-Test-1.7.3-release.apk"}
EXPECTED_CERT=204bf4f665ffe3df36630aa0fa335e1a962916344cf54f1ef7405b191ea8ca7c
for tool in python apksigner; do
  command -v "$tool" >/dev/null || { printf 'Missing command: %s\n' "$tool" >&2; exit 2; }
done
[[ -f "$INPUT" && -f "$JKS" ]] || { echo 'APK or original JKS file was not found.' >&2; exit 2; }
[[ ! -e "$OUTPUT" ]] || { echo 'Output already exists. Choose another output filename.' >&2; exit 2; }
umask 077
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
# apksigner replaces the old APK/JAR signatures itself, preserving entry alignment.
# Do not unzip/repack or run zipalign after signing.
echo 'Enter the ORIGINAL keystore password at the signing prompt. Do not paste it into chat.'
echo 'If the key has a different password, enter that at its prompt too.'
apksigner sign --ks "$JKS" --ks-key-alias "$ALIAS" --out "$WORK/final.apk" "$INPUT"
apksigner verify --verbose --print-certs "$WORK/final.apk" > "$WORK/verification.txt"
python - "$WORK/verification.txt" "$EXPECTED_CERT" <<'PY'
import re,sys
text=open(sys.argv[1]).read()
certs=re.findall(r'Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F:]+)',text)
if len(certs)!=1 or certs[0].replace(':','').lower()!=sys.argv[2]:
    raise SystemExit('STOP: certificate does not match the original TO Client signing certificate. No final APK was exported. Do not uninstall the existing app.')
PY
if command -v zipalign >/dev/null; then
  zipalign -c 4 "$WORK/final.apk"
fi
cat "$WORK/verification.txt"
cp -n "$WORK/final.apk" "$OUTPUT"
printf '\nVerified original certificate. Final APK: %s\n' "$OUTPUT"
echo 'Install ONLY this final APK as an update. Keep the currently installed app and its data.'
