#!/usr/bin/env python3
"""Fiesta safety check: reads Android lint results for the Fiesta apps and writes a plain summary.

Fails the build only for problem types that crash an app on the car:
  NewApi            - code that needs a newer Android than the head unit has (Android 10)
  WrongThread       - screen code run from a background thread
  MissingPermission - something used without the permission it needs
Everything else is listed for information.
"""
import glob, os, sys, xml.etree.ElementTree as ET

CRASHERS = {"NewApi", "WrongThread", "MissingPermission", "ServiceCast", "WrongConstant"}
rows, bad = [], []
for f in sorted(glob.glob("*/build/reports/lint-results-release.xml")):
    app = f.split("/")[0]
    for issue in ET.parse(f).getroot().iter("issue"):
        loc = issue.find("location")
        where = ""
        if loc is not None:
            where = os.path.basename(loc.get("file", "")) + ":" + loc.get("line", "?")
        row = (app, issue.get("severity"), issue.get("id"), where, issue.get("message", "")[:140])
        rows.append(row)
        if issue.get("id") in CRASHERS:
            bad.append(row)

out = ["# Fiesta safety check", ""]
out.append(f"**{len(bad)} crash-type problem(s)**, {len(rows)} lint notes in total.")
out.append("")
if bad:
    out += ["## Must fix (can crash on the car)", "", "| App | Check | Where | What |", "|---|---|---|---|"]
    out += [f"| {a} | {i} | {w} | {m} |" for a, s, i, w, m in bad]
    out.append("")
others = [r for r in rows if r not in bad and r[1] in ("Error", "Fatal")]
if others:
    out += ["## Other errors (worth a look)", "", "| App | Check | Where | What |", "|---|---|---|---|"]
    out += [f"| {a} | {i} | {w} | {m} |" for a, s, i, w, m in others[:80]]
text = "\n".join(out)
print(text)
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    open(summary, "a").write(text + "\n")
sys.exit(1 if bad else 0)
