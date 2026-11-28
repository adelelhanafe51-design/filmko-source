// خدمة الدومينات المجانية: Cloudflare Worker (الخطة المجانية تكفي)
// كل دومين = سجل CNAME فرعي على دومينك. الشهادة مجانية من وجهة الاستضافة (GitHub Pages = Let's Encrypt).
// ENV: DOMAINS (KV)، BASE_DOMAIN، CF_API_TOKEN، CF_ZONE_ID، MAX_PER_TARGET، RESERVED

const J = (o, s = 200) => new Response(JSON.stringify(o), {
  status: s,
  headers: { "content-type": "application/json; charset=utf-8", "access-control-allow-origin": "*",
             "access-control-allow-headers": "content-type", "cache-control": "no-store" }
});

const NAME_RE = /^[a-z0-9](?:[a-z0-9-]{1,38}[a-z0-9])$/;
// الوجهات المسموحة: استضافات مجانية معروفة فقط (يمنع استخدام الخدمة لتوجيه DNS لأي عنوان)
const TARGET_RE = /^[a-z0-9-]+\.(github\.io|pages\.dev|netlify\.app|vercel\.app|workers\.dev|gitlab\.io)$/;

async function sha(s) {
  const b = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
}
function rand() { return [...crypto.getRandomValues(new Uint8Array(18))].map(x => x.toString(16).padStart(2, "0")).join(""); }

async function cf(env, method, path, body) {
  const r = await fetch(`https://api.cloudflare.com/client/v4/zones/${env.CF_ZONE_ID}${path}`, {
    method, headers: { authorization: `Bearer ${env.CF_API_TOKEN}`, "content-type": "application/json" },
    body: body ? JSON.stringify(body) : undefined
  });
  return r.json();
}

function reason(env, name) {
  if (!NAME_RE.test(name)) return "الاسم من 3 إلى 40 حرف: إنجليزي وأرقام و - (من غير - في الأول أو الآخر)";
  if (name.includes("--")) return "ممنوع شرطتين ورا بعض";
  const res = (env.RESERVED || "").split(",").map(s => s.trim());
  if (res.includes(name)) return "الاسم ده محجوز للنظام";
  return "";
}

async function limited(env, ip) {
  // 5 حجوزات لكل IP كل 24 ساعة
  const k = "rl:" + (await sha(ip)).slice(0, 24);
  const n = parseInt((await env.DOMAINS.get(k)) || "0", 10);
  if (n >= 5) return true;
  await env.DOMAINS.put(k, String(n + 1), { expirationTtl: 86400 });
  return false;
}

export default {
  async fetch(req, env) {
    const u = new URL(req.url);
    if (req.method === "OPTIONS") return J({});
    const base = env.BASE_DOMAIN;
    try {
      if (u.pathname === "/api/check") {
        const name = (u.searchParams.get("name") || "").toLowerCase();
        const bad = reason(env, name);
        if (bad) return J({ available: false, reason: bad });
        const taken = await env.DOMAINS.get("d:" + name);
        return taken ? J({ available: false, reason: "الاسم مأخوذ" }) : J({ available: true, host: `${name}.${base}` });
      }

      if (u.pathname === "/api/claim" && req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        const name = String(b.name || "").toLowerCase();
        const target = String(b.target || "").toLowerCase().replace(/^https?:\/\//, "").replace(/\/.*$/, "");
        const bad = reason(env, name);
        if (bad) return J({ ok: false, error: bad }, 400);
        if (!TARGET_RE.test(target)) return J({ ok: false, error: "الوجهة لازم تكون استضافة مجانية مدعومة (github.io / pages.dev / netlify.app / vercel.app / gitlab.io)" }, 400);
        if (await env.DOMAINS.get("d:" + name)) return J({ ok: false, error: "الاسم مأخوذ" }, 409);
        const ip = req.headers.get("cf-connecting-ip") || "0";
        if (await limited(env, ip)) return J({ ok: false, error: "وصلت للحد اليومي، جرّب بكرة" }, 429);

        const tk = "t:" + target;
        const cnt = parseInt((await env.DOMAINS.get(tk)) || "0", 10);
        if (cnt >= parseInt(env.MAX_PER_TARGET || "3", 10)) return J({ ok: false, error: "وصلت للحد الأقصى من الدومينات لهذا الحساب" }, 429);

        // DNS-only (غير مُوكَّل) عشان GitHub Pages يصدر الشهادة بنفسه
        const r = await cf(env, "POST", "/dns_records", { type: "CNAME", name: `${name}.${base}`, content: target, ttl: 120, proxied: false, comment: "filmko-free" });
        if (!r.success) return J({ ok: false, error: "تعذر إنشاء السجل: " + (r.errors?.[0]?.message || "خطأ") }, 502);

        const key = rand();
        await env.DOMAINS.put("d:" + name, JSON.stringify({ target, rid: r.result.id, kh: await sha(key), at: Date.now() }));
        await env.DOMAINS.put(tk, String(cnt + 1));
        return J({ ok: true, host: `${name}.${base}`, target, manageKey: key });
      }

      if (u.pathname === "/api/release" && req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        const name = String(b.name || "").toLowerCase();
        const rec = JSON.parse((await env.DOMAINS.get("d:" + name)) || "null");
        if (!rec || (await sha(String(b.manageKey || ""))) !== rec.kh) return J({ ok: false, error: "الاسم أو المفتاح غلط" }, 403);
        await cf(env, "DELETE", `/dns_records/${rec.rid}`);
        await env.DOMAINS.delete("d:" + name);
        const tk = "t:" + rec.target;
        const n = Math.max(0, parseInt((await env.DOMAINS.get(tk)) || "1", 10) - 1);
        await env.DOMAINS.put(tk, String(n));
        return J({ ok: true });
      }

      if (u.pathname === "/api/status") {
        const name = (u.searchParams.get("name") || "").toLowerCase();
        const rec = JSON.parse((await env.DOMAINS.get("d:" + name)) || "null");
        if (!rec) return J({ exists: false });
        let https = false;
        try { const r = await fetch(`https://${name}.${base}/`, { method: "HEAD", redirect: "manual" }); https = r.status > 0 && r.status < 500; } catch (e) {}
        return J({ exists: true, host: `${name}.${base}`, target: rec.target, https });
      }

      return J({ name: "filmko-free-domains", ok: true });
    } catch (e) {
      return J({ ok: false, error: "خطأ داخلي" }, 500);
    }
  }
};
