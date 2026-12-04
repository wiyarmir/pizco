#!/usr/bin/env python3
"""The APK boundary between :perf and the benchmark app (P-20).

The :perf instrumentation runs in the app's process. AGP leaves out of the instrumentation APK every
library the app already carries and rewrites the instrumentation's references to the app's R8 names
(`-applymapping`), so every class and member the instrumentation APK references and does not define
must exist in the benchmark app APK. R8 shrinks, merges and rewrites the app as a closed world, so
whatever it removed is a runtime error on the device, never a build error. This makes it one:

    boundary.py check <perf.apk> <app.apk>
        Exits 1, listing them, unless every class, method and field the instrumentation APK
        references outside itself and the platform resolves in the app APK, every app type it
        extends or implements is there, and no class of the app APK extends a package-private class
        of another package (what R8 produces when a kept class's subclass is repackaged; the app
        then fails on start). examples/android/build.sh runs it.

    boundary.py rules <perf.apk> <app.apk> <app mapping.txt>
        Prints the keep rules for that boundary, one `-keep` per class, each member named, with the
        app's R8 names translated back through the mapping. A member the instrumentation reaches
        through a subclass (a Kotlin multi-file facade such as `CollectionsKt`) is kept on the class
        that declares it, found through the app's class hierarchy. app/proguard-benchmark.pro holds
        its output; rerun it when the instrumentation's code or dependencies change.

Both read the APKs with `dexdump` from the newest Android build-tools (`$ANDROID_HOME`).
"""

import glob
import os
import re
import subprocess
import sys
from collections import defaultdict

PLATFORM = (
    "Ljava/",
    "Ljavax/",
    "Landroid/",
    "Ldalvik/",
    "Lorg/json/",
    "Lorg/w3c/",
    "Lorg/xml/",
    "Lsun/",
    "Llibcore/",
)


def dexdump(apk):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    sdk = sdk or os.path.expanduser("~/Library/Android/sdk")
    tools = glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump"))
    if not tools:
        sys.exit(f"boundary: no dexdump under {sdk}/build-tools")
    key = lambda path: [int(p) if p.isdigit() else p for p in re.split(r"[.-]", path.split("/")[-2])]
    tool = sorted(tools, key=key)[-1]
    return subprocess.run(
        [tool, "-d", apk], check=True, capture_output=True, text=True, errors="replace"
    ).stdout.splitlines()


def definitions(lines):
    """Class descriptor -> {super, interfaces, methods: {(name, sig)}, fields: {(name, type)}}."""
    classes, current, section, name = {}, None, None, None
    for line in lines:
        m = re.match(r"\s*Class descriptor\s*:\s*'(L[^']+;)'", line)
        if m:
            current = {
                "super": None,
                "interfaces": [],
                "methods": set(),
                "fields": set(),
                "public": False,
            }
            classes[m.group(1)] = current
            section = None
            continue
        if current is None:
            continue
        m = re.match(r"\s*Access flags\s*:\s*0x[0-9a-f]+ \(([^)]*)\)", line)
        if m and section is None:
            current["public"] = "PUBLIC" in m.group(1).split()
            continue
        m = re.match(r"\s*Superclass\s*:\s*'(L[^']+;)'", line)
        if m:
            current["super"] = m.group(1)
            continue
        if re.match(r"\s*Interfaces\s*-", line):
            section = "interfaces"
            continue
        if re.match(r"\s*(Static|Instance) fields\s*-", line):
            section = "fields"
            continue
        if re.match(r"\s*(Direct|Virtual) methods\s*-", line):
            section = "methods"
            continue
        if section == "interfaces":
            m = re.match(r"\s*#\d+\s*:\s*'(L[^']+;)'", line)
            if m:
                current["interfaces"].append(m.group(1))
                continue
        m = re.match(r"\s*name\s*:\s*'([^']+)'", line)
        if m:
            name = m.group(1)
            continue
        m = re.match(r"\s*type\s*:\s*'([^']+)'", line)
        if m and name is not None and section in ("fields", "methods"):
            current[section].add((name, m.group(1)))
            name = None
    return classes


