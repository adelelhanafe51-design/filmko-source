#!/usr/bin/env python3
"""seal.py seal|unseal|check <titleId...>  (--episodes)  دمج/فك الختم لوثيقة titles. بيحفظ نسخة من الوثيقة قبل أي تغيير في /tmp/seal/backup/.
المفتاح من ملف SEAL_KEY_FILE (افتراضي /tmp/ks/seal.key). الصيغة: 1.<kid>.<b64url(iv12+ct+tag)>، AAD = معرّف الوثيقة."""
import sys,os,json,base64,time
sys.path.insert(0,'/tmp')
from tok import token,get
import urllib.request
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
SEALED=["name","poster","year","rating","story","cast","country","language","genre","quality","seasons","main","thumb"]
SEALED_PREFIX=("play","dl")
PLAIN_KEEP={"type","section","createdAt","published","qrOff","dlOff","qn","season","number","_c"}
P="projects/filmko-main/databases/(default)/documents"
BASE="https://firestore.googleapis.com/v1/"
def key(): return base64.b64decode(open(os.environ.get("SEAL_KEY_FILE","/tmp/ks/seal.key")).read().strip())
def dec(v):
    if "stringValue" in v: return v["stringValue"]
    if "integerValue" in v: return int(v["integerValue"])
    if "doubleValue" in v: return v["doubleValue"]
    if "booleanValue" in v: return v["booleanValue"]
    if "nullValue" in v: return None
    if "arrayValue" in v: return [dec(x) for x in v["arrayValue"].get("values",[])]
    if "mapValue" in v: return {k:dec(x) for k,x in v["mapValue"].get("fields",{}).items()}
    return None
def enc(x):
    if x is None: return {"nullValue":None}
    if isinstance(x,bool): return {"booleanValue":x}
    if isinstance(x,int): return {"integerValue":str(x)}
    if isinstance(x,float): return {"doubleValue":x}
    if isinstance(x,list): return {"arrayValue":{"values":[enc(i) for i in x]}}
    if isinstance(x,dict): return {"mapValue":{"fields":{k:enc(v) for k,v in x.items()}}}
    return {"stringValue":str(x)}
def sealable(k): return k in SEALED or (k.startswith(SEALED_PREFIX) and k not in PLAIN_KEEP)
def seal_map(did,m):
    inner={k:v for k,v in m.items() if sealable(k)}
    iv=os.urandom(12)
    ct=AESGCM(key()).encrypt(iv,json.dumps(inner,ensure_ascii=False).encode(),did.encode())
    c="1.1."+base64.urlsafe_b64encode(iv+ct).decode().rstrip("=")
    return {k:v for k,v in m.items() if not sealable(k)}|{"_c":c}
def unseal_map(did,m):
    c=m.get("_c")
    if not c: return m
    _,kid,b=c.split(".",2); raw=base64.urlsafe_b64decode(b+"="*(-len(b)%4))
    inner=json.loads(AESGCM(key()).decrypt(raw[:12],raw[12:],did.encode()))
    return {k:v for k,v in m.items() if k!="_c"}|inner
def put(path,m,t):
    body=json.dumps({"fields":{k:enc(v) for k,v in m.items()}}).encode()
    r=urllib.request.Request(BASE+path,body,method="PATCH",headers={"Authorization":"Bearer "+t,"Content-Type":"application/json"})
    return urllib.request.urlopen(r).status
if __name__=="__main__":
    mode=sys.argv[1]; ids=[a for a in sys.argv[2:] if not a.startswith("--")]
    t,_=token("/downloads/filmko-main service account key.json"); os.makedirs("/tmp/seal/backup",exist_ok=True)
    for did in ids:
        path=f"{P}/titles/{did}"; d=get(BASE+path,t); m={k:dec(v) for k,v in d.get("fields",{}).items()}
        json.dump(m,open(f"/tmp/seal/backup/{did}-{int(time.time())}.json","w"),ensure_ascii=False)
        new=seal_map(did,m) if mode=="seal" else unseal_map(did,m)
        if mode=="check": print(did,"sealed" if "_c" in m else "plain",sorted(m)); continue
        assert unseal_map(did,new)==(unseal_map(did,m)) , "roundtrip mismatch"
        print(did,mode,put(path,new,t) if "--dry" not in sys.argv else "dry")
