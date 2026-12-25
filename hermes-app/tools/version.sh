#!/usr/bin/env bash
# Writes version.json next to Kish.apk and Kish-Watch.apk: what the apps read to find and check an update.   version.sh folder source
set -euo pipefail
cd "$1"; here=$OLDPWD; tools=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
code() { "$tools/aapt2" dump badging "$1" | sed -n "s/^package:.*versionCode='\([0-9]*\)'.*/\1/p"; }
name() { "$tools/aapt2" dump badging "$1" | sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p"; }
signer() { "$tools/apksigner" verify --print-certs "$1" | sed -n 's/.*certificate SHA-256 digest: //p' | head -1; }
[ "$(code Kish.apk)" = "$(code Kish-Watch.apk)" ] || { echo "the two apps have different versions"; exit 1; }
[ "$(signer Kish.apk)" = "$(signer Kish-Watch.apk)" ] || { echo "the two apps are signed differently"; exit 1; }
CODE=$(code Kish.apk) NAME=$(name Kish.apk) SIGNER=$(signer Kish.apk) SOURCE=${2:-} NOTES=$(cat "$here/hermes-app/WHATS-NEW.md") python3 - <<'P'
import hashlib, json, os
def app(f): return {"sha256": hashlib.sha256(open(f, "rb").read()).hexdigest(), "size": os.path.getsize(f)}
e = os.environ
json.dump({"code": int(e["CODE"]), "name": e["NAME"], "tag": "kish-" + e["CODE"], "notes": e["NOTES"], "signer": e["SIGNER"], "source": e["SOURCE"],
           "phone": app("Kish.apk"), "watch": app("Kish-Watch.apk")}, open("version.json", "w"), indent=1)
P
cat version.json
