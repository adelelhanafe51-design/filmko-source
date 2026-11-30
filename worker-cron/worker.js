// Filmko cron worker. No secrets in this file. Secrets (set on the Worker, encrypted by Cloudflare):
//   GH_TOKEN (workflow dispatch + read), FIREBASE_SA (service account JSON, read-only use), 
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
    return new Response("ok");
  },
};
