#!/usr/bin/env python3
"""Weekly dependency & security report.

Checks, and writes a Markdown report:
  1. Outdated build tools and libraries: Gradle, the Android Gradle Plugin, Kotlin, and every
     library in the modules' build files (android/*/build.gradle.kts) and the root buildscript's
     classpath, against the latest stable versions on Google Maven /
     Maven Central / services.gradle.org.
  2. Outdated GitHub Actions: each `uses: owner/repo@vN` (in workflows and in this repo's own
     composite actions, .github/actions) against the action's latest release,
     plus actions still running on an old Node.js runtime (node16/node20).
  3. Known vulnerabilities: every resolved dependency (from `gradle dependencies` output
     files given with --deps) checked against the OSV database (osv.dev, free, no key).
  4. Open code-scanning (CodeQL) alerts in this repository (Kotlin, Swift, workflows).
  5. The iPhone app's Swift packages (ios/**/Package.swift) and Syncthing (android/syncthing.version,
     used by both apps) against their latest GitHub releases, and Syncthing's Go code for known
     vulnerabilities it actually calls (govulncheck's JSON, given with --govulncheck).

Usage: deps-report.py --out report.md [--deps deps1.txt ...] [--govulncheck govulncheck.json]
Writes `findings=<n>` to $GITHUB_OUTPUT. Never fails the step for findings.
"""
import argparse
import glob
import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

REPO = os.environ.get("GITHUB_REPOSITORY", "")
TOKEN = os.environ.get("GITHUB_TOKEN", "")
UNSTABLE = re.compile(r"(alpha|beta|rc|dev|eap|snapshot|-m\d|preview)", re.I)


def http_get(url, headers=None):
    req = urllib.request.Request(url, headers={"User-Agent": "gist-deps-report", **(headers or {})})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def gh_api(path):
    headers = {"Accept": "application/vnd.github+json"}
    if TOKEN:
        headers["Authorization"] = f"Bearer {TOKEN}"
    return json.loads(http_get(f"https://api.github.com{path}", headers))


def vkey(v):
    """Sort key for versions like 8.10.1, 2.1.21, 1.6.1."""
    return [int(p) if p.isdigit() else -1 for p in re.split(r"[.\-]", v)]


def latest_maven(group, artifact):
    path = group.replace(".", "/") + "/" + artifact
    for base in ("https://dl.google.com/android/maven2", "https://repo1.maven.org/maven2"):
        try:
            root = ET.fromstring(http_get(f"{base}/{path}/maven-metadata.xml"))
        except Exception:
            continue
        versions = [v.text for v in root.iter("version") if v.text and not UNSTABLE.search(v.text)]
        if versions:
            return max(versions, key=vkey)
    return None


def latest_gradle():
    try:
        return json.loads(http_get("https://services.gradle.org/versions/current"))["version"]
    except Exception:
        return None


def read(path):
    try:
        with open(path) as f:
            return f.read()
    except FileNotFoundError:
        return ""


def check_build_tools(findings, rows):
    root = read("android/build.gradle.kts")
    modules = "\n".join(read(f) for f in sorted(glob.glob("android/*/build.gradle.kts")))
    wrapper = read("android/gradle/wrapper/gradle-wrapper.properties")

    items = []
    # CI's Gradle comes from the wrapper too (each workflow reads it), so this one row covers both.
    m = re.search(r'gradle-([\d.]+)-bin\.zip', wrapper)
    if m:
        items.append(("Gradle (wrapper, also used by CI)", m.group(1), latest_gradle()))
    for plugin_id, (g, a) in {
        "com.android.application": ("com.android.tools.build", "gradle"),
        "org.jetbrains.kotlin.android": ("org.jetbrains.kotlin", "kotlin-gradle-plugin"),
    }.items():
        m = re.search(rf'id\("{re.escape(plugin_id)}"\)\s+version\s+"([^"]+)"', root)
        if m:
            items.append((f"{plugin_id} ({g}:{a})", m.group(1), latest_maven(g, a)))
    # The buildscript's own classpath entries (the Kotlin Gradle plugin), not its constraints
    # (those raise what AGP brings in past a vulnerable version; see SECURITY.md).
    for m in re.finditer(r'^\s*classpath\("([\w.\-]+):([\w.\-]+):([\w.\-]+)"\)\s*$', root, re.M):
        g, a, v = m.groups()
        items.append((f"{g}:{a} (buildscript)", v, latest_maven(g, a)))
    seen = set()
    for m in re.finditer(r'(?:implementation|Implementation|compileOnly)\("([\w.\-]+):([\w.\-]+):([\w.\-]+)"\)', modules):
        g, a, v = m.groups()
        if (g, a, v) in seen:
            continue
        seen.add((g, a, v))
        items.append((f"{g}:{a}", v, latest_maven(g, a)))

    for name, current, latest in items:
        if latest is None:
            rows.append((name, current, "?", "couldn't check"))
        elif vkey(latest) > vkey(current):
            rows.append((name, current, latest, "⬆ update available"))
            findings.append(f"{name}: {current} → {latest}")
        else:
            rows.append((name, current, latest, "✓ current"))


