#!/usr/bin/env python3
"""audit.py <evidence/role dir>: fail-closed audit of a blind role's actual injected context. Exit 0 = CLEAN."""
import json, os, re, sys
d = sys.argv[1].rstrip("/"); role = os.path.basename(d); problems = []
R = "/private/tmp/dinner-corpus-blind"
FORBID = re.compile(r"pizco|pizca|sourcecode|wiyarmir|search_recipes|SearchContract|matchesWithoutQuery|queryMatchedNothing|eval-1|eval-2|campaign|\bA0\b|A\+B|M4\.\d|claude-personal|claude-501|\.codex|cmux|development batch|search contract|experiment arm|Recent commits:|Current branch:|gitStatus|Is a git repository: true", re.I)
prompt = open(os.path.join(d, "prompt.txt")).read()

_PERMITTED = None
def permitted_texts():
    """Contents of the files this role may read: its recorded read-only and read-write inputs (evidence/<role>/ro.txt, rw.txt)."""
    global _PERMITTED
    if _PERMITTED is None:
        roots = []
        for fn in ("ro.txt", "rw.txt"):
            fp = os.path.join(d, fn)
            if os.path.exists(fp):
                for line in open(fp).read().strip().split(":"):
                    if line.strip(): roots.append(line.strip())
        _PERMITTED = []
        for root in roots:
            for dp, _, fs in os.walk(root):
                for fn in fs:
                    try: _PERMITTED.append(open(os.path.join(dp, fn), encoding="utf-8").read())
                    except Exception: pass
    return _PERMITTED
_LINES = None
def permitted_lines():
    global _LINES
    if _LINES is None: _LINES = {l.strip() for t in permitted_texts() for l in t.split("\n")}
    return _LINES
def bad(msg): problems.append(msg)
def scan(label, text):
    for m in sorted(set(x.group(0) for x in FORBID.finditer(text))): bad(f"{label}: '{m}'")
def keys_ok(label, obj, required, optional):
    if not isinstance(obj, dict): bad(f"{label}: not an object"); return False
    ks = set(obj); missing = set(required) - ks; extra = ks - set(required) - set(optional)
    if missing or extra: bad(f"{label}: keys missing {sorted(missing)} extra {sorted(extra)}"); return False
    return True

TOOLU = re.compile(r"^toolu_[A-Za-z0-9]{10,60}$")
def cache_ok(label, v):
    if not (isinstance(v, dict) and v.get("type") == "ephemeral" and set(v) <= {"type", "ttl"} and v.get("ttl", "5m") in ("5m", "1h")): bad(f"{label}: unsupported cache_control {v!r}"); return False
    return True
def opt_cache(label, b):
    return cache_ok(f"{label}.cache_control", b["cache_control"]) if "cache_control" in b else True
def is_str(label, v, pat=None):
    if not isinstance(v, str) or (pat and not pat.match(v)): bad(f"{label}: invalid value {v!r}"); return False
    return True
def top_values(f, j):
    ok = True
    if j["model"] != "claude-opus-5-5": bad(f"{f} model {j['model']!r}"); ok = False
    if not (isinstance(j["max_tokens"], int) and not isinstance(j["max_tokens"], bool) and j["max_tokens"] > 0): bad(f"{f} max_tokens {j['max_tokens']!r}"); ok = False
    if "stream" in j and j["stream"] is not True: bad(f"{f} stream"); ok = False
    if "metadata" in j and not (isinstance(j["metadata"], dict) and set(j["metadata"]) == {"user_id"} and isinstance(j["metadata"]["user_id"], str)): bad(f"{f} metadata shape"); ok = False
    if not effort_ok(j.get("output_config")): bad(f"{f} output_config missing or not the pinned effort: {j.get('output_config')!r}"); ok = False
    if "thinking" in j and j["thinking"] not in ({"type": "adaptive", "display": "updates"}, {"type": "adaptive"}): bad(f"{f} thinking {j['thinking']!r}"); ok = False
    if "context_management" in j and j["context_management"] != {"edits": [{"type": "clear_thinking_20251015", "keep": "all"}]}: bad(f"{f} context_management {j['context_management']!r}"); ok = False
    canon = json.load(open(os.path.join(R, "ctl2", "tools.canonical.json")))
    if j.get("tools") != canon: bad(f"{f} tools differ from the canonical audited tool set"); ok = False
    return ok
