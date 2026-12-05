#!/usr/bin/env bash
# The added artifact size (P-15): what Pizco adds to an Android app and to an iOS app.
#
#     examples/size.sh <label> [<output directory>]
#
# Local, no device. Builds four probes, each pair identical but for the Pizco dependencies and the
# one source file that reaches the runtime:
#   * Android: examples/android `:sizeprobe` flavors `bare` and `pizco`, build type `benchmark`
#     (`:app`'s, except signing), against Pizco published into a fresh build-local repository, as
#     examples/android/build.sh does, so the probe carries the published artifacts;
#   * iOS: `SizeProbeBare` and `SizeProbePizco` in the `Perf` configuration for
#     `generic/platform=iOS`, unsigned, with `DEPLOYMENT_POSTPROCESSING=YES` on both so the binaries
#     are stripped as an archive strips them (R-511).
#
# Then it writes, into the output directory (default build/size/<label>, which must be empty or
# absent):
#   * settings-android-{bare,pizco}.txt: each flavor's merged build flags;
#   * settings-android-{bare,pizco}-r8.txt: each flavor's R8 configuration (`-printconfiguration`,
#     which AGP writes as mapping/<variant>/configuration.txt), home and repository paths elided;
#   * settings-ios-{bare,pizco}.txt: `xcodebuild -showBuildSettings` for each target, filtered to the
#     settings that decide code size (the whole block is compared, not only these);
#   * dependencies-android-pizco.txt: `:sizeprobe:dependencies` for pizcoBenchmarkRuntimeClasspath;
#   * size.json: per platform, the figures for bare and pizco and the delta (pizco − bare), the
#     modules and keep rules that contribute to the delta, and the toolchains. There is no figure
#     that combines the two platforms.
#
# It exits 1, writing no size.json, if a pair's settings differ in anything but product name and
# identifiers, or if the R8 configuration the probe owns differs between the flavors: everything but
# the dependencies' consumer rules and the AAPT2 rules a dependency's manifest adds, which are the
# keep rules listed with the Android delta. iOS has no keep rules: the linker dead-strips. No
# weights are bundled; it fails if a probe carries a GGUF. Nothing here waits for an idle machine:
# run docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh first on the CI host.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/.." && pwd)"
android="$here/android"
ios_project="$here/ios/PizcoExample"