def references(lines):
    """(kind, class, name, signature) for every member reference, and every referenced type."""
    members, types = set(), set()
    for line in lines:
        if "|" not in line:
            continue
        m = re.search(r"(invoke-\S+|[is](?:get|put)\S*) .*?, (L[^;\s]+;)\.([^:\s]+):(\S+) //", line)
        if m:
            kind = "methods" if m.group(1).startswith("invoke") else "fields"
            members.add((kind, m.group(2), m.group(3), m.group(4)))
            continue
        m = re.search(
            r"(new-instance|check-cast|const-class|instance-of|new-array|filled-new-array)\s.*?, "
            r"(\[*L[^;\s]+;) //",
            line,
        )
        if m:
            types.add(m.group(2).lstrip("["))
    return members, types


def external(perf):
    """The boundary: what the perf APK references or extends and neither it nor the platform defines."""
    defs = definitions(perf)
    members, types = references(perf)
    outside = lambda cls: cls not in defs and not cls.startswith(PLATFORM)
    used = defaultdict(set)
    for kind, cls, name, sig in members:
        if outside(cls):
            used[cls].add((kind, name, sig))
    for cls in types:
        if outside(cls):
            used.setdefault(cls, set())
    supertypes = set()
    for info in defs.values():
        for parent in [info["super"]] + info["interfaces"]:
            if parent and outside(parent):
                supertypes.add(parent)
                used.setdefault(parent, set())
    return used, supertypes


def check(perf_apk, app_apk):
    used, supertypes = external(dexdump(perf_apk))
    app = definitions(dexdump(app_apk))

    def resolves(cls, kind, name, sig, seen):
        if cls.startswith(PLATFORM):
            return True  # inherited from the platform: Object, Enum, Throwable, ...
        if cls in seen or cls not in app:
            return False
        seen.add(cls)
        info = app[cls]
        if (name, sig) in info[kind]:
            return True
        return any(
            parent and resolves(parent, kind, name, sig, seen)
            for parent in [info["super"]] + info["interfaces"]
        )

    problems = []
    for cls in sorted(used):
        if cls not in app:
            problems.append(f"{cls}: not in the app APK")
            continue
        for kind, name, sig in sorted(used[cls]):
            if not resolves(cls, kind, name, sig, set()):
                problems.append(f"{cls}: {kind[:-1]} {name}{':' if kind == 'fields' else ''}{sig}")
    # R8 may move a class to another package while a kept, package-private supertype stays put;
    # ART then refuses to load the class (IllegalAccessError) and the app dies on start.
    package = lambda cls: cls.rsplit("/", 1)[0] if "/" in cls else ""
    for cls, info in sorted(app.items()):
        for parent in [info["super"]] + info["interfaces"]:
            if parent in app and not app[parent]["public"] and package(parent) != package(cls):
                problems.append(f"{cls}: extends package-private {parent} from another package")
    if problems:
        print(
            f"boundary: {len(problems)} problem(s) between {os.path.basename(perf_apk)} and "
            f"{os.path.basename(app_apk)}, each of which fails on the device. Regenerate "
            "app/proguard-benchmark.pro with `boundary.py rules`:",
            file=sys.stderr,
        )
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(
        f"boundary: all {len(used)} classes {os.path.basename(perf_apk)} reaches in the app "
        f"({len(supertypes)} of them extended or implemented) resolve in {os.path.basename(app_apk)}"
    )
    return 0


# --- rules ----------------------------------------------------------------------------------

PRIMITIVES = {
    "V": "void",
    "Z": "boolean",
    "B": "byte",
    "C": "char",
    "S": "short",
    "I": "int",
    "J": "long",
    "F": "float",
    "D": "double",
}


def read_mapping(path):
    """Obfuscated class name -> original, and (original class, obf member, orig signature) map."""
    classes, members, current = {}, defaultdict(dict), None
    for line in open(path):
        if line.startswith("#"):
            continue
        m = re.match(r"(\S+) -> (\S+):$", line)
        if m:
            current = m.group(1)
            classes[m.group(2)] = current
            continue
        m = re.match(r"\s+(?:\d+:\d+:)?(\S+) ([^\s(]+)(\(.*\))?(?::\d+(?::\d+)?)? -> (\S+)$", line)
        if m and current:
            ret, name, args, obf = m.groups()
            members[current][(obf, args is not None)] = members[current].get(
                (obf, args is not None), []
            ) + [(name, ret, args)]
    return classes, members


