#!/usr/bin/env python3
"""Validate text files, local documentation links, CI action pins, feature flags, and design tokens."""

from datetime import date, datetime
import json
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import unquote, urlsplit
from zoneinfo import ZoneInfo


ROOT = Path(__file__).resolve().parents[1]
TEXT_SUFFIXES = {
    ".md", ".py", ".yml", ".yaml", ".json", ".toml", ".rs", ".swift",
    ".kt", ".kts", ".sql", ".xml", ".properties", ".pbxproj", ".xcscheme",
    ".xcworkspacedata", ".sh",
}
TEXT_NAMES = {
    ".gitignore", ".gitattributes", ".editorconfig", ".dockerignore", "CODEOWNERS",
    "Dockerfile", "Makefile", "Caddyfile", "gradlew", "Cargo.lock",
}
LINK_PATTERN = re.compile(r"!?\[[^\]]*\]\(([^\s)]+)(?:\s+[^)]*)?\)")
ACTION_PATTERN = re.compile(r"^\s*(?:-\s*)?uses:\s*([^\s#]+)", re.MULTILINE)
DESIGN = "docs/DESIGN.md"
IOS_THEME = "apps/ios/Sources/FireflyTheme.swift"
ANDROID_THEME = "apps/android/app/src/main/java/dev/smallnext/app/progress/FireflyTheme.kt"
# DESIGN.md section: (Swift enum, Kotlin object)
THEME_TYPES = {
    "colors": ("FireflyColor", "FireflyColors"),
    "typography": ("FireflyType", "FireflyType"),
    "rounded": ("FireflyRadius", "FireflyShapes"),
    "spacing": ("FireflySpacing", "FireflySpacing"),
    "motion": ("FireflyMotion", "FireflyMotion"),
}
# App icon colors live in the icon assets, not in the theme files.
TOKENS_OUTSIDE_THEMES = {"icon-ground", "icon-firefly"}
# These typography tokens use the system size, so they may have no fontSize to compare (meta comes with #611).
SYSTEM_SIZE_TYPOGRAPHY = {"body", "label", "meta"}
MAX_DESIGN_SOURCE_BYTES = 200_000
NUMBER = r"(\d+(?:\.\d+)?)"


def trailing_whitespace_lines(text):
    # Split on "\n" only, like git and editors: str.splitlines() also cuts at U+2028, \v, \f.
    return [n for n, line in enumerate(text.split("\n"), 1) if line.rstrip(" \t") != line]


def crlf_paths(root):
    """Return files whose index or working copy has CRLF, whatever their suffix."""
    listing = subprocess.run(
        ["git", "ls-files", "--eol", "--cached", "--others", "--exclude-standard", "-z"],
        cwd=root,
        check=True,
        stdout=subprocess.PIPE,
    ).stdout.decode("utf-8")
    found = []
    for entry in filter(None, listing.split("\0")):
        info, name = entry.split("\t", 1)
        fields = info.split()
        # Bot commits made through the API skip .gitattributes normalization.
        if "attr/-text" not in fields and {"i/crlf", "i/mixed", "w/crlf", "w/mixed"} & set(fields[:2]):
            found.append(name)
    return found


def positive_integer(value):
    return type(value) is int and value > 0