def check_actions(findings, rows):
    seen = {}
    for f in sorted(glob.glob(".github/workflows/*.yml") + glob.glob(".github/actions/*/action.yml")):
        # "uses: owner/repo@<sha> # v7" (pinned) or "uses: owner/repo@v7"
        for m in re.finditer(r"uses:\s*([\w.\-]+/[\w.\-]+)(/[\w./\-]+)?@([\w.\-]+)(?:\s*#\s*(v[\w.\-]+))?", read(f)):
            repo, sub, ref, label = m.group(1), m.group(2) or "", m.group(3), m.group(4)
            seen[(repo, sub, ref, label)] = True
    for repo, sub, ref, label in seen:
        version = label or ref
        name = f"{repo}{sub}@{version}" + (" (pinned)" if label else "")
        latest = None
        try:
            latest = gh_api(f"/repos/{repo}/releases/latest")["tag_name"]
        except Exception:
            pass
        runtime = "?"
        try:
            meta = read_action_yml(repo, sub, ref)
            mm = re.search(r"using:\s*['\"]?([\w\-]+)", meta)
            runtime = mm.group(1) if mm else "?"
        except Exception:
            pass
        notes = []
        cur_major = re.match(r"v?(\d+)", version)
        new_major = re.match(r"v?(\d+)", latest or "")
        if cur_major and new_major and int(new_major.group(1)) > int(cur_major.group(1)):
            notes.append(f"⬆ newer major: {latest}")
            findings.append(f"Action {name}: newer release {latest}")
        if runtime in ("node12", "node16", "node20"):
            notes.append(f"⚠ runs on {runtime}")
            findings.append(f"Action {name} runs on {runtime}")
        rows.append((name, runtime, latest or "?", ", ".join(notes) or "✓ current"))


def read_action_yml(repo, sub, ref):
    for fname in ("action.yml", "action.yaml"):
        try:
            data = gh_api(f"/repos/{repo}/contents{sub}/{fname}?ref={ref}")
            import base64
            return base64.b64decode(data["content"]).decode()
        except Exception:
            continue
    return ""


def resolved_deps(files):
    coords = set()
    for f in files:
        for line in read(f).splitlines():
            m = re.search(r"([\w.\-]+):([\w.\-]+):([\w.\-]+)(?: -> ([\w.\-]+))?", line)
            if m and ("---" in line):
                g, a, v, override = m.groups()
                coords.add((g, a, override or v))
    return sorted(coords)


