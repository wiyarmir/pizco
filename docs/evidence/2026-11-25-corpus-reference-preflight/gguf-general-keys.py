# Prints every general.* key of a GGUF header (GGUF v2/v3 key-value section), one per line.
# Usage: python3 -I gguf-general-keys.py <file.gguf>
import struct, sys
f = open(sys.argv[1], "rb")
def rd(fmt): return struct.unpack("<" + fmt, f.read(struct.calcsize("<" + fmt)))[0]
SCALAR = {0: "B", 1: "b", 2: "H", 3: "h", 4: "I", 5: "i", 6: "f", 7: "?", 10: "Q", 11: "q", 12: "d"}
def rstr(): return f.read(rd("Q")).decode("utf-8", "replace")
def val(t):
    if t in SCALAR: return rd(SCALAR[t])
    if t == 8: return rstr()
    if t == 9:
        et, n = rd("I"), rd("Q")
        items = [val(et) for _ in range(n)]
        return items if n <= 16 else "<array of %d>" % n
    raise ValueError("unknown type %d" % t)
assert f.read(4) == b"GGUF", "not a GGUF file"
version, tensors, kvs = rd("I"), rd("Q"), rd("Q")
print("gguf version", version, "kv count", kvs)
for _ in range(kvs):
    k = rstr(); v = val(rd("I"))
    if k.startswith("general."): print(k, "=", repr(v)[:300])
