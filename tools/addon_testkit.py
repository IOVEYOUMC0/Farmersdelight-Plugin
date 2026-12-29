#!/usr/bin/env python3
"""Reusable third-party addon checks for FarmersDelight.

This is the addon test kit: it checks the API boundary, the Paper plugin dependency, the API
feature gate, and (unless --skip-build) runs the addon's Gradle build. With --smoke it also copies
trusted jars into a private directory, checks the loopback server lifecycle, then removes its copy.

Usage:
    python tools/addon_testkit.py ../MyAddon
    python tools/addon_testkit.py ../MyAddon --skip-build
    python tools/addon_testkit.py ../MyAddon --skip-build --smoke --ce-profile fd \
        --server-dir ../test1 --server-jar ../test1/shiroha.jar \
        --fd-jar ../FarmersDelight/build/libs/farmersdelight-<version>.jar

Smoke requires PyYAML and a test server with a previously accepted EULA. Use --log for a new log file.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from zipfile import BadZipFile, ZipFile

FD_API_PREFIX = "com.huidu.farmersdelight.api."
FD_PREFIX = "com.huidu.farmersdelight."
FQCN = re.compile(r"com\.huidu\.farmersdelight\.[A-Za-z0-9_.$]+")
DEPRECATED_API = (
    "com.huidu.farmersdelight.api.block.CraftEngineBlockAccess",
    "com.huidu.farmersdelight.api.registry.ContentRegistration",
    "com.huidu.farmersdelight.api.item.SlotPlaceholder",
    "com.huidu.farmersdelight.api.util.TooltipUtils",
    "com.huidu.farmersdelight.api.util.CeItemInterop",
    "com.huidu.farmersdelight.api.pack.AddonPackSections",
)


class Check:
    def __init__(self, name: str, ok: bool, detail: str = "") -> None:
        self.name = name
        self.ok = ok
        self.detail = detail


def java_sources(root: Path) -> list[Path]:
    source_root = root / "src" / "main" / "java"
    if not source_root.is_dir():
        return []
    return sorted(source_root.rglob("*.java"))


def check_api_boundary(root: Path) -> Check:
    violations: list[str] = []
    for path in java_sources(root):
        text = path.read_text(encoding="utf-8", errors="replace")
        for match in FQCN.finditer(text):
            fqcn = match.group(0)
            if not fqcn.startswith(FD_API_PREFIX):
                violations.append(f"{path.relative_to(root)}: {fqcn}")
    if violations:
        return Check("api-boundary", False, "imports outside api.**: " + "; ".join(violations[:5]))
    return Check("api-boundary", True, "all FarmersDelight references stay inside api.**")


def check_paper_dependency(root: Path) -> Check:
    manifests = list((root / "src" / "main" / "resources").glob("paper-plugin*.yml"))
    if not manifests:
        return Check("paper-dependency", False, "no paper-plugin.yml under src/main/resources")
    for manifest in manifests:
        text = manifest.read_text(encoding="utf-8", errors="replace")
        if "FarmersDelight:" not in text:
            continue
        block = text.split("FarmersDelight:", 1)[1].splitlines()[:8]
        joined = "\n".join(block)
        if "required: true" in joined and "join-classpath: true" in joined:
            return Check("paper-dependency", True, f"{manifest.name} declares FarmersDelight required + join-classpath")
        return Check("paper-dependency", False,
                     f"{manifest.name}: FarmersDelight dependency needs required: true and join-classpath: true")
    return Check("paper-dependency", False, "paper-plugin.yml does not declare the FarmersDelight dependency")


def check_feature_gate(root: Path) -> Check:
    text = "\n".join(path.read_text(encoding="utf-8", errors="replace") for path in java_sources(root))
    if "apiVersion()" in text or "hasFeature(" in text:
        return Check("feature-gate", True, "source uses apiVersion()/hasFeature()")
    return Check("feature-gate", False, "no apiVersion()/hasFeature() gate in addon Java sources")


COMMENT_TAG = re.compile(
    r"</?(?:p|b|i|code|br|ul|ol|li|pre|em|strong)\s*/?>"
    r"|\{@(?:link|linkplain|code|literal|value|inheritDoc|param|return|throws|see|since|deprecated)\b"
)


def check_comment_tags(root: Path) -> Check:
    violations: list[str] = []
    for path in java_sources(root):
        text = path.read_text(encoding="utf-8", errors="replace")
        for number, line in enumerate(text.splitlines(), start=1):
            stripped = line.lstrip()
            if not (stripped.startswith("*") or stripped.startswith("//") or stripped.startswith("/*")):
                continue
            match = COMMENT_TAG.search(line)
            if match:
                violations.append(f"{path.relative_to(root)}:{number}: {match.group(0)}")
    if violations:
        return Check("comment-tags", False,
                     "HTML/Javadoc inline tags belong in prose: " + "; ".join(violations[:5]))
    return Check("comment-tags", True, "comments carry no HTML or Javadoc inline tags")


def check_deprecated_api(root: Path) -> Check:
    violations: list[str] = []
    for path in java_sources(root):
        text = path.read_text(encoding="utf-8", errors="replace")
        for deprecated in DEPRECATED_API:
            if deprecated in text:
                violations.append(f"{path.relative_to(root)}: {deprecated}")
    if violations:
        return Check("deprecated-api", False,
                     "use the compat/neutral replacement: " + "; ".join(violations[:5]))
    return Check("deprecated-api", True, "no deprecated advanced API imports")


def run_gradle(root: Path) -> Check:
    if sys.platform.startswith("win"):
        wrapper = root / "gradlew.bat"
    else:
        wrapper = root / "gradlew"
    if not wrapper.is_file():
        return Check("build", False, f"no Gradle wrapper at {wrapper}")
    command = [str(wrapper), "build", "--no-daemon"]
    try:
        result = subprocess.run(command, cwd=root, text=True, capture_output=True, timeout=1800)
    except (OSError, subprocess.TimeoutExpired) as error:
        return Check("build", False, f"could not run {wrapper}: {error}")
    if result.returncode != 0:
        tail = (result.stderr or result.stdout or "").strip().splitlines()[-8:]
        return Check("build", False, "Gradle build failed: " + " | ".join(tail))
    return Check("build", True, "addon Gradle build passed")


def _find_java(explicit: str | None) -> str:
    if explicit:
        return explicit
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / ("java.exe" if sys.platform.startswith("win") else "java")
        if candidate.is_file():
            return str(candidate)
    found = shutil.which("java")
    if not found:
        raise RuntimeError("java not found; pass --java or set JAVA_HOME")
    return found


SETTLE_SECONDS = 5
STOP_SECONDS = 60
OTHER_ARTIFACT = re.compile(r"-(?:sources|javadoc|api|debug|plain|tests)\.jar$", re.I)


def _select_jar(role: str, explicit: str | None, directory: Path, patterns: tuple[str, ...]) -> Path:
    if explicit:
        path = Path(explicit).resolve()
        if path.is_file() and path.suffix.lower() == ".jar":
            return path
        raise ValueError(f"invalid --{role}-jar: {path}")
    candidates = [p for pattern in patterns for p in directory.glob(pattern)
                  if p.is_file() and not OTHER_ARTIFACT.search(p.name)
                  and not p.name.lower().startswith(("original-", "farmersdelight-plugin-"))]
    if len(candidates) != 1:
        raise ValueError(f"found {len(candidates)} {role} jars in {directory}; specify --{role}-jar")
    return candidates[0]


def _project_version(root: Path) -> str | None:
    path = root / "gradle/version.properties"
    if not path.is_file():
        return None
    versions = re.findall(r"(?m)^version[ \t]*=[ \t]*(\S+)", path.read_text("utf-8-sig"))
    if len(versions) != 1:
        raise ValueError(f"expected one version in {path}")
    return versions[0]


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _copy_verified(source: Path, target: Path, pin: str | None = None) -> str:
    digest = _sha256(source)
    if pin is not None and pin.lower() != digest:
        raise ValueError(f"SHA-256 mismatch for {source.name}")
    with source.open("rb") as src, target.open("xb") as dst:
        shutil.copyfileobj(src, dst)
    if _sha256(target) != digest:
        raise ValueError(f"copy changed for {source.name}")
    return digest


def _descriptor(data: bytes) -> dict:
    try:
        import yaml
    except ImportError as error:
        raise ValueError("--smoke requires PyYAML") from error
    try:
        values = yaml.load(data, Loader=yaml.BaseLoader)
    except yaml.YAMLError as error:
        raise ValueError("invalid plugin descriptor") from error
    name = values.get("name") if isinstance(values, dict) else None
    if not isinstance(name, str) or not re.fullmatch(r"[\w.-]+", name):
        raise ValueError("missing or invalid plugin name")
    return values


def _plugin(path: Path, expected: str | None, version: str | None, entry: str | None = None) -> tuple[str, str]:
    with ZipFile(path) as jar:
        manifest = "paper-plugin.yml" if "paper-plugin.yml" in jar.namelist() else "plugin.yml"
        if jar.namelist().count(manifest) != 1:
            raise ValueError(f"{path.name} needs one plugin descriptor")
        info = _descriptor(jar.read(manifest))
        name, actual = info["name"], info.get("version")
        if expected and name != expected:
            raise ValueError(f"{path.name} declares {name}, expected {expected}")
        if not isinstance(actual, str) or not actual or "$" in actual or (version and version != actual):
            raise ValueError(f"{name} version {actual!r}, expected {version or 'a resolved version'}")
        main = info.get("main", "")
        if entry and entry != main:
            raise ValueError(f"{name} main class does not match the addon source")
        if not isinstance(main, str) or main.replace(".", "/") + ".class" not in jar.namelist():
            raise ValueError(f"{name} main class missing")
        if expected == "FarmersDelight" and any(
                n.startswith("com/huidu/farmersdelight/debug/") for n in jar.namelist()):
            raise ValueError("FD smoke requires the regular runtime jar")
        return name, actual


def _fd_profile(plugins: Path) -> None:
    # Seed the private CE directory from the selected jar, without the two conflicting demo packs.
    destination = plugins / "CraftEngine"
    destination.mkdir(exist_ok=True)
    with ZipFile(plugins / "ce.jar") as jar:
        config = jar.read("config.yml").decode("utf-8")
        config, count = re.subn(r"(?m)^  serverside-blocks: \d+", "  serverside-blocks: 8000", config)
        required = {"resources/internal/pack.yml", "resources/default_templates/pack.yml"}
        if count != 1 or not required.issubset(jar.namelist()):
            raise ValueError("unrecognized CraftEngine layout for --ce-profile fd")
        (destination / "config.yml").write_text(config, encoding="utf-8")
        for entry in jar.infolist():
            name = entry.filename
            if entry.is_dir() or not name.startswith("resources/") or name.endswith("/_index.json"):
                continue
            if name.startswith(("resources/default_assets/", "resources/default_feature_populator/")):
                continue
            if "\\" in name or ":" in name or any(p in ("", ".", "..") for p in name.split("/")):
                raise ValueError("invalid CE resource path")
            target = destination / name
            target.parent.mkdir(parents=True, exist_ok=True)
            with jar.open(entry) as src, target.open("xb") as dst:
                shutil.copyfileobj(src, dst)


def _prepare_jars(root: Path, server_dir: Path, workdir: Path, server_jar: str | None, fd_jar: str | None,
                  addon_jar: str | None, ce_jar: str | None, extra: list[str], pins: dict[str, str],
                  reuse_cache: bool) -> tuple[dict[str, str], list[str]]:
    server = _select_jar("server", server_jar, server_dir,
                         ("paper-*.jar", "purpur-*.jar", "folia-*.jar", "shiroha.jar"))
    launcher = workdir / "server.jar"
    hashes = [f"{server.name}={_copy_verified(server, launcher, pins.get('server'))}"]
    with ZipFile(launcher) as jar:
        if "META-INF/MANIFEST.MF" not in jar.namelist() or b"Main-Class:" not in jar.read("META-INF/MANIFEST.MF"):
            raise ValueError("server jar is not an executable launcher")
        if reuse_cache and "META-INF/download-context" in jar.namelist():
            digest, _, filename = jar.read("META-INF/download-context").decode().strip().split("\t")
            if not re.fullmatch(r"mojang_[\w.-]+\.jar", filename):
                raise ValueError("invalid server cache filename")
            (workdir / "cache").mkdir()
            _copy_verified(server_dir / "cache" / filename, workdir / "cache" / filename, digest)

    source = _descriptor((root / "src/main/resources/paper-plugin.yml").read_bytes())
    addon_version = _project_version(root)
    declared_version = source.get("version")
    if not addon_version and isinstance(declared_version, str) and "$" not in declared_version:
        addon_version = declared_version
    installed = server_dir / "plugins"
    inputs = [
        ("ce", _select_jar("ce", ce_jar, installed, ("craft-engine-*.jar",)), "CraftEngine", None),
        ("fd", _select_jar("fd", fd_jar, installed, ("farmersdelight-*.jar",)), "FarmersDelight",
         _project_version(Path(__file__).resolve().parents[1])),
        ("addon", _select_jar("addon", addon_jar, root / "build/libs", ("*.jar",)), source["name"], addon_version),
    ]
    inputs.extend((f"extra-{i}", Path(path), None, None) for i, path in enumerate(extra))
    plugins = workdir / "plugins"
    plugins.mkdir()
    versions = {}
    for role, path, expected, version in inputs:
        target = plugins / f"{role}.jar"
        hashes.append(f"{role}:{path.name}={_copy_verified(path, target, pins.get(role))}")
        name, actual = _plugin(target, expected, version, source.get("main") if role == "addon" else None)
        if name.casefold() in {n.casefold() for n in versions}:
            raise ValueError(f"duplicate plugin {name}")
        versions[name] = actual
    if reuse_cache:
        libs = installed / "CraftEngine/libs"
        for path in libs.rglob("*.jar"):
            if path.resolve() != path.absolute():
                raise ValueError("linked CraftEngine library cache")
            target = plugins / "CraftEngine/libs" / path.relative_to(libs)
            target.parent.mkdir(parents=True, exist_ok=True)
            _copy_verified(path, target)
    return versions, hashes


def _write_server_properties(target: Path) -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    properties = {
        "server-ip": "127.0.0.1", "server-port": port, "online-mode": "true",
        "white-list": "true", "enforce-whitelist": "true", "max-players": 1,
        "enable-rcon": "false", "enable-query": "false", "management-server-enabled": "false",
        "view-distance": 2, "simulation-distance": 2, "spawn-protection": 0,
        "allow-nether": "false", "generate-structures": "false", "level-name": "smoke-world",
        "motd": "fd-addon-testkit",
    }
    target.write_text("".join(f"{k}={v}\n" for k, v in properties.items()), encoding="ascii")
    return port


_ANSI = re.compile(r"\x1b\[[0-9;?]*[a-zA-Z]")
_ERROR = re.compile(r"(?:^|\[|[/ ])(?:ERROR|FATAL|SEVERE)(?:\]|:)|\b(?:UnsupportedClassVersionError|"
                    r"NoClassDefFoundError|Exception in thread|Error occurred while (?:enabling|disabling))\b", re.I)
_PREFIX = re.compile(r"^\[\d\d:\d\d:\d\d(?:\.\d+)?(?: INFO|\] \[[^]\r\n]+/INFO)\]: ")
_DONE = re.compile(r"Done \([\d.,]+s\)!")
_BIND = re.compile(r"Starting Minecraft server on (\S+)")
_CE_ISSUE = re.compile(r"\bWARN(?:ING)?\]: \[CraftEngine\] \[\d+\] .+ - ")


def _message(line: str) -> str:
    return _PREFIX.sub("", line.strip())


def _fd_banner(plugins: dict[str, str]) -> str:
    if "FarmersDelight" not in plugins:
        return ""
    return f"[FarmersDelight] FarmersDelight {plugins['FarmersDelight']} | CraftEngine {plugins['CraftEngine']} "


def _check_log(path: Path, port: int, plugins: dict[str, str], stop_at: int) -> str | None:
    bound = done = stopping = False
    banner = _fd_banner(plugins)
    reported = not banner
    enabled, disabled = set(), set()
    with path.open("rb") as log:
        while raw := log.readline():
            line = _ANSI.sub("", raw.decode("utf-8", errors="replace")).strip()
            if _ERROR.search(line):
                return "server error: " + line[:240]
            if _CE_ISSUE.search(line):
                return "CraftEngine configuration issue: " + line.split(" - ", 1)[0][:240]
            message = _message(line)
            before_stop = log.tell() <= stop_at
            if match := _BIND.fullmatch(message):
                if match[1] != f"127.0.0.1:{port}":
                    return "unexpected listener: " + match[1]
                if done or not before_stop:
                    return "listener appeared after startup"
                bound = True
            if _DONE.match(message):
                if not before_stop or done or not bound or set(plugins) != enabled:
                    return "unexpected server readiness sequence"
                done = True
            if banner and message.startswith(banner) and before_stop and "FarmersDelight" in enabled:
                reported = True
            if message == "Stopping server":
                if before_stop or not done or stopping:
                    return "server stopped before requested shutdown"
                stopping = True
            for name, version in plugins.items():
                if message.startswith(f"[{name}] Enabling "):
                    if done or not before_stop or name in enabled or message != f"[{name}] Enabling {name} v{version}":
                        return f"unexpected {name} enable; expected v{version}"
                    enabled.add(name)
                if message.startswith(f"[{name}] Disabling "):
                    if not stopping:
                        return f"{name} disabled before shutdown"
                    if message == f"[{name}] Disabling {name} v{version}":
                        disabled.add(name)
    if not (bound and done and stopping):
        return "missing loopback listener, Done or Stopping server"
    if not reported:
        return "missing FarmersDelight startup summary for selected FD and CraftEngine versions"
    missing = set(plugins) - (enabled & disabled)
    if missing:
        return "incomplete enable/disable lifecycle: " + ", ".join(sorted(missing))
    return None


def _run_server(command: list[str], workdir: Path, log_path: Path, port: int,
                plugins: dict[str, str], timeout: int) -> str | None:
    # Redirect to a file so startup polling cannot block the child's shutdown output.
    with log_path.open("xb") as output, log_path.open("rb") as log:
        private_tmp = str(workdir / "tmp")
        (workdir / "tmp").mkdir()
        env = dict(os.environ, TMP=private_tmp, TEMP=private_tmp, TMPDIR=private_tmp)
        process = subprocess.Popen(command, cwd=workdir, stdin=subprocess.PIPE, stdout=output,
                                   stderr=subprocess.STDOUT, env=env, bufsize=0)
        try:
            deadline = time.monotonic() + timeout
            ready_at = None
            banner = _fd_banner(plugins)
            reported = not banner
            done = False
            partial = b""
            while time.monotonic() < (ready_at if ready_at is not None else deadline):
                if process.poll() is not None:
                    return f"server exited before stop (exit {process.returncode})"
                chunk = log.readline(65536)
                if not chunk:
                    time.sleep(0.05)
                    continue
                partial += chunk
                if not partial.endswith(b"\n") and len(partial) < 65536:
                    continue
                line = _ANSI.sub("", partial.decode("utf-8", errors="replace"))
                partial = b""
                message = _message(line)
                done |= bool(_DONE.match(message))
                reported |= message.startswith(banner)
                if done and reported and ready_at is None:
                    ready_at = time.monotonic() + SETTLE_SECONDS
                if _ERROR.search(line) or message == "Stopping server":
                    break
            stop_at = log_path.stat().st_size
            assert process.stdin is not None
            try:
                stop_request = b"stop\n"
                if process.stdin.write(stop_request) != len(stop_request):
                    return "incomplete stop request"
            except OSError as error:
                return f"server closed the console before stop: {error}"
            try:
                code = process.wait(timeout=STOP_SECONDS)
            except subprocess.TimeoutExpired:
                return "stop timeout; forced termination"
            if code:
                return f"server exited with code {code}"
            failure = _check_log(log_path, port, plugins, stop_at)
            if ready_at is None and not failure:
                return "startup timeout"
            return failure
        finally:
            if process.poll() is None:
                process.kill()
                process.wait(timeout=10)
            if process.stdin:
                process.stdin.close()


def check_server_smoke(root: Path, server_dir: Path, java: str | None, server_jar: str | None,
                       fd_jar: str | None, addon_jar: str | None, timeout: int, *,
                       ce_jar: str | None = None, extra: list[str] | None = None,
                       pins: dict[str, str] | None = None, reuse_cache: bool = False,
                       log_path: Path | None = None, ce_profile: str = "stock") -> Check:
    details = ""
    try:
        server_dir = server_dir.resolve()
        temp = Path(tempfile.gettempdir()).resolve()
        if timeout <= 0 or temp.is_relative_to(server_dir):
            raise ValueError("use a positive timeout and a temporary directory outside the source server")
        if log_path is not None:
            log_path = log_path.parent.resolve() / log_path.name
            if log_path.is_relative_to(server_dir):
                raise ValueError("--log must be outside the source server")
            details = f"; log={log_path}"
        accepted = [s.strip() for s in (server_dir / "eula.txt").read_text("utf-8-sig").splitlines()
                    if s.strip() and not s.lstrip().startswith("#")]
        if accepted != ["eula=true"]:
            raise ValueError("the authorized source server must already have eula=true")
        java_cmd = _find_java(java)
        with tempfile.TemporaryDirectory(prefix="fd-addon-smoke-", dir=temp) as private:
            workdir = Path(private)
            versions, hashes = _prepare_jars(root, server_dir, workdir, server_jar, fd_jar, addon_jar,
                                             ce_jar, extra or [], pins or {}, reuse_cache)
            details += f"; CE profile={ce_profile}; SHA256 " + ", ".join(hashes)
            if ce_profile == "fd":
                _fd_profile(workdir / "plugins")
            elif ce_profile != "stock":
                raise ValueError("unknown CE profile")
            port = _write_server_properties(workdir / "server.properties")
            (workdir / "eula.txt").write_text(accepted[0] + "\n", encoding="ascii")
            command = [java_cmd, "-Xms512M", "-Xmx2048M", "-Dterminal.jline=false", "-Dterminal.ansi=false",
                       "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", f"-Djava.io.tmpdir={workdir / 'tmp'}",
                       "-jar", "server.jar", "nogui"]
            failure = _run_server(command, workdir, log_path or workdir / "console.log", port, versions, timeout)
            summary = ", ".join(f"{name} v{version}" for name, version in versions.items())
            return Check("server-smoke", not failure, (failure or f"clean start/stop on 127.0.0.1:{port}: {summary}") + details)
    except (OSError, KeyError, ValueError, RuntimeError, BadZipFile, subprocess.SubprocessError) as error:
        return Check("server-smoke", False, str(error) + details)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="FarmersDelight third-party addon checks")
    parser.add_argument("addon", type=Path, help="addon project directory")
    parser.add_argument("--skip-build", action="store_true", help="only run source/manifest checks")
    parser.add_argument("--json", action="store_true", help="print a machine-readable report")
    parser.add_argument("--smoke", action="store_true", help="start an isolated copied server with the addon")
    parser.add_argument("--server-dir", type=Path, help="trusted test server with accepted EULA; read only")
    roles = ("server", "fd", "addon", "ce")
    for role in roles:
        parser.add_argument(f"--{role}-jar", help=f"select one trusted {role} jar (required when ambiguous)")
        parser.add_argument(f"--{role}-sha256", help=f"pin the expected {role} SHA-256")
    parser.add_argument("--plugin-jar", action="append", help="additional trusted plugin jar (repeatable)")
    parser.add_argument("--reuse-cache", action="store_true", help="copy matching launcher cache and trusted CE library jars")
    parser.add_argument("--ce-profile", choices=("stock", "fd"), default="stock",
                        help="fd uses 8000 server states and omits conflicting CE examples in the private copy")
    parser.add_argument("--log", type=Path, help="retain console output in a new file outside the source server")
    parser.add_argument("--java", help="java executable or JAVA_HOME/bin/java")
    parser.add_argument("--timeout", type=int, default=300, help="server startup timeout in seconds")
    args = parser.parse_args(argv)

    root = args.addon.resolve()
    if not root.is_dir():
        print(f"not an addon directory: {root}", file=sys.stderr)
        return 2

    checks = [
        check_api_boundary(root),
        check_deprecated_api(root),
        check_paper_dependency(root),
        check_feature_gate(root),
        check_comment_tags(root),
    ]
    if not args.skip_build:
        checks.append(run_gradle(root))
    if args.smoke:
        if any(not check.ok for check in checks):
            checks.append(Check("server-smoke", False, "blocked by failed prerequisite checks"))
        elif args.server_dir is None:
            checks.append(Check("server-smoke", False, "--smoke requires --server-dir"))
        else:
            pins = {role: getattr(args, role + "_sha256") for role in roles if getattr(args, role + "_sha256") is not None}
            checks.append(check_server_smoke(root, args.server_dir.resolve(), args.java, args.server_jar,
                                             args.fd_jar, args.addon_jar, args.timeout, ce_jar=args.ce_jar,
                                             extra=args.plugin_jar, pins=pins, reuse_cache=args.reuse_cache,
                                             log_path=args.log, ce_profile=args.ce_profile))

    if args.json:
        print(json.dumps([{"name": check.name, "ok": check.ok, "detail": check.detail}
                          for check in checks], ensure_ascii=False, indent=2))
    else:
        for check in checks:
            print(f"[{'PASS' if check.ok else 'FAIL'}] {check.name}: {check.detail}")
    return 0 if all(check.ok for check in checks) else 1


if __name__ == "__main__":
    raise SystemExit(main())