if [[ $# -lt 1 || $# -gt 2 || -z "$1" ]]; then
  echo "usage: examples/size.sh <label> [<output directory>]" >&2
  exit 2
fi
label="$1"
out="${2:-$root/build/size/$label}"
if [[ -e "$out" && -n "$(ls -A "$out" 2>/dev/null)" ]]; then
  echo "$out is not empty; size.sh writes a fresh record and refuses to mix runs" >&2
  exit 1
fi
mkdir -p "$out"
out="$(cd "$out" && pwd)"

revision="$(git -C "$root" rev-parse HEAD)"
if [[ -z "$(git -C "$root" status --porcelain)" ]]; then tree=clean; else tree=dirty; fi
echo "== size.sh $label at $revision (working tree $tree), into $out"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# ---------------------------------------------------------------------------------------------
# Android
# ---------------------------------------------------------------------------------------------
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
apkanalyzer="$sdk/cmdline-tools/latest/bin/apkanalyzer"
[[ -x "$apkanalyzer" ]] || { echo "no apkanalyzer at $apkanalyzer" >&2; exit 1; }

repo="$work/repo"
mkdir -p "$repo"
echo "== publishing Pizco into $repo"
(cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

echo "== building :sizeprobe bareBenchmark and pizcoBenchmark against it"
"$android/gradlew" -p "$android" -PpizcoRepo="$repo" -q \
  :sizeprobe:assembleBareBenchmark :sizeprobe:assemblePizcoBenchmark \
  :sizeprobe:writeBareBenchmarkSizeSettings :sizeprobe:writePizcoBenchmarkSizeSettings

probe_out="$android/sizeprobe/build/outputs"
for flavor in bare pizco; do
  apk="$probe_out/apk/$flavor/benchmark/sizeprobe-$flavor-benchmark-unsigned.apk"
  [[ -f "$apk" ]] || { echo "no $apk" >&2; exit 1; }
  "$apkanalyzer" apk download-size "$apk" >"$work/android-$flavor-download.txt"
  cp "$probe_out/size/${flavor}Benchmark-settings.txt" "$out/settings-android-$flavor.txt"
  cp "$probe_out/size/${flavor}Benchmark-modules.txt" "$work/android-$flavor-modules.txt"
  cp "$probe_out/mapping/${flavor}Benchmark/configuration.txt" "$work/android-$flavor-r8.txt"
  sed -n 's/^# compiler_version: //p' "$probe_out/mapping/${flavor}Benchmark/mapping.txt" \
    >"$work/r8-version-$flavor.txt"
done
"$android/gradlew" -p "$android" --version >"$work/gradle-version.txt"
# The pizco flavor's dependency tree, so which module arrives through Pizco and which through the
# host-chosen HTTP engine is Gradle's answer, not a hand grouping.
"$android/gradlew" -p "$android" -PpizcoRepo="$repo" -q \
  :sizeprobe:dependencies --configuration pizcoBenchmarkRuntimeClasspath \
  >"$out/dependencies-android-pizco.txt"

# ---------------------------------------------------------------------------------------------
# iOS
# ---------------------------------------------------------------------------------------------
echo "== gradle: the XCFrameworks the local Swift package points at"
(cd "$root" && ./gradlew -q :pizco-interop-apple:assemblePizcoReleaseXCFramework \
  :pizco-model-llama:buildNativeApple)

ios_settings=(
  -configuration Perf
  -destination 'generic/platform=iOS'
  CODE_SIGNING_ALLOWED=NO
  DEPLOYMENT_POSTPROCESSING=YES
)
for target in SizeProbeBare SizeProbePizco; do
  echo "== xcodebuild $target (Perf, generic/platform=iOS)"
  (cd "$ios_project" && xcodebuild build -scheme "$target" -derivedDataPath "$work/ios" \
    "${ios_settings[@]}") >"$work/ios-$target.log" 2>&1 || {
    tail -30 "$work/ios-$target.log"
    exit 1
  }
  (cd "$ios_project" && xcodebuild -showBuildSettings -scheme "$target" \
    -derivedDataPath "$work/ios" "${ios_settings[@]}") >"$work/ios-$target-settings.txt" 2>&1
done
xcodebuild -version >"$work/xcode-version.txt"

# ---------------------------------------------------------------------------------------------
# Figures, settings comparison and the record
# ---------------------------------------------------------------------------------------------
python3 - "$root" "$out" "$work" "$label" "$revision" "$tree" "$probe_out" <<'PY'
import difflib, json, os, re, subprocess, sys, zipfile

root, out, work, label, revision, tree, probe_out = sys.argv[1:]
home = os.path.expanduser("~")
failures = []

def read(path):
    with open(path) as f:
        return f.read()

def elide(text):
    """Machine paths out of a committed record: the repository and the home directory."""
    return text.replace(root, "<repo>").replace(home, "~")

def delta(bare, pizco):
    if isinstance(bare, dict):
        return {k: delta(bare.get(k, 0), pizco.get(k, 0)) for k in sorted(set(bare) | set(pizco))}
    return pizco - bare

# --- Android -------------------------------------------------------------------------------
def apk_figures(flavor):
    apk = f"{probe_out}/apk/{flavor}/benchmark/sizeprobe-{flavor}-benchmark-unsigned.apk"
    with zipfile.ZipFile(apk) as z:
        entries = z.infolist()
    names = [e.filename for e in entries]
    if any(n.lower().endswith(".gguf") for n in names):
        failures.append(f"android {flavor}: the APK carries a GGUF")
    native = {}
    for e in entries:
        m = re.match(r"lib/([^/]+)/[^/]+\.so$", e.filename)
        if m:
            native[m.group(1)] = native.get(m.group(1), 0) + e.file_size
    return {
        "apkBytes": os.path.getsize(apk),
        "apkDownloadBytes": int(read(f"{work}/android-{flavor}-download.txt").split()[0]),
        "dexBytes": sum(e.file_size for e in entries if re.match(r"classes\d*\.dex$", e.filename)),
        "nativeLibBytes": native,
    }

def flags(flavor):
    text = read(f"{out}/settings-android-{flavor}.txt")
    return dict(line.split("=", 1) for line in text.splitlines() if line)

android_identifiers = {"variant", "applicationId"}
bare_flags, pizco_flags = flags("bare"), flags("pizco")
for key in sorted(set(bare_flags) | set(pizco_flags)):
    if key in android_identifiers:
        continue
    if bare_flags.get(key) != pizco_flags.get(key):
        failures.append(
            f"android flag {key}: bare {bare_flags.get(key)!r}, pizco {pizco_flags.get(key)!r}")

SECTION = "# The proguard configuration file for the following section is "
COORDINATE = re.compile(r"^([\w.-]+:[\w.-]+:[\w.+-]+) \(extracted file: ")

def r8_sections(flavor):
    """[(source, lines)] in order; source is a Maven coordinate for a dependency's rules."""
    text = elide(read(f"{work}/android-{flavor}-r8.txt"))
    with open(f"{out}/settings-android-{flavor}-r8.txt", "w") as f:
        f.write(text)
    sections, current = [], None
    for line in text.splitlines():
        if line.startswith(SECTION):
            current = (line[len(SECTION):], [])
            sections.append(current)
        elif line.startswith("# End of content from "):
            continue
        elif current is not None:
            current[1].append(line)
    return sections

def normalise(text):
    text = re.sub(r"sizeprobe\.(bare|pizco)\b", "sizeprobe.<flavor>", text)
    text = re.sub(r"\b(bare|pizco)Benchmark", "<flavor>Benchmark", text)
    text = re.sub(r"(Bare|Pizco)Benchmark", "<Flavor>Benchmark", text)
    return re.sub(r"/(bare|pizco)/", "/<flavor>/", text)

def rules(lines):
    return [l for l in lines if l.strip() and not l.lstrip().startswith("#")]

# A dependency's consumer rules arrive in a section of their own, under its coordinate. AAPT2's
# rules come from the merged manifest, so a dependency that declares a component there (okhttp
# reaches androidx.startup's InitializationProvider) adds a keep rule to the probe's AAPT2 section:
# such a rule, naming a class outside the probe's package, is the dependency's and is listed with
# the delta. Anything else that differs in the sections the probe owns fails the comparison.
AAPT2 = "AAPT2 generated keep rules"
PROBE_PACKAGE = "es.wiyarmir.pizco.sizeprobe."
owned, dependency_rules, manifest_rules = {}, {}, {}
for flavor in ("bare", "pizco"):
    owned[flavor], dependency_rules[flavor], manifest_rules[flavor] = [], {}, []
    for source, lines in r8_sections(flavor):
        m = COORDINATE.match(source)
        if m:
            dependency_rules[flavor].setdefault(m.group(1), []).extend(rules(lines))
            continue
        if source.startswith(AAPT2):
            foreign = [l for l in rules(lines) if PROBE_PACKAGE not in l]
            manifest_rules[flavor].extend(foreign)
            lines = [l for l in lines if l not in foreign]
        owned[flavor].append(normalise(source) + "\n" + normalise("\n".join(lines)))
if owned["bare"] != owned["pizco"]:
    diff = difflib.unified_diff(
        "\n".join(owned["bare"]).splitlines(), "\n".join(owned["pizco"]).splitlines(),
        "bare", "pizco", lineterm="")
    failures.append(
        "android: the R8 configuration the probe owns differs between the flavors:\n"
        + "\n".join(diff))
if manifest_rules["bare"]:
    failures.append(f"android: the bare flavor's manifest keeps {manifest_rules['bare']}")

def modules(flavor):
    return set(read(f"{work}/android-{flavor}-modules.txt").split())

android_bare, android_pizco = apk_figures("bare"), apk_figures("pizco")
# Coordinates only the pizco flavor resolves, and those it resolves at another version instead
# (conflict resolution upgrading one of the bare flavor's own modules).
android_modules = sorted(modules("pizco") - modules("bare"))
android_replaced = sorted(modules("bare") - modules("pizco"))
android_keep = {
    coordinate: lines
    for coordinate, lines in sorted(dependency_rules["pizco"].items())
    if coordinate not in dependency_rules["bare"] and lines
}
if manifest_rules["pizco"]:
    android_keep[f"{AAPT2} (from dependency manifests)"] = manifest_rules["pizco"]
for coordinate, lines in dependency_rules["bare"].items():
    if dependency_rules["pizco"].get(coordinate) != lines:
        failures.append(f"android: {coordinate}'s consumer rules differ between the flavors")

# --- iOS -----------------------------------------------------------------------------------
IOS_KEYS = [
    "SWIFT_OPTIMIZATION_LEVEL", "GCC_OPTIMIZATION_LEVEL", "DEAD_CODE_STRIPPING",
    "STRIP_INSTALLED_PRODUCT", "STRIP_STYLE", "DEPLOYMENT_POSTPROCESSING", "LLVM_LTO",
]
IOS_IDENTIFIERS = ["PRODUCT_NAME", "PRODUCT_BUNDLE_IDENTIFIER"]

def ios_settings(target, short):
    text = read(f"{work}/ios-{target}-settings.txt")
    block = re.search(
        rf"Build settings for action build and target {target}:\n(.*?)(?:\n\n|\Z)", text, re.S)
    if not block:
        failures.append(f"ios: no build settings for target {target}")
        return {}
    values = {}
    for line in block.group(1).splitlines():
        m = re.match(r"\s+(\w+) = ?(.*)$", line)
        if m and m.group(1) in IOS_KEYS + IOS_IDENTIFIERS:
            values[m.group(1)] = m.group(2)
    with open(f"{out}/settings-ios-{short}.txt", "w") as f:
        f.writelines(f"{k}={values.get(k, '<unset>')}\n" for k in IOS_IDENTIFIERS + IOS_KEYS)
    return values

bare_ios, pizco_ios = ios_settings("SizeProbeBare", "bare"), ios_settings("SizeProbePizco", "pizco")
for key in IOS_KEYS:
    if bare_ios.get(key) != pizco_ios.get(key):
        failures.append(f"ios setting {key}: bare {bare_ios.get(key)!r}, pizco {pizco_ios.get(key)!r}")

def ios_block(target):
    """The target's whole -showBuildSettings output, target names and bundle ids normalised."""
    text = read(f"{work}/ios-{target}-settings.txt")
    text = re.sub(r"SizeProbe(Bare|Pizco)", "SizeProbe<target>", text)
    return re.sub(r"sizeprobe\.(bare|pizco)", "sizeprobe.<target>", text).splitlines()

block_diff = list(difflib.unified_diff(
    ios_block("SizeProbeBare"), ios_block("SizeProbePizco"), "bare", "pizco", lineterm=""))
if block_diff:
    failures.append("ios: the targets' build settings differ:\n" + "\n".join(block_diff))

def text_bytes(binary):
    report = subprocess.run(["size", "-m", binary], capture_output=True, text=True, check=True)
    m = re.search(r"^Segment __TEXT: (\d+)", report.stdout, re.M)
    return int(m.group(1))

def ios_figures(target):
    app = f"{work}/ios/Build/Products/Perf-iphoneos/{target}.app"
    du = subprocess.run(["du", "-sk", app], capture_output=True, text=True, check=True)
    for dirpath, _, files in os.walk(app):
        if any(f.lower().endswith(".gguf") for f in files):
            failures.append(f"ios {target}: the app bundle carries a GGUF")
    frameworks = {}
    fdir = f"{app}/Frameworks"
    for name in sorted(os.listdir(fdir)) if os.path.isdir(fdir) else []:
        stem = name.rsplit(".", 1)[0]
        binary = f"{fdir}/{name}/{stem}"
        frameworks[stem] = {"bytes": os.path.getsize(binary), "textBytes": text_bytes(binary)}
    return {
        "appBundleBytes": int(du.stdout.split()[0]) * 1024,
        "executableTextBytes": text_bytes(f"{app}/{target}"),
        "frameworks": frameworks,
    }

def ios_package_targets(target):
    log = read(f"{work}/ios-{target}.log")
    return set(re.findall(r"\(in target '([^']+)' from project '(?!PizcoExample')([^']+)'\)", log))

ios_bare, ios_pizco = ios_figures("SizeProbeBare"), ios_figures("SizeProbePizco")
ios_modules = sorted(
    f"{project}/{target}"
    for target, project in ios_package_targets("SizeProbePizco") - ios_package_targets("SizeProbeBare")
)

# --- the record ----------------------------------------------------------------------------
if failures:
    print("size.sh: the pair is not comparable:", file=sys.stderr)
    for failure in failures:
        print(f"  - {failure}", file=sys.stderr)
    sys.exit(1)

catalog = read(f"{root}/gradle/libs.versions.toml")
version = lambda key: re.search(rf'^{key} = "([^"]+)"', catalog, re.M).group(1)
gradle_version = re.search(r"^Gradle (\S+)", read(f"{work}/gradle-version.txt"), re.M).group(1)
r8_version = read(f"{work}/r8-version-pizco.txt").strip()
pizco_version = re.search(r"^pizcoVersion=(\S+)", read(f"{root}/gradle.properties"), re.M).group(1)

record = {
    "label": label,
    "revision": revision,
    "workingTree": tree,
    "pizcoVersion": pizco_version,
    "weightsBundled": False,
    "android": {
        "probe": "examples/android :sizeprobe, build type benchmark, unsigned",
        "toolchain": {"agp": version("agp"), "r8": r8_version, "gradle": gradle_version,
                      "kotlin": version("kotlin")},
        "bare": android_bare,
        "pizco": android_pizco,
        "delta": delta(android_bare, android_pizco),
        "contributingModules": android_modules,
        "replacedModules": android_replaced,
        "contributingKeepRules": android_keep,
        "settings": ["settings-android-bare.txt", "settings-android-pizco.txt",
                     "settings-android-bare-r8.txt", "settings-android-pizco-r8.txt"],
        "dependencyTree": "dependencies-android-pizco.txt",
    },
    "ios": {
        "probe": "examples/ios SizeProbeBare/SizeProbePizco, Perf, generic/platform=iOS, unsigned, "
                 "DEPLOYMENT_POSTPROCESSING=YES",
        "toolchain": {"xcode": " ".join(read(f"{work}/xcode-version.txt").split())},
        "bare": ios_bare,
        "pizco": ios_pizco,
        "delta": {
            "appBundleBytes": ios_pizco["appBundleBytes"] - ios_bare["appBundleBytes"],
            "executableTextBytes":
                ios_pizco["executableTextBytes"] - ios_bare["executableTextBytes"],
            "frameworks": {
                name: delta(ios_bare["frameworks"].get(name, {"bytes": 0, "textBytes": 0}),
                            ios_pizco["frameworks"].get(name, {"bytes": 0, "textBytes": 0}))
                for name in sorted(set(ios_bare["frameworks"]) | set(ios_pizco["frameworks"]))
            },
        },
        "contributingModules": ios_modules,
        "contributingKeepRules": "none: the linker strips dead code; there are no keep rules",
        "settings": ["settings-ios-bare.txt", "settings-ios-pizco.txt"],
    },
}
with open(f"{out}/size.json", "w") as f:
    json.dump(record, f, indent=2)
    f.write("\n")

print(json.dumps({p: record[p]["delta"] for p in ("android", "ios")}, indent=2))
print("contributing Android modules:", *android_modules, sep="\n  ")
print("Android modules they replace (another version):", *android_replaced, sep="\n  ")
print("contributing Android keep rules from:", *android_keep, sep="\n  ")
print("contributing iOS modules:", *ios_modules, sep="\n  ")
print("weights bundled: none (no GGUF in any probe)")
print(f"settings: the pairs agree in everything but product name and identifiers; written to {out}")
PY
