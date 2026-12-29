"""Self-tests for tools/addon_testkit.py.

Run from the repository root:
    python -m unittest tools.tests.test_addon_testkit -v
"""
from __future__ import annotations

import contextlib
import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "tools" / "addon_testkit.py"
sys.path.insert(0, str(SCRIPT.parent))
import addon_testkit as kit
sys.path.pop(0)

VALID_JAVA = """package com.example.addon;
import com.huidu.farmersdelight.api.FarmersDelightApi;
public final class Addon {
    public int version() { return FarmersDelightApi.get().apiVersion(); }
}
"""
DEPRECATED_JAVA = """package com.example.addon;
import com.huidu.farmersdelight.api.util.CeItemInterop;
public final class Addon { Object interop() { return CeItemInterop; } }
"""
INVALID_JAVA = """package com.example.addon;
import com.huidu.farmersdelight.FarmersDelightPlugin;
public final class Addon {
    FarmersDelightPlugin plugin;
}
"""
MANIFEST = """name: TestAddon
version: '1.0.0'
api-version: '1.21.5'
dependencies:
  server:
    FarmersDelight:
      load: BEFORE
      required: true
      join-classpath: true
"""


class AddonTestkitSelfTest(unittest.TestCase):
    def run_kit(self, java: str, manifest: str | None = MANIFEST) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory(prefix="fd-addon-test-") as directory:
            root = Path(directory)
            source = root / "src" / "main" / "java" / "com" / "example" / "addon" / "Addon.java"
            source.parent.mkdir(parents=True)
            source.write_text(java, encoding="utf-8")
            if manifest is not None:
                resources = root / "src" / "main" / "resources"
                resources.mkdir(parents=True)
                (resources / "paper-plugin.yml").write_text(manifest, encoding="utf-8")
            return subprocess.run([sys.executable, str(SCRIPT), str(root), "--skip-build"],
                                  text=True, capture_output=True, timeout=60)

    def test_valid_addon_passes(self) -> None:
        result = self.run_kit(VALID_JAVA)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_internal_import_fails(self) -> None:
        result = self.run_kit(INVALID_JAVA)
        self.assertEqual(1, result.returncode)
        self.assertIn("api-boundary", result.stdout)

    def test_deprecated_api_fails(self) -> None:
        result = self.run_kit(DEPRECATED_JAVA)
        self.assertEqual(1, result.returncode)
        self.assertIn("deprecated-api", result.stdout)

    def test_missing_dependency_fails(self) -> None:
        result = self.run_kit(VALID_JAVA, "name: TestAddon\n")
        self.assertEqual(1, result.returncode)
        self.assertIn("paper-dependency", result.stdout)

    def test_missing_feature_gate_fails(self) -> None:
        result = self.run_kit("package com.example.addon;\npublic class Addon {}\n")
        self.assertEqual(1, result.returncode)
        self.assertIn("feature-gate", result.stdout)


class SmokeTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="fd-smoke-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.source = self.root / "source"
        self.addon = self.root / "addon"
        self.server = self.source / "shiroha.jar"
        self.source.mkdir()
        (self.source / "eula.txt").write_text("eula=true\n")
        (self.source / "server.properties").write_text(
            "server-ip=0.0.0.0\nrcon.password=private\nlevel-name=../shared\nenable-query=true\n")
        self.resources = self.addon / "src/main/resources"
        self.resources.mkdir(parents=True)
        (self.resources / "paper-plugin.yml").write_text(MANIFEST)
        (self.addon / "gradle").mkdir()
        (self.addon / "gradle/version.properties").write_text("version=1.0.0\n")
        with ZipFile(self.server, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Main-Class: TestServer\n")
        self.jar(self.addon / "build/libs/addon.jar", "TestAddon", "1.0.0")
        self.ce = self.source / "plugins/craft-engine-test.jar"
        self.fd = self.source / "plugins/farmersdelight-1.1.0.jar"
        self.jar(self.ce, "CraftEngine", "26.12")
        self.jar(self.fd, "FarmersDelight", kit._project_version(ROOT) or "1.1.0")

    @staticmethod
    def jar(path, name, version):
        path.parent.mkdir(parents=True, exist_ok=True)
        with ZipFile(path, "w") as jar:
            jar.writestr("paper-plugin.yml", f"name: {name}\nversion: '{version}'\nmain: example.Main\n")
            jar.writestr("example/Main.class", b"test")

    def smoke(self, **kwargs):
        return kit.check_server_smoke(self.addon, self.source, "java", None, None, None, 15, **kwargs)

    def test_smoke_uses_only_private_workspaces_and_loopback(self):
        existing = self.addon / "build/addon-testkit-smoke"
        existing.mkdir()
        marker = existing / "owned-by-another-user"
        marker.write_text("keep")
        directories = []

        def run(command, workdir, log_path, port, plugins, timeout):
            directories.append(workdir)
            props = dict(t.split("=", 1) for t in (workdir / "server.properties").read_text().splitlines())
            self.assertEqual(str(port), props["server-port"])
            self.assertEqual("127.0.0.1", props["server-ip"])
            self.assertEqual("true", props["online-mode"])
            self.assertEqual("true", props["white-list"])
            self.assertEqual("false", props["enable-query"])
            self.assertEqual("false", props["enable-rcon"])
            self.assertNotIn("rcon.password", props)
            self.assertEqual("smoke-world", props["level-name"])
            self.assertEqual({"TestAddon", "FarmersDelight", "CraftEngine"}, set(plugins))
            self.assertTrue((workdir / "eula.txt").is_file())
            self.assertNotIn(self.source, workdir.parents)
            return None

        with mock.patch.object(kit, "_run_server", side_effect=run):
            for _ in range(2):
                result = self.smoke()
                self.assertTrue(result.ok, result.detail)
                self.assertIn(kit._sha256(self.ce), result.detail)
        self.assertNotEqual(*directories)
        self.assertFalse(any(p.exists() for p in directories))
        self.assertEqual("keep", marker.read_text())
        self.assertIn("private", (self.source / "server.properties").read_text())

    def test_exclude_non_runtime_artifacts_and_refuse_renamed_debug_jar(self):
        for name in ("farmersdelight-plugin-1.1.0.jar", "farmersdelight-1.1.0-debug.jar",
                     "farmersdelight-1.1.0-sources.jar", "farmersdelight-1.1.0-api.jar"):
            (self.fd.parent / name).write_bytes(b"not a runtime")
        with mock.patch.object(kit, "_run_server", return_value=None) as launch:
            self.assertTrue(self.smoke().ok)
            with ZipFile(self.fd, "a") as jar:
                jar.writestr("com/huidu/farmersdelight/debug/DebugArguments.class", b"debug")
            self.assertIn("regular runtime", self.smoke().detail)
            self.jar(self.fd, "FarmersDelight", kit._project_version(ROOT) or "1.1.0")
            with ZipFile(self.fd.with_name("farmersdelight-other.jar"), "w") as jar:
                jar.writestr("metadata", b"other")
            self.assertIn("--fd-jar", self.smoke().detail)
            launch.assert_called_once()

    def test_preflight_rejects_wrong_inputs_without_launch(self):
        with mock.patch.object(kit.subprocess, "Popen") as start:
            self.assertFalse(self.smoke(pins={"ce": "0" * 64}).ok)
            self.assertFalse(self.smoke(log_path=self.source / "console.log").ok)
            log = self.root / "owned.log"
            log.write_text("keep")
            self.assertFalse(self.smoke(log_path=log).ok)
            self.assertEqual("keep", log.read_text())
            (self.source / "eula.txt").write_text("eula=false\n")
            self.assertFalse(self.smoke().ok)
            (self.source / "eula.txt").write_text("eula=true\n")
            other = self.source / "paper-other.jar"
            other.write_bytes(b"other")
            self.assertFalse(self.smoke().ok)
            other.unlink()
            self.jar(self.addon / "build/libs/addon.jar", "TestAddon", "0.9.0")
            self.assertFalse(self.smoke().ok)
            self.jar(self.addon / "build/libs/addon.jar", "Other", "1.0.0")
            self.assertFalse(self.smoke().ok)
            self.jar(self.addon / "build/libs/addon.jar", "TestAddon", "1.0.0")
            self.jar(self.fd, "FarmersDelight", "0.8.0")
            self.assertFalse(self.smoke().ok)
            self.fd.write_bytes(b"not a jar")
            self.assertFalse(self.smoke().ok)
            start.assert_not_called()

    def test_build_failure_cannot_run_an_old_jar(self):
        (self.addon / "src/main/java").mkdir()
        (self.addon / "src/main/java/Addon.java").write_text(VALID_JAVA)
        with mock.patch.object(kit, "run_gradle", return_value=kit.Check("build", False)), \
                mock.patch.object(kit, "check_server_smoke") as smoke, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, kit.main([str(self.addon), "--smoke", "--server-dir", str(self.source)]))
            smoke.assert_not_called()

    def test_only_trusted_cache_files_and_selected_builtin_resources(self):
        mojang = self.source / "cache/mojang_26.3.jar"
        mojang.parent.mkdir()
        mojang.write_bytes(b"cached")
        with ZipFile(self.server, "a") as jar:
            jar.writestr("META-INF/download-context", f"{kit._sha256(mojang)}\tunused\t{mojang.name}\n")
        libs = self.source / "plugins/CraftEngine/libs"
        libs.mkdir(parents=True)
        (libs / "driver.jar").write_bytes(b"driver")
        (libs / "private.txt").write_text("do not copy")
        (libs.parent / "config.yml").write_text("private settings")
        with ZipFile(self.ce, "a") as jar:
            jar.writestr("config.yml", "block:\n  serverside-blocks: 2000\n")
            for pack in ("internal", "default_templates", "default_assets", "default_feature_populator"):
                jar.writestr(f"resources/{pack}/pack.yml", "enable: true")
            jar.writestr("resources/internal/_index.json", "{}")

        def verify(command, workdir, *args):
            ce = workdir / "plugins/CraftEngine"
            self.assertEqual(b"cached", (workdir / "cache" / mojang.name).read_bytes())
            self.assertEqual(b"driver", (ce / "libs/driver.jar").read_bytes())
            self.assertFalse((ce / "libs/private.txt").exists())
            self.assertEqual("block:\n  serverside-blocks: 8000\n", (ce / "config.yml").read_text())
            resources = {p.relative_to(ce).as_posix() for p in (ce / "resources").rglob("*") if p.is_file()}
            self.assertEqual({"resources/internal/pack.yml", "resources/default_templates/pack.yml"}, resources)

        with mock.patch.object(kit, "_run_server", side_effect=verify) as launch:
            result = self.smoke(reuse_cache=True, ce_profile="fd")
            self.assertTrue(result.ok, result.detail)
            mojang.write_bytes(b"changed")
            self.assertFalse(self.smoke(reuse_cache=True).ok)
            with ZipFile(self.ce, "a") as jar:
                jar.writestr("resources/../../escape", "untrusted")
            self.assertFalse(self.smoke(ce_profile="fd").ok)
            launch.assert_called_once()
        self.assertEqual("private settings", (libs.parent / "config.yml").read_text())


