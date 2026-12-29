"""PreToolUse hook: allow a few `python3 -I .baseline/baseline.py` commands of the pinned copy and nothing else.

Auto mode drops an allow rule for these commands (an interpreter with a flag), and a rule cannot see which
code it runs. This hook answers "allow" only when the copy has the sha256 given in `--sha256`, which lives
in `.claude/settings.json`, a path Claude Code does not let an agent change without a prompt or the auto
mode classifier. Git refs are not trusted: an agent can move them. Otherwise the hook prints nothing and
the call goes through the normal permission flow. Deny rules still win.

A reviewer runs origin/main's copy, so a PR cannot change the code it runs: `python3 -I <(git --no-replace-objects
show --no-textconv origin/main:.baseline/baseline.py) ...` takes the same commands but `enqueue`. An agent can move
origin/main, so the hook runs that same git command and allows only when the bytes have the pinned sha256. The two
options make the output the stored blob, the same on both runs. As with the local copy, a writer running at the same
time could change the ref or the file between the hook and the command; the hook does not guard against that.

Allowed: `enqueue <PR number> <40-hex SHA>` exactly, and the read, check or PR comment commands in SUBCOMMANDS with
plain words only. A command with any character outside SAFE (so no `;`, `&`, `|`, `<`, `>`, `$`, backtick,
backslash, glob or newline), an option outside FLAGS and OPTIONS (no abbreviations, one value each), a PR that
is not a plain number or `--remote` with any value but `origin` (either could write to another repository) gets nothing.
Never `run` or `doctor`: they execute what `.baseline/commands.json` or `.mise.toml` names, which is not pinned.
`review-report` also takes the flag `--owner-decision`; no other subcommand does. `unlabel <number> <label>` takes no
option, and the label must be one of REMOVABLE_LABELS: a free label could take off one a project gates work on, and
`ready-for-human` and `wontfix` hold agents back, so taking either off always asks.
A command that names a PR also needs `git remote get-url origin` to be the GitHub repository given in `--repo`, which
sits next to `--sha256` in `.claude/settings.json`: the remote is the agent's to change, the settings file is not.
baseline.py reads the URL with the same config (no system file), so both see the same repository.
`review-report --file <path>` could post any local file, so the path must resolve to the one file
`git rev-parse --git-path baseline-review.md` names (inside the git directory, so never tracked; a linked worktree
has its own), and that file must be a regular file with one link, not a symlink. A git error means no answer.
`review-report` checks the file again on the descriptor it reads.
`--file -` gets nothing: the Bash tool gives no stdin, and SAFE refuses a heredoc.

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
import stat
import subprocess
import sys

PREFIX = "python3 -I .baseline/baseline.py "
MAIN_COPY = ["git", "--no-replace-objects", "show", "--no-textconv", "origin/main:.baseline/baseline.py"]
MAIN = "python3 -I <(" + " ".join(MAIN_COPY) + ") "
ENQUEUE = re.compile(re.escape(PREFIX) + r"enqueue [1-9][0-9]{0,9} [0-9a-f]{40}")
SUBCOMMANDS = {"review-preflight", "review-status", "review-report", "check", "budget", "unlabel"}
NO_PR = {"check", "budget"}
PR = re.compile(r"[1-9][0-9]{0,9}")
FLAGS = {"--json"}
OPTIONS = {"--remote", "--file", "--thread", "--exception"}
REMOVABLE_LABELS = {"needs-triage", "needs-info", "ready-for-agent", "career-evidence",
                    "wayfinder:map", "wayfinder:research", "wayfinder:prototype", "wayfinder:grilling", "wayfinder:task"}
# Words, spaces, quotes, URL punctuation and Korean prose marks: bash, zsh and shlex split these the same way.
SAFE = re.compile(r"[\w '\".,:/=@+%\-·「」—…]*")
# GIT_* that change no repository, object or config git reads: anything else in the environment means no answer.
GIT_ENV_OK = re.compile(r"GIT_(EDITOR|SEQUENCE_EDITOR|PAGER|TERMINAL_PROMPT|ASKPASS|(AUTHOR|COMMITTER)_(NAME|EMAIL|DATE))")
MAX_COPY_BYTES = 4 << 20
GITHUB_REMOTE = re.compile(r"^(?:(?:https?|ssh)://(?:[^\s/@?#\\]*@)?github\.com/|(?:[\w.-]+@)?github\.com:)([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+?)(?:\.git)?/?$")
REPO = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
REVIEW_FILE = "baseline-review.md"


def subcommand(command):
    """(the subcommand when the command may be allowed, else None, the `--file` value or None)."""
    if ENQUEUE.fullmatch(command):
        return "enqueue", None
    prefix = next((p for p in (PREFIX, MAIN) if command.startswith(p)), "")
    if not prefix or not SAFE.fullmatch(command[len(prefix):]):
        return None, None
    words = shlex.split(command[len(prefix):])
    if not words or words[0] not in SUBCOMMANDS:
        return None, None
    if words[0] in NO_PR:
        return (words[0] if len(words) == 1 else None), None
    if len(words) < 2 or not PR.fullmatch(words[1]):
        return None, None
    if words[0] == "unlabel":
        return ("unlabel" if len(words) == 3 and words[2] in REMOVABLE_LABELS else None), None
    rest, file = words[2:], None
    while rest:
        option, rest = rest[0], rest[1:]
        if option in FLAGS or (option == "--owner-decision" and words[0] == "review-report"):
            continue
        if option not in OPTIONS or not rest:
            return None, None
        value, rest = rest[0], rest[1:]
        if value.startswith(("=", "-")) or (option == "--remote" and value != "origin"):  # zsh expands a leading "="
            return None, None
        if option == "--file":
            file = value
    return words[0], file


def git(cwd, *args):
    """stdout of git in cwd. Any failure or a slow git raises, and the hook says nothing.

    The folder and its git config are the agent's, and that config can name programs for git to run. The hook calls
    `remote get-url origin`, `rev-parse --git-path`, `cat-file -t`, `cat-file -s` and `show` of an object `cat-file -t` called a blob. The
    options and variables here turn off the programs we know those calls can reach: fsmonitor, hooks, the pager,
    and the fetch a partial clone makes for a missing object (GIT_NO_LAZY_FETCH, and
    GIT_ALLOW_PROTOCOL=none for a git without it). This is a list of known keys, not a sandbox.
    The user's global config stays. A GIT_* variable outside GIT_ENV_OK could make the shell's git in the allowed
    command read another repository or other objects, so the hook gives no answer then; it cannot see what the
    shell profile adds.
    """
    if any(k.startswith("GIT_") and not GIT_ENV_OK.fullmatch(k) for k in os.environ):
        raise ValueError("GIT_* in the environment")
    env = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_TERMINAL_PROMPT="0", GIT_NO_REPLACE_OBJECTS="1",
               GIT_PAGER="cat", GIT_NO_LAZY_FETCH="1", GIT_ALLOW_PROTOCOL="none")
    return subprocess.run(["git", "--no-pager", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null",
                           "-c", "log.showSignature=false", *args],
                          cwd=cwd, env=env, stdin=subprocess.DEVNULL, capture_output=True, timeout=5, check=True).stdout


def review_file(cwd, file):
    """True when `file` from cwd is the git directory's review file: a regular file with one link, not a symlink."""
    fixed = os.path.join(cwd, git(cwd, "rev-parse", "--git-path", REVIEW_FILE).decode("utf-8").rstrip("\n"))
    st = os.lstat(fixed)
    return (os.path.realpath(os.path.join(cwd, file)) == os.path.realpath(fixed)
            and stat.S_ISREG(st.st_mode) and st.st_nlink == 1)


