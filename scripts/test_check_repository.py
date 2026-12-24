"""Exercise line-ending detection for files outside the text suffix list."""

from datetime import date
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_repository import (
    ANDROID_THEME, DESIGN, IOS_THEME, ROOT, codeql_source_drift, crlf_paths, design_token_drift,
    trailing_whitespace_lines, validate_flags,
)


class CrlfPathsTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name).resolve()
        self.git("init", "-q")
        (self.root / ".gitattributes").write_bytes(b"* text=auto eol=lf\n*.pdf binary\n")
        self.git("add", ".gitattributes")

    def git(self, *args, stdin=None):
        return subprocess.run(["git", *args], cwd=self.root, check=True, input=stdin,
                              stdout=subprocess.PIPE).stdout.decode().strip()

    def stage_raw(self, name, data):
        # Store bytes as-is, like a bot commit created through the GitHub API.
        (self.root / name).write_bytes(data)
        blob = self.git("hash-object", "-w", "--no-filters", "--stdin", stdin=data)
        self.git("update-index", "--add", "--cacheinfo", f"100644,{blob},{name}")

    def test_reports_crlf_in_index_for_unlisted_suffix(self):
        self.stage_raw("gradlew.bat", b"@rem one\r\n@rem two\r\n")
        self.stage_raw("gradlew", b"#!/bin/sh\n")
        self.assertEqual(crlf_paths(self.root), ["gradlew.bat"])

    def test_reports_untracked_crlf_and_ignores_lf_and_binary(self):
        (self.root / "notes.txt").write_bytes(b"a\r\nb\n")
        (self.root / "ok.txt").write_bytes(b"a\nb\n")
        (self.root / "fixture.pdf").write_bytes(b"%PDF\r\n")
        self.assertEqual(crlf_paths(self.root), ["notes.txt"])


class TrailingWhitespaceTest(unittest.TestCase):
    def test_line_separator_inside_a_line_is_not_a_line_end(self):
        self.assertEqual(trailing_whitespace_lines("a \u2028b\n\x0b \x0c\nc\n"), [])

    def test_real_trailing_whitespace_is_reported_and_cr_is_not_whitespace(self):
        self.assertEqual(trailing_whitespace_lines("ok\nbad \nbad\t\ncrlf\r\n"), [2, 3])


class FlagsTest(unittest.TestCase):
    def setUp(self):
        self.flag = {"key": "goal_resplitting", "default": False, "phase": "development", "owner": "minjunkim-dev", "issue": 17, "remove_by": "2026-11-03"}
        self.today = date(2026, 10, 3)

    def test_empty_and_default_off(self):
        self.assertEqual([], validate_flags({"version": 1, "flags": []}, self.today))
        self.assertEqual([], validate_flags({"version": 1, "flags": [self.flag]}, self.today))

    def test_unfinished_on_missing_owner_invalid_issue_and_expiry_fail(self):
        for key, value in [("default", True), ("default", "false"), ("owner", ""), ("issue", True), ("remove_by", "2026-10-02"), ("phase", "unknown"), ("key", "GoalSplit")]:
            flag = dict(self.flag, **{key: value})
            with self.subTest(key=key):
                self.assertTrue(validate_flags({"version": 1, "flags": [flag]}, self.today))

    def test_duplicate_and_malformed(self):
        self.assertTrue(validate_flags({"version": 1, "flags": [self.flag, self.flag]}, self.today))
        for value in [[], {"version": True, "flags": []}, {"version": 1, "flags": [None]}]:
            self.assertTrue(validate_flags(value, self.today))

    def test_released_requires_approval(self):
        flag = dict(self.flag, phase="released", default=True)
        self.assertTrue(validate_flags({"version": 1, "flags": [flag]}, self.today))
        flag["release_issue"] = 19
        self.assertEqual([], validate_flags({"version": 1, "flags": [flag]}, self.today))

    def test_issue_must_be_positive_integer(self):
        rejected = [0, -1, True, "3", 1.0, None]
        for value in rejected:
            with self.subTest(issue=value):
                flag = dict(self.flag, issue=value)
                self.assertEqual(["Feature flag 0: owner and issue are required"], validate_flags({"version": 1, "flags": [flag]}, self.today))
        with self.subTest(issue="missing"):
            flag = {k: v for k, v in self.flag.items() if k != "issue"}
            self.assertEqual(["Feature flag 0: owner and issue are required"], validate_flags({"version": 1, "flags": [flag]}, self.today))
        self.assertEqual([], validate_flags({"version": 1, "flags": [dict(self.flag, issue=1)]}, self.today))

    def test_release_issue_must_be_positive_integer(self):
        released = dict(self.flag, phase="released", default=True)
        for value in [0, -1, True, "3", 1.0, None]:
            with self.subTest(release_issue=value):
                flag = dict(released, release_issue=value)
                self.assertEqual(["Feature flag 0: link the release approval issue"], validate_flags({"version": 1, "flags": [flag]}, self.today))
        with self.subTest(release_issue="missing"):
            self.assertEqual(["Feature flag 0: link the release approval issue"], validate_flags({"version": 1, "flags": [released]}, self.today))
        self.assertEqual([], validate_flags({"version": 1, "flags": [dict(released, release_issue=1)]}, self.today))