def check_osv(findings, files):
    """Returns ([(coord, vuln id, where)], count). 'where' is 'app' or 'build tools only'."""
    build_only = resolved_deps([f for f in files if "buildscript" in f])
    in_app = set(resolved_deps([f for f in files if "buildscript" not in f]))
    coords = sorted(set(build_only) | in_app)
    if not coords:
        return [], 0
    vulns = []
    for i in range(0, len(coords), 500):
        chunk = coords[i:i + 500]
        body = json.dumps({"queries": [
            {"package": {"ecosystem": "Maven", "name": f"{g}:{a}"}, "version": v} for g, a, v in chunk
        ]}).encode()
        req = urllib.request.Request("https://api.osv.dev/v1/querybatch", data=body,
                                     headers={"Content-Type": "application/json", "User-Agent": "gist-deps-report"})
        with urllib.request.urlopen(req, timeout=60) as r:
            results = json.loads(r.read())["results"]
        for (g, a, v), res in zip(chunk, results):
            for vuln in res.get("vulns", []) or []:
                ships = (g, a, v) in in_app
                where = "app / tests" if ships else "build tools only (not in the APK)"
                vulns.append((f"{g}:{a}:{v}", vuln["id"], where))
                # Build-tool-only issues can't be fixed here (they come with the Android Gradle
                # Plugin and are fixed by updating it, which the outdated check reports), so
                # they're listed for information but don't count as findings.
                if ships:
                    findings.append(f"Vulnerability {vuln['id']} in {g}:{a}:{v}")
    return vulns, len(coords)


def latest_github(repo):
    """The latest release's tag, or else the highest stable-looking tag."""
    try:
        return gh_api(f"/repos/{repo}/releases/latest")["tag_name"]
    except Exception:
        pass
    try:
        tags = [t["name"] for t in gh_api(f"/repos/{repo}/tags?per_page=100")]
        tags = [t for t in tags if re.fullmatch(r"v?\d+(\.\d+)*", t)]
        return max(tags, key=lambda t: vkey(t.lstrip("v"))) if tags else None
    except Exception:
        return None


def check_ios_and_syncthing(findings, rows):
    items = []
    v = read("android/syncthing.version").strip()
    if v:
        items.append(("Syncthing (both apps, android/syncthing.version)", v, latest_github("syncthing/syncthing")))
    for f in sorted(glob.glob("ios/**/Package.swift", recursive=True)):
        for m in re.finditer(r'\.package\(url:\s*"https://github\.com/([\w.\-]+/[\w.\-]+?)(?:\.git)?",\s*from:\s*"([^"]+)"', read(f)):
            repo, current = m.groups()
            items.append((f"{repo} (Swift package, from: in {f})", current, latest_github(repo)))
    for name, current, latest in items:
        if latest is None:
            rows.append((name, current, "?", "couldn't check"))
        elif vkey(latest.lstrip("v")) > vkey(current.lstrip("v")):
            rows.append((name, current, latest, "⬆ update available"))
            findings.append(f"{name}: {current} → {latest}")
        else:
            rows.append((name, current, latest, "✓ current"))


def check_govulncheck(findings, path):
    """govulncheck -format json output: a stream of objects ({"osv": ...}, {"finding": ...}).
    Returns (called, imported_only, error): called = [(id, module@version, fixed, summary)]."""
    if not path:
        return None, 0, None
    text = read(path)
    if not text.strip():
        return None, 0, "govulncheck didn't run (see build-logs)"
    dec, i, osv, found = json.JSONDecoder(), 0, {}, {}
    try:
        while True:
            while i < len(text) and text[i].isspace():
                i += 1
            if i >= len(text):
                break
            obj, i = dec.raw_decode(text, i)
            if "osv" in obj:
                osv[obj["osv"]["id"]] = obj["osv"].get("summary", "")
            elif "finding" in obj:
                fnd = obj["finding"]
                trace = fnd.get("trace") or [{}]
                level = 2 if trace[0].get("function") else 1
                key = fnd["osv"]
                prev = found.get(key)
                if not prev or level > prev[0]:
                    found[key] = (level, f"{trace[0].get('module', '?')}@{trace[0].get('version', '?')}", fnd.get("fixed_version", ""))
    except ValueError as e:
        return None, 0, f"couldn't read govulncheck's output: {e}"
    called = sorted((k, mv, fixed, osv.get(k, "")) for k, (lvl, mv, fixed) in found.items() if lvl == 2)
    for k, mv, fixed, _ in called:
        findings.append(f"Syncthing: {k} in {mv}")
    return called, sum(1 for lvl, _, _ in found.values() if lvl < 2), None


