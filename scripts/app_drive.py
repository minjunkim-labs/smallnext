#!/usr/bin/env python3
"""Let an agent run the debug app, look at it and press its buttons (see docs/feature-map.md).

android: launch, shot, tree, tap, type, scroll, back, all through adb on the one connected device.
ios: launch and shot through simctl. simctl cannot tap, so iOS taps stay in XCUITest (TimingUITests).
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "dev.smallnext.app"


def run(argv, **kwargs):
    return subprocess.run(argv, check=True, capture_output=True, timeout=120, **kwargs).stdout


def flag_keys():
    return {flag["key"] for flag in json.loads((ROOT / "config/feature-flags.json").read_text())["flags"]}


def checked_flags(flags):
    unknown = sorted(set(flags) - flag_keys())
    if unknown:
        raise ValueError(f"Unknown flag {', '.join(unknown)}; keys are in config/feature-flags.json.")
    return flags


def android_launch_command(flags, off=()):
    extras = [part for key in checked_flags(flags) for part in ("--ez", key, "true")]
    extras += [part for key in checked_flags(off) for part in ("--ez", key, "false")]
    return ["adb", "shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity", *extras]


def ios_launch_command(flags, off=()):
    return ["xcrun", "simctl", "launch", "--terminate-running-process", "booted", PACKAGE,
            *[part for key in checked_flags(flags) for part in (f"-{key}", "YES")],
            *[part for key in checked_flags(off) for part in (f"-{key}", "NO")]]


def nodes(dump):
    """Visible nodes that carry text or a description, with their tap centre."""
    found = []
    for node in ET.fromstring(dump).iter("node"):
        label = node.get("text") or node.get("content-desc")
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if label and match:
            x1, y1, x2, y2 = map(int, match.groups())
            found.append({"label": label, "clickable": node.get("clickable") == "true",
                          "centre": ((x1 + x2) // 2, (y1 + y2) // 2)})
    return found


def ui_dump():
    out = run(["adb", "exec-out", "uiautomator", "dump", "/dev/tty"]).decode()
    return out[out.index("<?xml"):out.rindex("</hierarchy>") + len("</hierarchy>")]


def find(items, label):
    """Exact label first, then a substring; one match is required so a tap is never a guess."""
    for hits in ([n for n in items if n["label"] == label], [n for n in items if label in n["label"]]):
        if len(hits) == 1:
            return hits[0]
        if hits:
            raise ValueError(f"'{label}' matches {len(hits)} nodes: {[n['label'] for n in hits]}")
    raise ValueError(f"No node with '{label}'. Run `tree` to see what is on screen.")


def android_type_args(text):
    if not (text.isascii() and text.isprintable()):
        raise ValueError("adb input text types printable ASCII only; use a goal such as 'write report'.")
    return ["adb", "shell", "input", "text", re.sub(r"([^A-Za-z0-9.,@_+=:/-])", lambda m: "%s" if m.group() == " " else "\\" + m.group(), text)]


def android_scroll_args(direction, width, height):
    """Swipe along the middle line. `down` shows content further down the page, so the finger moves up."""
    if direction not in ("up", "down"):
        raise ValueError("scroll takes 'up' or 'down'.")
    top, bottom = height // 5, height * 3 // 5  # stay above the fixed bottom button bar
    start, end = (bottom, top) if direction == "down" else (top, bottom)
    return ["adb", "shell", "input", "swipe", str(width // 2), str(start), str(width // 2), str(end), "300"]


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="platform", required=True)
    commands = {"android": sub.add_parser("android").add_subparsers(dest="command", required=True),
                "ios": sub.add_parser("ios").add_subparsers(dest="command", required=True)}
    for group in commands.values():
        launch = group.add_parser("launch")
        launch.add_argument("--flag", action="append", default=[], help="feature flag key to turn on")
        launch.add_argument("--off", action="append", default=[], help="feature flag key to turn off")
        group.add_parser("shot").add_argument("path")
    android = commands["android"]
    android.add_parser("tree")
    android.add_parser("tap").add_argument("label")
    android.add_parser("type").add_argument("text")
    android.add_parser("scroll").add_argument("direction", choices=["up", "down"])
    android.add_parser("back")
    args = parser.parse_args(argv)
    try:
        if (args.platform, args.command) == ("android", "launch"):
            run(["adb", "shell", "am", "force-stop", PACKAGE])
            print(run(android_launch_command(args.flag, args.off)).decode())
        elif (args.platform, args.command) == ("ios", "launch"):
            print(run(ios_launch_command(args.flag, args.off)).decode())
        elif (args.platform, args.command) == ("android", "shot"):
            Path(args.path).write_bytes(run(["adb", "exec-out", "screencap", "-p"]))
        elif (args.platform, args.command) == ("ios", "shot"):
            run(["xcrun", "simctl", "io", "booted", "screenshot", args.path])
        elif args.command == "tree":
            for node in nodes(ui_dump()):
                print(("[button] " if node["clickable"] else "         ") + node["label"].replace("\n", " "))
        elif args.command == "tap":
            x, y = find(nodes(ui_dump()), args.label)["centre"]
            run(["adb", "shell", "input", "tap", str(x), str(y)])
        elif args.command == "type":
            run(android_type_args(args.text))
        elif args.command == "scroll":
            size = re.search(r"(\d+)x(\d+)", run(["adb", "shell", "wm", "size"]).decode())
            run(android_scroll_args(args.direction, int(size[1]), int(size[2])))
        elif args.command == "back":
            run(["adb", "shell", "input", "keyevent", "KEYCODE_BACK"])
    except (ValueError, subprocess.CalledProcessError, subprocess.TimeoutExpired, FileNotFoundError) as error:
        detail = error.stderr.decode().strip() if isinstance(error, subprocess.CalledProcessError) else error
        sys.exit(f"app_drive: {detail}")


if __name__ == "__main__":
    main(sys.argv[1:])
