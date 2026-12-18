"""Exercise the Gradle convention itself with a tiny source archive and no external dependencies."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

from check_build_metadata import properties, require


def run_cases(base: Path):
    repo = Path(__file__).resolve().parents[1]
    wrapper = repo / ("gradlew.bat" if os.name == "nt" else "gradlew")
    (base / "gradle").mkdir()
    shutil.copyfile(repo / "gradle/plugin-version.gradle.kts", base / "gradle/plugin-version.gradle.kts")
    (base / "settings.gradle.kts").write_text('rootProject.name = "sample"\n')
    (base / "build.gradle.kts").write_text('plugins { java }\napply(from = "gradle/plugin-version.gradle.kts")\n')
    resources = base / "src/main/resources"
    private = resources / "META-INF/farmersdelight"
    private.mkdir(parents=True)
    shutil.copyfile(repo / "src/main/resources/META-INF/farmersdelight/build.properties", private / "build.properties")
    (resources / "paper-plugin.yml").write_text("name: FarmersDelight\nversion: '${version}'\n")
    clean_env = {k: v for k, v in os.environ.items() if k not in {
        "GITHUB_REF_TYPE", "GITHUB_REF_NAME", "GITHUB_RUN_NUMBER", "CI_PIPELINE_IID", "BUILD_NUMBER",
        "ORG_GRADLE_PROJECT_buildNumber"}}

    def build(version, channel=None, number="local", args=(), failure="", **env):
        (base / "gradle/version.properties").write_text(f"version={version}\n")
        result = subprocess.run([str(wrapper), "--offline", "--console=plain", "--configuration-cache",
                                 "--max-workers=2", "-p", str(base), *args, "jar"], cwd=base,
                                env={**clean_env, **env}, text=True, encoding="utf-8", errors="replace",
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if failure:
            require(result.returncode and failure in result.stdout, f"Expected {failure}: {result.stdout}")
            print(f"PASS rejected {version}: {failure}")
            return
        require(result.returncode == 0, result.stdout)
        with ZipFile(base / f"build/libs/sample-{version}.jar") as jar:
            actual = properties(jar.read("META-INF/farmersdelight/build.properties").decode("ascii"))
            require(actual == dict(version=version, channel=channel, build=number, commit="unknown"), str(actual))
            require(f"version: '{version}'" in jar.read("paper-plugin.yml").decode(), "descriptor version mismatch")
            manifest = jar.read("META-INF/MANIFEST.MF").decode()
            for key, value in {"Implementation-Version": version, "Build-Number": number, "Build-Channel": channel,
                               "Git-Commit": "unknown"}.items():
                require(f"{key}: {value}" in manifest.splitlines(), f"bad {key}: {manifest}")
        print(f"PASS {version}: {channel} {number} unknown")

    build("1.1.0-alpha.1", "Alpha")
    build("1.1.0-beta.2", "Beta", "142", GITHUB_RUN_NUMBER="142", BUILD_NUMBER="77")
    build("1.1.0-beta.2", "Beta", "76", args=("-PbuildNumber=76",), GITHUB_RUN_NUMBER="142")
    build("1.1.0-rc.1", "RC", GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="v1.1.0-rc.1")
    build("1.1.0", "Release")
    build("1.1.0", failure="does not match version", GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="1.0.4")
    for invalid in ("1.1.0-fix3", "1.1.0-beta2", "1.1.0-final", "1.1.0-new", "01.1.0", "1.1.0-rc.01"):
        build(invalid, failure="Expected MAJOR.MINOR.PATCH")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="fd-build-metadata-") as directory:
        run_cases(Path(directory))
