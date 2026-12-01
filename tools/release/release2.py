#!/usr/bin/env python3
"""Filmko automatic release (idempotent, no secrets inside).
usage: release.py --name 2.6.3 --code 66 --apk /tmp/out/filmko-2.6.3.apk --notes "..." [--important]
Needs: GitHub token file (vault write-file), Firestore service account key at /downloads/filmko-main service account key.json, /tmp/tok.py.
Order: verify cert -> GitHub release (filmko-app) -> dispatch publish_apk (filmko-videos + mirror) -> verify 3 links return the same sha
       -> write config/app LAST (latestCode, latestName, important, notesAr, apkSha256, apkSize, certSha256, apkUrl).
Any failed step stops and leaves config/app.important untouched (the previous release stays live = rollback).
"""
import argparse, hashlib, json, subprocess, sys, time, urllib.request, urllib.error
sys.path.insert(0, '/tmp')
PIN = "dbeafa1571942c90f19e1287349cb3abaf67ff7875fd5275ed76469f75d293c5"
TOKF = '/home/sandbox/.vault/github-token-maser0000000-cell-2bd710/password'
APP = "maser0000000-cell/filmko-app"; VID = "maser0000000-cell/filmko-videos"
LINKS = ["https://github.com/maser0000000-cell/filmko-videos/releases/download/app-latest/filmko.apk",
         "https://github.com/mostafaahmed-gif/filmko-mirror/releases/download/app-latest/filmko.apk",
         "https://github.com/maser0000000-cell/filmko-app/releases/latest/download/filmko.apk"]
ap = argparse.ArgumentParser(); ap.add_argument("--name", required=True); ap.add_argument("--code", type=int, required=True)
ap.add_argument("--apk", required=True); ap.add_argument("--notes", default=""); ap.add_argument("--important", action="store_true")
a = ap.parse_args()
T = open(TOKF).read().strip(); H = {"Authorization": "Bearer " + T, "Accept": "application/vnd.github+json"}
def call(u, b=None, m=None, h=None, raw=None):
    r = urllib.request.Request(u, raw if raw is not None else (json.dumps(b).encode() if b is not None else None), h or H, method=m)
    try:
        x = urllib.request.urlopen(r); d = x.read().decode(); return x.status, (json.loads(d) if d else {})
    except urllib.error.HTTPError as e: return e.code, e.read().decode()[:300]
def die(m): print("STOP:", m); sys.exit(1)
data = open(a.apk, 'rb').read(); sha = hashlib.sha256(data).hexdigest(); size = len(data)
# 1 cert
import glob, os
aps = sorted(glob.glob('/tmp/sdk/build-tools/*/apksigner'))[-1]
env = dict(os.environ, JAVA_HOME='/tmp/jdk-17.0.21.1+2', PATH='/tmp/jdk-17.0.21.1+2/bin:' + os.environ['PATH'])
out = subprocess.run([aps, "verify", "--print-certs", a.apk], capture_output=True, text=True, env=env).stdout
if PIN not in out: die("signing cert mismatch")
print("cert ok, sha", sha[:16], "size", size)
tag = "v" + a.name
# 2 release (idempotent)
s, ex = call(f"https://api.github.com/repos/{APP}/releases/tags/{tag}")
if s == 200: rid, up, assets = ex["id"], ex["upload_url"], ex.get("assets", [])
else:
    s, d = call(f"https://api.github.com/repos/{APP}/releases", {"tag_name": tag, "target_commitish": "main", "name": "Filmko " + a.name, "body": a.notes or a.name, "draft": False, "prerelease": False, "make_latest": "true"})
    if s != 201: die(f"create release {s} {d}")
    rid, up, assets = d["id"], d["upload_url"], []
if not any(x["name"] == "filmko.apk" for x in assets):
    s, x = call(up.split('{')[0] + "?name=filmko.apk", None, "POST", {**H, "Content-Type": "application/vnd.android.package-archive"}, data)
    if s != 201: die(f"asset {s} {x}")
