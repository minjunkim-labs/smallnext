#!/usr/bin/env python3
"""Check that a built iOS app can be uploaded: real settings, release flags, and no Debug leftovers.

The app turns features off silently when a setting is missing or malformed, so the build itself cannot show it.
Prints setting names only, never their values.
"""
import argparse
import json
from pathlib import Path
import plistlib
import re
import sys
from urllib.parse import urlsplit
from xml.parsers.expat import ExpatError
import zipfile
import zlib

BUNDLE_ID = "dev.smallnext.app"
IPHONE_ONLY = [1]
REQUIRED_FLAGS = ("ios_core_flow", "user_server_ai", "ios_crash_reporting")
ORIGINS = {"SmallnextAPIBaseURL": "SMALLNEXT_API_BASE_URL", "SmallnextSupabaseURL": "SMALLNEXT_SUPABASE_URL"}
# The same patterns as UserServerAI.swift and FirebaseClientConfiguration.swift.
PATTERNS = {
    "SmallnextSupabasePublishableKey": ("SMALLNEXT_SUPABASE_PUBLISHABLE_KEY", r"sb_publishable_[A-Za-z0-9_-]+"),
    "SmallnextFirebaseAppID": ("SMALLNEXT_FIREBASE_APP_ID", r"1:[0-9]+:ios:[0-9a-f]+"),
    "SmallnextFirebaseSenderID": ("SMALLNEXT_FIREBASE_SENDER_ID", r"[0-9]+"),
    "SmallnextFirebaseProjectID": ("SMALLNEXT_FIREBASE_PROJECT_ID", r"[a-z][a-z0-9-]{4,28}[a-z0-9]"),
    "SmallnextFirebaseAPIKey": ("SMALLNEXT_FIREBASE_API_KEY", r"AIza[A-Za-z0-9_-]{35}"),
}
# Narrower than a URL allows, so a leftover placeholder such as <project-ref> fails.
HOST = r"[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+"
SITE_KEY = r"[A-Za-z0-9_-]{1,256}"


def read_app(path):
    """Return Info.plist and feature-flags.json from an .app, .xcarchive or .ipa."""
    if path.suffix == ".ipa":
        with zipfile.ZipFile(path) as ipa:
            plists = [name for name in ipa.namelist() if re.fullmatch(r"Payload/[^/]+\.app/Info\.plist", name)]
            if len(plists) != 1:
                raise ValueError("The .ipa must hold one app")
            folder = plists[0].removesuffix("Info.plist")
            return plistlib.loads(ipa.read(plists[0])), json.loads(ipa.read(folder + "feature-flags.json"))
    if path.suffix == ".xcarchive":
        apps = list(path.glob("Products/Applications/*.app"))
        if len(apps) != 1:
            raise ValueError("The .xcarchive must hold one app")
        path = apps[0]
    if path.suffix != ".app":
        raise ValueError("Give an .app, .xcarchive or .ipa")
    return plistlib.loads((path / "Info.plist").read_bytes()), json.loads((path / "feature-flags.json").read_text())


def https(value, origin):
    try:
        url = urlsplit(value)
        url.port
    except ValueError:
        return False
    if url.scheme.lower() != "https" or not re.fullmatch(HOST, url.hostname or "") or "@" in url.netloc or re.search(r"\s", value):
        return False
    return not origin or (url.path in ("", "/") and "?" not in value and "#" not in value)


def problems(info, flags):
    def value(key):
        text = info.get(key)
        return "" if not isinstance(text, str) or "$(" in text else text

    found = []
    if info.get("CFBundleIdentifier") != BUNDLE_ID:
        found.append(f"The bundle ID is not {BUNDLE_ID}")
    if info.get("CFBundleSupportedPlatforms") != ["iPhoneOS"]:
        found.append("This is not a device build")
    if info.get("UIDeviceFamily") != IPHONE_ONLY:
        found.append("The app is not iPhone only; set TARGETED_DEVICE_FAMILY to 1")
    if "NSAppTransportSecurity" in info:
        found.append("The app allows plain HTTP; build with the Release configuration")
    defaults = {flag["key"]: flag["default"] for flag in flags["flags"]}
    found += [f"The {key} flag is OFF" for key in REQUIRED_FLAGS if defaults.get(key) is not True]

    found += [f"{name} is missing or is not an HTTPS origin" for key, name in ORIGINS.items() if not https(value(key), True)]
    if not https(value("SmallnextPrivacyPolicyURL"), False):
        found.append("SMALLNEXT_PRIVACY_POLICY_URL is missing or is not an HTTPS page")
    found += [f"{name} is missing or malformed" for key, (name, pattern) in PATTERNS.items()
              if not re.fullmatch(pattern, value(key))]
    app_id, sender = value("SmallnextFirebaseAppID").split(":"), value("SmallnextFirebaseSenderID")
    if sender and len(app_id) == 4 and app_id[1] != sender:
        found.append("SMALLNEXT_FIREBASE_APP_ID and SMALLNEXT_FIREBASE_SENDER_ID are from different projects")
    address, site_key = value("SmallnextAuthCaptchaURL"), value("SmallnextTurnstileSiteKey")
    if (address or site_key) and not (https(address, True) and re.fullmatch(SITE_KEY, site_key)):
        found.append("SMALLNEXT_AUTH_CAPTCHA_URL and SMALLNEXT_TURNSTILE_SITE_KEY must both be valid or both be empty")
    return found


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("app", type=Path, help="an .app, .xcarchive or .ipa")
    args = parser.parse_args(argv)
    try:
        info, flags = read_app(args.app)
        found = problems(info, flags)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError, ExpatError, zipfile.BadZipFile,
            zlib.error, plistlib.InvalidFileException) as error:
        print(f"Could not read the app: {error}", file=sys.stderr)
        return 1
    print(f"Version {info.get('CFBundleShortVersionString')} ({info.get('CFBundleVersion')})")
    if not info.get("SmallnextAuthCaptchaURL"):
        print("CAPTCHA is not set; sign-up works only while the Supabase CAPTCHA setting is OFF")
    for problem in found:
        print(f"FAIL {problem}", file=sys.stderr)
    if not found:
        print("PASS the app has the release settings; nothing was sent to a server")
    return 1 if found else 0


if __name__ == "__main__":
    raise SystemExit(main())