def validate_flags(registry, today=None):
    today = today or datetime.now(ZoneInfo("Asia/Seoul")).date()
    if not isinstance(registry, dict) or type(registry.get("version")) is not int or registry["version"] != 1 or not isinstance(registry.get("flags"), list):
        return ["Feature flags: expected version 1 and a flags array"]
    errors, keys = [], set()
    for index, flag in enumerate(registry["flags"]):
        prefix = f"Feature flag {index}"
        if not isinstance(flag, dict):
            errors.append(f"{prefix}: expected an object")
            continue
        key = flag.get("key")
        if not isinstance(key, str) or not re.fullmatch(r"[a-z][a-z0-9]*(?:_[a-z0-9]+)*", key) or key in keys:
            errors.append(f"{prefix}: key must be unique snake_case")
        elif key:
            keys.add(key)
        phase = flag.get("phase")
        if phase not in ("development", "released") or type(flag.get("default")) is not bool:
            errors.append(f"{prefix}: expected a valid phase and boolean default")
        if phase == "development" and flag.get("default") is not False:
            errors.append(f"{prefix}: unfinished features must default to OFF")
        if phase == "released" and not positive_integer(flag.get("release_issue")):
            errors.append(f"{prefix}: link the release approval issue")
        if not isinstance(flag.get("owner"), str) or not flag["owner"].strip() or not positive_integer(flag.get("issue")):
            errors.append(f"{prefix}: owner and issue are required")
        try:
            remove_by = date.fromisoformat(flag.get("remove_by", ""))
            if remove_by < today:
                errors.append(f"{prefix}: remove_by has expired; remove the flag or record a new date")
        except (TypeError, ValueError):
            errors.append(f"{prefix}: remove_by must be YYYY-MM-DD")
    return errors


def codeql_source_drift(root):
    """init and analyze must share one github/codeql-action commit."""
    path = ".github/workflows/codeql.yml"
    text = (root / path).read_text(encoding="utf-8")
    if len(set(re.findall(r"uses:\s*github/codeql-action/[\w-]+@([0-9a-f]{40})", text))) > 1:
        return [f"{path}: every github/codeql-action step must use one commit"]
    return []


def design_tokens(text):
    """Read {section: {token: value}} for THEME_TYPES from the frontmatter; typography keeps only fontSize."""
    frontmatter = re.match(r"---\n(.*?)\n---\n", text, re.DOTALL)
    if not frontmatter:
        raise ValueError("missing frontmatter")
    tokens = {section: {} for section in THEME_TYPES}
    section = token = token_indent = None
    for line in frontmatter[1].split("\n"):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        if not line[0].isspace():
            section, token, token_indent = line.split(":")[0].strip(), None, None
            continue
        if section not in THEME_TYPES:
            continue
        entry = re.fullmatch(r"""( +)([\w-]+):\s*(?:"([^"]*)"|'([^']*)'|([^\s"'#][^#]*?))?\s*(?:\s#.*)?""", line)
        if not entry:
            raise ValueError(f"cannot read {section} line: {line.strip()}")
        indent, key, value = len(entry[1]), entry[2], entry[3] or entry[4] or entry[5]
        token_indent = token_indent or indent
        if indent == token_indent:
            if key in tokens[section]:
                raise ValueError(f"duplicate token {section}.{key}")
            token = key
            if section == "typography" and value:
                raise ValueError(f"typography.{token} has no fontSize line: {line.strip()}")
            tokens[section][token] = None if section == "typography" else value
        elif section != "typography":
            raise ValueError(f"cannot read {section} line: {line.strip()}")
        elif key == "fontSize":
            tokens[section][token] = value or ""
        elif re.fullmatch(r"font[-_]?size", key, re.IGNORECASE):
            raise ValueError(f"typography.{token} has no fontSize line: {line.strip()}")
    for name, size in list(tokens["typography"].items()):
        if size is None:
            if name not in SYSTEM_SIZE_TYPOGRAPHY:
                raise ValueError(f"typography.{name} has no fontSize line")
            del tokens["typography"][name]
    for section, values in tokens.items():
        if not values:
            raise ValueError(f"no {section} tokens in frontmatter")
    return tokens


def theme_block(source, name):
    """Return the body of one Swift enum or Kotlin object, or an empty string."""
    start = re.search(rf"\b(?:enum|object)\s+{name}\b[^{{]*{{", source)
    depth = 1
    for brace in re.finditer(r"[{}]", source[start.end():] if start else ""):
        depth += 1 if brace[0] == "{" else -1
        if not depth:
            return source[start.end():start.end() + brace.start()]
    return ""


