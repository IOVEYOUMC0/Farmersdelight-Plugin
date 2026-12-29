"""Runs every repository contract check, the self-tests of those checks, and the verification matrix check.

Usage: python tools/run_all_checks.py [--quiet] [--source-only | --matrix-dir DIR --evidence-dir DIR]

Each step runs in the directory it needs: the contract checks and the matrix check in this module (the matrix
check finds the repository from its own path, so the working directory only has to be somewhere sensible), and
the self-tests in tools (so they can import the support module). The exit status is non-zero when any step
failed, so the whole set can be a single build gate.
"""

import argparse
import os
import subprocess
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
MODULE = TOOLS.parent

CHECKS = (
    ("strip_ce_comments.py", ["--check"]),
    ("meal_icons.py", ["--check"]),
    ("check_lang_keys.py", ["--quiet"]),
    ("check_api_boundary.py", ["--quiet"]),
    ("check_ce_api_boundary.py", ["--quiet"]),
    ("check_api_signatures.py", ["--quiet"]),
    ("check_error_handling.py", ["--quiet"]),
    ("check_config_paths.py", ["--quiet"]),
    ("check_duplicate_yaml_keys.py", ["--quiet"]),
    ("check_block_state_occupancy.py", ["--quiet"]),
    ("check_pack_client_keys.py", ["--quiet"]),
    ("check_behavior_keys.py", ["--quiet"]),
    ("check_addon_config_keys.py", ["--quiet"]),
    ("check_comment_tags.py", ["--quiet"]),
)


def run(label: str, command: list, cwd: Path, quiet: bool) -> bool:
    result = subprocess.run([sys.executable, *command], cwd=str(cwd), capture_output=True, text=True, encoding="utf-8",
                            env={**os.environ, "PYTHONUTF8": "1"})
    ok = result.returncode == 0
    print(f"[{'PASS' if ok else 'FAIL'}] {label}" + ("" if ok else f"  (exit {result.returncode})"))
    output = (result.stdout or "") + (result.stderr or "")
    if not ok:
        for line in [row for row in output.splitlines() if row.strip()][-8:]:
            print(f"        {line}")
    elif not quiet:
        summary = [row for row in output.splitlines() if "problems:" in row]
        for line in summary[:2]:
            print(f"        {line.strip()}")
    return ok


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--quiet", action="store_true", help="only print each step's verdict")
    parser.add_argument("--source-only", action="store_true", help="check source contracts in a standalone checkout")
    parser.add_argument("--matrix-dir", type=Path, help="directory containing verification.md")
    parser.add_argument("--evidence-dir", type=Path, help="directory containing the round manifest(s)")
    args = parser.parse_args()
    if args.source_only and (args.matrix_dir is not None or args.evidence_dir is not None):
        parser.error("--source-only cannot be combined with verification record directories")
    if not args.source_only and (args.matrix_dir is None or args.evidence_dir is None):
        parser.error("the full gate requires both --matrix-dir and --evidence-dir (or pass --source-only)")

    siblings = ["BarbequesDelight", "BrewinAndChewin", "CrabbersDelight", "EndsDelight", "FruitsDelightPlugin",
                "FDAddonTemplate", "VillagersDelight"]
    missing = [name for name in siblings if not (MODULE.parent / name).is_dir()]
    if missing:
        print("[SCOPE] Missing sibling repositories are not checked: " + ", ".join(missing))

    steps = [(f"check {script} {' '.join(extra)}", [str(TOOLS / script), *extra], MODULE)
             for script, extra in CHECKS]
    steps.append(("self-test tools/test_checks.py", ["-m", "unittest", "test_checks", "test_test_results"], TOOLS))
    steps.append(("addon test kit", ["-m", "unittest", "tools.tests.test_addon_testkit"], MODULE))
    if args.source_only:
        print("[SCOPE] Source contracts only. Verification matrix and evidence are outside this run.")
    else:
        matrix_dir = args.matrix_dir.resolve()
        evidence_dir = args.evidence_dir.resolve()
        steps.extend([
            ("verification evidence", [str(TOOLS / "check_verification_evidence.py"),
                                       "--dir", str(evidence_dir)], MODULE),
            ("verification matrix", [str(TOOLS / "check_verification_matrix.py"),
                                     "--dir", str(matrix_dir)], MODULE),
        ])

    failures = [label for label, command, cwd in steps if not run(label, command, cwd, args.quiet)]

    tail = "" if not failures else "  <-- " + ", ".join(failures)
    print(f"\n{len(steps) - len(failures)}/{len(steps)} steps passed{tail}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
