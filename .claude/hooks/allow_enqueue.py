"""PreToolUse hook: allow a few pinned `python3 -I .baseline/baseline.py` commands and nothing else.

Auto mode drops an allow rule for these commands (an interpreter with a flag), and a rule cannot see which
code it runs. This hook answers "allow" only when the copy has the sha256 given in `--sha256`, which lives
in `.claude/settings.json`, a path Claude Code does not let an agent change without a prompt or the auto
mode classifier. Git refs are not trusted: an agent can move them. Otherwise the hook prints nothing and
the call goes through the normal permission flow. Deny rules still win.

Allowed: `enqueue <PR number> <40-hex SHA>` exactly, and the read, check or PR comment commands in READ with
plain words only. A command with any character outside SAFE (so no `;`, `&`, `|`, `<`, `>`, `$`, backtick,
backslash, glob or newline), an option outside FLAGS and OPTIONS (no abbreviations, one value each), `--file` with any value but
`-` (`review-report --file <path>` could post a local file), a PR that is not a plain number or `--remote`
with any value but `origin` (either could write to another repository) gets nothing.

On allow it also sets `hookSpecificOutput.additionalContext`, so the session can see that the hook ran:
`permissionDecisionReason` goes to the debug log only for "allow", while additionalContext is "added to Claude's
context alongside the tool result" (PreToolUse decision control table).
https://code.claude.com/docs/en/hooks#pretooluse-decision-control (checked 2026-12-05)
"""
import hashlib
import json
import os
import re
import shlex
import sys

PREFIX = "python3 -I .baseline/baseline.py "
ENQUEUE = re.compile(re.escape(PREFIX) + r"enqueue [1-9][0-9]{0,9} [0-9a-f]{40}")
# Never `run` or `doctor`: they execute what `.baseline/commands.json` or `.mise.toml` names, which is not pinned.
READ = {"review-preflight", "review-status", "review-report", "cross-review", "bot-review", "check", "budget"}
NO_PR = {"check", "budget"}
# The PR is a number of the origin repository only: a URL or another remote would write to a repository outside the project.
PR = re.compile(r"[1-9][0-9]{0,9}")
FLAGS = {"--json", "--dry-run"}  # every other option takes one value
OPTIONS = {"--remote", "--file", "--thread", "--exception", "--app", "--effort", "--implementer", "--why"}
# Words, spaces, quotes, URL punctuation and Korean prose marks: bash, zsh and shlex split these the same way.
SAFE = re.compile(r"[\w '\".,:/=@+%\-·「」—…]*")


def subcommand(command):
    """The subcommand when the command may be allowed, else None."""
    if ENQUEUE.fullmatch(command):
        return "enqueue"
    if not command.startswith(PREFIX) or not SAFE.fullmatch(command):
        return None
    words = shlex.split(command)
    if len(words) < 4 or words[3] not in READ:
        return None
    if words[3] in NO_PR:
        return words[3] if len(words) == 4 else None
    if len(words) < 5 or not PR.fullmatch(words[4]):
        return None
    rest = words[5:]
    while rest:
        option, rest = rest[0], rest[1:]
        if option in FLAGS:
            continue
        if option not in OPTIONS or not rest:
            return None
        value, rest = rest[0], rest[1:]
        if value.startswith("=") or (value.startswith("-") and option != "--file"):  # zsh expands a leading "="
            return None
        if (option == "--file" and value != "-") or (option == "--remote" and value != "origin"):
            return None
    return words[3]


def allowed(event, want):
    if event.get("tool_name") != "Bash":
        return None
    name = subcommand(event["tool_input"]["command"])
    if name is None:
        return None
    folder = os.path.join(event["cwd"], ".baseline")
    copy = os.path.join(folder, "baseline.py")
    if os.path.islink(folder) or os.path.islink(copy):
        return None
    with open(copy, "rb") as f:
        return name if hashlib.sha256(f.read()).hexdigest() == want else None


def main(argv):
    try:
        if len(argv) != 2 or argv[0] != "--sha256" or not re.fullmatch(r"[0-9a-f]{64}", argv[1]):
            return 0
        name = allowed(json.load(sys.stdin), argv[1])
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        name = None
    if name:
        print(json.dumps({"hookSpecificOutput": {
            "hookEventName": "PreToolUse", "permissionDecision": "allow",
            "permissionDecisionReason": f"baseline {name} (pinned copy)",
            "additionalContext": f"baseline {name} 훅이 고정된 baseline.py(sha256 {argv[1][:12]})로 허용했다"}}))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
