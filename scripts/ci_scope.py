#!/usr/bin/env python3
"""Select required checks from the full PR diff; unknown history checks everything."""

import json
import os
from pathlib import Path
import subprocess


PROJECTS = ("api", "container", "ios", "android")
SCOPED_FILES = {
    ".gitignore": (),
    ".editorconfig": (),
    ".github/dependabot.yml": (),
    ".github/workflows/project-checks.yml": PROJECTS,
    ".github/workflows/repository-checks.yml": (),
    ".github/workflows/agent-review.yml": (),
    ".github/workflows/api-checks.yml": ("api",),
    ".github/workflows/api-container.yml": ("container",),
    ".github/workflows/ios-checks.yml": ("ios",),
    ".github/workflows/android-checks.yml": ("android",),
    "scripts/ci_scope.py": PROJECTS,
    "scripts/test_ci_scope.py": PROJECTS,
    "scripts/check_repository.py": (),
    "scripts/review_failure.py": (),
    "scripts/review_report.py": (),
    "scripts/check_api_spec.py": ("api",),
    # The Rust contract test and this script replay one fixture.
    "scripts/oauth_quality.py": ("api",),
    "scripts/ios_simulator.py": ("ios",),
    "scripts/check_ios.sh": ("ios",),
    "scripts/gradle_retry.sh": ("android",),
    # The iOS job runs apps/ios/scripts/test-turnstile-page.cjs against this file.
    "infra/production/captcha/bridge.js": ("container", "ios"),
    ".mise.toml": (),
    "mise.lock": (),
    "rust-toolchain.toml": ("api", "container"),
    "Makefile": PROJECTS,
    ".dockerignore": ("container",),
    ".env.example": ("container",),
    # `make api-image-check` runs or bundles these through check_production_compose.py.
    **dict.fromkeys((
        "scripts/check_production_compose.py", "scripts/check_production_purge.py",
        "scripts/deploy_production.py", "scripts/prepare_production.py", "scripts/backup_ai_budget.py",
        "scripts/draft_release.py", "scripts/trusted_ci.py", "scripts/review_context.py",
    ), ("container",)),
    # No project job reads these: automation with its own trigger, and tools a person runs.
    **dict.fromkeys((
        ".github/workflows/draft-release.yml",
        ".github/workflows/enqueue.yml", ".github/workflows/merge-queue-dequeued.yml",
        ".github/workflows/rerun-unacquired.yml", ".github/workflows/trusted-aggregation.yml",
        "scripts/app_drive.py", "scripts/check_android_release.py", "scripts/check_ios_release.py", "scripts/human_review.py", "scripts/launch_evaluation.py",
        "scripts/oauth_bridge.py", "scripts/prepare_beta_accounts.sh", "scripts/rejudge_oauth_quality.py",
        "scripts/rerun_unacquired.py", "scripts/screen_evaluation.py", "scripts/screen_observer.py",
        "scripts/supplemental_evaluation.py", "scripts/supplemental_review.py",
    ), ()),
}
# Repository hygiene checks these on every run; no project job reads them. SCOPED_FILES wins.
HYGIENE_PREFIXES = (".agents/", ".baseline/", ".claude/", ".github/ISSUE_TEMPLATE/", "scripts/test_")


# App-hosted simulator tests check the bundle, Info.plist and Firebase setup; SmallnextCore logic runs in swift test.
SIMULATOR_PREFIXES = (
    "apps/ios/Sources/", "apps/ios/Tests/", "apps/ios/Config/", "apps/ios/scripts/",
    "apps/ios/Smallnext.xcodeproj/",
)
SIMULATOR_FILES = {
    "apps/ios/project.yml", "config/feature-flags.json", ".ci/toolchains.json", "Makefile",
    ".github/workflows/project-checks.yml", ".github/workflows/ios-checks.yml",
    "scripts/check_ios.sh", "scripts/ios_simulator.py", "scripts/environment.py", "scripts/ci_scope.py",
}


def changed_paths(event):
    """Return the changed paths, or None when history cannot prove what changed."""
    if "pull_request" in event:
        base = event["pull_request"]["base"]["sha"]
    elif "merge_group" in event:
        base = event["merge_group"]["base_sha"]
    else:
        base = event.get("before")
    if not base or set(base) == {"0"}:
        return None
    try:
        # A move between projects must select both the deleted and added paths.
        return subprocess.check_output(
            ["git", "diff", "--no-renames", "--name-only", base, "HEAD"], text=True,
        ).splitlines()
    except subprocess.CalledProcessError:
        return None


def projects(paths):
    return dict.fromkeys(PROJECTS, True) if paths is None else select(paths)


def scopes(event):
    return projects(changed_paths(event))


def outputs(event):
    """Project selection plus the iOS simulator decision, from one diff."""
    paths = changed_paths(event)
    return {**projects(paths), "ios_simulator": needs_simulator(paths)}


def needs_simulator(paths):
    if paths is None:
        return True
    return any(path.startswith(SIMULATOR_PREFIXES) or path in SIMULATOR_FILES for path in paths)


def select(paths):
    """Apply the same policy to local Git paths and trusted API diff paths."""
    selected = dict.fromkeys(PROJECTS, False)
    for path in paths:
        # Markdown under the API source tree is compiled in with include_str!.
        if (path.endswith(".md") and not path.startswith("services/api/src/")) or path.startswith("docs/"):
            continue
        if path in SCOPED_FILES:
            projects = SCOPED_FILES[path]
        elif path.startswith(HYGIENE_PREFIXES):
            projects = ()
        elif path.startswith((".github/workflows/", ".github/actions/", "scripts/", "contracts/")):
            projects = PROJECTS
        elif path.startswith("services/api/"):
            projects = ("api",) if path.startswith("services/api/tests/") else ("api", "container")
        elif path.startswith("infra/"):
            projects = ("container",)
        elif path.startswith("apps/ios/"):
            projects = ("ios",)
        elif path.startswith("apps/android/"):
            projects = ("android",)
        else:
            projects = PROJECTS
        for project in projects:
            selected[project] = True
    return selected


if __name__ == "__main__":
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    selected = outputs(event)
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        for name, enabled in selected.items():
            output.write(f"{name}={str(enabled).lower()}\n")
    print(json.dumps(selected))
