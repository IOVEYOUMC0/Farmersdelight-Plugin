"""Check the written public API signatures for new CraftEngine dependencies outside api.compat.ce."""

import argparse
import re

from check_api_signatures import API_PACKAGE, api_root, package_of, repo_root, signature_lines
from check_api_signatures import strip_comments_and_literals

CE_PACKAGE = "net.momirealms.craftengine."
CE_IMPORT = re.compile(r"\bimport\s+(" + re.escape(CE_PACKAGE) + r"[\w.$*]+)\s*;")
COMPAT_PACKAGE = API_PACKAGE + ".compat.ce"
LEGACY_SIGNATURES = "ce-api-legacy-signatures.txt"


def collect(root):
    signatures = set()
    problems = []
    for path in sorted(api_root(root).rglob("*.java")):
        package = package_of(root, path)
        if package == COMPAT_PACKAGE or package.startswith(COMPAT_PACKAGE + "."):
            continue
        source = strip_comments_and_literals(path.read_text(encoding="utf-8"))
        imports = {match.rsplit(".", 1)[-1] for match in CE_IMPORT.findall(source)}
        if "*" in imports:
            problems.append(f"{path.relative_to(root)}: use explicit CraftEngine type imports")
        for entry in signature_lines(package, source):
            declaration = entry.split("|", 2)[2]
            if CE_PACKAGE in declaration or imports.intersection(re.findall(r"[\w$]+", declaration)):
                signatures.add(entry)
    return signatures, problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--quiet", action="store_true")
    args = parser.parse_args()
    root = repo_root()
    legacy_path = root / "tools" / LEGACY_SIGNATURES
    problems = []
    if legacy_path.is_file():
        legacy = {line.strip() for line in legacy_path.read_text(encoding="utf-8").splitlines() if line.strip()}
    else:
        legacy = set()
        problems.append(f"missing legacy signature baseline: {legacy_path}")
    current, collect_problems = collect(root)
    problems.extend(collect_problems)
    problems.extend(f"new CraftEngine signature outside api.compat.ce: {entry}" for entry in sorted(current - legacy))
    problems.extend(f"stale legacy CraftEngine signature: {entry}" for entry in sorted(legacy - current))
    if not args.quiet:
        print(f"CraftEngine API boundary: {len(legacy)} legacy signatures")
    for problem in problems:
        print(problem)
    print(f"problems: {len(problems)}")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