class LifecycleTest(unittest.TestCase):
    startup = ("[12:34:56] [Server thread/INFO]: Starting Minecraft server on 127.0.0.1:25566\n"
               "[12:34:56 INFO]: [Addon] Enabling Addon v1.0\n"
               "[12:34:57 INFO]: Done (1.4s)! For help, type \"help\"\n")
    shutdown = "[12:34:58 INFO]: Stopping server\n[12:34:58 INFO]: [Addon] Disabling Addon v1.0\n"

    def run_child(self, start=None, stop=None, exit_code=0, wait=True):
        program = ("import sys\n"
                   f"print({self.startup if start is None else start!r}, flush=True)\n"
                   + ("assert input() == 'stop'\n" if wait else "")
                   + f"print({self.shutdown if stop is None else stop!r}, flush=True)\n"
                   + f"sys.exit({exit_code})")
        with tempfile.TemporaryDirectory(prefix="fd-process-") as directory, \
                mock.patch.object(kit, "SETTLE_SECONDS", 0.05):
            root = Path(directory)
            log = root / "out.log"
            failure = kit._run_server([sys.executable, "-B", "-c", program], root, log,
                                      25566, {"Addon": "1.0"}, 2)
            if wait:
                self.assertIn(self.shutdown if stop is None else stop, log.read_text())
            return failure

    def test_clean_stop_and_exact_enable(self):
        self.assertIsNone(self.run_child())
        for bad in ("Loading Addon v1.0", "Disabling Addon v1.0", "Enabling Addon v1.01"):
            with self.subTest(bad=bad):
                self.assertTrue(self.run_child(self.startup.replace("Enabling Addon v1.0", bad)))
        self.assertTrue(self.run_child(self.startup.replace("127.0.0.1", "*")))

    def test_errors_before_and_after_stop_are_fatal(self):
        for line in ("[Server thread/ERROR]: enable failed", "[ERROR] UnsupportedClassVersionError", "SEVERE: failed",
                     "[11:00:00 ERROR]: build.zip", "[Addon] Disabling Addon v1.0"):
            with self.subTest(line=line):
                self.assertTrue(self.run_child(self.startup + line))
        self.assertTrue(self.run_child(stop=self.shutdown + "[Server thread/ERROR]: save failed"))
        self.assertTrue(self.run_child(stop=""))
        self.assertTrue(self.run_child(exit_code=3))
        self.assertTrue(self.run_child(wait=False))
        self.assertTrue(self.run_child(start="", wait=False))

    def test_ce_configuration_failure_after_done_is_not_a_version_notice(self):
        self.assertIsNone(self.run_child(self.startup + "[12:34:57 WARN]: [CraftEngine] Update available"))
        warning = "[12:34:57 WARN]: [CraftEngine] [1] blocks.fd:wild.state - appearance group full"
        self.assertIn("blocks.fd:wild.state", self.run_child(self.startup + warning))

    def test_require_lifecycle_from_the_expected_plugin_at_the_right_time(self):
        self.assertTrue(self.run_child(stop=self.shutdown.replace("[Addon]", "[Other] simulate [Addon]")))
        loading = self.startup.replace("Enabling", "Loading")
        self.assertTrue(self.run_child(loading, stop="[Addon] Enabling Addon v1.0\n" + self.shutdown))
        self.assertTrue(self.run_child(self.startup.replace("[Addon]", "[Other] simulate [Addon]")))

    def test_fd_summary_must_match_both_versions_before_stop(self):
        plugins = {"FarmersDelight": "1.1.0", "CraftEngine": "26.12"}
        startup = self.startup.replace("[Addon] Enabling Addon v1.0",
                                       "[CraftEngine] Enabling CraftEngine v26.12\n"
                                       "[FarmersDelight] Enabling FarmersDelight v1.1.0")
        shutdown = self.shutdown.replace("[Addon] Disabling Addon v1.0",
                                         "[FarmersDelight] Disabling FarmersDelight v1.1.0\n"
                                         "[CraftEngine] Disabling CraftEngine v26.12")
        banner = "[FarmersDelight] FarmersDelight 1.1.0 | CraftEngine 26.12 -- enabled\n"
        with tempfile.TemporaryDirectory(prefix="fd-banner-") as tmp:
            log = Path(tmp) / "server.log"
            for summary in (banner, "", banner.replace("26.12", "26.12.1")):
                log.write_bytes((startup + summary + shutdown).encode())
                failure = kit._check_log(log, 25566, plugins, len((startup + summary).encode()))
                self.assertEqual(summary == banner, failure is None, failure)
            log.write_bytes((startup + banner + shutdown).encode())
            self.assertTrue(kit._check_log(log, 25566, plugins, len(startup.encode())))

    def test_forced_termination_is_a_failure(self):
        with tempfile.TemporaryDirectory(prefix="fd-hung-") as directory, \
                mock.patch.object(kit, "STOP_SECONDS", 0.1), mock.patch.object(kit, "SETTLE_SECONDS", 0):
            root = Path(directory)
            program = f"import time; print({self.startup!r}, flush=True); input(); time.sleep(20)"
            failure = kit._run_server([sys.executable, "-B", "-c", program], root, root / "run.log",
                                      25566, {"Addon": "1.0"}, 2)
            self.assertIn("timeout", failure)


if __name__ == "__main__":
    unittest.main()
