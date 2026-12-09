#!/usr/bin/env python3
"""Print concise, actionable Gradle/JUnit failures into GitHub Actions logs."""
import argparse
import glob
import os
import re
import xml.etree.ElementTree as ET
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--log", required=True)
    parser.add_argument("--reports", required=True)
    parser.add_argument("--summary", default="")
    args = parser.parse_args()

    sections = ["## Unit-test failure diagnostics", ""]
    failures = []
    total_tests = total_failures = total_errors = total_skipped = 0
    for filename in sorted(glob.glob(str(Path(args.reports) / "TEST-*.xml"))):
        try:
            root = ET.parse(filename).getroot()
        except (ET.ParseError, OSError) as exc:
            failures.append(f"Could not parse {filename}: {exc}")
            continue
        suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
        for suite in suites:
            total_tests += int(suite.attrib.get("tests", 0))
            total_failures += int(suite.attrib.get("failures", 0))
            total_errors += int(suite.attrib.get("errors", 0))
            total_skipped += int(suite.attrib.get("skipped", 0))
            for case in suite.findall("testcase"):
                for node in list(case.findall("failure")) + list(case.findall("error")):
                    message = node.attrib.get("message", "").strip()
                    detail = (node.text or "").strip()
                    failures.append(
                        f"{case.attrib.get('classname', '<class>')}.{case.attrib.get('name', '<test>')} "
                        f"[{node.tag}]: {message}\n{detail[:7000]}"
                    )

    sections.append(
        f"- Tests: **{total_tests}** · Failures: **{total_failures}** · "
        f"Errors: **{total_errors}** · Skipped: **{total_skipped}**"
    )
    sections.append("")
    if failures:
        sections.append("### First failing tests")
        for item in failures[:20]:
            sections.extend(["```text", item, "```", ""])
    else:
        sections.append("No JUnit XML failure report was found. The Gradle log excerpt below should show configuration, compilation, dependency, or test-worker errors.")
        sections.append("")

    log_path = Path(args.log)
    if log_path.exists():
        lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines()
        patterns = re.compile(
            r"(What went wrong|Execution failed|Caused by:|FAILED|FAILURE:|e: file:|error:|Exception|AssertionError|Could not resolve|Could not find)",
            re.IGNORECASE,
        )
        matched = [i for i, line in enumerate(lines) if patterns.search(line)]
        # Include a little context around each match, de-duplicated and capped.
        indexes = set()
        for i in matched[:30]:
            indexes.update(range(max(0, i - 2), min(len(lines), i + 5)))
        sections.append("### Relevant Gradle log lines")
        sections.append("```text")
        if indexes:
            for i in sorted(indexes)[:220]:
                sections.append(f"{i + 1}: {lines[i]}")
        else:
            sections.extend(lines[-100:])
        sections.append("```")
        sections.append("")
        sections.append(f"Full raw log: `{log_path}` (also uploaded as an Actions artifact).")

    output = "\n".join(sections) + "\n"
    print(output)
    if args.summary:
        with open(args.summary, "a", encoding="utf-8") as handle:
            handle.write(output)


if __name__ == "__main__":
    main()
