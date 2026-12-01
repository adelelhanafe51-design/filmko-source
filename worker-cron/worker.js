// Filmko cron worker. No secrets in this file. Secrets (set on the Worker, encrypted by Cloudflare):
//   GH_TOKEN (workflow dispatch + read), FIREBASE_SA (service account JSON, read-only use), 

// ---- /resolve?ref=tg://|kd://|mf://... : server-side ref resolution (tokens live only as Worker secrets) ----
async function sha1hex(s) {
  const b = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(s));
  return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
}
function b64url(b) { return btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, ""); }
function b64urlDec(s) { s = s.replace(/-/g, "+").replace(/_/g, "/"); while (s.length % 4) s += "="; return Uint8Array.from(atob(s), c => c.charCodeAt(0)); }
// caller must prove they are a signed-in app user (anonymous Firebase Auth); verified with Google's public certs, no service account needed
async function validUser(env, t) {
  try {
    const [h, p, sig] = (t || "").split(".");
    if (!h || !p || !sig) return false;
    const head = JSON.parse(new TextDecoder().decode(b64urlDec(h)));
    let jwks = JSON.parse((await env.STATE.get("gjwks")) || "null");
    if (!jwks) {
      const r = await fetch("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com");
      jwks = (await r.json()).keys || [];
      await env.STATE.put("gjwks", JSON.stringify(jwks), { expirationTtl: 3000 });
    }
    let jwk = jwks.find(k => k.kid === head.kid);
    if (!jwk) { // key rotated: drop cache and refetch once
      const r = await fetch("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com");
      jwks = (await r.json()).keys || [];
      await env.STATE.put("gjwks", JSON.stringify(jwks), { expirationTtl: 3000 });
      jwk = jwks.find(k => k.kid === head.kid); if (!jwk) return false;
    }
    const key = await crypto.subtle.importKey("jwk", { kty: jwk.kty, n: jwk.n, e: jwk.e, alg: "RS256", ext: true }, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    const ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, b64urlDec(sig), new TextEncoder().encode(h + "." + p));
    if (!ok) return false;
    const claims = JSON.parse(new TextDecoder().decode(b64urlDec(p)));
    const now = Math.floor(Date.now() / 1000);
    return claims.aud === "filmko-main" && claims.iss === "https://securetoken.google.com/filmko-main" && claims.exp > now;
  } catch { return false; }
}
async function resolveRef(env, ref) {
  if (ref.startsWith("tg://")) {
    // ref: tg://<chat>/<n>:<fid1>,<fid2>,...  (n = number of parts). Old single-file refs still work.
    const seg = (ref.split("/").pop() || "");
    const m = seg.match(/^(\d+):(.+)$/);
    const fids = (m ? m[2] : seg).split(",").map((x) => x.trim()).filter(Boolean);
    if (!fids.length) return null;
    const urls = [], sizes = [];
    for (const fid of fids) {
      const j = await (await fetch(`https://api.telegram.org/bot${env.TG_TOKEN}/getFile?file_id=${encodeURIComponent(fid)}`)).json();
      if (!j.ok || !j.result || !j.result.file_path) return null;   // any failed part = not a valid copy
      urls.push(`https://api.telegram.org/file/bot${env.TG_TOKEN}/${j.result.file_path}`);
      sizes.push(j.result.file_size || 0);
    }
    if (urls.length === 1) return urls[0];
    return { parts: urls, sizes, n: urls.length };
  }
  if (ref.startsWith("kd://")) {
    const [, drive, fid] = ref.match(/^kd:\/\/(\d+)\/(\d+)$/) || [];
    if (!drive) return null;
    const r = await fetch(`https://api.infomaniak.com/2/drive/${drive}/files/${fid}/download`, { headers: { Authorization: "Bearer " + env.KD_TOKEN }, redirect: "manual" });
    return r.headers.get("location") || null;
  }
  if (ref.startsWith("mf://")) {
    const em = env.MF_EMAIL, aid = env.MF_APPID, key = env.MF_KEY, pw = env.MF_PW;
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
        if (!(await validUser(env, u.searchParams.get("t")))) return new Response("unauthorized", { status: 401 });
        const direct = await resolveRef(env, ref);
        if (!direct) return new Response("resolve failed", { status: 502 });
        if (typeof direct === "object") return new Response(JSON.stringify(direct), { status: 200, headers: { "content-type": "application/json", "cache-control": "no-store" } });
        return Response.redirect(direct, 302);
      } catch { return new Response("resolve error", { status: 502 }); }
    }
    return new Response("ok");
  },
};
