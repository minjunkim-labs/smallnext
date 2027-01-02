import contextlib
import io
import json
from pathlib import Path
import plistlib
import re
import tempfile
import unittest
import zipfile

import check_ios_release as release

ROOT = Path(__file__).resolve().parents[1]
INFO = {
    "CFBundleIdentifier": "dev.smallnext.app", "CFBundleSupportedPlatforms": ["iPhoneOS"],
    "UIDeviceFamily": [1],
    "CFBundleShortVersionString": "1.0.0", "CFBundleVersion": "1",
    "SmallnextAPIBaseURL": "https://api.example.com", "SmallnextSupabaseURL": "https://project.example.com/",
    "SmallnextSupabasePublishableKey": "sb_publishable_test-key",
    "SmallnextPrivacyPolicyURL": "https://example.com/privacy/",
    "SmallnextAuthCaptchaURL": "https://api.example.com", "SmallnextTurnstileSiteKey": "0xSITE",
    "SmallnextFirebaseAppID": "1:123:ios:abc", "SmallnextFirebaseSenderID": "123",
    "SmallnextFirebaseProjectID": "smallnext-test", "SmallnextFirebaseAPIKey": "AIza" + "x" * 35,
}
FLAGS = {"flags": [{"key": key, "default": True} for key in release.REQUIRED_FLAGS]}


class ReleaseAppTests(unittest.TestCase):
    def problems(self, flags=FLAGS, **changes):
        return release.problems({**INFO, **changes}, flags)

    def test_accepts_a_complete_release_app(self):
        self.assertEqual(self.problems(), [])
        self.assertEqual(self.problems(SmallnextAuthCaptchaURL="", SmallnextTurnstileSiteKey=""), [])

    def test_names_each_missing_or_unresolved_setting(self):
        for key in INFO:
            if not key.startswith("Smallnext"):
                continue
            for value in ("", "$(SMALLNEXT_VALUE)"):
                with self.subTest(key=key, value=value):
                    found = self.problems(**{key: value})
                    self.assertEqual(len(found), 1, found)
                    self.assertIn("SMALLNEXT_", found[0])

    def test_rejects_settings_the_app_would_ignore(self):
        for key, value in {
            "SmallnextAPIBaseURL": "http://api.example.com", "SmallnextSupabaseURL": "https://project.example.com/rest",
            "SmallnextPrivacyPolicyURL": "https:/", "SmallnextSupabasePublishableKey": "sb_secret_value",
            "SmallnextFirebaseSenderID": "456", "SmallnextTurnstileSiteKey": "has space",
            "SmallnextAuthCaptchaURL": "https://<domain>",
        }.items():
            with self.subTest(key=key):
                self.assertEqual(len(self.problems(**{key: value})), 1)
        self.assertEqual(len(self.problems(SmallnextSupabaseURL="https://<project-ref>.supabase.co")), 1)

    def test_rejects_debug_simulator_and_switched_off_apps(self):
        self.assertEqual(len(self.problems(CFBundleIdentifier="dev.smallnext.app.devicecheck")), 1)
        self.assertEqual(len(self.problems(CFBundleSupportedPlatforms=["iPhoneSimulator"])), 1)
        self.assertEqual(len(self.problems(NSAppTransportSecurity={})), 1)
        for family in ([1, 2], [2], None):
            self.assertEqual(len(self.problems(UIDeviceFamily=family)), 1, family)
        off = {"flags": [{"key": "ios_core_flow", "default": False}]}
        self.assertEqual(len(self.problems(flags=off)), len(release.REQUIRED_FLAGS))

    def test_reads_app_archive_and_ipa_without_printing_values(self):
        with tempfile.TemporaryDirectory() as folder:
            archive = Path(folder) / "Smallnext.xcarchive"
            app = archive / "Products/Applications/Smallnext.app"
            app.mkdir(parents=True)
            (app / "Info.plist").write_bytes(plistlib.dumps(INFO, fmt=plistlib.FMT_BINARY))
            (app / "feature-flags.json").write_text(json.dumps(FLAGS))
            ipa = Path(folder) / "Smallnext.ipa"
            with zipfile.ZipFile(ipa, "w") as bundle:
                for name in ("Info.plist", "feature-flags.json"):
                    bundle.write(app / name, f"Payload/Smallnext.app/{name}")
            for path in (app, archive, ipa):
                with self.subTest(path=path.suffix):
                    output = io.StringIO()
                    with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
                        self.assertEqual(release.main([str(path)]), 0)
                    self.assertIn("Version 1.0.0 (1)", output.getvalue())
                    self.assertNotIn("example.com", output.getvalue())
            for plist in (b"<?xml version='1.0'?><plist><dict>", plistlib.dumps([]), None):
                if plist is None:
                    (app / "Info.plist").unlink()
                else:
                    (app / "Info.plist").write_bytes(plist)
                with self.subTest(plist=plist), contextlib.redirect_stderr(io.StringIO()) as error:
                    self.assertEqual(release.main([str(app)]), 1)
                    self.assertIn("Could not read the app", error.getvalue())

    def test_covers_every_setting_in_the_release_plist(self):
        plist = plistlib.loads((ROOT / "apps/ios/Config/Release.plist").read_bytes())
        settings = {key for key, value in plist.items() if isinstance(value, str) and "$(SMALLNEXT_" in value}
        self.assertEqual(settings, {key for key in INFO if key.startswith("Smallnext")})
        self.assertNotIn("NSAppTransportSecurity", plist)
        self.assertIn("NSAppTransportSecurity",
                      plistlib.loads((ROOT / "apps/ios/Config/Debug.plist").read_bytes()))

    def test_project_and_its_generator_build_for_iphone_only(self):
        spec = (ROOT / "apps/ios/project.yml").read_text()
        self.assertEqual(re.findall(r"TARGETED_DEVICE_FAMILY: (.+)", spec), ['"1"'])
        project = (ROOT / "apps/ios/Smallnext.xcodeproj/project.pbxproj").read_text()
        app = [block for block in re.findall(r"buildSettings = \{(.*?)\n\t\t\t\};", project, re.S)
               if "PRODUCT_BUNDLE_IDENTIFIER = dev.smallnext.app;" in block]
        self.assertEqual([re.findall(r"TARGETED_DEVICE_FAMILY = (.+);", block) for block in app], [["1"], ["1"]])

    def test_uses_the_patterns_the_app_uses(self):
        sources = "".join((ROOT / "apps/ios/Sources" / name).read_text() for name in
                          ("UserServerAI.swift", "FirebaseClientConfiguration.swift", "TurnstileAuthentication.swift"))
        swift = {pattern for pattern in re.findall(r'#"\^(.+?)\$"#', sources)}
        ours = {pattern for key, (_, pattern) in release.PATTERNS.items() if key != "SmallnextFirebaseSenderID"}
        self.assertLessEqual(ours | {release.SITE_KEY}, swift)


if __name__ == "__main__":
    unittest.main()
