"""Self-tests for the repository contract checks.

Each class proves one check is still able to fail: a throwaway module tree gets a violation, the check has to
exit non-zero and print the offending place, and the same tree with the violation repaired has to exit zero. A
check whose rule is removed or weakened stops failing the first half, so the test goes red with it.
"""

import shutil
import subprocess
import sys
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

from selftest_support import CheckSelfTest, build_tree, run_check, write  # noqa: E402


class StripCeCommentsSelfTest(CheckSelfTest):

    script = "strip_ce_comments.py"
    args = ("--check",)
    path = "src/main/resources/craftengine/farmersdelight/configuration/items.yml"

    def test_a_comment_in_a_shipped_config_fails(self):
        self.assert_red_then_green(
            {},
            self.path,
            "items:\n  example:\n    # the operator can rename this\n    material: minecraft:stick\n",
            "items:\n  example:\n    material: minecraft:stick\n",
            "items.yml")


class DuplicateYamlKeysSelfTest(CheckSelfTest):

    script = "check_duplicate_yaml_keys.py"
    args = ("--quiet",)
    path = "src/main/resources/config.yml"

    def test_a_repeated_key_in_one_mapping_fails(self):
        self.assert_red_then_green(
            {},
            self.path,
            "settings:\n  first: 1\n  first: 2\n",
            "settings:\n  first: 1\n  second: 2\n",
            "config.yml")


class LangKeysSelfTest(CheckSelfTest):

    script = "check_lang_keys.py"
    args = ("--quiet",)
    path = "src/main/resources/lang/zh_cn.yml"
    en = "command:\n  greeting: \"Hello\"\n"

    def test_a_key_defined_in_only_one_locale_fails(self):
        self.assert_red_then_green(
            {"src/main/resources/lang/en_us.yml": self.en},
            self.path,
            "command:\n  other: \"Other\"\n",
            'command:\n  greeting: "Hello"\n',
            "greeting")

    def test_a_placeholder_that_differs_between_locales_fails(self):
        # One message must substitute the same named arguments in both locales; a missing one renders the raw
        # placeholder to every player of that language.
        self.assert_red_then_green(
            {"src/main/resources/lang/en_us.yml":
                 'command:\n  report: "Report: {total}ms, {issues} issue(s)"\n'},
            self.path,
            'command:\n  report: "共 {total}ms"\n',
            'command:\n  report: "共 {total}ms，{issues} 个问题"\n',
            "report")

    def test_a_printf_placeholder_in_console_text_fails(self):
        # The console formatter substitutes {name} only, so a printf conversion reaches the log as literal text.
        # Both locales carry the same {world} so the locale-symmetry check stays quiet and only the printf
        # token is left to fail: a test that failed for the other reason would not prove this check works.
        en = 'console:\n  plugin:\n    sample: "Could not reach {world}"\n'
        self.assert_red_then_green(
            {"src/main/resources/lang/en_us.yml": en},
            self.path,
            'console:\n  plugin:\n    sample: "无法到达 {world}（%world%）"\n',
            'console:\n  plugin:\n    sample: "无法到达 {world}"\n',
            "console.plugin.sample")


class ApiBoundarySelfTest(CheckSelfTest):

    script = "check_api_boundary.py"
    args = ("--quiet",)
    path = "src/main/java/com/huidu/farmersdelight/api/Leaky.java"

    def test_a_public_api_member_naming_an_internal_type_fails(self):
        self.assert_red_then_green(
            {},
            self.path,
            "package com.huidu.farmersdelight.api;\n\n"
            "import com.huidu.farmersdelight.util.BlockPosKey;\n\n"
            "public final class Leaky {\n"
            "    public BlockPosKey position() {\n"
            "        return null;\n"
            "    }\n"
            "}\n",
            "package com.huidu.farmersdelight.api;\n\n"
            "public final class Leaky {\n"
            "    public int position() {\n"
            "        return 0;\n"
            "    }\n"
            "}\n",
            "BlockPosKey")


class ConfigPathsSelfTest(CheckSelfTest):

    script = "check_config_paths.py"
    args = ("--quiet",)
    path = "src/main/java/com/huidu/farmersdelight/Reads.java"

    def test_a_literal_config_path_with_no_shipped_key_fails(self):
        self.assert_red_then_green(
            {"src/main/resources/config.yml": "settings:\n  known: true\n"},
            self.path,
            "package com.huidu.farmersdelight;\n\n"
            "public final class Reads {\n"
            "    static boolean read() {\n"
            "        return getConfigBoolean(true, \"settings.missing\");\n"
            "    }\n"
            "}\n",
            "package com.huidu.farmersdelight;\n\n"
            "public final class Reads {\n"
            "    static boolean read() {\n"
            "        return getConfigBoolean(true, \"settings.known\");\n"
            "    }\n"
            "}\n",
            "settings.missing")


