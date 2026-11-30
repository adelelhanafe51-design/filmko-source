// Filmko cron worker. No secrets in this file. Secrets (set on the Worker, encrypted by Cloudflare):
//   GH_TOKEN (workflow dispatch + read), FIREBASE_SA (service account JSON, read-only use), 

// ---- /resolve?ref=tg://|kd://|mf://... : server-side ref resolution (tokens live only as Worker secrets) ----
async function sha1hex(s) {
  const b = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(s));
  return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
}
function b64url(b) { return btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, ""); }
async function saToken(env) {
  const k = JSON.parse(env.FIREBASE_SA); const now = Math.floor(Date.now() / 1000);
  const head = b64url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = b64url(new TextEncoder().encode(JSON.stringify({ iss: k.client_email, scope: "https://www.googleapis.com/auth/datastore", aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3000 })));
  const pkcs8 = Uint8Array.from(atob(k.private_key.replace(/-----[^-]+-----|\s/g, "")), c => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", pkcs8, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(head + "." + claims));
  const r = await fetch("https://oauth2.googleapis.com/token", { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
    body: "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=" + head + "." + claims + "." + b64url(sig) });
  return { tok: (await r.json()).access_token, pid: k.project_id };
}
// ref must be actually registered in vmirrors before we spend a provider call on it
async function refInUse(env, ref) {
  const cache = await env.STATE.get("refs");
  let set;
  if (cache) { set = new Set(JSON.parse(cache)); } else {
    const { tok, pid } = await saToken(env);
    let all = [], pt = "";
    for (let i = 0; i < 10; i++) {
      const r = await fetch(`https://firestore.googleapis.com/v1/projects/${pid}/databases/(default)/documents/vmirrors?pageSize=300${pt ? "&pageToken=" + pt : ""}`, { headers: { Authorization: "Bearer " + tok } });
      const d = await r.json();
      for (const doc of d.documents || []) for (const f of Object.values(doc.fields || {})) for (const v of (f.arrayValue || {}).values || []) if (v.stringValue) all.push(v.stringValue);
      pt = d.nextPageToken || ""; if (!pt) break;
    }
    set = new Set(all);
    await env.STATE.put("refs", JSON.stringify(all), { expirationTtl: 300 });
  }
  return set.has(ref);
}
async function resolveRef(env, ref) {
  if (ref.startsWith("tg://")) {
    const fid = ref.split("/").pop();
    const j = await (await fetch(`https://api.telegram.org/bot${env.TG_TOKEN}/getFile?file_id=${encodeURIComponent(fid)}`)).json();
    return j.ok ? `https://api.telegram.org/file/bot${env.TG_TOKEN}/${j.result.file_path}` : null;
  }
  if (ref.startsWith("kd://")) {
    const [, drive, fid] = ref.match(/^kd:\/\/(\d+)\/(\d+)$/) || [];
    if (!drive) return null;
    const r = await fetch(`https://api.infomaniak.com/2/drive/${drive}/files/${fid}/download`, { headers: { Authorization: "Bearer " + env.KD_TOKEN }, redirect: "manual" });
    return r.headers.get("location") || null;
  }
  if (ref.startsWith("mf://")) {
    const i1 = env.MF_CRED.indexOf(":"), i2 = env.MF_CRED.indexOf(":", i1 + 1), i3 = env.MF_CRED.indexOf(":", i2 + 1);
    const em = env.MF_CRED.slice(0, i1), aid = env.MF_CRED.slice(i1 + 1, i2), key = env.MF_CRED.slice(i2 + 1, i3), pw = env.MF_CRED.slice(i3 + 1);
    const sig = await sha1hex(em + pw + aid + key);
    const qs = new URLSearchParams({ email: em, password: pw, application_id: aid, signature: sig, token_version: "1", response_format: "json" });
    const j1 = await (await fetch("https://www.mediafire.com/api/1.5/user/get_session_token.php?" + qs)).json();
    const st = j1.response && j1.response.session_token; if (!st) return null;
    const j2 = await (await fetch(`https://www.mediafire.com/api/1.5/file/get_links.php?link_type=direct_download&session_token=${st}&quick_key=${ref.slice(5)}&response_format=json`)).json();
    return j2.response && j2.response.links && j2.response.links[0] && j2.response.links[0].direct_download || null;
  }
  return null;
}

// Crons: "* * * * *" health + failover status, "*/5 * * * *" backup trigger on publish events only.
const HOSTS = ["https://filmko-main.web.app/", "https://filmko-alt.web.app/"];
const REPO = "maser0000000-cell/filmko-videos";

async function up(u) {
  try { const r = await fetch(u, { method: "GET", headers: { Range: "bytes=0-0" } }); return r.status >= 200 && r.status < 400; } catch { return false; }
}

async function health(env) {
  const res = await Promise.all(HOSTS.map(up));
  return { at: Date.now(), main: res[0], alt: res[1] };
}

// publish/video-add event: latest successful publish run on the videos repo is newer than the last backup mark
async function needBackup(env) {
  const h = { Authorization: "Bearer " + env.GH_TOKEN, "User-Agent": "filmko-cron", Accept: "application/vnd.github+json" };
  const r = await fetch(`https://api.github.com/repos/${REPO}/actions/runs?status=success&per_page=5`, { headers: h });
  if (!r.ok) return false;
  const runs = (await r.json()).workflow_runs || [];
  const pub = runs.find(x => /publish|ext/i.test(x.name || ""));
  if (!pub) return false;
  const last = Number(await env.STATE.get("last_pub") || 0);
  const t = Date.parse(pub.updated_at);
  if (t <= last) return false;
  await env.STATE.put("last_pub", String(t));
  return true;
}

async function triggerBackup(env) {
  const h = { Authorization: "Bearer " + env.GH_TOKEN, "User-Agent": "filmko-cron", Accept: "application/vnd.github+json" };
  // dispatches the existing backup workflow; that workflow verifies the new backup restores before deleting the old (keeps one previous)
  await fetch(`https://api.github.com/repos/maser0000000-cell/filmko-backup/actions/workflows/backup.yml/dispatches`, { method: "POST", headers: h, body: JSON.stringify({ ref: "main" }) });
}

export default {
  async scheduled(ev, env) {
    if (ev.cron === "* * * * *") {
      const s = await health(env);
      const prev = await env.STATE.get("health");
      const j = JSON.stringify({ main: s.main, alt: s.alt });
      if (prev !== j) await env.STATE.put("health", JSON.stringify({ ...s })); // write only on change
    } else {
      if (await needBackup(env)) await triggerBackup(env);
    }
  },
  async fetch(req, env) {
    const u = new URL(req.url);
    if (u.pathname === "/status") return new Response((await env.STATE.get("health")) || "{}", { headers: { "content-type": "application/json" } });
    if (u.pathname === "/resolve") {
      const ref = u.searchParams.get("ref") || "";
      try {
        if (!(ref.startsWith("tg://") || ref.startsWith("kd://") || ref.startsWith("mf://"))) return new Response("bad ref", { status: 400 });
        if (!(await refInUse(env, ref))) return new Response("unknown ref", { status: 404 });
        const direct = await resolveRef(env, ref);
        return direct ? Response.redirect(direct, 302) : new Response("resolve failed", { status: 502 });
      } catch { return new Response("resolve error", { status: 502 }); }
    }
    return new Response("ok");
  },
};
