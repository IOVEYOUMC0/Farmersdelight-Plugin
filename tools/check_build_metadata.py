"""Check the real plugin/API files built by one or more independent plugin checkouts."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile

RELEASE = re.compile(r"(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}(?:-(alpha|beta|rc)\.[1-9]\d*)?", re.ASCII)
CHANNEL = {"alpha": "Alpha", "beta": "Beta", "rc": "RC", None: "Release"}


def require(ok: bool, message: str):
    if not ok:
        raise ValueError(message)


def properties(text: str) -> dict[str, str]:
    return dict(line.split("=", 1) for line in text.splitlines() if "=" in line and not line.startswith("#"))


def commit(root: Path) -> str:
    if not (root / ".git").exists():
        return "unknown"
    try:
        sha = subprocess.check_output(["git", "rev-parse", "--verify", "HEAD"], cwd=root,
                                      text=True, stderr=subprocess.DEVNULL).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"
    return sha[:8]


def artifacts(name: str, version: str, debug: bool):
    if name == "VillagersDelight":
        yield "core", f"villagersdelight-core-{version}.jar", False
        yield "core", f"villagersdelight-core-{version}-api.jar", True
        for module, suffix in (("nms-1.21.5", "1.21.5"), ("nms-1211", "1.21.11"),
                               ("nms-26", "26"), ("nms-263", "26.3")):
            yield module, f"villagersdelight-{version}-{suffix}.jar", False
        yield "launcher", f"villagersdelight-{version}.jar", False
    else:
        suffix = "-debug" if debug and name == "FarmersDelight" else ""
        yield ".", f"{name.lower()}-{version}{suffix}.jar", False
        if name == "FarmersDelight":
            yield ".", f"farmersdelight-plugin-{version}.jar", True
            yield ".", f"farmersdelight-plugin-{version}-api.jar", True


def verify(root: Path, number: str, debug: bool = False, pom: bool = False):
    policy = Path(__file__).resolve().parents[1] / "gradle/plugin-version.gradle.kts"
    require((root / "gradle/plugin-version.gradle.kts").read_text("utf-8") == policy.read_text("utf-8"),
            f"{root} has a different Gradle metadata convention")
    version = properties((root / "gradle/version.properties").read_text("utf-8"))["version"]
    match = RELEASE.fullmatch(version)
    require(match, f"{root} has invalid version {version}")
    channel = CHANNEL[match[1]]
    sha = commit(root)
    descriptor = "src/main/resources/paper-plugin.yml"
    source = root / descriptor if (root / descriptor).is_file() else root / "core" / descriptor
    name = re.search(r"(?m)^name:\s*(\w+)", source.read_text("utf-8"))[1]
    desired = {"Implementation-Title": name, "Implementation-Version": version,
               "Build-Channel": channel, "Build-Number": number, "Git-Commit": sha}
    for module, filename, api in artifacts(name, version, debug):
        path = root / module / "build/libs" / filename
        with ZipFile(path) as jar:
            header = jar.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n ", "")
            attrs = dict(line.split(": ", 1) for line in header.splitlines() if ": " in line)
            for key, value in desired.items():
                require(attrs.get(key) == value, f"{filename}: {key} is {attrs.get(key)}, expected {value}")
            if api:
                require("paper-plugin.yml" not in jar.namelist(), f"{filename}: API jar has a plugin descriptor")
                classes = [f for f in jar.namelist() if f.endswith(".class")]
                prefix = "com/huidu/" + name.lower() + "/api/"
                require(classes and all(f.startswith(prefix) for f in classes), f"{filename}: invalid API contents")
            else:
                paper = jar.read("paper-plugin.yml").decode("utf-8")
                require(re.search(rf"(?m)^name:\s*{re.escape(name)}\s*$", paper), f"{filename}: descriptor name")
                require(re.search(rf"(?m)^version:\s*['\"]?{re.escape(version)}['\"]?\s*$", paper),
                        f"{filename}: descriptor version")
                if name == "FarmersDelight":
                    actual = properties(jar.read("META-INF/farmersdelight/build.properties").decode("ascii"))
                    require(actual == dict(version=version, channel=channel, build=number, commit=sha),
                            f"{filename}: inconsistent runtime metadata {actual}")
                    bundled_sqlite = [entry for entry in jar.namelist()
                                      if entry == "org/sqlite/" or entry.startswith(
                                          ("org/sqlite/", "org/xerial/sqlite-jdbc/"))]
                    driver_service = "META-INF/services/java.sql.Driver"
                    if driver_service in jar.namelist():
                        providers = jar.read(driver_service).decode("utf-8").splitlines()
                        if any(provider.strip().startswith("org.sqlite.") for provider in providers):
                            bundled_sqlite.append(driver_service)
                    if bundled_sqlite:
                        raise ValueError(
                            f"{filename}: bundles server-provided sqlite-jdbc ({bundled_sqlite[0]})")
        print(f"PASS {filename} {channel} build={number} commit={sha}")
    if pom and name == "FarmersDelight":
        doc = ElementTree.parse(root / "build/publications/farmersdelightApi/pom-default.xml")
        coords = [doc.findtext("{*}" + key) for key in ("groupId", "artifactId", "version")]
        require(coords == ["com.huidu.farmersdelight", "farmersdelight-plugin", version], f"Invalid POM {coords}")
        print(f"PASS {':'.join(coords)}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roots", nargs="+", type=Path)
    parser.add_argument("--debug", action="store_true", help="inspect the FD debug variant")
    parser.add_argument("--pom", action="store_true", help="also check the generated FD publication POM")
    default = next((os.environ[key] for key in ("GITHUB_RUN_NUMBER", "CI_PIPELINE_IID", "BUILD_NUMBER")
                    if key in os.environ), "local")
    parser.add_argument("--build-number", default=default, help="same override as Gradle -PbuildNumber")
    args = parser.parse_args()
    try:
        for root in args.roots:
            verify(root, args.build_number, args.debug, args.pom)
    except (OSError, KeyError, ValueError, BadZipFile, ElementTree.ParseError) as failure:
        print(f"FAIL {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
