// Deployed as Cloudflare Worker "filmko-mailbox". Bindings: KV (namespace filmko-mailbox-kv), secret AK (HMAC key, never in the repo).
const E=new TextEncoder();
async function mac(k,s){const key=await crypto.subtle.importKey('raw',E.encode(k),{name:'HMAC',hash:'SHA-256'},false,['sign']);const g=await crypto.subtle.sign('HMAC',key,E.encode(s));return [...new Uint8Array(g)].map(b=>b.toString(16).padStart(2,'0')).join('')}
function eq(a,b){if(a.length!==b.length)return false;let r=0;for(let i=0;i<a.length;i++)r|=a.charCodeAt(i)^b.charCodeAt(i);return r===0}
const H={'content-type':'application/json','access-control-allow-origin':'*','access-control-allow-headers':'x-t,x-s,content-type'};
const j=(o,c)=>new Response(JSON.stringify(o),{status:c||200,headers:H});
export default{async fetch(req,env){
if(req.method==='OPTIONS')return new Response(null,{headers:H});
const u=new URL(req.url);
const body=req.method==='POST'?await req.text():'';
const t=req.headers.get('x-t')||'',s=req.headers.get('x-s')||'';
if(!env.AK||Math.abs(Date.now()-Number(t))>600000)return j({e:'t'},401);
const m=await mac(env.AK,req.method+'\n'+u.pathname+u.search+'\n'+t+'\n'+body);
if(!eq(m,s))return j({e:'a'},401);
if(u.pathname==='/put'&&req.method==='POST'&&body.length<9000){const f=u.searchParams.get('f')==='a'?'a':'u';const id=Date.now().toString().padStart(14,'0')+Math.random().toString(36).slice(2,8);await env.KV.put('m:'+id,JSON.stringify({f,ct:body}),{expirationTtl:1209600});return j({id})}
if(u.pathname==='/list'){const l=await env.KV.list({prefix:'m:'});const o=[];for(const k of l.keys){const v=await env.KV.get(k.name);if(v)o.push(Object.assign({id:k.name.slice(2)},JSON.parse(v)))}return j(o)}
return j({e:'n'},404)}};