def java_type(descriptor, classes):
    """`[Lkotlin/Pair;` -> `kotlin.Pair[]`, translating R8 names back to the original."""
    dims = len(descriptor) - len(descriptor.lstrip("["))
    base = descriptor[dims:]
    if base in PRIMITIVES:
        name = PRIMITIVES[base]
    else:
        name = base[1:-1].replace("/", ".")
        name = classes.get(name, name)
    return name + "[]" * dims


def split_args(args):
    out, i = [], 0
    while i < len(args):
        j = i
        while args[j] == "[":
            j += 1
        if args[j] == "L":
            j = args.index(";", j)
        out.append(args[i : j + 1])
        i = j + 1
    return out


def rules(perf_apk, app_apk, mapping):
    classes, members = read_mapping(mapping)
    used, supertypes = external(dexdump(perf_apk))
    app = definitions(dexdump(app_apk))

    def lineage(cls):
        """`cls` and its app superclasses, as (descriptor in the app, original name)."""
        while cls and cls in app:
            yield cls, java_type(cls, classes)
            cls = app[cls]["super"]

    def declaring(cls, name, raw, signature, is_method):
        """The classes from `cls` up to the one declaring the member `cls.name`, and its name.

        Returns ([original class, ..., declaring class], original member name). `raw` is the
        reference's own descriptor, in the app's names; `signature` is (return type, argument list)
        for a method and (type, None) for a field, in original names. A mapping entry whose name is
        qualified is a frame R8 inlined into the obfuscated member, not the member itself, and is
        skipped.
        """
        returns, arguments = signature
        path = []
        for descriptor, original in lineage(cls):
            path.append(original)
            for orig_name, orig_returns, orig_args in members[original].get((name, is_method), []):
                if "." in orig_name or orig_returns != returns:
                    continue
                if not is_method or orig_args == arguments:
                    return path, orig_name
            kind = "methods" if is_method else "fields"
            if (name, raw) in app[descriptor][kind]:
                return path, name
        return [java_type(cls, classes)], name

    def keep(path, member):
        """Keeps `member` on the last class of `path`, and every class on the way by name.

        A Kotlin multi-file facade (`CollectionsKt`) inherits its members from package-private part
        classes. Keeping the declaring part by name while R8 moves a part between it and the facade
        to another package makes the app fail to load that part (IllegalAccessError), so the whole
        path keeps its names and package.
        """
        for between in path[:-1]:
            out.setdefault(between, set())
        out[path[-1]].add(member)

    out = defaultdict(set)
    for cls, items in used.items():
        original = java_type(cls, classes)
        if cls in supertypes:
            out[original].add("*;")
            continue
        out.setdefault(original, set())
        for kind, name, sig in items:
            if kind == "fields":
                path, field_name = declaring(cls, name, sig, (java_type(sig, classes), None), False)
                keep(path, f"{java_type(sig, classes)} {field_name};")
                continue
            args, ret = re.match(r"\((.*)\)(.*)", sig).groups()
            arg_types = [java_type(a, classes) for a in split_args(args)]
            ret_type = java_type(ret, classes)
            arguments = ",".join(arg_types)
            if name == "<init>":
                out[original].add(f"<init>({arguments});")
                continue
            path, member_name = declaring(cls, name, sig, (ret_type, f"({arguments})"), True)
            keep(path, f"{ret_type} {member_name}({arguments});")
    for cls in sorted(out):
        body = sorted(out[cls])
        if not body:
            print(f"-keep class {cls}")
        elif body == ["*;"]:
            print(f"-keep class {cls} {{ *; }}")
        else:
            print(f"-keep class {cls} {{")
            for member in body:
                print(f"    {member}")
            print("}")
    return 0


def main(argv):
    if len(argv) == 4 and argv[1] == "check":
        return check(argv[2], argv[3])
    if len(argv) == 5 and argv[1] == "rules":
        return rules(argv[2], argv[3], argv[4])
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