def check_code_scanning(findings):
    if not REPO:
        return None
    try:
        alerts = gh_api(f"/repos/{REPO}/code-scanning/alerts?state=open&per_page=100")
    except urllib.error.HTTPError as e:
        return f"couldn't read code-scanning alerts ({e.code})"
    out = []
    for a in alerts:
        rule = a.get("rule", {})
        loc = a.get("most_recent_instance", {}).get("location", {})
        out.append((rule.get("security_severity_level") or rule.get("severity") or "?",
                    rule.get("description") or rule.get("id"), f"{loc.get('path')}:{loc.get('start_line')}",
                    a.get("html_url")))
        findings.append(f"Code scanning: {rule.get('id')} at {loc.get('path')}")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="report.md")
    ap.add_argument("--deps", action="append", default=[])
    ap.add_argument("--govulncheck", default="")
    args = ap.parse_args()

    findings = []
    tool_rows, action_rows = [], []
    check_build_tools(findings, tool_rows)
    check_actions(findings, action_rows)
    other_rows = []
    check_ios_and_syncthing(findings, other_rows)
    go_called, go_imported, go_error = check_govulncheck(findings, args.govulncheck)
    try:
        vulns, scanned = check_osv(findings, args.deps)
        osv_error = None
    except Exception as e:
        vulns, scanned, osv_error = [], 0, str(e)
    alerts = check_code_scanning(findings)

    lines = ["# Dependency & security report", ""]
    lines.append(f"**{len(findings)} finding(s).**" if findings else "**All clear.** Nothing outdated or vulnerable found.")
    lines += ["", "## Build tools and libraries", "", "| Name | Current | Latest stable | Status |", "|---|---|---|---|"]
    lines += [f"| `{n}` | {c} | {l} | {s} |" for n, c, l, s in tool_rows]
    lines += ["", "## iPhone app and Syncthing", "", "| Name | Current | Latest | Status |", "|---|---|---|---|"]
    lines += [f"| `{n}` | {c} | {l} | {s} |" for n, c, l, s in other_rows]
    lines += ["", "### Syncthing's Go code (govulncheck)", ""]
    if go_error:
        lines.append(f"⚠ {go_error}")
    elif go_called is None:
        lines.append("Not checked.")
    else:
        lines += [f"- **{k}** in `{mv}`" + (f", fixed in {fx}" if fx else "") + (f": {sm}" if sm else "") + f" (https://pkg.go.dev/vuln/{k})"
                  for k, mv, fx, sm in go_called]
        if not go_called:
            lines.append("None that Syncthing's code calls.")
        if go_imported:
            lines.append(f"({go_imported} more in modules or packages it uses, in code it never calls: not counted.)")
    lines += ["", "## GitHub Actions", "", "| Action | Runtime | Latest release | Status |", "|---|---|---|---|"]
    lines += [f"| `{n}` | {rt} | {l} | {s} |" for n, rt, l, s in action_rows]
    lines += ["", "## Known vulnerabilities (OSV)", ""]
    if osv_error:
        lines.append(f"⚠ Couldn't query OSV: {osv_error}")
    elif not scanned:
        lines.append("No resolved dependency list was provided.")
    elif vulns:
        lines += [f"- **{vid}** in `{coord}` ({where}): https://osv.dev/vulnerability/{vid}" for coord, vid, where in vulns]
    else:
        lines.append(f"None in {scanned} resolved dependencies.")
    lines += ["", "## Code scanning (CodeQL)", ""]
    if alerts is None:
        lines.append("Not checked.")
    elif isinstance(alerts, str):
        lines.append(alerts)
    elif alerts:
        lines += [f"- **{sev}**: {desc} at `{loc}` ({url})" for sev, desc, loc, url in alerts]
    else:
        lines.append("No open alerts.")

    report = "\n".join(lines) + "\n"
    with open(args.out, "w") as f:
        f.write(report)
    print(report)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(report)
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a") as f:
            f.write(f"findings={len(findings)}\n")


if __name__ == "__main__":
    sys.exit(main())