class CodeqlSourceTest(unittest.TestCase):
    def test_one_action_commit(self):
        self.assertEqual([], codeql_source_drift(ROOT))
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / ".github/workflows").mkdir(parents=True)
            (root / ".github/workflows/codeql.yml").write_text(
                "- uses: github/codeql-action/init@" + "a" * 40 + "\n- uses: github/codeql-action/analyze@" + "b" * 40 + "\n",
                encoding="utf-8")
            self.assertEqual(1, len(codeql_source_drift(root)))


class DesignTokenDriftTest(unittest.TestCase):
    FILES = {
        DESIGN: """---
name: Sample
colors:
  night-sky: "#010203"
  jar-line: "#0A0B0C80"
  icon-ground: "#FFFFFF"
typography:
  big-title:
    fontSize: "30px"
  body:
    fontFamily: "system"
rounded:
  sheet: "20px"
spacing:
  screen-x: "16px"
motion:
  text-fade: "0.25s"
  arrive: "0.5"
  glow-radius: "10px"
---
""",
        IOS_THEME: """
enum FireflyColor {
    static let nightSky = Color(rgb: 0x010203)
    static let jarLine = Color(rgb: 0x0A0B0C, opacity: 0.5)
}
enum FireflyRadius { static let sheet: CGFloat = 20 }
enum FireflySpacing { static let screenX: CGFloat = 16 }
enum FireflyMotion {
    static let textFade = 0.25 // seconds
    static let arrive = 0.5
    static let glowRadius: CGFloat = 10
}
enum FireflyType {
    case bigTitle
    var base: (CGFloat, Font.TextStyle) { switch self { case .bigTitle: (30, .title) } }
}
""",
        ANDROID_THEME: """
object FireflyColors {
    val nightSky = Color(0xFF010203)
    val jarLine = Color(0x800A0B0C)
}
object FireflyShapes { val sheet = RoundedCornerShape(20.dp) }
object FireflySpacing { val screenX = 16.dp }
object FireflyMotion {
    const val TEXT_FADE_MILLIS = 250
    const val ARRIVE = 0.5f
    val glowRadius = 10.dp
}
object FireflyType { val bigTitle = bold.copy(fontSize = 30.sp, lineHeight = 40.sp) }
""",
    }

    def drift(self, path=None, old="", new=""):
        with tempfile.TemporaryDirectory() as folder:
            for name, text in self.FILES.items():
                if name == path:
                    self.assertIn(old, text)
                    text = text.replace(old, new)
                (Path(folder) / name).parent.mkdir(parents=True, exist_ok=True)
                (Path(folder) / name).write_text(text, encoding="utf-8")
            return design_token_drift(Path(folder))

    def test_equal_values_pass_in_each_platform_form(self):
        self.assertEqual([], self.drift())
        top_corners = "RoundedCornerShape(\n    topStart = 20.dp,\n    topEnd = 20.dp,\n)\nval dialog = RoundedCornerShape(9.dp)"
        self.assertEqual([], self.drift(ANDROID_THEME, "RoundedCornerShape(20.dp)", top_corners))

    def test_drift_names_the_file_token_and_both_values(self):
        for path, old, new, token, value in [
            (IOS_THEME, "0x010203", "0x010204", "colors.night-sky", "#010203"),
            (IOS_THEME, "opacity: 0.5", "opacity: 0.6", "colors.jar-line", "#0A0B0C80"),
            (IOS_THEME, "(30,", "(31,", "typography.big-title", "30px"),
            (IOS_THEME, "0.25", "0.35", "motion.text-fade", "0.25s"),
            (ANDROID_THEME, "0x800A0B0C", "0x810A0B0C", "colors.jar-line", "#0A0B0C80"),
            (ANDROID_THEME, "30.sp", "31.sp", "typography.big-title", "30px"),
            (ANDROID_THEME, "(20.dp)", "(topStart = 20.dp, topEnd = 21.dp)", "rounded.sheet", "20px"),
            (ANDROID_THEME, "16.dp", "17.dp", "spacing.screen-x", "16px"),
            (ANDROID_THEME, "= 250", "= 350", "motion.text-fade", "0.25s"),
        ]:
            with self.subTest(path=path, token=token):
                errors = self.drift(path, old, new)
                self.assertEqual(1, len(errors), errors)
                for part in (path, token, new.removeprefix("= ").strip("(,"), value):
                    self.assertIn(part, errors[0])

    def test_token_missing_from_a_theme_is_reported(self):
        for path, old, new in [
            (IOS_THEME, "static let arrive", "// static let arrive"),
            (ANDROID_THEME, "const val ARRIVE", "const val OTHER"),
        ]:
            with self.subTest(path=path):
                errors = self.drift(path, old, new)
                self.assertEqual(1, len(errors), errors)
                self.assertIn("motion.arrive: missing", errors[0])

    def test_unreadable_frontmatter_is_reported(self):
        for old, new in [("---\n", ""), ("rounded:\n", "corners:\n"), ('"16px"', '"wide"'), ("  arrive: ", "  arrive ")]:
            with self.subTest(old=old):
                self.assertTrue(self.drift(DESIGN, old, new))

    def test_typography_token_without_a_readable_size_is_reported(self):
        second = '  small-title:\n    fontSize: "30px"\n'
        for size in ['\n    fontsize: "31px"', ' {fontSize: "31px"}']:
            with self.subTest(size=size):
                errors = self.drift(DESIGN, '  big-title:\n    fontSize: "30px"\n', f"  big-title:{size}\n{second}")
                self.assertIn("typography.big-title has no fontSize", errors[0])

    def test_system_size_token_with_an_unreadable_size_is_reported(self):
        body = '  body:\n    fontFamily: "system"\n'
        for size in ['\n    fontsize: "31px"\n', '\n    font-size: "31px"\n', ' {fontSize: "31px"}\n']:
            with self.subTest(size=size):
                errors = self.drift(DESIGN, body, f"  body:{size}")
                self.assertEqual(1, len(errors), errors)
                self.assertIn("typography.body has no fontSize", errors[0])

    def test_nested_value_under_a_flat_token_is_reported(self):
        self.assertTrue(self.drift(DESIGN, '  sheet: "20px"\n', '  sheet: "20px"\n    large: "40px"\n'))

    def test_theme_behind_a_symlink_or_too_large_is_reported(self):
        self.assertIn("too large", self.drift(IOS_THEME, "enum FireflyRadius", " " * 200_000 + "enum FireflyRadius")[0])
        with tempfile.TemporaryDirectory() as folder, tempfile.TemporaryDirectory() as outside:
            root = Path(folder)
            for name, text in self.FILES.items():
                target = Path(outside) / Path(name).name if name == IOS_THEME else root / name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(text, encoding="utf-8")
            (root / IOS_THEME).parent.parent.mkdir(parents=True)
            (root / IOS_THEME).parent.symlink_to(outside, target_is_directory=True)
            errors = design_token_drift(root)
            self.assertEqual(1, len(errors), errors)
            self.assertIn("symlink", errors[0])


if __name__ == "__main__":
    unittest.main()
