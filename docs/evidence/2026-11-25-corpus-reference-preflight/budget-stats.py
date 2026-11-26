import json,glob,sys,collections
root=sys.argv[1]
rows=[]; req=collections.defaultdict(list)
for f in sorted(glob.glob(root+"/attempts/*/r*/*.json")):
    if f.endswith(".started.json"): continue
    d=json.load(open(f)); r=d["record"]; e=d["entry"]
    m=e["model"]; u=r["usage"]
    rows.append((m,r["taskId"],r["category"],e["cell"]["tools"]+"/"+e["cell"]["grammar"],r["terminal"],r["status"],u["turns"],u["toolCalls"],u["elapsedMillis"]))
    ev=f[:-5]+".events.jsonl"
    t0=None
    for line in open(ev):
        x=json.loads(line)
        if x["type"]=="RunStarted": base=x["elapsedMillis"]
        if x["type"]=="TurnStarted": t0=x["elapsedMillis"]
        if x["type"]=="AssistantMessage" and t0 is not None: req[m].append(x["elapsedMillis"]-t0); t0=None
for m in ("candidate","reference"):
    R=[r for r in rows if r[0]==m]
    print(m,"n",len(R),"terminals",collections.Counter(r[4] for r in R))
    print("  max turns",max(r[6] for r in R),"max toolCalls",max(r[7] for r in R),"max elapsed",max(r[8] for r in R))
    print("  turns dist",sorted(collections.Counter(r[6] for r in R).items()),"tool dist",sorted(collections.Counter(r[7] for r in R).items()))
    q=sorted(req[m]); import math
    p=lambda pc: q[max(0,math.ceil(pc*len(q))-1)]
    print("  model request ms: n",len(q),"p50",p(.5),"p90",p(.9),"max",q[-1])
    el=sorted(r[8] for r in R); print("  elapsed p90 (nearest rank)", el[max(0,math.ceil(.9*len(el))-1)])
for r in rows:
    if r[4]!="completed" and r[4]!="awaiting_input": print(r)