def theme_expression(block, name, swift_type_size=False):
    """Return the source expression assigned to name, or None when it is not declared."""
    if swift_type_size:
        found = re.search(rf"\bcase\b[^:]*\.{name}\b[^:]*:\s*(?:return\s*)?\(\s*(?:size:\s*)?([^,]*?)\s*,", block)
    else:
        found = re.search(
            rf"\b(?:let|val)\s+{name}\b[^=]*=\s*(.*?)"
            r"(?=\s*(?:\b(?:private|internal|public|static|const)\s+)*\b(?:let|val|var|func|fun|case)\b|\s*\Z)",
            block, re.DOTALL)
    return found[1] if found else None


def theme_value(expression, section, unit, kotlin):
    """Convert an expression to DESIGN.md units; None means its shape is not one we can compare."""
    if section == "colors":
        if kotlin:
            color = re.fullmatch(r"Color\(\s*0x([0-9A-Fa-f]{2})([0-9A-Fa-f]{6})\s*\)", expression)
            return (color[2] + color[1]).upper() if color else None
        color = re.fullmatch(rf"Color\(\s*rgb:\s*0x([0-9A-Fa-f]{{6}})\s*(?:,\s*opacity:\s*{NUMBER}\s*)?\)", expression)
        return f"{color[1]}{int(float(color[2] or 1) * 255 + 0.5):02X}".upper() if color else None
    if kotlin and section == "typography":
        numbers = re.findall(rf"\bfontSize\s*=\s*{NUMBER}\.sp\b", expression)
    elif kotlin and section == "rounded":
        # A shape may round only some corners, but every corner it names must use the token.
        shape = re.fullmatch(rf"RoundedCornerShape\((?:\s*(?:\w+\s*=\s*)?{NUMBER}\.dp\s*(?:,|(?=\))))+\s*\)", expression)
        numbers = re.findall(rf"{NUMBER}\.dp", expression) if shape else []
    else:
        suffix = "" if not kotlin else r"\.dp" if unit == "px" else "f?"
        numbers = re.findall(rf"\A{NUMBER}{suffix}\Z", expression)
    values = {float(number) / (1000 if kotlin and unit == "s" else 1) for number in numbers}
    return values.pop() if len(values) == 1 else None


def read_design_source(root, path):
    """Read one repository file; refuse symlinks anywhere in its path and files too large for the patterns here."""
    file = root / path
    if file.resolve() != root.resolve() / path:
        raise ValueError(f"{path} is behind a symlink")
    if file.stat().st_size > MAX_DESIGN_SOURCE_BYTES:
        raise ValueError(f"{path} is too large")
    return file.read_text(encoding="utf-8")


def design_token_drift(root):
    """DESIGN.md frontmatter tokens must have the same value in both theme files."""
    try:
        tokens = design_tokens(read_design_source(root, DESIGN))
        # Drop comments so that a commented-out declaration is not read as a value.
        themes = {path: re.sub(r"/\*.*?\*/|//[^\n]*", "", read_design_source(root, path), flags=re.DOTALL)
                  for path in (IOS_THEME, ANDROID_THEME)}
    except (OSError, ValueError) as error:
        return [f"{DESIGN}: design tokens: {error}"]
    errors = []
    for section, values in tokens.items():
        for token, value in values.items():
            if token in TOKENS_OUTSIDE_THEMES:
                continue
            pattern = r"#([0-9A-Fa-f]{6})([0-9A-Fa-f]{2})?" if section == "colors" else rf"{NUMBER}(px|s)?"
            parsed = re.fullmatch(pattern, value or "")
            if not parsed:
                errors.append(f"{DESIGN}: {section}.{token}: cannot read value {value}")
                continue
            unit = None if section == "colors" else parsed[2]
            expected = (parsed[1] + (parsed[2] or "FF")).upper() if section == "colors" else float(parsed[1])
            for path, type_name in zip(themes, THEME_TYPES[section]):
                kotlin = path == ANDROID_THEME
                name = re.sub(r"-(\w)", lambda match: match[1].upper(), token)
                if kotlin and section == "motion" and unit != "px":
                    # Kotlin keeps plain numbers as const val; dp values cannot be const.
                    name = token.replace("-", "_").upper() + ("_MILLIS" if unit == "s" else "")
                expression = theme_expression(theme_block(themes[path], type_name), name,
                                              swift_type_size=section == "typography" and not kotlin)
                if expression is None:
                    errors.append(f"{path}: {section}.{token}: missing {type_name}.{name} ({DESIGN} has {value})")
                elif theme_value(expression, section, unit, kotlin) != expected:
                    errors.append(f"{path}: {section}.{token}: {type_name}.{name} is {expression}, but {DESIGN} has {value}")
    return errors