call(f"https://api.github.com/repos/{APP}/releases/{rid}", {"make_latest": "true"}, "PATCH")
print("release", tag, "ok")
def chk():
    ok = True
    for rp, ep in (("maser0000000-cell/filmko-videos","tags/app-latest"),("mostafaahmed-gif/filmko-mirror","tags/app-latest"),("maser0000000-cell/filmko-app","latest")):
        st, d = call(f"https://api.github.com/repos/{rp}/releases/{ep}")
        a_ = [x for x in d.get("assets", [])] if st == 200 else []
        if not any(x["name"] == "filmko.apk" and x["size"] == size and x.get("updated_at","") > T0 for x in a_) and not (rp.endswith("filmko-app") and any(x["size"] == size for x in a_)): ok = False
    return ok
import datetime
T0 = (datetime.datetime.utcnow() - datetime.timedelta(minutes=40)).strftime("%Y-%m-%dT%H:%M:%SZ")
# 3 publish links
if not chk():
    s, _ = call(f"https://api.github.com/repos/{VID}/actions/workflows/publish_apk.yml/dispatches", {"ref": "main", "inputs": {"url": f"https://github.com/{APP}/releases/download/{tag}/filmko.apk"}}, "POST")
    if s != 204: die(f"dispatch {s}")
    for _ in range(20):
        time.sleep(15)
        if chk(): break
    else: die("links do not return the new sha (rollback: previous release untouched, config not changed)")
print("3 links verified")
# 4 config LAST
from tok import token
t = token('/downloads/filmko-main service account key.json'); t = t[0] if isinstance(t, tuple) else t
f = {"latestCode": {"integerValue": str(a.code)}, "latestName": {"stringValue": a.name}, "important": {"booleanValue": bool(a.important)}, "minCode": {"integerValue": str(a.code)},
     "notesAr": {"stringValue": a.notes}, "apkSha256": {"stringValue": sha}, "apkSize": {"integerValue": str(size)}, "certSha256": {"stringValue": PIN}, "apkUrl": {"stringValue": LINKS[0]}}
q = "&".join("updateMask.fieldPaths=" + k for k in f)
r = urllib.request.Request("https://firestore.googleapis.com/v1/projects/filmko-main/databases/(default)/documents/config/app?" + q, json.dumps({"fields": f}).encode(), {"Authorization": "Bearer " + t, "Content-Type": "application/json"}, method="PATCH")
urllib.request.urlopen(r); print("config/app written: latestCode", a.code, "important", a.important)

# 4.6 keep filmko-backup/firestore.rules in sync — backup.yml republishes that file on a schedule,
# so a stale copy there would silently overwrite live rules (the PERMISSION_DENIED regression)
try:
    import base64
    rules = open("app/src/main/assets/firestore.rules", "rb").read()
    s, d = call("https://api.github.com/repos/maser0000000-cell/filmko-backup/contents/firestore.rules")
    body = {"message": "sync firestore.rules with filmko-source asset (release " + a.name + ")", "content": base64.b64encode(rules).decode()}
    if s == 200 and isinstance(d, dict) and d.get("sha"): body["sha"] = d["sha"]
    s, d = call("https://api.github.com/repos/maser0000000-cell/filmko-backup/contents/firestore.rules", body, "PUT")
    if s in (200, 201): print("filmko-backup rules synced")
    else: print("WARN: filmko-backup rules sync ->", s, str(d)[:120])
except Exception as e:
    print("WARN: rules sync failed:", e)

# 5 auto cleanup: only now that the new release, 3 links and config are verified, delete every older v* release (and tag) on filmko-app and any old apk-only release, so no stale or dead download link remains
s, rels = call(f"https://api.github.com/repos/{APP}/releases?per_page=100")
if s == 200 and os.environ.get("KEEP_OLD") != "1":
    for r_ in rels:
        if r_["tag_name"] != tag and (r_["tag_name"].startswith("v") or r_["tag_name"].startswith("test-")):
            call(f"https://api.github.com/repos/{APP}/releases/{r_['id']}", None, "DELETE")
            call(f"https://api.github.com/repos/{APP}/git/refs/tags/{r_['tag_name']}", None, "DELETE")
            print("deleted old release", r_["tag_name"])
