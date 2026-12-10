#!/usr/bin/env python3
"""Checks that the docs still agree with the repository. Run from the repo root; exits 1 on any problem.

  python3 scripts/check_docs.py              check the docs
  python3 scripts/check_docs.py --self-test  prove each check catches what it claims to
"""
import pathlib
import re
import sys
import tempfile

ADR_SECTIONS = ["## Context and Problem Statement", "## Decision Outcome", "Consequences", "## Confirmation"]
REPO_PATH = re.compile(r"`((?:app|shared|server|docs|gradle|scripts|\.github)/[^`\s*]+)`")
TEST_NAME = re.compile(r"`([A-Z][A-Za-z0-9]*Test)(?:\.([A-Za-z0-9_]+))?`")
LINK = re.compile(r"\[[^\]]*\]\(([^)\s]+)\)")
COUNT_CLAIM = re.compile(r"(\d+) tests, 0 failed \((\d+) shared, (\d+) server, (\d+) app\)")
RESULTS = {"shared": "shared/build/test-results/jvmTest", "server": "server/build/test-results/test",
           "app": "app/build/test-results/testDebugUnitTest"}


def docs(root):
    return [root / "README.md", *sorted((root / "docs").rglob("*.md"))]


def slug(heading):
    return re.sub(r"[^\w\- ]", "", heading.strip().lower()).replace(" ", "-")


def anchors(path):
    return {slug(line.lstrip("#")) for line in path.read_text().splitlines() if line.startswith("#")}


def check_adrs(root):
    adr_dir = root / "docs" / "adr"
    index = (adr_dir / "README.md").read_text()
    for adr in sorted(adr_dir.glob("ADR-*.md")):
        text = adr.read_text()
        if f"]({adr.name})" not in index:
            yield f"{adr.name} is not listed in docs/adr/README.md"
        if not re.match(r"---\nstatus: \w+\ndate: \d{4}-\d{2}-\d{2}\n---", text):
            yield f"{adr.name} lacks front matter with status and date"
        for section in ADR_SECTIONS:
            if not re.search(rf"^#{{2,3}} ?{re.escape(section.lstrip('# '))}\s*$", text, re.M):
                yield f"{adr.name} lacks the section '{section}'"


def check_audit_ids(root):
    for path in sorted((root / "docs" / "quality").glob("ux-audit-*.md")):
        rows = [line for line in path.read_text().splitlines() if re.match(r"\| [A-Z]+-\d+ \|", line)]
        ids = [row.split("|")[1].strip() for row in rows]
        for dup in sorted({i for i in ids if ids.count(i) > 1}):
            yield f"{path.name}: {dup} appears in more than one row"
        numbers = sorted({int(i.split("-")[1]) for i in ids})
        for gap in sorted(set(range(1, numbers[-1] + 1)) - set(numbers)) if numbers else []:
            yield f"{path.name}: no row for number {gap:02d}"
        for row in rows:
            if not row.strip().strip("|").split("|")[-1].strip():
                yield f"{path.name}: {row.split('|')[1].strip()} has no status"


def check_links(root):
    for path in docs(root):
        for target in LINK.findall(path.read_text()):
            if re.match(r"[a-z]+:", target):
                continue
            file_part, _, anchor = target.partition("#")
            resolved = (path.parent / file_part).resolve() if file_part else path
            name = path.relative_to(root)
            if not resolved.exists():
                yield f"{name}: link to {target} points at nothing"
            elif anchor and resolved.suffix == ".md" and anchor not in anchors(resolved):
                yield f"{name}: link to {target} names a heading that doesn't exist"


def check_named_code(root):
    sources = [p for p in root.glob("*/src/**/*.kt") if "/build/" not in str(p)]
    for path in docs(root):
        text, name = path.read_text(), path.relative_to(root)
        for repo_path in REPO_PATH.findall(text):
            plain = re.sub(r":[\d,\-]+$", "", repo_path)
            if "..." not in plain and not (root / plain).exists():
                yield f"{name}: `{repo_path}` doesn't exist"
        for test, member in TEST_NAME.findall(text):
            files = [p for p in sources if p.name == f"{test}.kt"]
            if not files:
                yield f"{name}: test class {test} doesn't exist"
            elif member and not any(member in f.read_text() for f in files):
                yield f"{name}: {test} has no case named {member}"


