const { run } = require("../cloud-backup/sys_watch.js");
const assert = require("assert");
function fakeDb(name, data, dead) {
  return { project: name, data, async get(p){ if(dead) throw new Error("UNAVAILABLE"); return data[p] ? JSON.parse(JSON.stringify(data[p])) : null; },
    async set(p,o){ if(dead) throw new Error("UNAVAILABLE"); data[p]=o; },
    async tx(p,fn){ if(dead) throw new Error("UNAVAILABLE"); const out=fn(data[p]?JSON.parse(JSON.stringify(data[p])):null); if(!out) return false; data[p]=Object.assign({},data[p],out); return true; } };
}
(async()=>{
  // 1) توكن أساسي واقع + بديل سليم + دومين شغال
  const dp = { "config/app": { domains:[{host:"a.com"},{host:"b.com"}], domainActive:"a.com" },
    "secrets/src_video": { items:[{id:"1",name:"أساسي",key:"ghp_dead",enabled:true},{id:"2",name:"بديل",key:"ghp_ok",enabled:true}] },
    "secrets/src_backup": { items:[{id:"3",name:"ب",key:"ghp_ok",enabled:true},{id:"4",name:"ب2",key:"ghp_ok",enabled:true}] } };
  const P = fakeDb("main", dp), A = fakeDb("alt", { "config/app": {} });
  const io = { primary:P, alt:A, runId:"9", status: async (u,h)=> u.includes("api.github.com") ? (h.Authorization.includes("dead")?401:200) : 200,
    rules:{ check: async()=>({same:true}), publish: async()=>{} }, readJson:()=>({ok:true,at:Date.now()}) };
  let r = await run(io);
  assert.deepStrictEqual(dp["secrets/src_video"].items.map(x=>x.id), ["2","1"]);
  assert(r.status.points.find(p=>p.key==="tok_video").level===2);
  assert(dp["sysguard/status"] && dp["sysguard/status"].points.length>=5);
  assert(JSON.stringify(dp).indexOf("ghp_dead")>=0 && JSON.stringify(dp["sysguard/status"]).indexOf("ghp_")<0, "no token leak in status");
  assert(Object.keys(dp).some(k=>k.startsWith("sysguard_log/")));
  console.log("test1 ok");
  // 2) دومين: مرة واحدة ما يبدّلش، مرتين يبدّل
  io.status = async (u,h)=> u.includes("api.github.com") ? 200 : (u.includes("a.com") ? 0 : 200);
  r = await run(io);
  assert.strictEqual(dp["config/app"].domainActive, "a.com");
  r = await run(io);
  assert.strictEqual(dp["config/app"].domainActive, "b.com");
  assert(dp["config/app"].domains.find(d=>d.host==="a.com").ok===false);
  console.log("test2 ok");
  // 3) الأساسية واقعة: يكتب على البديلة، ما يرميش
  const A2 = fakeDb("alt", { "config/app": {domains:[],domainActive:""}, "secrets/src_video":{items:[]}, "secrets/src_backup":{items:[]} });
  const io3 = { primary: fakeDb("main", {}, true), alt: A2, runId:"1", status: async()=>200, rules:null, readJson:()=>null };
  r = await run(io3);
  assert.strictEqual(r.status.points[0].key, "fb"); assert(r.status.points[0].level>=1);
  assert(A2.data["sysguard/status"]); console.log("test3 ok");
  // 4) الاتنين واقعين: ما يكتبش وما يرميش
  r = await run({ primary: fakeDb("m",{},true), alt: fakeDb("a",{},true), status: async()=>200, runId:"2" });
  assert.strictEqual(r.wrote, 0); console.log("test4 ok");
  // 5) قواعد مختلفة تتصلح
  let pub=0, same=false;
  const dp5={ "config/app":{}, "secrets/src_video":{items:[]}, "secrets/src_backup":{items:[]} };
  await run({ primary: fakeDb("m",dp5), alt:null, status: async()=>200, runId:"3", rules:{ check: async()=>({same}), publish: async()=>{pub++; same=true;} }, readJson:()=>null });
  assert.strictEqual(pub,1); console.log("test5 ok");
})().catch(e=>{console.error("FAIL",e);process.exit(1)});