PINNED_EFFORT = (open(os.path.join(d, "effort.txt")).read().strip() if os.path.exists(os.path.join(d, "effort.txt")) else "medium")
def effort_ok(v):
    return isinstance(v, dict) and set(v) == {"effort"} and v["effort"] == PINNED_EFFORT
def text_block(label, b, allow=("cache_control",)):
    if not keys_ok(label, b, {"type", "text"}, allow): return None
    if b["type"] != "text" or not isinstance(b["text"], str): bad(f"{label}: not a text block"); return None
    if not opt_cache(label, b): return None
    return b["text"]
# init event
init = None
for line in open(os.path.join(d, "stream.jsonl")):
    try: e = json.loads(line)
    except Exception: continue
    if e.get("type") == "system" and e.get("subtype") == "init": init = e; break
if not init: bad("no init event")
else:
    if init.get("cwd") != f"{R}/roles/{role}": bad(f"cwd {init.get('cwd')}")
    if init.get("mcp_servers"): bad(f"mcp {init['mcp_servers']}")
    if any(p.get("path") != "builtin" for p in init.get("plugins", [])): bad("non-builtin plugin")
    mem = (init.get("memory_paths") or {}).get("auto", "")
    if not mem.startswith(f"{R}/rt/{role}/config/"): bad(f"memory {mem}")
    elif os.path.isdir(mem) and os.listdir(mem): bad("memory not empty")