def check_placeholders(root):
    for path in docs(root):
        for number, line in enumerate(path.read_text().splitlines(), 1):
            if re.search(r"\{\{|\bTODO\b|\bTBD\b", line):
                yield f"{path.relative_to(root)}:{number} has a placeholder"


def check_test_counts(root):
    counts = {}
    for module, directory in RESULTS.items():
        reports = list((root / directory).glob("*.xml"))
        if not reports:
            return  # tests haven't run here, so there is nothing to compare against
        counts[module] = sum(int(re.search(r'<testsuite[^>]*\stests="(\d+)"', r.read_text()).group(1)) for r in reports)
    actual = (sum(counts.values()), counts["shared"], counts["server"], counts["app"])
    for path in docs(root):
        for claim in COUNT_CLAIM.findall(path.read_text()):
            if tuple(map(int, claim)) != actual:
                yield (f"{path.relative_to(root)} claims {claim[0]} tests ({claim[1]} shared, {claim[2]} server, "
                       f"{claim[3]} app), the latest run has {actual[0]} ({actual[1]}, {actual[2]}, {actual[3]})")


CHECKS = [check_adrs, check_audit_ids, check_links, check_named_code, check_placeholders, check_test_counts]


def problems(root):
    return [f"{check.__name__.removeprefix('check_')}: {p}" for check in CHECKS for p in check(root)]


def self_test():
    with tempfile.TemporaryDirectory() as tmp:
        root = pathlib.Path(tmp)
        (root / "docs" / "adr").mkdir(parents=True)
        (root / "docs" / "quality").mkdir()
        (root / "app" / "src" / "test").mkdir(parents=True)
        (root / "app" / "src" / "test" / "CartTest.kt").write_text("fun reprice() {}")
        good_adr = "---\nstatus: accepted\ndate: 2026-12-10\n---\n\n# A\n\n## Context and Problem Statement\n\n" \
                   "## Decision Outcome\n\n### Consequences\n\n## Confirmation\n"
        (root / "docs" / "adr" / "ADR-0001-a.md").write_text(good_adr)
        (root / "docs" / "adr" / "README.md").write_text("[ADR-0001](ADR-0001-a.md)\n")
        (root / "docs" / "quality" / "ux-audit-2026-12.md").write_text(
            "## Findings\n\n| FOOD-01 | x | Fixed |\n| FOOD-02 | y | Roadmap |\n")
        (root / "README.md").write_text("See [findings](docs/quality/ux-audit-2026-12.md#findings) and `CartTest.reprice`.\n")
        assert problems(root) == [], problems(root)

        (root / "docs" / "adr" / "ADR-0002-b.md").write_text(good_adr.replace("## Confirmation\n", ""))
        (root / "docs" / "quality" / "ux-audit-2026-12.md").write_text(
            "| FOOD-01 | x | Fixed |\n| FOOD-01 | x | Fixed |\n| FOOD-03 | y | |\n")
        (root / "README.md").write_text(
            "[a](docs/nowhere.md) [b](docs/adr/README.md#missing) `app/src/Gone.kt:12` `NoSuchTest` "
            "`CartTest.rename` {{VERIFICATION}}\n| `x` | 5 tests, 0 failed (1 shared, 1 server, 3 app) |\n")
        for module, directory in RESULTS.items():
            (root / directory).mkdir(parents=True)
            (root / directory / "TEST-x.xml").write_text('<testsuite tests="2"/>')
        found = "\n".join(problems(root))
        for expected in ["ADR-0002-b.md is not listed", "lacks the section '## Confirmation'",
                         "FOOD-01 appears in more than one row", "no row for number 02", "FOOD-03 has no status",
                         "docs/nowhere.md points at nothing", "#missing names a heading",
                         "`app/src/Gone.kt:12` doesn't exist", "test class NoSuchTest", "no case named rename",
                         "has a placeholder", "the latest run has 6 (2, 2, 2)"]:
            assert expected in found, f"missed: {expected}\n{found}"
    print("self-test: every check caught its planted problem, and a clean tree passed")


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        self_test()
        sys.exit(0)
    found = problems(pathlib.Path.cwd())
    print("\n".join(found) if found else "docs agree with the repository")
    sys.exit(1 if found else 0)