def main():
    tracked = subprocess.run(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
        cwd=ROOT,
        check=True,
        stdout=subprocess.PIPE,
    ).stdout.decode("utf-8").split("\0")
    paths = [ROOT / name for name in tracked if name]
    crlf = crlf_paths(ROOT)
    errors = [f"{name}: use LF line endings" for name in crlf]
    checked = 0

    if not paths:
        print("FAIL: no tracked files; stage repository files before checking.")
        return 1

    for path in paths:
        name = path.relative_to(ROOT).as_posix()
        if path.suffix not in TEXT_SUFFIXES and path.name not in TEXT_NAMES:
            continue
        checked += 1
        if path.is_symlink():
            errors.append(f"{name}: text files must not be symlinks")
            continue
        try:
            raw = path.read_bytes()
            text = raw.decode("utf-8")
        except (OSError, UnicodeDecodeError) as error:
            errors.append(f"{name}: cannot read UTF-8 text ({error})")
            continue
        room_schema = name.startswith("apps/android/app/schemas/") and path.suffix == ".json"
        # Room's schema exporter writes JSON without a final newline.
        if raw and not raw.endswith(b"\n") and not room_schema:
            errors.append(f"{name}: missing final newline")
        if b"\r" in raw and name not in crlf:
            errors.append(f"{name}: use LF line endings")
        for number in trailing_whitespace_lines(text):
            errors.append(f"{name}:{number}: trailing whitespace")

        # .claude/skills/ holds upstream bytes that `baseline check` pins; a link to a skill
        # the baseline deliberately leaves out (statechart) is not ours to fix here.
        if path.suffix == ".md" and not name.startswith(".claude/skills/"):
            without_fences = re.sub(r"```[^\n]*\n.*?```", "", text, flags=re.DOTALL)
            for target in LINK_PATTERN.findall(without_fences):
                parts = urlsplit(target)
                if parts.scheme or parts.netloc or not parts.path:
                    continue
                if parts.path.startswith("/"):
                    errors.append(f"{name}: use repository-relative links ({target})")
                    continue
                destination = (path.parent / unquote(parts.path)).resolve()
                if not destination.is_relative_to(ROOT):
                    errors.append(f"{name}: link leaves repository ({target})")
                elif not destination.exists():
                    errors.append(f"{name}: broken local link ({target})")

        if name.startswith(".github/workflows/"):
            for action in ACTION_PATTERN.findall(text):
                if action.startswith("./"):
                    continue
                if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_./-]+@[0-9a-f]{40}", action):
                    errors.append(f"{name}: pin external actions to full commit SHA ({action})")

    flags = ROOT / "config/feature-flags.json"
    try:
        if flags.is_symlink():
            raise ValueError("refusing to follow a symlink")
        errors.extend(validate_flags(json.loads(flags.read_text(encoding="utf-8"))))
    except (OSError, ValueError) as error:
        errors.append(f"Feature flags: {error}")
    errors.extend(codeql_source_drift(ROOT))
    errors.extend(design_token_drift(ROOT))

    if errors:
        print("FAIL: repository hygiene")
        print("\n".join(errors))
        return 1
    print(f"PASS: {checked} repository text files; whitespace, local links, action pins, feature flags, design tokens.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