TOP_REQ = {"model", "messages", "system", "max_tokens"}
TOP_OPT = {"context_management", "metadata", "output_config", "stream", "thinking", "tools"}
api = os.path.join(d, "api"); files = sorted(f for f in os.listdir(api) if f.endswith(".json")) if os.path.isdir(api) else []
valid = 0; first = True
for f in files:
    head, _, body = open(os.path.join(api, f)).read().partition("\n")
    try: meta = json.loads(head)
    except Exception: bad(f"{f}: bad capture header"); continue
    if not str(meta.get("path", "")).startswith("/v1/messages"): scan(f"{f} non-messages body", body); continue
    if str(meta.get("path", "")).startswith("/v1/messages/count_tokens"):
        # A token count of text the role itself read: exactly {model, messages:[one user string], tools: []}.
        try: cj = json.loads(body)
        except Exception: bad(f"{f}: unparseable count_tokens body"); continue
        if not (isinstance(cj, dict) and set(cj) == {"model", "messages", "tools"} and cj["model"] == "claude-opus-5-5" and cj["tools"] == []
                and isinstance(cj["messages"], list) and len(cj["messages"]) == 1 and isinstance(cj["messages"][0], dict)
                and set(cj["messages"][0]) == {"role", "content"} and cj["messages"][0]["role"] == "user" and isinstance(cj["messages"][0]["content"], str)):
            bad(f"{f}: count_tokens body of unsupported shape"); continue
        text = cj["messages"][0]["content"]
        for mm in FORBID.finditer(text):
            lo = text.rfind("\n", 0, mm.start()) + 1; hi = text.find("\n", mm.end()); hi = len(text) if hi < 0 else hi
            line = text[lo:hi].strip()
            if line not in permitted_lines(): bad(f"{f} count_tokens: '{mm.group(0)}' in a line that is not a line of any permitted input file: {line[:120]!r}")
        continue
    try: j = json.loads(body)
    except Exception: bad(f"{f}: unparseable messages body"); continue
    n0 = len(problems)
    if not keys_ok(f"{f} top", j, TOP_REQ, TOP_OPT): continue
    top_values(f, j)
    # system prompt: str or list of text blocks
    sysv = j["system"]
    if isinstance(sysv, str) and sysv.strip(): scan(f"{f} system", sysv)
    elif isinstance(sysv, list) and sysv:
        for k, b in enumerate(sysv):
            t = text_block(f"{f} system[{k}]", b, ("cache_control",))
            if t is not None: scan(f"{f} system[{k}]", t)
    else: bad(f"{f}: system prompt missing or of unsupported shape")
    for k in set(j) - {"messages", "system"}: scan(f"{f} {k}", json.dumps(j[k]))
    msgs = j["messages"]
    if not isinstance(msgs, list) or not msgs: bad(f"{f}: no messages"); continue
    for i, m in enumerate(msgs):
        L = f"{f} msg{i}"
        if not keys_ok(L, m, {"role", "content"}, {"output_config"}): continue
        r, c = m["role"], m["content"]
        if "output_config" in m and not effort_ok(m["output_config"]): bad(f"{L} output_config {m['output_config']!r}")
        if r not in ("user", "assistant", "system"): bad(f"{L}: unsupported role {r!r}"); continue
        if isinstance(c, str):
            if not c.strip(): bad(f"{L}: empty content"); continue
            if r != "assistant": scan(f"{L}({r})", c)
            continue
        if not isinstance(c, list) or not c: bad(f"{L}: missing or empty content"); continue
        for k, b in enumerate(c):
            B = f"{L}({r}) block{k}"
            ty = b.get("type") if isinstance(b, dict) else None
            if r == "system":
                t = text_block(B, b, ("cache_control",))
                if t is not None: scan(B, t)
            elif r == "user":
                if ty == "text":
                    t = text_block(B, b, ("cache_control",))
                    if t is None: continue
                    if i == 0 and k == len(c) - 1 and t.strip() == prompt.strip(): continue
                    scan(B, t)
                elif ty == "tool_result":
                    if not keys_ok(B, b, {"type", "tool_use_id", "content"}, {"is_error", "cache_control"}): continue
                    if not (is_str(f"{B}.tool_use_id", b["tool_use_id"], TOOLU) and isinstance(b.get("is_error", False), bool) and opt_cache(B, b)): bad(f"{B}: invalid tool_result fields"); continue
                    tc = b["content"]
                    if isinstance(tc, str): texts = [tc]
                    elif isinstance(tc, list): texts = [text_block(f"{B} content[{q}]", x, ()) for q, x in enumerate(tc)]
                    else: bad(f"{B}: unsupported tool_result content"); continue
                    for t in texts:
                        if t is None: continue
                        for sr in re.findall(r"<system-reminder>.*?</system-reminder>", t, re.S): scan(f"{B} reminder", sr)
                else: bad(f"{B}: unsupported user block type {ty!r}")
            else:  # assistant: model output, shape-checked only
                if ty == "text": text_block(B, b)
                elif ty == "thinking":
                    if keys_ok(B, b, {"type", "thinking", "signature"}, ()) and not (isinstance(b["thinking"], str) and isinstance(b["signature"], str)): bad(f"{B}: invalid thinking fields")
                elif ty == "redacted_thinking":
                    if keys_ok(B, b, {"type", "data"}, ()) and not isinstance(b["data"], str): bad(f"{B}: invalid redacted_thinking")
                elif ty == "tool_use":
                    if keys_ok(B, b, {"type", "id", "name", "input"}, {"caller", "cache_control"}):
                        if not (is_str(f"{B}.id", b["id"], TOOLU) and is_str(f"{B}.name", b["name"], re.compile(r"^[A-Za-z0-9_-]{1,64}$")) and isinstance(b["input"], dict) and b.get("caller", {"type": "direct"}) == {"type": "direct"} and opt_cache(B, b)): bad(f"{B}: invalid tool_use fields")
                else: bad(f"{B}: unsupported assistant block type {ty!r}")
    if first:
        first = False
        m0 = msgs[0] if isinstance(msgs[0], dict) else {}
        c0 = m0.get("content"); last = c0[-1].get("text", "") if isinstance(c0, list) and c0 and isinstance(c0[-1], dict) else ""
        if m0.get("role") != "user" or last.strip() != prompt.strip(): bad(f"{f}: first message is not a user message ending with the role prompt")
    if len(problems) == n0: valid += 1
if valid == 0: bad("no valid messages request captured")
print("CLEAN" if not problems else "CONTAMINATED:\n" + "\n".join(sorted(set(problems))))
sys.exit(0 if not problems else 1)