class PackClientKeysSelfTest(CheckSelfTest):

    script = "check_pack_client_keys.py"
    args = ("--quiet",)
    path = "src/main/resources/config.yml"
    pack = ("src/main/resources/craftengine/farmersdelight/resourcepack/assets/farmersdelight/"
            "lang/en_us.json")
    locale = '{"gui.example": "Example"}'

    def test_a_client_bound_key_missing_from_the_pack_fails(self):
        self.assert_red_then_green(
            {self.pack: self.locale},
            self.path,
            'title: "<lang:gui.missing>"\n',
            'title: "<lang:gui.example>"\n',
            "gui.missing")

    def test_a_vanilla_block_name_is_not_demanded_from_the_pack(self):
        """block.minecraft.* is written as one of the vanilla namespaces and resolves from the client's jar.

        The mutation at the end patches the prefix list out of a copy of the check: the same tree then has to
        fail, which is what keeps the rule from being deleted without a yellow light.
        """
        tree = build_tree({self.pack: self.locale})
        try:
            write(tree, self.path, 'title: "<lang:block.minecraft.crimson_fence>"\n')
            passed = run_check(tree, self.script, *self.args)
            self.assertEqual(0, passed.returncode,
                             "a vanilla block name must not be demanded from the pack language files:\n"
                             + passed.stdout + passed.stderr)

            patched = (TOOLS / self.script).read_text(encoding="utf-8").replace(
                '"block.minecraft.", "item.minecraft.", "entity.minecraft.",', "")
            self.assertNotEqual(patched, (TOOLS / self.script).read_text(encoding="utf-8"),
                                "the mutation has to change the prefix list, or this test proves nothing")
            mutated = tree / "tools" / self.script
            mutated.write_text(patched, encoding="utf-8")
            failed = subprocess.run([sys.executable, str(mutated), *self.args], cwd=str(tree),
                                    capture_output=True, text=True)
            self.assertNotEqual(0, failed.returncode,
                                "without the vanilla prefixes the same tree must fail:\n"
                                + failed.stdout + failed.stderr)
            self.assertIn("block.minecraft.crimson_fence", failed.stdout + failed.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class BlockStateOccupancySelfTest(CheckSelfTest):

    script = "check_block_state_occupancy.py"
    args = ()
    path = "src/main/resources/craftengine/farmersdelight/configuration/blocks.yml"

    def test_two_blocks_writing_a_model_for_one_vanilla_state_fail(self):
        self.assert_red_then_green(
            {},
            self.path,
            "blocks:\n"
            "  first:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    model:\n"
            "      path: test:first\n"
            "  second:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    model:\n"
            "      path: test:second\n",
            "blocks:\n"
            "  first:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    model:\n"
            "      path: test:first\n"
            "  second:\n"
            "    state: minecraft:bamboo_button[face=ceiling]\n"
            "    model:\n"
            "      path: test:second\n",
            "bamboo_button")

    def test_two_blocks_sharing_a_state_without_models_pass(self):
        self.assert_red_then_green(
            {},
            self.path,
            "blocks:\n"
            "  first:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    model:\n"
            "      path: test:first\n"
            "  second:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    model:\n"
            "      path: test:second\n",
            "blocks:\n"
            "  first:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    entity-renderer:\n"
            "      item: test:first\n"
            "  second:\n"
            "    state: minecraft:bamboo_button[face=floor]\n"
            "    entity-renderer:\n"
            "      item: test:second\n",
            "bamboo_button")


class AddonConfigKeysSelfTest(CheckSelfTest):
    """The addon checker has to judge the leaf path, not merely that some parent exists."""

    script = "check_addon_config_keys.py"
    args = ("--quiet",)
    path = "CrabbersDelight/src/main/java/com/example/Reads.java"
    config = "CrabbersDelight/src/main/resources/config.yml"

    def run_addon_check(self, tree):
        return run_check(tree, self.script, *self.args, "--addons", str(tree))

    def test_allowances_follow_the_checked_out_addons(self):
        tree = build_tree({
            self.config: "enabled: true\n",
            "tools/addon-config-allow.txt": "BrewinAndChewin: coaster\n",
        })
        self.addCleanup(shutil.rmtree, tree)
        partial = self.run_addon_check(tree)
        self.assertEqual(0, partial.returncode, partial.stdout + partial.stderr)

        write(tree, "BrewinAndChewin/src/main/resources/config.yml", "enabled: true\n")
        stale = self.run_addon_check(tree)
        self.assertNotEqual(0, stale.returncode)
        self.assertIn("BrewinAndChewin: allowance 'coaster' no longer matches a read", stale.stdout)

    def test_partial_update_preserves_absent_addons_and_replaces_present_entries(self):
        tree = build_tree({
            self.path: 'getConfig().getBoolean("new-key");\n',
            "tools/addon-config-allow.txt": "BrewinAndChewin: coaster\nCrabbersDelight: obsolete\n",
        })
        self.addCleanup(shutil.rmtree, tree)
        result = run_check(tree, self.script, "--addons", str(tree), "--update")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        lines = (tree / "tools/addon-config-allow.txt").read_text(encoding="utf-8").splitlines()
        self.assertEqual(["BrewinAndChewin: coaster", "CrabbersDelight: new-key"],
                         [line for line in lines if line and not line.startswith("#")])

    def test_a_leaf_below_a_defined_parent_still_fails(self):
        tree = build_tree({self.config: "keg:\n  tank:\n    capacity-mb: 1000\n"})
        try:
            write(tree, self.path,
                  "package com.example;\n"
                  "public final class Reads {\n"
                  "    static int read(org.bukkit.plugin.java.JavaPlugin plugin) {\n"
                  "        return plugin.getConfig().getInt(\"keg.tank.capacity-mbb\", 1000);\n"
                  "    }\n"
                  "}\n")
            failed = self.run_addon_check(tree)
            self.assertNotEqual(0, failed.returncode,
                                "a misspelled leaf under an existing parent must fail:\n"
                                + failed.stdout + failed.stderr)
            self.assertIn("capacity-mbb", failed.stdout + failed.stderr)

            write(tree, self.path,
                  "package com.example;\n"
                  "public final class Reads {\n"
                  "    static int read(org.bukkit.plugin.java.JavaPlugin plugin) {\n"
                  "        return plugin.getConfig().getInt(\"keg.tank.capacity-mb\", 1000);\n"
                  "    }\n"
                  "}\n")
            passed = self.run_addon_check(tree)
            self.assertEqual(0, passed.returncode,
                             "the defined leaf must pass:\n" + passed.stdout + passed.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_a_section_read_accepts_the_children_it_parses(self):
        tree = build_tree({self.config: "keg:\n  tank:\n    capacity-mb: 1000\n"})
        try:
            write(tree, self.path,
                  "package com.example;\n"
                  "public final class Reads {\n"
                  "    static Object read(org.bukkit.plugin.java.JavaPlugin plugin) {\n"
                  "        return plugin.getConfig().getConfigurationSection(\"keg\");\n"
                  "    }\n"
                  "}\n")
            passed = self.run_addon_check(tree)
            self.assertEqual(0, passed.returncode,
                             "a section read parses its children itself:\n" + passed.stdout + passed.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

class CommentTagsSelfTest(CheckSelfTest):

    script = "check_comment_tags.py"
    args = ("--quiet",)
    path = "src/main/java/example/Example.java"

    def test_a_tag_in_a_comment_fails_and_plain_prose_passes(self):
        clean = ("package example;\n\nclass Example {\n"
                 "    /** Reads the key from the stack, or null when it carries none. */\n"
                 "    String a() {\n        return null;\n    }\n}\n")
        self.assert_red_then_green(
            {"src/main/java/example/Keep.java": "package example;\n\nclass Keep {\n}\n"},
            self.path,
            "package example;\n\nclass Example {\n"
            "    /** Reads the {@code key} from the {@link Example} stack. */\n"
            "    String a() {\n        return null;\n    }\n}\n",
            clean,
            "{@code")

    def test_a_paragraph_tag_on_its_own_line_fails(self):
        tree = build_tree({"src/main/java/example/Keep.java": "package example;\n\nclass Keep {\n}\n"})
        try:
            write(tree, self.path,
                  "package example;\n\nclass Example {\n"
                  "    /**\n     * <p>First paragraph.\n     */\n"
                  "    String a() {\n        return null;\n    }\n}\n")
            failed = run_check(tree, self.script, *self.args)
            self.assertNotEqual(0, failed.returncode,
                                f"{self.script} accepted a paragraph tag:\n{failed.stdout}{failed.stderr}")
            self.assertIn("<p>", failed.stdout + failed.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_a_tag_inside_a_string_literal_is_not_a_comment(self):
        tree = build_tree({})
        try:
            write(tree, self.path,
                  "package example;\n\nclass Example {\n"
                  "    String a() {\n        return \"{@code not a comment}\";\n    }\n}\n")
            passed = run_check(tree, self.script, *self.args)
            self.assertEqual(0, passed.returncode,
                             f"{self.script} flagged code, not a comment:\n{passed.stdout}{passed.stderr}")
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class VerificationEvidenceSelfTest(CheckSelfTest):

    script = "check_verification_evidence.py"
    args = ("--quiet",)
    path = "docs/verification/2026-10-21-offline/manifest.json"

    # One complete manifest the check accepts; every test breaks a single rule of it.
    manifest = (
        "{\n"
        '  "date": "2026-10-21",\n'
        '  "scope": "Offline build and unit tests; no server run",\n'
        '  "limitations": ["No Paper or Folia server start"],\n'
        '  "artifacts": {\n'
        '    "farmersdelight-1.0.3.jar": {"sha256": "' + "0" * 64 + '", "bytes": 1024}\n'
        "  },\n"
        '  "runs": [\n'
        '    {"environment": "paper-26.2", "java": "21.0.9", "craft_engine": "26.9.2",\n'
        '     "checks": {"junit": {"status": "PASS", "detail": "zero failures"}}}\n'
        "  ]\n"
        "}\n"
    )

    def test_a_round_without_limitations_fails(self):
        self.assert_red_then_green(
            {},
            self.path,
            self.manifest.replace('  "limitations": ["No Paper or Folia server start"],\n', ""),
            self.manifest,
            "limitations")

    def test_an_unknown_check_status_fails(self):
        self.assert_red_then_green(
            {},
            self.path,
            self.manifest.replace('"status": "PASS"', '"status": "ok"'),
            self.manifest,
            "status")

    def test_a_record_outside_the_repository_is_checked_only_on_request(self):
        tree = build_tree({})
        try:
            record = "records/2026-10-21-round/manifest.json"
            write(tree, record, self.manifest)
            without = run_check(tree, self.script, *self.args)
            self.assertEqual(0, without.returncode,
                             "a record outside the repository must not be required:\n"
                             + without.stdout + without.stderr)

            inside = run_check(tree, self.script, *self.args, "--dir", str(tree / "records"))
            self.assertEqual(0, inside.returncode,
                             "a valid record given with --dir has to pass:\n" + inside.stdout + inside.stderr)

            write(tree, record, self.manifest.replace('  "limitations": ["No Paper or Folia server start"],\n', ""))
            broken = run_check(tree, self.script, *self.args, "--dir", str(tree / "records"))
            self.assertNotEqual(0, broken.returncode,
                                "--dir has to check the shape of an external record:\n"
                                + broken.stdout + broken.stderr)
            self.assertIn("limitations", broken.stdout + broken.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_explicit_evidence_directory_needs_at_least_one_manifest(self):
        tree = build_tree({})
        try:
            (tree / "records").mkdir()
            result = run_check(tree, self.script, *self.args, "--dir", str(tree / "records"))
            self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertIn("no manifest.json", result.stdout + result.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_explicit_matrix_directory_needs_a_matrix(self):
        tree = build_tree({})
        try:
            result = run_check(tree, "check_verification_matrix.py", "--quiet", "--dir", str(tree / "records"))
            self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertIn("required verification matrix missing", result.stdout + result.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class ApiSignaturesSelfTest(unittest.TestCase):
    """The binary surface check: a removed member fails, an added member does not, the restore passes."""

    script = "check_api_signatures.py"
    api_file = "src/main/java/com/huidu/farmersdelight/api/Example.java"

    def test_ce_boundary_accepts_nested_types_only_in_compat_package(self):
        import check_ce_api_boundary

        api = "com.huidu.farmersdelight.api"
        source = ("import net.momirealms.craftengine.core.util.Key;\n"
                  "public interface Example {\n"
                  "    java.util.List<Key> keys();\n"
                  "}\n")
        tree = build_tree({
            self.api_file: f"package {api};\n" + source,
            "src/main/java/com/huidu/farmersdelight/api/compat/ce/Example.java":
                f"package {api}.compat.ce;\n" + source,
        })
        try:
            signatures, problems = check_ce_api_boundary.collect(tree)
            self.assertEqual([], problems)
            self.assertEqual({f"member|{api}.Example|public java.util.List<Key>keys()"}, signatures)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_a_removed_member_fails_and_a_restored_one_passes(self):
        original = ("package com.huidu.farmersdelight.api;\n\n"
                    "public final class Example {\n"
                    "    public int value() {\n"
                    "        return 1;\n"
                    "    }\n"
                    "}\n")
        tree = build_tree({self.api_file: original})
        try:
            seeded = run_check(tree, self.script, "--update")
            self.assertEqual(0, seeded.returncode, seeded.stdout + seeded.stderr)

            write(tree, self.api_file,
                  "package com.huidu.farmersdelight.api;\n\npublic final class Example {\n}\n")
            failed = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, failed.returncode,
                                f"{self.script} accepted a removed api member:\n{failed.stdout}{failed.stderr}")
            self.assertIn("public int value()", failed.stdout + failed.stderr)

            write(tree, self.api_file, original)
            passed = run_check(tree, self.script, "--quiet")
            self.assertEqual(0, passed.returncode,
                             f"{self.script} rejected the restored api:\n{passed.stdout}{passed.stderr}")

            write(tree, self.api_file,
                  "package com.huidu.farmersdelight.api;\n\npublic final class Example {\n"
                  "    public int value() {\n        return 1;\n    }\n\n"
                  "    public String added() {\n        return \"x\";\n    }\n}\n")
            extended = run_check(tree, self.script, "--quiet")
            self.assertEqual(0, extended.returncode,
                             f"{self.script} rejected an additive api change:\n{extended.stdout}{extended.stderr}")
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_update_cannot_launder_a_removal(self):
        """The 1.0.4 regression: a commit deleted two api methods and refreshed the baseline in the same change,
        so the gate passed while published addons broke at runtime. --update must refuse and keep the line."""
        original = ("package com.huidu.farmersdelight.api;\n\n"
                    "public final class Example {\n"
                    "    public int value() {\n        return 1;\n    }\n"
                    "    public String gone() {\n        return \"x\";\n    }\n}\n")
        tree = build_tree({self.api_file: original})
        try:
            seeded = run_check(tree, self.script, "--update")
            self.assertEqual(0, seeded.returncode, seeded.stdout + seeded.stderr)
            baseline = (tree / "tools" / "api-signatures.txt").read_text(encoding="utf-8")
            self.assertIn("public String gone()", baseline)

            write(tree, self.api_file,
                  "package com.huidu.farmersdelight.api;\n\npublic final class Example {\n"
                  "    public int value() {\n        return 1;\n    }\n}\n")
            laundered = run_check(tree, self.script, "--update")
            self.assertNotEqual(0, laundered.returncode,
                                f"{self.script} --update laundered a removal:\n"
                                f"{laundered.stdout}{laundered.stderr}")
            self.assertIn("public String gone()", laundered.stdout + laundered.stderr)
            after = (tree / "tools" / "api-signatures.txt").read_text(encoding="utf-8")
            self.assertIn("public String gone()", after,
                          "the baseline must keep the removed signature so the next run still fails")

            removed_only = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, removed_only.returncode)

            write(tree, self.api_file, original)
            self.assertEqual(0, run_check(tree, self.script, "--quiet").returncode)
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class CeApiBoundarySelfTest(unittest.TestCase):
    """CraftEngine names may appear in api.compat.ce only; the legacy baseline stays explicit."""

    script = "check_ce_api_boundary.py"
    api_file = "src/main/java/com/huidu/farmersdelight/api/Example.java"

    def tree(self, files):
        tree = build_tree(files)
        (tree / "tools").mkdir(exist_ok=True)
        shutil.copy(TOOLS / "check_api_signatures.py", tree / "tools" / "check_api_signatures.py")
        return tree

    def test_ce_type_outside_compat_fails_until_moved(self):
        source = ("package com.huidu.farmersdelight.api;\n\n"
                  "import net.momirealms.craftengine.core.util.Key;\n\n"
                  "public interface Example {\n"
                  "    Key key();\n"
                  "}\n")
        tree = self.tree({self.api_file: source, "tools/ce-api-legacy-signatures.txt": ""})
        try:
            failed = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, failed.returncode, failed.stdout + failed.stderr)
            self.assertIn("new CraftEngine signature outside api.compat.ce", failed.stdout + failed.stderr)

            (tree / self.api_file).unlink()
            compat = "src/main/java/com/huidu/farmersdelight/api/compat/ce/Example.java"
            write(tree, compat, source.replace(
                "package com.huidu.farmersdelight.api;", "package com.huidu.farmersdelight.api.compat.ce;"))
            passed = run_check(tree, self.script, "--quiet")
            self.assertEqual(0, passed.returncode, passed.stdout + passed.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)

    def test_missing_or_stale_legacy_baseline_fails(self):
        source = ("package com.huidu.farmersdelight.api;\n\n"
                  "public interface Example {\n"
                  "    String value();\n"
                  "}\n")
        tree = self.tree({self.api_file: source})
        try:
            missing = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, missing.returncode, missing.stdout + missing.stderr)
            self.assertIn("missing legacy signature baseline", missing.stdout + missing.stderr)

            write(tree, "tools/ce-api-legacy-signatures.txt",
                  "member|com.huidu.farmersdelight.api.Example|public java.lang.String gone()\n")
            stale = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, stale.returncode, stale.stdout + stale.stderr)
            self.assertIn("stale legacy CraftEngine signature", stale.stdout + stale.stderr)
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class ErrorHandlingSelfTest(unittest.TestCase):
    """A new empty catch fails until it explains itself; a commented one passes without a baseline refresh."""

    script = "check_error_handling.py"
    path = "src/main/java/example/Example.java"

    def test_a_new_empty_catch_fails_until_explained(self):
        java = ("package example;\n\n"
                "class Example {\n"
                "    void a() {\n"
                "        try { b(); } catch (RuntimeException ignored) {\n"
                "        }\n"
                "    }\n"
                "    void b() {}\n"
                "}\n")
        tree = build_tree({self.path: java})
        try:
            seeded = run_check(tree, self.script, "--update")
            self.assertEqual(0, seeded.returncode, seeded.stdout + seeded.stderr)
            self.assertEqual(0, run_check(tree, self.script, "--quiet").returncode)

            write(tree, self.path, java.replace(
                "    void b() {}\n",
                "    void c() {\n"
                "        try { b(); } catch (RuntimeException ignored) {\n"
                "        }\n"
                "    }\n"
                "    void b() {}\n"))
            failed = run_check(tree, self.script, "--quiet")
            self.assertNotEqual(0, failed.returncode,
                                f"{self.script} accepted a new empty catch:\n{failed.stdout}{failed.stderr}")
            self.assertIn("RuntimeException ignored", failed.stdout + failed.stderr)

            write(tree, self.path, java.replace(
                "    void b() {}\n",
                "    void c() {\n"
                "        try { b(); } catch (RuntimeException ignored) {\n"
                "            // The optional integration is absent; the call degrades to no result.\n"
                "        }\n"
                "    }\n"
                "    void b() {}\n"))
            passed = run_check(tree, self.script, "--quiet")
            self.assertEqual(0, passed.returncode,
                             f"{self.script} rejected an explained empty catch:\n{passed.stdout}{passed.stderr}")
        finally:
            shutil.rmtree(tree, ignore_errors=True)


class MealIconsSelfTest(unittest.TestCase):
    """The one check whose rule is a pure function, so its self-test drives the function directly."""

    def setUp(self):
        import meal_icons
        self.meal_icons = meal_icons

    def read(self, text):
        import tempfile
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "recipes.yml"
            path.write_text(text, encoding="utf-8")
            return self.meal_icons.result_ids(path)

    def test_the_three_recipe_roots_and_every_result_shape(self):
        self.assertEqual(["example:soup", "example:stew", "example:pie"], self.read("""
cooking_pot_recipes:
  mapping:
    result: {item: "example:soup", count: 3}
  list:
    result: ["example:stew"]
  bare:
    result: "example:pie"
"""))

    def test_the_pack_root_and_the_addon_root_are_read_too(self):
        self.assertEqual(["example:soup", "minecraft:baked_potato"], self.read("""
cooking_recipes:
  pack:
    result: {item: "example:soup"}
custom_cooking_pot_recipes:
  addon:
    result: {item: "minecraft:baked_potato"}
"""))

    def test_missing_results_and_unclaimed_sections_are_ignored(self):
        self.assertEqual([], self.read("""
unclaimed_recipes:
  meal:
    result: {item: "example:soup"}
cooking_pot_recipes:
  missing: {}
"""))


if __name__ == "__main__":
    unittest.main()
