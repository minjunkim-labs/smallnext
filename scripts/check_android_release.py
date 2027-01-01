#!/usr/bin/env python3
"""Check that a built Android app bundle can be uploaded: real settings, release flags, signing and 16 KB pages.

The app turns features off silently when a setting is missing or malformed, so the build itself cannot show it.
Prints setting names only, never their values.
"""
import argparse
import json
from pathlib import Path
import re
import struct
import sys
import zipfile
import zlib

from check_ios_release import SITE_KEY, https

REQUIRED_FLAGS = ("android_core_flow", "android_server_ai", "android_crash_reporting")
ORIGINS = ("SMALLNEXT_API_BASE_URL", "SMALLNEXT_SUPABASE_URL")
CAPTCHA = ("SMALLNEXT_AUTH_CAPTCHA_URL", "SMALLNEXT_TURNSTILE_SITE_KEY")
# The same patterns as ServerAI.kt and CrashReporting.kt.
PATTERNS = {
    "SMALLNEXT_SUPABASE_PUBLISHABLE_KEY": r"sb_publishable_[A-Za-z0-9_-]+",
    "SMALLNEXT_FIREBASE_APP_ID": r"1:[0-9]+:android:[0-9a-f]+",
    "SMALLNEXT_FIREBASE_SENDER_ID": r"[0-9]+",
    "SMALLNEXT_FIREBASE_PROJECT_ID": r"[a-z][a-z0-9-]{4,28}[a-z0-9]",
    "SMALLNEXT_FIREBASE_API_KEY": r"AIza[A-Za-z0-9_-]{35}",
}
PUBLIC = (*ORIGINS, "SMALLNEXT_PRIVACY_POLICY_URL", *PATTERNS, *CAPTCHA)
PAGE = 16384


def read_settings(path):
    """Read only the public settings from a Gradle properties file; signing passwords are never kept."""
    settings = {}
    # Java properties: Latin-1, and spaces after a value belong to it.
    for line in path.read_text(encoding="iso-8859-1").split("\n"):
        name, separator, value = line.partition("=")
        if separator and name.strip() in PUBLIC:
            settings[name.strip()] = re.sub(r"\\(.)", r"\1", value.lstrip())
    return settings


def smallest_alignment(library):
    """The smallest LOAD segment alignment of a 64-bit little-endian ELF file."""
    if library[:6] != b"\x7fELF\x02\x01":
        raise ValueError("A 64-bit native library is not a 64-bit ELF file")
    table, = struct.unpack_from("<Q", library, 32)
    size, count = struct.unpack_from("<HH", library, 54)
    return min(struct.unpack_from("<Q", library, table + size * index + 48)[0] for index in range(count)
               if struct.unpack_from("<I", library, table + size * index)[0] == 1)


def dex_string(value):
    """One whole ASCII string as a DEX file stores it: ULEB128 length, bytes, NUL."""
    length, prefix = len(value), bytearray()
    while length > 127:
        prefix.append(length & 127 | 128)
        length >>= 7
    return bytes(prefix) + bytes([length]) + value.encode() + b"\0"


def problems(archive, settings):
    names = archive.namelist()
    flags = json.loads(archive.read("base/assets/feature-flags.json"))
    defaults = {flag["key"]: flag["default"] for flag in flags["flags"]}
    found = [f"The {key} flag is OFF" for key in REQUIRED_FLAGS if defaults.get(key) is not True]
    if not any(re.fullmatch(r"META-INF/[^/]+\.(RSA|DSA|EC)", name) for name in names):
        found.append("The bundle is not signed; set the four SMALLNEXT_RELEASE_ properties")
    for name in names:
        if re.search(r"/lib/(arm64-v8a|x86_64)/[^/]+\.so$", name) and smallest_alignment(archive.read(name)) < PAGE:
            found.append(f"{name.rsplit('/', 1)[1]} does not support 16 KB pages")

    def value(name):
        return settings.get(name, "")

    found += [f"{name} is missing or is not an HTTPS origin" for name in ORIGINS if not https(value(name), True)]
    if not https(value("SMALLNEXT_PRIVACY_POLICY_URL"), False):
        found.append("SMALLNEXT_PRIVACY_POLICY_URL is missing or is not an HTTPS page")
    found += [f"{name} is missing or malformed" for name, pattern in PATTERNS.items() if not re.fullmatch(pattern, value(name))]
    app_id, sender = value("SMALLNEXT_FIREBASE_APP_ID").split(":"), value("SMALLNEXT_FIREBASE_SENDER_ID")
    if sender and len(app_id) == 4 and app_id[1] != sender:
        found.append("SMALLNEXT_FIREBASE_APP_ID and SMALLNEXT_FIREBASE_SENDER_ID are from different projects")
    address, site_key = map(value, CAPTCHA)
    if (address or site_key) and not (https(address, True) and re.fullmatch(SITE_KEY, site_key)):
        found.append(f"{CAPTCHA[0]} and {CAPTCHA[1]} must both be valid or both be empty")
    # A build made before the settings changed still holds the old ones.
    code = b"".join(archive.read(name) for name in names if re.fullmatch(r"base/dex/classes\d*\.dex", name))
    found += [f"{name} is not in the app; build it again with these settings" for name in PUBLIC
              if value(name) and dex_string(value(name)) not in code]
    return found


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("app", type=Path, help="the .aab file")
    parser.add_argument("--settings", type=Path, default=Path.home() / ".gradle/gradle.properties",
                        help="the Gradle properties file the build used (default: %(default)s)")
    args = parser.parse_args(argv)
    try:
        settings = read_settings(args.settings)
        with zipfile.ZipFile(args.app) as archive:
            found = problems(archive, settings)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError, struct.error, zipfile.BadZipFile, zlib.error) as error:
        print(f"Could not check the app: {error}", file=sys.stderr)
        return 1
    if not settings.get(CAPTCHA[0]):
        print("CAPTCHA is not set in the settings file; sign-up works only while the Supabase CAPTCHA setting is OFF")
    for problem in found:
        print(f"FAIL {problem}", file=sys.stderr)
    if not found:
        print("PASS the app has the release settings; nothing was sent to a server")
    return 1 if found else 0


if __name__ == "__main__":
    raise SystemExit(main())
