import contextlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import check_android_release as release

ROOT = Path(__file__).resolve().parents[1]
SETTINGS = {
    "SMALLNEXT_API_BASE_URL": "https://api.example.com", "SMALLNEXT_SUPABASE_URL": "https://project.example.com",
    "SMALLNEXT_SUPABASE_PUBLISHABLE_KEY": "sb_publishable_test-key",
    "SMALLNEXT_PRIVACY_POLICY_URL": "https://example.com/privacy/",
    "SMALLNEXT_AUTH_CAPTCHA_URL": "https://api.example.com", "SMALLNEXT_TURNSTILE_SITE_KEY": "0xSITE",
    "SMALLNEXT_FIREBASE_APP_ID": "1:123:android:abc", "SMALLNEXT_FIREBASE_SENDER_ID": "123",
    "SMALLNEXT_FIREBASE_PROJECT_ID": "smallnext-test", "SMALLNEXT_FIREBASE_API_KEY": "AIza" + "x" * 35,
}


def library(alignment):
    """A minimal 64-bit ELF file: one PT_NOTE and one PT_LOAD program header."""
    header = b"\x7fELF\x02\x01".ljust(32, b"\0") + struct.pack("<Q", 64) + b"\0" * 14 + struct.pack("<HH", 56, 2)
    segments = struct.pack("<I44xQ", 4, 4) + struct.pack("<I44xQ", 1, alignment)
    return header.ljust(64, b"\0") + segments


class ReleaseBundleTests(unittest.TestCase):
    def bundle(self, settings=SETTINGS, flags=release.REQUIRED_FLAGS, signed=True, alignment=release.PAGE):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as archive:
            archive.writestr("base/assets/feature-flags.json",
                             json.dumps({"flags": [{"key": key, "default": True} for key in flags]}))
            archive.writestr("base/dex/classes2.dex", b"".join(bytes([len(value)]) + value.encode() + b"\0" for value in settings.values()))
            archive.writestr("base/lib/arm64-v8a/libtest.so", library(alignment))
            archive.writestr("base/lib/armeabi-v7a/libtest.so", b"32-bit libraries are not checked")
            if signed:
                archive.writestr("META-INF/KEY.RSA", b"")
        return data

    def problems(self, settings=SETTINGS, built=SETTINGS, **build):
        with zipfile.ZipFile(self.bundle(built, **build)) as archive:
            return release.problems(archive, settings)

    def test_accepts_a_complete_bundle(self):
        self.assertEqual(self.problems(), [])
        self.assertEqual(self.problems({**SETTINGS, "SMALLNEXT_AUTH_CAPTCHA_URL": "", "SMALLNEXT_TURNSTILE_SITE_KEY": ""}), [])

    def test_names_each_missing_setting(self):
        for name in release.PUBLIC:
            with self.subTest(name=name):
                found = self.problems({**SETTINGS, name: ""})
                self.assertEqual(len(found), 1, found)
                self.assertIn(name, found[0])

    def test_rejects_settings_the_app_would_ignore(self):
        for name, value in {"SMALLNEXT_API_BASE_URL": "http://api.example.com", "SMALLNEXT_FIREBASE_PROJECT_ID": "smallnext-test ",
                            "SMALLNEXT_SUPABASE_URL": "https://<project-ref>.supabase.co",
                            "SMALLNEXT_FIREBASE_APP_ID": "1:123:ios:abc", "SMALLNEXT_FIREBASE_SENDER_ID": "456"}.items():
            with self.subTest(name=name):
                settings = {**SETTINGS, name: value}
                self.assertEqual(len(self.problems(settings, built=settings)), 1)

    def test_rejects_a_bundle_built_with_other_settings(self):
        for old in ("https://old.example.com", SETTINGS["SMALLNEXT_API_BASE_URL"] + "/v1"):
            with self.subTest(old=old):
                found = self.problems(built={**SETTINGS, "SMALLNEXT_API_BASE_URL": old, "SMALLNEXT_AUTH_CAPTCHA_URL": ""},
                                      settings={**SETTINGS, "SMALLNEXT_AUTH_CAPTCHA_URL": "", "SMALLNEXT_TURNSTILE_SITE_KEY": ""})
                self.assertEqual(found, ["SMALLNEXT_API_BASE_URL is not in the app; build it again with these settings"])

    def test_dex_string_length_uses_uleb128(self):
        self.assertEqual(release.dex_string("a" * 300), b"\xac\x02" + b"a" * 300 + b"\0")

    def test_rejects_switched_off_unsigned_and_4_kb_bundles(self):
        self.assertEqual(len(self.problems(flags=())), len(release.REQUIRED_FLAGS))
        self.assertEqual(len(self.problems(signed=False)), 1)
        self.assertEqual(self.problems(alignment=4096), ["libtest.so does not support 16 KB pages"])

    def test_command_reads_settings_without_printing_values_or_passwords(self):
        with tempfile.TemporaryDirectory() as folder:
            app, properties = Path(folder) / "app-release.aab", Path(folder) / "gradle.properties"
            app.write_bytes(self.bundle().getvalue())
            lines = [f"{name} = {value}".replace("https:", "https\\:") for name, value in SETTINGS.items()]
            properties.write_text("# comment\n" + "\n".join(lines) + "\nSMALLNEXT_RELEASE_STORE_PASSWORD=synthetic-password\xe9\n", encoding="iso-8859-1")
            self.assertEqual(release.read_settings(properties), SETTINGS)
            properties.write_text("SMALLNEXT_API_BASE_URL=https://api.example.com \n")
            self.assertEqual(release.read_settings(properties), {"SMALLNEXT_API_BASE_URL": "https://api.example.com "})
            properties.write_text("\n".join(lines) + "\nSMALLNEXT_RELEASE_STORE_PASSWORD=synthetic-password\xe9\n", encoding="iso-8859-1")
            output = io.StringIO()
            with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
                self.assertEqual(release.main([str(app), "--settings", str(properties)]), 0)
                app.write_bytes(b"not a zip")
                self.assertEqual(release.main([str(app), "--settings", str(properties)]), 1)
            self.assertNotIn("example.com", output.getvalue())
            self.assertNotIn("synthetic-password", output.getvalue())

    def test_matches_the_build_and_the_app(self):
        build = (ROOT / "apps/android/app/build.gradle.kts").read_text()
        for name in release.PUBLIC:
            self.assertIn(f'"{name.removeprefix("SMALLNEXT_")}"', build)
        app = ROOT / "apps/android/app/src/main/java/dev/smallnext/app"
        sources = (app / "progress/ServerAI.kt").read_text() + (app / "CrashReporting.kt").read_text()
        for name in ("SMALLNEXT_SUPABASE_PUBLISHABLE_KEY", "SMALLNEXT_FIREBASE_PROJECT_ID", "SMALLNEXT_FIREBASE_API_KEY"):
            self.assertIn(release.PATTERNS[name], sources)
        self.assertIn("1:([0-9]+):android:[0-9a-f]+", sources)


if __name__ == "__main__":
    unittest.main()