def origin_is(cwd, repo):
    """True when origin is the GitHub repository repo (owner/name, case ignored as GitHub does)."""
    url = git(cwd, "remote", "get-url", "origin").decode("utf-8").rstrip("\n")
    match = GITHUB_REMOTE.search(url)
    return bool(match) and match.group(1).casefold() == repo.casefold()


def allowed(event, want, repo):
    if event.get("tool_name") != "Bash":
        return None
    command, cwd = event["tool_input"]["command"], event["cwd"]
    name, file = subcommand(command)
    if name is None or (name not in NO_PR and not origin_is(cwd, repo)):
        return None
    if command.startswith(MAIN):
        if git(cwd, "--no-replace-objects", "cat-file", "-t", MAIN_COPY[-1]) != b"blob\n":
            return None
        if int(git(cwd, "--no-replace-objects", "cat-file", "-s", MAIN_COPY[-1])) > MAX_COPY_BYTES:
            return None
        code = git(cwd, *MAIN_COPY[1:])
    else:
        folder = os.path.join(cwd, ".baseline")
        copy = os.path.join(folder, "baseline.py")
        if os.path.islink(folder) or os.path.islink(copy):
            return None
        with open(copy, "rb") as f:
            code = f.read(MAX_COPY_BYTES + 1)
    if len(code) > MAX_COPY_BYTES or hashlib.sha256(code).hexdigest() != want:
        return None
    return name if file is None or review_file(cwd, file) else None


def main(argv):
    try:
        if len(argv) != 4 or argv[0] != "--sha256" or not re.fullmatch(r"[0-9a-f]{64}", argv[1]) \
                or argv[2] != "--repo" or not REPO.fullmatch(argv[3]):
            return 0
        name = allowed(json.load(sys.stdin), argv[1], argv[3])
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError):
        name = None
    if name:
        print(json.dumps({"hookSpecificOutput": {
            "hookEventName": "PreToolUse", "permissionDecision": "allow",
            "permissionDecisionReason": f"baseline {name} (pinned copy)",
            "additionalContext": f"baseline {name} 훅이 고정된 baseline.py(sha256 {argv[1][:12]})로 허용했다"}}))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
