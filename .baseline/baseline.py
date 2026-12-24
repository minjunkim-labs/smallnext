"""repo-baseline v2: copy the core into a repo and check that it still matches.

Python 3.9+ standard library only. Run with `python3 -I`. In a consumer repo every command
runs from the pinned copy `.baseline/baseline.py`.
"""
import argparse
import ast
import copy
from datetime import datetime, timedelta, timezone
import difflib
import fnmatch
import hashlib
import itertools
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from urllib.parse import quote

VERSION = "2.14.1"
START, END = b"<!-- baseline:start -->\n", b"<!-- baseline:end -->\n"
ENV_IGNORE = (".env", ".env.*", "!.env.example", "*.pem", "*.key", "*.p12")  # the v1 core gitignore had the same
ENV_SAMPLES = (".env", ".env.local", "a.pem", "a.key", "a.p12")
# core/.claude/settings.json's deny list. upgrade and fix-settings add the lines a consumer's settings.json lacks:
# a consumer may add rules (not the OLD_ASK lines, which every fix drops), never drop these.
# test_baseline.py keeps this equal to core/.
CORE_DENY = (
    "Read(**/.env*)", "Read(**/.env*/**)", "Read(~/.ssh/**)", "Read(~/.aws/**)", "Bash(git push * main)",
    "Bash(git push * main *)", "Bash(git push *:main)", "Bash(git push *:main *)", "Bash(git push *refs/heads/main*)",
    "Bash(git push *--force*)", "Bash(git push *-f)", "Bash(git push *-f *)", "Bash(git push * +*)",
    "Bash(git push *--mirror*)", "Bash(git push *--all*)", "Bash(git reset *--hard*)", "Bash(git clean *)",
    "Bash(gh api *protection*)", "Bash(gh api *rulesets*)", "Bash(gh api *hooks*)", "Bash(gh api *collaborators*)",
    "Bash(gh api *secrets*)", "Bash(gh api *allow_*merge*)", "Bash(gh api *-X DELETE*)", "Bash(gh api *-XDELETE*)",
    "Bash(gh api *--method DELETE*)", "Bash(gh api *--method=DELETE*)", "Bash(gh api *X DELETE*)", "Bash(gh api *XDELETE*)",
    "Bash(gh api *X=DELETE*)", "Bash(gh api *X delete*)", "Bash(gh api *Xdelete*)", "Bash(gh api *X=delete*)", "Bash(gh api *--method delete*)", "Bash(gh api *--method=delete*)", "Bash(gh secret *)", "Bash(gh repo edit *)",
    "Bash(gh repo delete *)", "Bash(gh pr merge *)", "Bash(gh api *pulls/*/merge*)",
    "Bash(gh api *mergePullRequest*)", "Bash(gh api *enqueuePullRequest*)",
    "Bash(gh api *enablePullRequestAutoMerge*)", "Bash(*baseline.py*github*apply*)", "Bash(gh api *=@*.env*)",
    "Bash(gh api *=@*.pem*)", "Bash(gh api *=@*.key*)", "Bash(gh api *=@*.p12*)", "Bash(gh api *=@*.ssh/*)", "Bash(gh api *=@*.aws/*)",
    "Bash(gh api *--input*.env*)", "Bash(gh api *--input*.pem*)", "Bash(gh api *--input*.key*)",
    "Bash(gh api *--input*.p12*)", "Bash(gh api *--input*.ssh/*)",
    "Bash(gh api *--input*.aws/*)",
    # Repository writes the narrow lines of OLD_ASK asked about: REST paths, then GraphQL mutation names (schema of
    # 2026-12-23; no v1 line matched enablePullRequestAgentMerge). Broader words (/merge,
    # Repository, Environment) also match reads such as ?ref=refs/pull/1/merge, "... on Repository" and isCrossRepository.
    # updateOrganization and updateEnterprise are wider than the v1 lines on purpose: every such name is a settings write.
    "Bash(gh api *actions/variables*)", "Bash(gh api */environments*)",
    "Bash(gh api */invitations*)", "Bash(gh api *actions/permissions*)",
    "Bash(gh api */merges*)", "Bash(gh api */merge-upstream*)", "Bash(gh api *BranchProtectionRule*)",
    "Bash(gh api *RepositoryRuleset*)", "Bash(gh api *mergeBranch*)", "Bash(gh api *createRepository*)",
    "Bash(gh api *updateRepository*)", "Bash(gh api *archiveRepository*)", "Bash(gh api *cloneTemplateRepository*)",
    "Bash(gh api *setRepository*)", "Bash(gh api *deleteRepository*)",
    "Bash(gh api *dismissRepositoryVulnerabilityAlert*)", "Bash(gh api *RepositoryMigration*)",
    "Bash(gh api *updateTeamsRepository*)", "Bash(gh api *createEnvironment*)", "Bash(gh api *updateEnvironment*)",
    "Bash(gh api *deleteEnvironment*)", "Bash(gh api *enablePullRequestAgentMerge*)",
    "Bash(gh api *updateOrganization*)", "Bash(gh api *updateEnterprise*)",
    "Bash(gh api *agents/variables*)", "Bash(gh api *accessUserNamespaceRepository*)",
    # Keys and transfers by a field only their writes have: /keys and /transfer alone also match file and branch names.
    "Bash(gh api */keys*key=*)", "Bash(gh api *key=*/keys*)", "Bash(gh api */keys*--input*)",
    "Bash(gh api *--input*/keys*)", "Bash(gh api *new_owner*)", "Bash(gh api */transfer*--input*)",
    "Bash(gh api *--input*/transfer*)", "Bash(gh api *agent-merge*)",
    # A query read from a file hides the mutation name from every line above.
    "Bash(gh api *graphql*query=@*)", "Bash(gh api *graphql*--input*)",
    "Bash(gh api *query=@*graphql*)", "Bash(gh api *--input* graphql*)",
    "Bash(gh api *graphql*query='@*)", 'Bash(gh api *graphql*query="@*)',
    "Bash(gh api *query='@*graphql*)", 'Bash(gh api *query="@*graphql*)',
    "Bash(gh api *--input* 'graphql*)", 'Bash(gh api *--input* "graphql*)',
    "Bash(gh api *--input* /graphql*)", "Bash(gh api *--input* '/graphql*)", 'Bash(gh api *--input* "/graphql*)',
    "Bash(gh api *--input*api.github.com/graphql*)",
)
# The `gh api` lines of the v1 profile's ask list (removed in #256) that core deny replaces. A consumer that merged the
# v2 fields into its v1 settings.json kept them, and an ask stops unattended work in auto mode. The first five match
# every `gh api` write: an issue comment (`-F body=@file`), closing an issue (`-X PATCH`). The other 16 name a path
# or a GraphQL word and match reads too. upgrade and fix-settings drop them only together with CORE_DENY, which
# denies the merges, DELETE, secret files and most of the settings writes they asked about. Not denied: a REST PATCH of
# the repository or organization itself (repos/o/r -f visibility=public), which only the first five matched;
# disablePullRequestAutoMerge, which can be undone; and a few GraphQL mutations *Repository* and *Environment* also
# matched (project links, environment order, custom property promotion). A rule sees only the text of the command.
# Other ask lines are left.
OLD_ASK = (
    "Bash(gh api *-X*)", "Bash(gh api *--method*)", "Bash(gh api *iX*)", "Bash(gh api *=@*)",
    "Bash(gh api *--input*)",
    "Bash(gh api *PullRequestAutoMerge*)", "Bash(gh api */merge*)", "Bash(gh api */secrets*)",
    "Bash(gh api */variables*)", "Bash(gh api */hooks*)", "Bash(gh api */keys*)", "Bash(gh api */collaborators*)",
    "Bash(gh api */invitations*)", "Bash(gh api */actions/permissions*)", "Bash(gh api */environments*)",
    "Bash(gh api */transfer*)", "Bash(gh api *Repository*)", "Bash(gh api *BranchProtection*)",
    "Bash(gh api *Ruleset*)", "Bash(gh api *mergeBranch*)", "Bash(gh api *Environment*)",
)
# The hashes of this version. check trusts these, not only baseline.json, so editing a managed
# file together with baseline.json still fails. test_baseline.py keeps them equal to core/.
# Each value is the sha256 of the source file, keyed by what the repo may change (GLOSSARY.md):
# sha256 nothing, block_sha256 all but the managed block, prefix_sha256 the lines below the source's
# lines at the top, seed_sha256 everything (written only when missing, never checked or upgraded).
MANAGED = {
    ".gitattributes": {"prefix_sha256": "f01ccd20df59eeae0218ed8481f7f5674731d2f9ff22a8c0b7f0193359bc3f8b"},
    "AGENTS.md": {"block_sha256": "7b74de9d3c8b57bbaf9621e7f6f7b87a3374c5dd4995e658f30ae76d8aeeb588"},
    "CLAUDE.md": {"sha256": "336cc4fbf19beaada7ccf9986414fa91851a8d7a07dfb3ccbe800a69eed0ab49"},
    "REVIEW.md": {"block_sha256": "12c242d9401ef946001ad68dc2cf84769a10517f4f583414dacff01db8c0ced1"},
    ".github/pull_request_template.md": {"sha256": "aef8593d614584e0ca349e65fd8b301a97d6908a88d4e6a6a98ba880c9b53511"},
    ".claude/hooks/allow_enqueue.py": {"sha256": "3ae75d0eed6fa26a512c1dc891a7d76120bd0bec86881fde3a13a6d8daa6aae4"},
    ".claude/hooks/check.py": {"sha256": "6b27ea25423c46e4cd0acd2510b7b4b1d0ee6ae6f38f8f4307a37ce6b1b3b758"},
    "docs/agents/issue-tracker.md": {"seed_sha256": "6fdb3e9b00b7b0b115ecac3b1c00e3790f637f190abf598815368722c0a94692"},
    "docs/agents/triage-labels.md": {"seed_sha256": "c628a76f84db7988ac9a98806cb3a8b8da690aa884b20da07a6f2dd3511dab05"},
    "docs/agents/domain.md": {"seed_sha256": "0d1898179f817883b9956224333fb8dd5a519d6292875e95872e1c38de1233fc"},
    "docs/agents/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/architect/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/architect/SKILL.md": {"sha256": "aea83d7aa109eb73402182701b14c289844663ad9c8f959fedbef2df66787ce0"},
    ".claude/skills/arena/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/arena/SKILL.md": {"sha256": "24366948a9546dcb7dfc15a5cf7a4571edd917a8c1efef060b458a0fad608053"},
    ".claude/skills/ask-matt/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/ask-matt/PHASE-BOUNDARIES.md": {"sha256": "a8aa20158609ef39e2b308b6ba0660c91066838d07a867202e63a7744a88a3ed"},
    ".claude/skills/ask-matt/SKILL.md": {"sha256": "1371f5ce005de0992a44b137748bfb960a56948aa9871b405fe9d90b24332e3c"},
    ".claude/skills/ask-matt/agents/openai.yaml": {"sha256": "bdffbc5a0a99ed1b6ef3253d251d755fd18162b9845972e380007f844b09b05c"},
    ".claude/skills/automate-me/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/automate-me/SKILL.md": {"sha256": "ffdb2db6d56b29518f50837d4e5d9194034bb3a767d77eb76efe82351ab1489c"},
    ".claude/skills/benchmark-checklist/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/benchmark-checklist/SKILL.md": {"sha256": "5efd79495e3eebf3b53814861330fe812458212958f8f009492e866c329161f6"},
    ".claude/skills/blast-radius/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/blast-radius/SKILL.md": {"sha256": "4248d03e22365207d2e5f90c9542720f80a88a6b42fd542ef88dde3cf9f9223f"},
    ".claude/skills/bro/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/bro/SKILL.md": {"sha256": "aa329d0ceeeecb6822a7174ad76bb07a7826a3c52ceb6a588dec4138815084bb"},
    ".claude/skills/chief-of-staff/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/chief-of-staff/SKILL.md": {"sha256": "d13f3a542a4664f27bf14977811ee9dcd83fae03655b20720b3441850a2008a4"},
    ".claude/skills/chief-of-staff/agents/openai.yaml": {"sha256": "c0f68ed9da6977adc97a791be3bb0830d301b2d27f9c635d92d6f325bffefb83"},
    ".claude/skills/claude-handoff/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/claude-handoff/SKILL.md": {"sha256": "79357a18425d66d4c24048bedf83dceb79d3bba356f38014950f764a7fab4026"},
    ".claude/skills/claude-handoff/agents/openai.yaml": {"sha256": "2308a672978864633286fb9f0792b08657e501426b3f7883fc418d5d2eac5eb0"},
    ".claude/skills/code-review/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/code-review/SKILL.md": {"sha256": "9c921a8d88138a41401d8897ca1bb852088ab1b7b605cdd04edc13e3e8aab6dd"},
    ".claude/skills/code-review/agents/openai.yaml": {"sha256": "8229ca854e11dc8e6aef2131ee03f31fb1561cf905fab9ccc325180cf3331352"},
    ".claude/skills/codebase-design/DEEPENING.md": {"sha256": "f3dd099ce99289bd213914d8ee3e2429b78309c3957ca4583f7659551b1d53c1"},
    ".claude/skills/codebase-design/DESIGN-IT-TWICE.md": {"sha256": "c222ab5a82e0405672eb9062d62496139a08828e45d07fc5f18e4952c10fac1a"},
    ".claude/skills/codebase-design/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/codebase-design/SKILL.md": {"sha256": "2c20617f87ec8af6a434859f381b2f061a69b530444e74eb39e78bb016a6d1e2"},
    ".claude/skills/codebase-design/agents/openai.yaml": {"sha256": "edebc9e4fcfe102114012575eaa9600b9b5fd08c311664f389c36e7bc717740f"},
    ".claude/skills/correct/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/correct/SKILL.md": {"sha256": "e347045d00c967a0b831ef883cc6ac79d21329aa10b5968637df95de7febf0ba"},
    ".claude/skills/create-formal-verification-skill/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/create-formal-verification-skill/SKILL.md": {"sha256": "30ef0ac27612ecd16fdc081112113221d673053cef3f8603db11932193861211"},
    ".claude/skills/create-verification-skill/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/create-verification-skill/SKILL.md": {"sha256": "d353973547bf8ad8977eca645f4cd4feaed0d32f4b43d1448f906b0a76c4d694"},
    ".claude/skills/create-verification-skill/references/feature-map-example/README.md": {"sha256": "cb7bd782cf89968a4ba3d58a5151db837430db92d19a6f52a906973b77b516ba"},
    ".claude/skills/create-verification-skill/references/feature-map-example/create-note.md": {"sha256": "644a44c74f35d38c2feb7cd05a0121fdebbb623e8dc376c185b565a581d1ccf7"},
    ".claude/skills/create-verification-skill/references/feature-map-example/search.md": {"sha256": "6e87b9e7f2791a7776ba1bb83f371cd285c306c67f19d245cc4dd6ca3015c823"},
    ".claude/skills/diagnosing-bugs/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/diagnosing-bugs/SKILL.md": {"sha256": "849198df88cdb65fd0d97236604c1fca7ff2f22d2f705f9724a800d0266b118d"},
    ".claude/skills/diagnosing-bugs/agents/openai.yaml": {"sha256": "3e430dbe4334a87597488c060cb3dc3786bb00c9182877d6f5ec41f62490e90b"},
    ".claude/skills/diagnosing-bugs/scripts/hitl-loop.template.sh": {"sha256": "35103539fc36873eea36074769ad454f9379d6fc8b2dc0e26ce987fd3bfe5503"},
    ".claude/skills/domain-modeling/ADR-FORMAT.md": {"sha256": "944c92aa790e8fbdc9199640b170979abb8a34ba8d0fe18c2a01a63bce140ca0"},
    ".claude/skills/domain-modeling/GLOSSARY-FORMAT.md": {"sha256": "21dcc40cdec8e151a829b98ab1517c1867bc444e3665134a98c6983411996801"},
    ".claude/skills/domain-modeling/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/domain-modeling/SKILL.md": {"sha256": "7b925d7b1e341a2eeae33ad68a8a8c0ab889a38ddd22a7598e4c240e5a7556a3"},
    ".claude/skills/domain-modeling/agents/openai.yaml": {"sha256": "f6bf2aa996c6e6f53fdd0708e18a0d16a56aed8322cca59fedbe3c0d2c75f06b"},
    ".claude/skills/figure-it-out/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/figure-it-out/SKILL.md": {"sha256": "30693f2510b111128a6bae0d0ac35f97d972a30c0b84364dc87290b9fdc3b699"},
    ".claude/skills/git-guardrails-claude-code/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/git-guardrails-claude-code/SKILL.md": {"sha256": "69b291d655626a01602b998a1836fcb93c058ede68dfafddfd71e87f17074764"},
    ".claude/skills/git-guardrails-claude-code/agents/openai.yaml": {"sha256": "d53cd783fc0ac208dec9a4c267989284384785aab6422dccdaed42f9e40243ec"},
    ".claude/skills/git-guardrails-claude-code/scripts/block-dangerous-git.sh": {"sha256": "234922b83c0a1737ee7300806c21ac0f389b07aaeb65c2d71ccedafbc5e1ea4b"},
    ".claude/skills/grill-me/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/grill-me/SKILL.md": {"sha256": "caaf8b8de1684f96e26b28f3c29189db5c89cce4b73e1c93d86164f66ef88637"},
    ".claude/skills/grill-me/agents/openai.yaml": {"sha256": "c061e39c3e0f9d865fb1b97556d485704af2a8a58f4b8221a8917a5c2074a32b"},
    ".claude/skills/grill-with-docs/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/grill-with-docs/SKILL.md": {"sha256": "7de372c13488f1ee96cc11cd8907b56b6809cc93eef776eeddd37de6b6cbe3fe"},
    ".claude/skills/grill-with-docs/agents/openai.yaml": {"sha256": "94cd0ab161fb468a836349f5ed482ba58ce8e709a05c57ce533d739dbd35cca9"},
    ".claude/skills/grilling/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/grilling/SKILL.md": {"sha256": "a146842ed93ca43d833550fa9adf02e58cb63c83fea9d4b4522995b82242d4e2"},
    ".claude/skills/grilling/agents/openai.yaml": {"sha256": "1411d7df7d99b7e621a1ff8283c8133cc2464be63d064e52d8ce169c6800ee9b"},
    ".claude/skills/handoff/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/handoff/SKILL.md": {"sha256": "4cbb043950dad2ffd3662ff1a5a0b51ae676004b5cae10e3787e8ee7a4ee69d3"},
    ".claude/skills/handoff/agents/openai.yaml": {"sha256": "5c479fd562c691851690e8b18c8501045bef0943c10743d636b2fae26add1d28"},
    ".claude/skills/how/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/how/SKILL.md": {"sha256": "23d5cc79a449b9838242e7af5563aa8a4f0417bab136bbcc054b4bebc7284680"},
    ".claude/skills/implement/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/implement/SKILL.md": {"sha256": "483bdc4ccf4ac31d86ac7beeaa0d0db80313e71e120bb8c59b3196ae5decd53d"},
    ".claude/skills/implement/agents/openai.yaml": {"sha256": "8970a8596ade0c28ab427f41a4ea242d6bdf6186c59ebf55e1238dbecaab79dc"},
    ".claude/skills/implement-spec/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/implement-spec/SKILL.md": {"sha256": "8d8300f7f12325dbfc99cad124a4bcc96ac0d02d0b2d73dfb348e9262afacfc4"},
    ".claude/skills/implement-spec/agents/openai.yaml": {"sha256": "fd41efb42c60c96320d6531be7e4bf15cbf5518cd652d57dff27ccffa46988e9"},
    ".claude/skills/improve-codebase-architecture/HTML-REPORT.md": {"sha256": "581e8bb5a521e46bbda8ca7e19b15948bed882187108092ebb90c62513b77528"},
    ".claude/skills/improve-codebase-architecture/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/improve-codebase-architecture/SKILL.md": {"sha256": "35b03a3db61e0f5aa333ea59b54963e45a3d2ace6649b2ef4f9576603e2582a6"},
    ".claude/skills/improve-codebase-architecture/agents/openai.yaml": {"sha256": "c8cb20f68ebf0edb4e497bc11ae5fcaa196004e661cd189015b04f4109ced7f1"},
    ".claude/skills/in-your-own-words/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/in-your-own-words/SKILL.md": {"sha256": "fa8ba74e27d7be371dc270ec78bbf816411477d0dfab185356c861ac8dd413ad"},
    ".claude/skills/interrogate/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/interrogate/SKILL.md": {"sha256": "3f3c2e9b8cf6b180dba9f32a4aff85e5691b09805232468e37a0ba45437a9984"},
    ".claude/skills/ketchup/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/ketchup/SKILL.md": {"sha256": "f2923ffd14f6fc778f75a47aaed1f317fb5fd00b5701ca769d6446c74106dead"},
    ".claude/skills/ketchup-video/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/ketchup-video/SKILL.md": {"sha256": "027aed9a01adf208aeac3a134f47d12f7c1e42d6fea03095aedc2bae58cdcfd1"},
    ".claude/skills/loop-me/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/loop-me/SKILL.md": {"sha256": "e44d1cc3e760fb86ac42964c2a5f1fcac511715db50fb375f3f7be814de1eaa7"},
    ".claude/skills/loop-me/agents/openai.yaml": {"sha256": "b66fa10079957051be6a812f45e55b67ac394b71d5ba88349962b4c9205802c3"},
    ".claude/skills/maintain-formal-verification-skill/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/maintain-formal-verification-skill/SKILL.md": {"sha256": "0c96f54293542d3818b68754562b338073958781a9684454611dca37592e2d2c"},
    ".claude/skills/maintain-verification-skill/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/maintain-verification-skill/SKILL.md": {"sha256": "515c0eaa054b3f6be1b1fb06f2c2f173c80fddb58bbcac57576f89c479bc68e8"},
    ".claude/skills/make-bot-ui/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/make-bot-ui/SKILL.md": {"sha256": "ad19d0bc6764287ec08c2521701974e7dac941f72e4d0fe81a24f4614494586f"},
    ".claude/skills/migrate-to-shoehorn/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/migrate-to-shoehorn/SKILL.md": {"sha256": "de4da4c11d924fac79c924b2ee3d2db4a5cb98386eb490a599119463d036ae72"},
    ".claude/skills/migrate-to-shoehorn/agents/openai.yaml": {"sha256": "395c2db852e66a199f1cd07f7ed92d66cb6f0787460c5475926f1a5e778b699d"},
    ".claude/skills/no-comments/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/no-comments/SKILL.md": {"sha256": "054a46f2662c725add02d9e0440d8dcb4351f3bd0afcf797acc22a501b527b54"},
    ".claude/skills/no-prose/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/no-prose/SKILL.md": {"sha256": "95434ab1187858c5f8025a2186d8dbef1b0791d3ea184e246fc1e6b8bbb8d070"},
    ".claude/skills/poteto-help/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/poteto-help/SKILL.md": {"sha256": "6fe8944414549949da1f4ae23935c7b238a24c54a35b77314ce30d1a40614412"},
    ".claude/skills/poteto-help/references/prompting.md": {"sha256": "463f450c44a60afd001a2f69fdf8a5dea174351f339369b12ec3c41515e564d3"},
    ".claude/skills/poteto-help/references/recipes.md": {"sha256": "2ae5ce6cfd8724a23a01e95863768aa30f2128564327a5abb688a336f31727ce"},
    ".claude/skills/poteto-mode/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/poteto-mode/SKILL.md": {"sha256": "7aa026dc1fad7db0ea1ff39171e6b768ee99d03a7f46d0b9cd38973511251d81"},
    ".claude/skills/poteto-mode/playbooks/authoring-a-skill.md": {"sha256": "f6a13a445c360b48d6cd72780ac01955f45b82826476efe0e67c7559329407aa"},
    ".claude/skills/poteto-mode/playbooks/autonomous-run.md": {"sha256": "613c7b3079779ecfa27e1fb41a082711b5a1207e720b87f75c3aaa9b25aac480"},
    ".claude/skills/poteto-mode/playbooks/autopilot-full.md": {"sha256": "2a8856b7e11590f6faba87c11520e0a20f46c78dbfdaac5eceab48ea308bf787"},
    ".claude/skills/poteto-mode/playbooks/autopilot-stack.md": {"sha256": "3dc6961df12a74a917571c21de482b42939b728cb4879d1852c51fd9fbabd152"},
    ".claude/skills/poteto-mode/playbooks/babysit.md": {"sha256": "06fed1fa997c8899d7365fb0f21c0177084fcb8d0561841d2eca753660f63a85"},
    ".claude/skills/poteto-mode/playbooks/bug-fix.md": {"sha256": "eef68686ea0128d36979c39ce88f5cd5c248eb4e58f1ca3229692b9902961170"},
    ".claude/skills/poteto-mode/playbooks/eval.md": {"sha256": "196940939bf05151705705e333ef73e12beabe8c362f4a4593aa69fe6705cb9f"},
    ".claude/skills/poteto-mode/playbooks/feature.md": {"sha256": "beb7b527049eab12052deac8a32e6ee7f6cf26e7ebffb3c3f5d6cead1ec7df7e"},
    ".claude/skills/poteto-mode/playbooks/hillclimb.md": {"sha256": "a1d71e026d648991646533539939641f33508d5a02340f5041482ddd58116216"},
    ".claude/skills/poteto-mode/playbooks/investigation.md": {"sha256": "1009fdb6596a9c06cb93e224ec86bfb60226f2c603474c968a4f2c2983e96a69"},
    ".claude/skills/poteto-mode/playbooks/multi-phase-plan.md": {"sha256": "98e0ed1acc5410fd23ed52cc399346c7c3f83f9f6f7068f8cc52d95ff84ab653"},
    ".claude/skills/poteto-mode/playbooks/opening-a-pr.md": {"sha256": "a14cf04833cd6a3eb899fb8814759c937294d0faa3da1ef09d568f45002026b4"},
    ".claude/skills/poteto-mode/playbooks/pause-safely.md": {"sha256": "77968cfe5f4a71a8cd33e0ae8ffcdbd88dd693a212c240457773e6c40c96c21d"},
    ".claude/skills/poteto-mode/playbooks/perf-issue.md": {"sha256": "0eb3130e34798cdc0971eb1b3582856cb81023ccab0abeb64301458660be15a1"},
    ".claude/skills/poteto-mode/playbooks/prototype.md": {"sha256": "7aa1f52c691c3d46d5afc527b23f90977fce869ce33573c73c81a4c7f0cde962"},
    ".claude/skills/poteto-mode/playbooks/refactoring.md": {"sha256": "f11ff3c3ff0ea09d3ce2db0a3c11be3a3c11c279c04b83324723d0e0f984755b"},
    ".claude/skills/poteto-mode/playbooks/runtime-forensics.md": {"sha256": "79634d9bbc1a6fef3fa5c852c1c723d525f7fab45568e9637121e4afc058405f"},
    ".claude/skills/poteto-mode/playbooks/session-pickup.md": {"sha256": "15a6b61eeb89e2dd66ab8254f7c6807694a06eb103342983a7620f10c942ecf9"},
    ".claude/skills/poteto-mode/playbooks/shipping.md": {"sha256": "486a6211859eeacfc9a85c7a9d2632b7dddecad189a6b2551212ef274ef1d85c"},
    ".claude/skills/poteto-mode/playbooks/trace-forensics.md": {"sha256": "a2d5e20b544835755407b9bdd945e2b595d2e5f826b44c438cbadf92e7efd797"},
    ".claude/skills/poteto-mode/playbooks/visual-parity.md": {"sha256": "950ca51999a6454c98eee6bcbc3d1bbe501a4e3a5d5439b6f6ddc378991b256c"},
    ".claude/skills/poteto-mode/playbooks/worktree-cleanup.md": {"sha256": "2d4d3dcc9e4ddff4770c5f2a254c7915e6bbed968861cfa0c3c45bd04f99b3a5"},
    ".claude/skills/poteto-mode/references/bugbot-triage.md": {"sha256": "b2d146c770d8d3593e1ef3d77b668039b8e1f78093ea1a86f1d45d7f99614309"},
    ".claude/skills/poteto-mode/scripts/bootstrap.ts": {"sha256": "ccd2ed08fd9da9d0d942e5f2491cfc74bb92d8a08fa51755e0da1ac8de287361"},
    ".claude/skills/poteto-mode/scripts/bun.lock": {"sha256": "667d9cf7222e9aae3fa42a4be383e657784216e9df115da02227fbc5ac7bbe46"},
    ".claude/skills/poteto-mode/scripts/package.json": {"sha256": "0b7aa62edc524bf9d3f735b17f10ab7fea22797b80b7edc4a91620a570332d13"},
    ".claude/skills/poteto-mode/scripts/watch-pr/cli.test.ts": {"sha256": "a35592b4c6da96caf8d47987e9cd503fab6c7774ab87d11a43f24b4b5df2a9d1"},
    ".claude/skills/poteto-mode/scripts/watch-pr/cli.ts": {"sha256": "89c08863089181a232be782c4b2ed90a1552f44aeecb0dcb7aac2c623620e680"},
    ".claude/skills/poteto-mode/scripts/watch-pr/fakes.test-helper.ts": {"sha256": "cf0c5ee61b4a73444c1b775cfb6c81a40d312e055dd21a1f5eae6276e54de13f"},
    ".claude/skills/poteto-mode/scripts/watch-pr/github.test.ts": {"sha256": "9d9f644388f3516364d47f5eb96c1f977dd6f560bd6005b660d90d3b367cf4b9"},
    ".claude/skills/poteto-mode/scripts/watch-pr/github.ts": {"sha256": "7ba193190d488c8ce0982c85234ebea026e9a595703e99a3c3df0fcd640ddd18"},
    ".claude/skills/poteto-mode/scripts/watch-pr/policy.test.ts": {"sha256": "7ee38c20ed605f4a255f1f78e5a4be56b3563fcd8d3d65cfeea58d44c3f58d53"},
    ".claude/skills/poteto-mode/scripts/watch-pr/policy.ts": {"sha256": "2d4823aeea788acab258ec60eb52e7b9e3a23a6649850af128d6ada5c33d7778"},
    ".claude/skills/poteto-mode/scripts/watch-pr/render.ts": {"sha256": "2b709e86628d5b8fdb61f860e60ababc342b0626c67576305442cf548283a604"},
    ".claude/skills/poteto-mode/scripts/watch-pr/tsconfig.json": {"sha256": "1ecccc72320b086c63ce3f73c959896fd747363e63553b3b1136296ea4069e45"},
    ".claude/skills/poteto-mode/scripts/watch-pr/types.compile.ts": {"sha256": "621af4c9a664fbf699a9737efccdc248abb416df8819c9dc5f824beae2b9b1d6"},
    ".claude/skills/poteto-mode/scripts/watch-pr/types.ts": {"sha256": "daa66c56220bae084c18cc6d3b0a2c66c0e72206d298e40973b44ee085ce16d2"},
    ".claude/skills/poteto-mode/scripts/watch-pr/watch-pr": {"sha256": "d955603be6cc0e8b8ffcec722f635192b2261410b1f2929abea94480e47eb5d4"},
    ".claude/skills/poteto-mode/scripts/worktree-audit.sh": {"sha256": "06be04b38346ded24ce761d373726f98cd9b9737f20ec98214e88b5f08f521b8"},
    ".claude/skills/poteto-mode/worker.md": {"sha256": "d051060527ab1649fb1e69d1e7d416950264f9955c3de3635c0d63569f1b90d8"},
    ".claude/skills/pr/CREDITS.md": {"sha256": "a7a087127665d7298a72280ef6e19c41ad8404523712a788c8dc3ab414bc2497"},
    ".claude/skills/pr/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/pr/SKILL.md": {"sha256": "ab63f1cf78647389edcd386c9427c5dfca27ed2836930c24773ffee834c19bcd"},
    ".claude/skills/pr/agents/openai.yaml": {"sha256": "2295b586624db4ef546f3fd4695492f039d941a46d8a1593a702ce3ca511b8ad"},
    ".claude/skills/principle-attack-the-premise/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-attack-the-premise/SKILL.md": {"sha256": "831e916c540f4b6b720b7472aeea6e6ef93996655e36cc2517221f6f2081b480"},
    ".claude/skills/principle-boundary-discipline/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-boundary-discipline/SKILL.md": {"sha256": "c02c26cca3906bfd57829535f8fa7ee9e00df037b4dbb24e5f85ec9e12710b48"},
    ".claude/skills/principle-build-the-lever/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-build-the-lever/SKILL.md": {"sha256": "753d81cf9ca2a4e9d1f057429f0c63c9c622e6022dd877ec97ec15f442076aac"},
    ".claude/skills/principle-encode-lessons-in-structure/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-encode-lessons-in-structure/SKILL.md": {"sha256": "228963799189f481827d6f28065f278bc2008ffa37030b1234cbd5814d36b9e9"},
    ".claude/skills/principle-exhaust-the-design-space/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-exhaust-the-design-space/SKILL.md": {"sha256": "2de83d99f93f60ec6313455b0bc9aa9f0bfb93dd59f414f403691322db00d4db"},
    ".claude/skills/principle-experience-first/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-experience-first/SKILL.md": {"sha256": "58903529d733b1c1a7c9ccf127d45ef3c7d0d9f0b81164a4dc6b80efe6f2912b"},
    ".claude/skills/principle-explain-the-number/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-explain-the-number/SKILL.md": {"sha256": "e6a3f00991f4949cf18a0b5c77dd3126ca4402b8553f88c9c7905e577512676e"},
    ".claude/skills/principle-fix-root-causes/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-fix-root-causes/SKILL.md": {"sha256": "79afd7e67d8951203231f6f1ccfc7b4a1f30d8d6cdb68e92755c80012414dbeb"},
    ".claude/skills/principle-foundational-thinking/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-foundational-thinking/SKILL.md": {"sha256": "5c63eecf4b83ea5a99eda7a95a96cac0929d2dce7393d7089c83917bc12cf820"},
    ".claude/skills/principle-guard-the-context-window/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-guard-the-context-window/SKILL.md": {"sha256": "af0b9dd70b43628ce4a59a4d332e9d9ad055084e460f430e7a757495c627e81a"},
    ".claude/skills/principle-laziness-protocol/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-laziness-protocol/SKILL.md": {"sha256": "1be6e7a435f26a75a76eb848b9c3d611b9977d0f5822361753244da25ca3ca45"},
    ".claude/skills/principle-make-operations-idempotent/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-make-operations-idempotent/SKILL.md": {"sha256": "76ad0a99b6ff2a05a159accfeee48412d62f62774eb8d05bbff26a1f3aa3eab5"},
    ".claude/skills/principle-migrate-callers-then-delete-legacy-apis/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-migrate-callers-then-delete-legacy-apis/SKILL.md": {"sha256": "580ad9bb1a0994ecb924321ba49efc38a2f85c64e22c76fb133f57a78272a2e6"},
    ".claude/skills/principle-minimize-reader-load/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-minimize-reader-load/SKILL.md": {"sha256": "22d27deffb0a3726858d0d4b02d71acd4a3eb4d44e218bc89b66e49dc9823937"},
    ".claude/skills/principle-model-the-domain/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-model-the-domain/SKILL.md": {"sha256": "97c6214dc6a18b93177dda6429185a8640878b36ddee6ec9400c23a0eb9be2d8"},
    ".claude/skills/principle-never-block-on-the-human/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-never-block-on-the-human/SKILL.md": {"sha256": "05030a7a083c337676f793881b4e93cd218e8f1dd676529f56e6ac1d3efb8d1f"},
    ".claude/skills/principle-outcome-oriented-execution/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-outcome-oriented-execution/SKILL.md": {"sha256": "10eb91633aa570355ba4bb37088fcade2b22e498df7a58edc749e65bc5a78e2d"},
    ".claude/skills/principle-prove-it-works/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-prove-it-works/SKILL.md": {"sha256": "3d6c482e341974cfcb8d19ebf66fb1d4274d8673af35e36d3c231a6aa9e03f25"},
    ".claude/skills/principle-redesign-from-first-principles/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-redesign-from-first-principles/SKILL.md": {"sha256": "170e0a658783e43fee8ec5a8c2422a4abb8f69cef621dd1819a95910b8207034"},
    ".claude/skills/principle-separate-before-serializing-shared-state/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-separate-before-serializing-shared-state/SKILL.md": {"sha256": "2e5625d686b657e0b607c329fd8043bf50261b808239308fe4c6776e2817e95a"},
    ".claude/skills/principle-sequence-verifiable-units/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-sequence-verifiable-units/SKILL.md": {"sha256": "ab0cc331cf317c07bb0ed6dd13ee9f618338b36e4e851521977bc5c4a8d429e1"},
    ".claude/skills/principle-subtract-before-you-add/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-subtract-before-you-add/SKILL.md": {"sha256": "8c93bb9d1a7f38e2ef37655d93f0e790fa59903105af3d500cc8a663ebe45f3f"},
    ".claude/skills/principle-test-behavior-not-implementation/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-test-behavior-not-implementation/SKILL.md": {"sha256": "42afc1a2c7176363b6410cfde06a9fd3e96f5022ba86bdb8de4838ad65c2442d"},
    ".claude/skills/principle-type-system-discipline/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/principle-type-system-discipline/SKILL.md": {"sha256": "9cd1ce345bc9d666c73c64c89c89164217b659aa4c4dde5600cbbe6f6e775461"},
    ".claude/skills/prototype/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/prototype/LOGIC.md": {"sha256": "f61c7d249e786a79ef289018901c348271e1798dd0b0bc5607b5c6f4d4a01ab9"},
    ".claude/skills/prototype/SKILL.md": {"sha256": "714de632d116bb73f65cdb5a882db15b9369a6713b9a47c0fad827848f0bfbe3"},
    ".claude/skills/prototype/UI.md": {"sha256": "723211e878acbc7b6ff09755263f3295cde724ba902ff0064da41eed51d45ad3"},
    ".claude/skills/prototype/agents/openai.yaml": {"sha256": "5af65e43ab41a350436697b81e27b7f848d36782043b73c322bb2c9fa9cc55dc"},
    ".claude/skills/recall/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/recall/SKILL.md": {"sha256": "1f4eda450650a7bd3948f44489a94f6c692f6a14ab9ce56ab9ed6f60c50e2258"},
    ".claude/skills/reflect/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/reflect/SKILL.md": {"sha256": "6f6952f91514dc86257830da93a446c732a1af906f6acd5e5783dc587a29031e"},
    ".claude/skills/reframe/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/reframe/SKILL.md": {"sha256": "1e2e8a11da838c9169dae6fb71257041cf4e91d58862d1629354648b9bd458f3"},
    ".claude/skills/research/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/research/SKILL.md": {"sha256": "1f629e18ab899412683bc6a1c4efb4339999e27c2fdac328f26ee10a8c031d33"},
    ".claude/skills/research/agents/openai.yaml": {"sha256": "9b4c470d63221c1f68f22df70b83e2f12401b317babe0d1b7b5f24a974474d0d"},
    ".claude/skills/retro/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/retro/SKILL.md": {"sha256": "33fbc28568e3146f20fd908b12998bc0ab30aa4f4c87288199a40793efa94696"},
    ".claude/skills/retro/agents/openai.yaml": {"sha256": "cb6fb9d7e6b4be5975f41f6def1dd00a1255bad5d9b02696b124c924a8b8745c"},
    ".claude/skills/scaffold-exercises/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/scaffold-exercises/SKILL.md": {"sha256": "75f5c9d771606fb9762f16522efc954df11c324f87148d8ff069bce166257de9"},
    ".claude/skills/scaffold-exercises/agents/openai.yaml": {"sha256": "525b33913340bea7947ad2de17f2a7c5fb94be543345fe80ae753b9a44ba601d"},
    ".claude/skills/setup-matt-pocock-skills/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/setup-matt-pocock-skills/SKILL.md": {"sha256": "b01e05bfe8c323171275c6ceec78b12f1bd4c62dfd26c2cfe8be806d3883f1ed"},
    ".claude/skills/setup-matt-pocock-skills/agents/openai.yaml": {"sha256": "9527de0110541c45712319025155aeab8dc7d77c6ed6e5e83271bab1851ab939"},
    ".claude/skills/setup-matt-pocock-skills/domain.md": {"sha256": "593a7042218689f1d24df89df14eaf0a20e19e0d0a7d479a01947ac78f0784b9"},
    ".claude/skills/setup-matt-pocock-skills/issue-tracker-github.md": {"sha256": "6fdb3e9b00b7b0b115ecac3b1c00e3790f637f190abf598815368722c0a94692"},
    ".claude/skills/setup-matt-pocock-skills/issue-tracker-gitlab.md": {"sha256": "947602d33a80f98f939fb990995b8f95a3459b114b919c4221d08bd75d7cffe0"},
    ".claude/skills/setup-matt-pocock-skills/issue-tracker-local.md": {"sha256": "7dcda20a2eb4bdc89b95d1143423c0691309921cadae3132e6424f371030506e"},
    ".claude/skills/setup-matt-pocock-skills/triage-labels.md": {"sha256": "ae512af838c78b8750471c42cd2b20fa32319553e61d84c9a23d171b40ce14aa"},
    ".claude/skills/setup-pre-commit/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/setup-pre-commit/SKILL.md": {"sha256": "c9819d7f1e3b198064edc1faa3154224ed67395e9f07f5d3cea4b67cf0a11a98"},
    ".claude/skills/setup-pre-commit/agents/openai.yaml": {"sha256": "acf41db398c5c43afe504008bb7d615a97b6498b0f1f6c5b2395254c0bfb57d1"},
    ".claude/skills/setup-pstack/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/setup-pstack/SKILL.md": {"sha256": "9347e6a17d41c92fd9d57e689c63d81defbd63df18dbcd5e9858ab03de5994ea"},
    ".claude/skills/setup-ts-deep-modules/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/setup-ts-deep-modules/SKILL.md": {"sha256": "29acca66ac99d4532e2a6f0370d8125d7cba1e87c9ac66573203c75189d3e6c7"},
    ".claude/skills/setup-ts-deep-modules/agents/openai.yaml": {"sha256": "159f680217d50747702620c05fd65734a152185b3219a8ca5ee4630878a354fa"},
    ".claude/skills/setup-ts-deep-modules/dependency-cruiser.config.cjs": {"sha256": "3c4973bec69f73b2117654abf9e666a7c28665b213be20e6d39869e29842428e"},
    ".claude/skills/sharpen/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/sharpen/SKILL.md": {"sha256": "aac4f8e6a1ffd70e3763314db37d3c2eb0cfea08bc63e98907aca6dae0343031"},
    ".claude/skills/show-me-your-work/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/show-me-your-work/SKILL.md": {"sha256": "ec29326ac20515f2941198205bec615320a55b21659692e19650530dbf217bde"},
    ".claude/skills/show-me-your-work/references/decision-log-template.tsv": {"sha256": "6779378006a2f5225e8c06deb84f1d913fb532041ebbb6e50d94600bfe3f4b76"},
    ".claude/skills/show-me-your-work/scripts/log.sh": {"sha256": "a65a4bc5fb7cdeadbdb7b7ff1ca4682f4d9c42420942b2977cd17b46c4ac338e"},
    ".claude/skills/statechart/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/statechart/SKILL.md": {"sha256": "2797da48cd8378b4667fca315d535f21340872763934db950b120ebb578f9e47"},
    ".claude/skills/statechart/references/render.md": {"sha256": "bc96fbf39d013fd8f580fba0a3a4edd49e939bf7e9c03f4f045cb6d13d897f84"},
    ".claude/skills/statechart/scripts/backends/cfg.ts": {"sha256": "aea4d8766d214e7fa08f4881f1037319655e75eb56652e1b6d5d4f13a162e3e1"},
    ".claude/skills/statechart/scripts/backends/mermaid.ts": {"sha256": "ce293d34ce3928d93329bd6d1a889d5722620008dae4339add79ef226c3f9b88"},
    ".claude/skills/statechart/scripts/backends/plain-text.ts": {"sha256": "e2bedb855eb3806ec3fe7a7bfa49baa309fb4cf0da425b5fe1e0686268ce255a"},
    ".claude/skills/statechart/scripts/backends/report.ts": {"sha256": "730b4048578ab0468e1581f16fec60b246e321161effb68e481efb373f0f2501"},
    ".claude/skills/statechart/scripts/frontends/config.ts": {"sha256": "5eeab1e755f20a2c83b408c6503fdc9c6b10c971d8dedad3f912bd15f9763daf"},
    ".claude/skills/statechart/scripts/frontends/dot.ts": {"sha256": "cd2e681ff58c759ddeaa17c2f3d4af1f0c3e71273566be555187b5d0e7767dac"},
    ".claude/skills/statechart/scripts/frontends/marks.ts": {"sha256": "eb0120e61a4004a435c7b7c46916da9dc8b2fa8696ed0d3eb64dc953fed3ab11"},
    ".claude/skills/statechart/scripts/frontends/messages.ts": {"sha256": "36bfc6fb3ffa86897661efb2aa67bd95b55a4da9a3e952831f6e0668826b4b92"},
    ".claude/skills/statechart/scripts/frontends/spec.ts": {"sha256": "450cdfc8d0577a96818ca3697efebbbf70b530a4ba7e3eee03cf1ba8d3f1a0fd"},
    ".claude/skills/statechart/scripts/frontends/trace.ts": {"sha256": "7d083cf89b81c41556fc3fd5f07019886e0f6783c632475e7181ac4b81887367"},
    ".claude/skills/statechart/scripts/frontends/value.ts": {"sha256": "7c54be394b7a10f60591858a0f08fb1e8dc0941df1f38ede07fbe7719ff56da0"},
    ".claude/skills/statechart/scripts/frontends/verdict.ts": {"sha256": "0d0a9d6b6d6da5a7c48851b86d9d041f22982404dda6288795a1715138d7008b"},
    ".claude/skills/statechart/scripts/frontends/view.ts": {"sha256": "2c0af8939321c5aaed4b6ecac8ce6a98d0e6774d8bd15d4b02fe4f406b8c9620"},
    ".claude/skills/statechart/scripts/ir.ts": {"sha256": "5602beca4e4ac08421cfa07e4da989f0e75439f1d136cc923226909e771dc7ff"},
    ".claude/skills/statechart/scripts/janitor.ts": {"sha256": "defac41e4cbfca3044c5078c544a0667f857a610c500c5ec96cb3bfaeec7120b"},
    ".claude/skills/statechart/scripts/kill.ts": {"sha256": "058df69d1184029e55d7e81b4fd37a6dc8557c9208979fb7032482d5ab0db448"},
    ".claude/skills/statechart/scripts/lean/Extract.lean": {"sha256": "61facbc8670af16694ce8ebdf46d1952f2cc17ccb21fcbdda7bb913f638a973e"},
    ".claude/skills/statechart/scripts/lean/backends/lemma-chart.ts": {"sha256": "c90c125007747336a47c49c5c07fdbb414fd77773d7f58f1d526fd92a05472e4"},
    ".claude/skills/statechart/scripts/lean/backends/mermaid.ts": {"sha256": "d199fc34b2d7fe880ccccdfb19c2a27808d9cbbaf9300b5ae84034f369d70e7d"},
    ".claude/skills/statechart/scripts/lean/backends/proof-chart.ts": {"sha256": "e6655614a47d6319579588899daa59ebb45806721e0d04504b26e12d276de9f3"},
    ".claude/skills/statechart/scripts/lean/backends/report.ts": {"sha256": "794fc1df2b7321d6d8f3c3e3879f84b50c29fffbdc7018c91a611d7508fa05c2"},
    ".claude/skills/statechart/scripts/lean/frontends/facts.ts": {"sha256": "cbeff21342242e5ed0f714e5c3c930ca3dcf40513bdf89bd1b0fa9f5eb505759"},
    ".claude/skills/statechart/scripts/lean/frontends/view.ts": {"sha256": "deaaf238594b757b95ecf1632411b4b61bf6a34e78421535e839a9fe718e8260"},
    ".claude/skills/statechart/scripts/lean/ir.ts": {"sha256": "98cd1b1ee803e6ff91610e630dd371330571664ae2053c64cf932b6dd84a0503"},
    ".claude/skills/statechart/scripts/lean/passes/attribute.ts": {"sha256": "dbe3315db2d3dcb32998dbed0cfeec6bc5360b55dbc3e4fee4c5f12e079176ab"},
    ".claude/skills/statechart/scripts/lean/passes/blocks.ts": {"sha256": "109a3e45ee6f27f986e55ac327a47939615c67b55f8ee4ff9ab7850b58ebfe99"},
    ".claude/skills/statechart/scripts/lean/passes/budget.ts": {"sha256": "49869391e08720abb1e75e5dc8ebf1fe83ed83f80d8810d8b6628d10f27cfae9"},
    ".claude/skills/statechart/scripts/lean/passes/check.ts": {"sha256": "89cae883e2e5592abfff145ad1286c12953d7a5476eb68da747c7fc4d7fc0ace"},
    ".claude/skills/statechart/scripts/lean/passes/contract.ts": {"sha256": "f5ff285e501409e3e7f9b2e36d6ff275e2e2bc2b9f856a9367adf684e0c27911"},
    ".claude/skills/statechart/scripts/lean/passes/fold.ts": {"sha256": "02ad1e9839a7b8cd531311ff4354a63b47537682d9ab142aa010bcc4579ca907"},
    ".claude/skills/statechart/scripts/lean/passes/inline.ts": {"sha256": "bbf380d3d6808c8cb728c4f42cfbd8418514903f656916d8ad7a2f01d53d6ba0"},
    ".claude/skills/statechart/scripts/lean/passes/mark.ts": {"sha256": "4516f74b77b0881d1c835daa1d963d8524d270e38c00da0741479d9b0e991a45"},
    ".claude/skills/statechart/scripts/lean/passes/reduce.ts": {"sha256": "ad0c7405e9362ddc32d609fcefbc290270046bcf693f022ab9e419221de16151"},
    ".claude/skills/statechart/scripts/lean/passes/trust.ts": {"sha256": "ca1796c6b94d6ab25025d0b27ea4944973ec24ad4a594fb80a20e507097d848c"},
    ".claude/skills/statechart/scripts/lean/passes/view-lemmas.ts": {"sha256": "c119f8fcc76dfcf8e0fae348abd44772dd37fdbab710d86725b6eec9a49310f8"},
    ".claude/skills/statechart/scripts/lean/pipeline.ts": {"sha256": "d52436adf46a06c01d14e587a5ef1b2067647927415f82726fb4e6ad44791a2e"},
    ".claude/skills/statechart/scripts/lean/run.ts": {"sha256": "ae42db5267daf109f64c73908bcec379908582862091a34273324303cf148257"},
    ".claude/skills/statechart/scripts/lean/toolchain.ts": {"sha256": "765eb8738cd597b8b07618d121677e96729ccfdb7b9b8e182f0caacfc9add65d"},
    ".claude/skills/statechart/scripts/package.json": {"sha256": "2c36842f391275b0f343a38947560adee155fab4a744eacef1e595e9f07c4e3d"},
    ".claude/skills/statechart/scripts/passes/annotate.ts": {"sha256": "dc8eeee09c3a9a0c060f32fb1d554e01bd80e5265751cdeb041ef3e19561b92a"},
    ".claude/skills/statechart/scripts/passes/label.ts": {"sha256": "b5ef402369c5e7846be1fd39165e95cbfe715fc36eb9331a0401b26523c539c9"},
    ".claude/skills/statechart/scripts/passes/lift.ts": {"sha256": "8977dddc6c93bb2e3914d5b50760eb66876107ba51e2b8cf9e18611b4c40c89c"},
    ".claude/skills/statechart/scripts/passes/loop-check.ts": {"sha256": "07d459385849aa35834040bf34e279c39baba68244ec9da17c57703a6ee8e2d4"},
    ".claude/skills/statechart/scripts/passes/paths.ts": {"sha256": "9af1066b007ef86cb05c5e278eef09f090f1e46eb91d356e5146edbd4fee4ec7"},
    ".claude/skills/statechart/scripts/passes/reach.ts": {"sha256": "b52b38f926814937b733221b40bd31075a69a2fb91ecbce2164752a8684bc5d6"},
    ".claude/skills/statechart/scripts/passes/region-check.ts": {"sha256": "8a6e0618740a14bb7048f6563b4324958177f4685d4d6d90364cc6245b1498b4"},
    ".claude/skills/statechart/scripts/passes/regions.ts": {"sha256": "d740ebfdbb5ec7b4984412a635a596b43af7a77b8bcb49a1463c8afa75299f72"},
    ".claude/skills/statechart/scripts/pipeline.ts": {"sha256": "8aa8d9295ab6762f7f2ffae91a0aee98b1a1314747c875edba4598fdab8ed543"},
    ".claude/skills/statechart/scripts/run.ts": {"sha256": "fb6ec4a1835a15e6e72df28bb932b8df5a4c04c5de6f9c270fd63ff5cd148dc7"},
    ".claude/skills/statechart/scripts/statechart": {"sha256": "aeffb7077850fd4c225e3d18049ca6ed7b988cf48e88cd8463526a7feaa74d13"},
    ".claude/skills/statechart/scripts/statechart.ts": {"sha256": "52c00116bfb1a956882f00923c14c88c560a0fb6989953da746447cae25649a6"},
    ".claude/skills/statechart/scripts/test/ConfigOracle.java": {"sha256": "4f3367314f0fc34e39777d40dd31f96451985b77834fd0e925716aa3b169a021"},
    ".claude/skills/statechart/scripts/test/chart.test.ts": {"sha256": "e5c4bb0dcb9bcb570066d427ee768b2eb01aea87aa3bd9136c8e92459f513ae4"},
    ".claude/skills/statechart/scripts/test/charts/Braces.mmd": {"sha256": "dad412ccff506f4ace1b40617bcc2f103ad0372ddc0135ab26535fc488fef8d3"},
    ".claude/skills/statechart/scripts/test/charts/Escapes.mmd": {"sha256": "211adde39edbb349e2d8acc2f95762bfb7da1fb030e5dc815a8982775e1cd372"},
    ".claude/skills/statechart/scripts/test/charts/Phases.mmd": {"sha256": "bf6062f6a0ee7b8d487882a1810d17951606fd536b2ee370aecc3d3914da0339"},
    ".claude/skills/statechart/scripts/test/cli.test.ts": {"sha256": "7201a0eece44078a27f85880e2118c69bbfa072fbb9770af1db64442f03970a7"},
    ".claude/skills/statechart/scripts/test/config-fuzz.test.ts": {"sha256": "a258744d47529418d32de0fd47aa2d013298581b73064f7ba4d628e4d5471321"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/ChartRun.out": {"sha256": "05cf40936af6590878a1bbe8290b9fdebe7d33503331105be352b1901584200e"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/Counter.cfg": {"sha256": "ee4c110b174a3bd2cc54226420ba2c979682be57c7964273b8a30d6395dc2c3f"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/Counter.tla": {"sha256": "a277dd9ba29b50b21d87d5ebbbaff3ed87949e427ce563ddb37ede7ba728da05"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/chart.mmd": {"sha256": "bcdc46dccfa6172fa9e36c3236fb1cb9221d0648534499d5fe0c51ebd13d22b0"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/graph.dot": {"sha256": "4c12b6f39274a6227df5837a066430cc2ce5b928d0c8cf63269bd428367c7026"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/report.md": {"sha256": "e52a2affff3ca2d85c6ee87a4543ca99024fa0db8a3d48070a6752520121a413"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/sany.out": {"sha256": "9041a7726d3e497fb10c5d67293d76f3318d448ce08c371a90454c43c65722c1"},
    ".claude/skills/statechart/scripts/test/corpus/Counter/verdict-1.out": {"sha256": "ce981c26c48bba282ebc9794a473575f3981909c4ec47bd9df9327316eae71e4"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/ChartRun.out": {"sha256": "ea9ceacfd5ea703bf19893d82f7e790f3b39441b3588c7248286710cf472495d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/CounterAction.cfg": {"sha256": "4666d0659cf69047aa41e64a48f307cff103a6b0815d85ead5bd4c0386a0f5b7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/CounterAction.tla": {"sha256": "895ed84802b88a6deb9653e7baf36b1eb67b848592c91d168d84db03b73c74f5"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/chart.mmd": {"sha256": "d35190a320e1b9e5cb35ae583b8367d2d10bf4cc17b1f7e94e4edf0613d01730"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/graph.dot": {"sha256": "906fdbce95c4d0628441a231d9d9124d506d34f95ba08f653f3db084d13c5c1d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/report.md": {"sha256": "36d49034aab3b675026e717c876ad5da5f74468338295b399da3fd4c3b0e8d6a"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/sany.out": {"sha256": "e529b1c17203bbc05da9d74a48adb9ac4f06cff3f33df94ba215daa8b315dc9a"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/verdict-1.out": {"sha256": "a5e7c90e12c0f9b3b7420db90c06a8277369a4757c7b20ece83689ac577129ce"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/verdict-2.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/verdict-2.out": {"sha256": "ad46743f4fbbd0557be8cdbec10e127bd90e3fd9c88c50f3338f95118d9d5b49"},
    ".claude/skills/statechart/scripts/test/corpus/CounterAction/verdict-3.out": {"sha256": "9b6d49a17a5371709ee942785acf8c8742fdddaed7723d1cb3ade58686732301"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/ChartRun.out": {"sha256": "c3ac24eafc6f680c59b976e6ddd4ec6272623e1a3641fe43707abbf208c9d9d3"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/CounterDeadlock.cfg": {"sha256": "394991fa4d162ed8ea74e6e5b5473af8c246ec3db12da3737fce046c41e78692"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/CounterDeadlock.tla": {"sha256": "d6af2fc22ab5fbe8d64ae6202187ce807e53189a43eef1af860db55db933b132"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/chart.mmd": {"sha256": "928b930e2d28f94e083183cc064f1dde292a5f65fcc0dfec013b04c234e6254b"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/graph.dot": {"sha256": "4c12b6f39274a6227df5837a066430cc2ce5b928d0c8cf63269bd428367c7026"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/report.md": {"sha256": "b4e4365f95f4b34abea8ffb1fde1bd39b8e8eb6f30e839d75332c6c834460c25"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/sany.out": {"sha256": "7a8d40cbae42b10eaea8e6dc42f28ce31892e22c77d521e2cb8d8a6d3d0f0c33"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/verdict-1.out": {"sha256": "ae615936a1dde25fd76c7cd7a98891c2e8e8a363ea3457bf8e51b9412f0b050b"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/verdict-2.exit": {"sha256": "25d4f2a86deb5e2574bb3210b67bb24fcc4afb19f93a7b65a057daa874a9d18e"},
    ".claude/skills/statechart/scripts/test/corpus/CounterDeadlock/verdict-2.out": {"sha256": "94f71505e927d30483f539ca838f6661df4488332075f1dfec5eabe188f3f855"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/ChartRun.out": {"sha256": "819af259403aab9b4eb407b8a6f04e088d9a428d8fbf6fa871c2380d44de8d21"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/CounterFan.cfg": {"sha256": "e2de6875a48efd06a1db4aae4d7cc5b86ff9a0b4698074049c7ee52bfb49d3f7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/CounterFan.tla": {"sha256": "1fddc670bda9ad7a900d29891aca1329a9e9f932d353ea944379f6f45bc50a5e"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/chart.mmd": {"sha256": "2f59dcc1236cc70d4e6609139237e07b7e6645f63129b8722ef6e1d44030b0fd"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/graph.dot": {"sha256": "ee3e20bd9b56b5dc2cc21b653719a588c9dbe08855e0493c262e3c673cea2805"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/report.md": {"sha256": "016771561b9b5b0a45c0d8c805723a6b8bc39396281dba6d4f6c7b3f1e151612"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/sany.out": {"sha256": "5a58a05867b5cb952d4b1de562190e85b8dc1485a7201385e622a2af27519c96"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/verdict-1.out": {"sha256": "546e81530ae614ae7264ae857b00e677cb01211a0194cd88583b0d80794fc260"},
    ".claude/skills/statechart/scripts/test/corpus/CounterFan/verdict-2.out": {"sha256": "8e6dc10d24a0ac3ddb86afd8674310c44a8d20488d38346dc8ee896807fc3320"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/ChartRun.exit": {"sha256": "84b9bb077be0d8a29d0d01ef350d718b77c2ec5f40c3ab90502b1b4b5016c550"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/ChartRun.out": {"sha256": "78a0d2a62cbb70c1f182a994f1661db2596115b5e53210a2f0125b1390129c29"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/CounterGuard.cfg": {"sha256": "3239ec0757c48dfbf02f914005fd2c9d114e9f2989d42e15184df887e322a301"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/CounterGuard.tla": {"sha256": "c2d7ed7d7bd4b317764d590dbd9bb6cbe7819500c7e6707787fe3065460c99a7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/chart.mmd": {"sha256": "8baa9330755dd4217aadd731b77fde833f747d09998944ada660b2708cc7d313"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/graph.dot": {"sha256": "7b0b58221d3980d6d64cb979c22523fbfe5796e465bae79e6d19fdd9c607e547"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/report.md": {"sha256": "454b4672f07c18e52827e9906fea37c6e701c5d87eea7ca3675163375c02b64f"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/sany.out": {"sha256": "8d331316b1be40a834e166268f8abe94f884bfcfe35135b6492eacb1ee825788"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/verdict-1.out": {"sha256": "580ce25bf18afc8bd1b9df54f4053b719acce5ca10c2794475a8fba249417eb6"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/verdict-2.exit": {"sha256": "84b9bb077be0d8a29d0d01ef350d718b77c2ec5f40c3ab90502b1b4b5016c550"},
    ".claude/skills/statechart/scripts/test/corpus/CounterGuard/verdict-2.out": {"sha256": "3828a6b606057844dedf464e94374092293787b0f4be8b9950931de7d70946da"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/ChartRun.out": {"sha256": "9323d9f012374d2392fd4f7fbe655e1ed6fce04160270c11ceada536c51ce677"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/CounterInitPast.cfg": {"sha256": "f42b6456243b9a8f39599597bb630b68b02b0e66683e96896cb06d2b81af94d9"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/CounterInitPast.tla": {"sha256": "745a6e54d0b9c285d797481a09d4a531004f46b04fb5ef0b7c35194fa4d6a137"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/chart.mmd": {"sha256": "28797d6572aa78a9f49f04a3247b62a7047e660af586d8717877164f3bda73e2"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/graph.dot": {"sha256": "372ed91b09c1602514668fe24101315737f060e607fb959af0b55dde9efc4ed1"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/report.md": {"sha256": "757128a547d5de236c96e47780e5ce8852d1b5873912f31fd4a964222b986295"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/sany.out": {"sha256": "74535350e20489c088c310d49ac2abab35c0bd3dcd7b9a500b351846da01f62f"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/verdict-1.out": {"sha256": "a10d803555dbc95cdeae0850097f60e04ed20e467760270c8c58400b0629b6d8"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPast/verdict-2.out": {"sha256": "9133f74a060cd7b2ff3364ca90bbcec4596c6fee035468e49e0ad1209260899c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/ChartRun.out": {"sha256": "a1bf4035560dba1b655bb1577caf63df9f3dd9444380e42c9cffc721c1f6e019"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/CounterInitPastHolds.cfg": {"sha256": "b1ca71d25dbb08c93b0ebaf628eb536ef6c98e3e599d8146e0a0c43f5eeb800d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/CounterInitPastHolds.tla": {"sha256": "97bafdcba8976d26069b89c31a549d3d7d992cf9cde10d654133d55f2ce604e7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/chart.mmd": {"sha256": "f74c6486f80c1e9820a901a730eecb3d6f9aa88076f704b87a60bb02b8b24d01"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/graph.dot": {"sha256": "372ed91b09c1602514668fe24101315737f060e607fb959af0b55dde9efc4ed1"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/report.md": {"sha256": "60a12f6918ea21e77def19b66ff94ff47ce834f7ddbfef4c246570d02a0c6e78"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/sany.out": {"sha256": "91f7850c1fe9fd4507f457dea2a047abd4013182f56cda2e7aa587b7b4edaf77"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInitPastHolds/verdict-1.out": {"sha256": "ff6df0e311060e629b11d3f5939ef4e9efb23beafb3d8db9facca963a3a86acd"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/ChartRun.out": {"sha256": "12e78945b0e37f41b86705b53c09c044a06427265e23613908052a0c7661c5f6"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/CounterInstance.cfg": {"sha256": "f0d016dfb57a8661eac65d738ca9b797242c486e4fe5a0d7379e9424c7de3cc8"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/CounterInstance.tla": {"sha256": "cbee0c802f8984ef74bb2d85e7d75635522755540e0175c51ba1cb0a099a9345"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/CounterSteps.tla": {"sha256": "ec27748a316d01d7384a402166ff3fe36c7364511fd1681797832f2a1777e8ac"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/chart.mmd": {"sha256": "649d905eb59e1a2972e56396f4aeaff6cafb40c6733c55b5829d36cb4986eb8e"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/graph.dot": {"sha256": "ca06f91bdafb423be1fac388ab5b90d8f78ff96148c2120a61e085f0dc4c108b"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/report.md": {"sha256": "2d6a8b73b1a6f4003bd5c3c669191ab08d04cb03fe441fad8f892b4e8d581569"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/sany.out": {"sha256": "5b8a514e26f02cf174138ba433a2a3d792c1822011e2c69907ef18f2ba5a27d8"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/verdict-1.exit": {"sha256": "1a252402972f6057fa53cc172b52b9ffca698e18311facd0f3b06ecaaef79e17"},
    ".claude/skills/statechart/scripts/test/corpus/CounterInstance/verdict-1.out": {"sha256": "79dd3301ed8763da38d13e871e333e1f739ef985b43d586f70c7e45c93a7157f"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/ChartRun.out": {"sha256": "e5a45da16ae7638b1bf30fd72cb482ed4b97183262ee130a73337a2fa4f28a0d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/CounterJump.cfg": {"sha256": "a94be2a46d740142d19cf03c288547c03cb0fa7d8ab9590a78eb0de7b99ba235"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/CounterJump.tla": {"sha256": "62e09e72adfdc0bda81d4e4d26c3c8c56641589258b6308d4c3c0e62c882f035"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/chart.mmd": {"sha256": "b9829b90a85d056c88c8742e17caf5058941048dc411a48524115481a29be92f"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/graph.dot": {"sha256": "f829d5cb1d9027aed499564e5574c8955d91a9b3decb32179000de757c9817a1"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/report.md": {"sha256": "b459f42807ac3dc2d0ac0f26aa13b549525e0b946871e787ca07e58f6c8ade98"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/sany.out": {"sha256": "68b6e92c3232530a43b49e8292eb0a6e2e8e2c8e04a7e0932e59e7d38f8d4527"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/verdict-1.out": {"sha256": "9ceb7d389d7cd13f894db85dc00f0b1f0aaccfe7931804202ad6ab770e284461"},
    ".claude/skills/statechart/scripts/test/corpus/CounterJump/verdict-2.out": {"sha256": "7e52bb5a6f8ddb55669eb03ea5dd360ba4bf7f5c3155a1078f1ba152805038d9"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/ChartRun.out": {"sha256": "8e7aaaa8f605109e5dff38439ec5a9ff4d3b94d02612a4b1ce2763754a66cb54"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/CounterLoop.cfg": {"sha256": "f0d016dfb57a8661eac65d738ca9b797242c486e4fe5a0d7379e9424c7de3cc8"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/CounterLoop.tla": {"sha256": "84449896e318fd129b82f574b644ea16a73c1f23e9331cdb9361d5a284e17cdc"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/chart.mmd": {"sha256": "0157bf074e7aa642a0819cd6eb2352fc57c21866962f2944bf71e2c028c9bff9"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/graph.dot": {"sha256": "6558ade4931cfbe5c28ed713504072976d401072dad6acc4506c84afb3169b99"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/report.md": {"sha256": "fb9d5d76f6c1c00746f9fdc211ee26eb82c5649ed212c2fdf9e9810a4a33ab10"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/sany.out": {"sha256": "2a3cb63115eaaf7e19557949fc97785d112b2dcfec55dcb00583daa8926d19f7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/verdict-1.exit": {"sha256": "1a252402972f6057fa53cc172b52b9ffca698e18311facd0f3b06ecaaef79e17"},
    ".claude/skills/statechart/scripts/test/corpus/CounterLoop/verdict-1.out": {"sha256": "33158ae03c65371f4b028818420652deaee879b77f4e6b8da688038079e98511"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/ChartRun.out": {"sha256": "07e4fc2dca6afe0d621dd26603330c59a6052d1bebb19f395ff8e30c3772e667"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/CounterOrder.cfg": {"sha256": "6f321b62ecd415eda4363ce98e05b470d277f8b169dee8658a267668e7f3fb5b"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/CounterOrder.tla": {"sha256": "173e3ba50a4b662464e1188d31d5c306c0202a03385978a8aa841cf0c2f5e8a0"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/chart.mmd": {"sha256": "8259183f842918dfaa6f70fb805db9db5a61f3db0af13c2cf09e9e131136d8d1"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/graph.dot": {"sha256": "7a5d0a1efcf36b579f640e283c38a2054c8740cf96bb2b332bb42e2aaff8481c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/report.md": {"sha256": "a37510137bc3d2c9bdf2be48a40aca3f36b44aa5b9be1f4f2f6cfbacfbbd2693"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/sany.out": {"sha256": "e4d8472643a723ed5b3cc8772af07d24d534edcc1a6d36b2690de2d395906ed5"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/verdict-1.out": {"sha256": "a9d4f6b1b08b5ee7505e20d9a0f90a88cf533a1a4737fd71ae70a162e520af6c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/verdict-2.exit": {"sha256": "25d4f2a86deb5e2574bb3210b67bb24fcc4afb19f93a7b65a057daa874a9d18e"},
    ".claude/skills/statechart/scripts/test/corpus/CounterOrder/verdict-2.out": {"sha256": "57fba1d11f08153f7598c7a6843c557d4804d7ab57b59cf68eafd22116267de3"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/ChartRun.out": {"sha256": "c6a688529dfb153ca9206928f04563b2c0f2cb448bf1cf6cfabfeb94981f9d72"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/CounterRules.cfg": {"sha256": "931efa110d01b684843f905cae87fb2308b70b324ca9f51ab1bb6617595047c2"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/CounterRules.tla": {"sha256": "57f1be6cc35c3f8252aacc2916975045d1932fab868d961d9c461e23f666eb86"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/Moves.tla": {"sha256": "3c58aaa6098d94f727d427d7ce65ebbc79d684c5a6d7b8e18ccdf2b9222a0a56"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/chart.mmd": {"sha256": "a8349b6203985b4cf3f10d581d7a15a312c19262ee7a8de8b73ba62311a817ea"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/graph.dot": {"sha256": "80b70738200d8b16e52b598fd6ddffb607f672550168cc8756c8605180210fce"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/report.md": {"sha256": "6db41c347e7d680d126168093dcce483e5406c5ea4728b32149f3d8c104b1259"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/sany.out": {"sha256": "6c96b7563f60ca3b1860627a5588093b401d30c13724ccb2c77cee6238c69667"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-1.out": {"sha256": "47b09992efa66d8a3ed65f24d25f5227dbfb48fe2b46b1803ef07ac461122073"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-2.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-2.out": {"sha256": "fb0503db6628e034c70ee48dc402bc79514564a438ff2c61d02f7533faf7d64c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-3.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-3.out": {"sha256": "8cd2712e7ec2f9f4941e1ae12c9476126f19c1a1a11d2a20291ec131e2f63819"},
    ".claude/skills/statechart/scripts/test/corpus/CounterRules/verdict-4.out": {"sha256": "b776bfd4513942329b885fdd7fce1bde2d25c063ef81ec382eba7769555a53eb"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/ChartRun.out": {"sha256": "0cc81c2f968b23b4c8c1fd8e1c2032991a8d2d6137ab267958aeb7aee478b240"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/CounterStart.cfg": {"sha256": "eff943bab49dc0cad0567a0d4456671724b778d7913a2ba38de16a12386b7a58"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/CounterStart.tla": {"sha256": "dbbb6c141d88a7bc4dc354c89d85ce9623871070b0dc93ca7ba6c0ece2043b28"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/chart.mmd": {"sha256": "fca72ed62e89b903e63a7f2a646a29cee33f72b1b60a6c96793bbcc807e09f74"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/graph.dot": {"sha256": "1c259eb08cedb809a62f24d59232f229d2cc0df8f6bd97285946ce2d586daaef"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/report.md": {"sha256": "01444b757bca7435af323af5a6a31caff91388bb84ab48948b2660a80d78b8e4"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/sany.out": {"sha256": "61a0c605d5ab3806d5ea8779ac00d344e4b19a2c423288b48fb893037de63425"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/verdict-1.out": {"sha256": "152cbd7654bbe39c550b3122009fecfa07dabed3e658ac4845b5f5f60dc309de"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStart/verdict-2.out": {"sha256": "e4d43ce2f301d2ac1c03693981dc6a7b3c84c7af671f9b0d6bff1c4b287c6876"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/ChartRun.out": {"sha256": "11bcbb21c9a5b3c5491e436c8fc61d339a7c27593fced2199132ab6cf8e4d489"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/CounterStop.cfg": {"sha256": "eff943bab49dc0cad0567a0d4456671724b778d7913a2ba38de16a12386b7a58"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/CounterStop.tla": {"sha256": "e4486923b563ac7fb028e8513e79e3caa5e0905579d423569e9c918938e0f12c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/chart.mmd": {"sha256": "0ddf7a93d1317fa0414c0c5b05dba856c268a2124c4e06caebc3f5b4ad6f393c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/graph.dot": {"sha256": "1c259eb08cedb809a62f24d59232f229d2cc0df8f6bd97285946ce2d586daaef"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/report.md": {"sha256": "5d0e28ce1ceefb740ecc85076c8be6a5a5bf00d00a8bc3a0a00b5494dfbf025d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/sany.out": {"sha256": "933921ca1dcf5b7e089d2aca59ac79a50e521f22c60cebd5812be4e3e67ec58c"},
    ".claude/skills/statechart/scripts/test/corpus/CounterStop/verdict-1.out": {"sha256": "9d4714340d24c6d5a1a22ed36b6bce0943c8eeff28fc32bd0b54fc1aba2b9331"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/ChartRun.out": {"sha256": "bce917da55d7f549b2902c3ebbf2a7bfc7da9d7de8e3e099a9dc6c7fa815fc37"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/CounterTie.cfg": {"sha256": "b3d7d0ae1bba01c98903b54cefb4ba76afbb3ce07957431a03e53505ffe95510"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/CounterTie.tla": {"sha256": "e668ff93e2213651d6bb14e14255814cb37ab61062466384b953563b2d844daa"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/chart.mmd": {"sha256": "0fcc808934cbf91f592eda060de978064e4854c704d1c861332f875cf7415543"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/graph.dot": {"sha256": "906fdbce95c4d0628441a231d9d9124d506d34f95ba08f653f3db084d13c5c1d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/report.md": {"sha256": "9649f57adfbd71a5f4430bcde0d95234883b1daf80eff2d91a0dbd1ddf6d3739"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/sany.out": {"sha256": "4ce39c0150c1cc1c9d657b927f22103fc8ecf1d0f0678137970ac98fe2a8d355"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-1.out": {"sha256": "62f4153c4a5e690d868b0e623c83c272a1a15ea3b9fde47f5e4ebafb6f3766d7"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-2.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-2.out": {"sha256": "bccbbf5d54a039d540712a11047e6a8d4ae168c1294e15de4f78e12e678ac7cd"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-3.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-3.out": {"sha256": "f832750ac5552dbcc3515ec93ff959fd6f70e6462f590d7c1cd3493440f8c6f4"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTie/verdict-4.out": {"sha256": "7589bdcdaf666e3b8f1df98ddd47034fe44450e0f9c00ea552c749c7544465a6"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/ChartRun.out": {"sha256": "4f0a042594b6b512195658761c84bf0054fa14fc6d52e72a78113a8230a28d93"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/CounterTieInGraph.cfg": {"sha256": "4a48e4418169113fdd2abb891981d4917fca6b76915e38f6bcddbc5596786195"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/CounterTieInGraph.tla": {"sha256": "cf1818fc7d96bd4082f9260a42b7e792d5e6494ce7ae6c97730b63e8085e0ac0"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/chart.mmd": {"sha256": "2c3fb00ad851c1bab2516ce25838209c342cbc8c5d3d795a54bb6eac3ad5d0d0"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/graph.dot": {"sha256": "ec76c05526f13d71d561cd67118da823cb0337af4f4d7b011d84f420aa8663ed"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/report.md": {"sha256": "efb16c681db5ffef7312d550393bc62e1b3682615b06d8f2991fea29ba3938a8"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/sany.out": {"sha256": "eb1991c5d584f35db0bcdb3ad4ab5444be5c84f324f177e51b95bb8b46f75324"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/verdict-1.out": {"sha256": "2cdd96422ac6aff9f266db7c2b644b02c047ce23ca85486cd5c62cb7b4f9253b"},
    ".claude/skills/statechart/scripts/test/corpus/CounterTieInGraph/verdict-2.out": {"sha256": "cc159ae8b3034dea7f055fe6290c0becfc8da8d879459b7ba0421fd57b750e53"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/ChartRun.out": {"sha256": "1763153dd2d92f64250e983f283e622a7c7519aa21b5357c07f5931225039314"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/CounterView.cfg": {"sha256": "f7f1939032d3fb09af0d2e38907b2f8e3da73cd6f90769a801638c4c50f9ccdc"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/CounterView.tla": {"sha256": "273e549d576351809a2220003ae1b3c8cd2e687499be05fb21b3ce461d1b5162"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/chart.mmd": {"sha256": "e6e0208a45a15a8af7be73b8e89ee665117414c3fc082679f35b250f2643cd05"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/graph.dot": {"sha256": "906fdbce95c4d0628441a231d9d9124d506d34f95ba08f653f3db084d13c5c1d"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/report.md": {"sha256": "2a64bbb36844f44e97626e6c0579ba1aaa6fdaea99216b7322642ab07d1cbbb5"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/sany.out": {"sha256": "a1cd34d2d89ca38c44999e7376075047947927899d406c401c87308fd5ab203a"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-1.out": {"sha256": "5981442a7a969e88a98934eb3244542f9c8ec99f73de9050280103f12cb0c4a2"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-2.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-2.out": {"sha256": "6237dc3d67262ecfac29bd09515e9fd81eb4c7b0340cf944fb841864c50687f0"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-3.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-3.out": {"sha256": "c72cdc09ad69e03d04f4ee840659aee046e0e6af39a9c839e6d8d20e3dd9762a"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/verdict-4.out": {"sha256": "27f4981b9ba54df20bc33114fea2e521cd5a476173eb307a7cf5ff4c8b3f2c91"},
    ".claude/skills/statechart/scripts/test/corpus/CounterView/view.mjs": {"sha256": "5f6114fd8ca165604456048f2d7e2c29f667eb4537076647aaf3bb856f1c826e"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/ChartRun.out": {"sha256": "dfd5fadfb9ea0030ecdf82c184268d09ce877336f19e3b9f2f3b95866099538a"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/DieHard.cfg": {"sha256": "d75cf14954dfc65a36abbbbde7b6d52b77c4df36a4fdf64974acd51adfdd13f8"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/DieHard.tla": {"sha256": "8a63111dc1aea97f4b32cc6fb7f36112775ef65b5a8a8603fbd35c493eba306d"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/chart.mmd": {"sha256": "89057b576e59f437dd8c96a25edfd6891512d9b5788c5883e7d1affb6b5a9681"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/graph.dot": {"sha256": "6cf64ad56b08000c6a3f05aecd54331b71192aca1de3d737afe24b157a06ee84"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/report.md": {"sha256": "044c2a2b41ffe7f522af78b33f1c0fa09f822b42ae0913560db355e88b9cdb4d"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/sany.out": {"sha256": "818c71c8a84a41a626740fcc61608ad77d45d8cea2175690163da289f1eda4bd"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/verdict-1.out": {"sha256": "24363932a41b49f302c1dd934c36d583e443850e3c34677a423aecf49fc9081e"},
    ".claude/skills/statechart/scripts/test/corpus/DieHard/verdict-2.out": {"sha256": "86b8e78b53127ebbfc013ad1423d4ca66c92d118685508dbf57307076d7cf9b5"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/ChartRun.out": {"sha256": "6514873d106dda3ed051e38f2e7df8932c597c3d27e68538899ee9c2f70a9405"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/FirstRule.cfg": {"sha256": "422dbc8bd263458fb1706fdaa4888ca3375ca5db1394dcf6b5aaa6ad0645fede"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/FirstRule.tla": {"sha256": "9f1b2ddb4a573c4612cee6657f728117656a2dd1ab9e8e800e171ee1f3cbb1f4"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/chart.mmd": {"sha256": "60b3c9d31e74b633d5d97a2847aab3bd3fb4f63813e8e0d8a3a493ff5dde1bc3"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/graph.dot": {"sha256": "a1b348348bf032ff81cfd796ae19f8cdcf491d5af18eab73ebfca3058a15691b"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/report.md": {"sha256": "2323122a1509c6c554a18da72a549922e364d2e89f0e5d274f1fa4b89f14c6e1"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/sany.out": {"sha256": "94176927597f47550c6ca1cd91807367a1e2ce968c1eceae20256d96cfba1139"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-1.out": {"sha256": "f444852a2c5f029b3d76a3d1365763435e8cfeaeedab4769bf0d580dfd8a5f70"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-2.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-2.out": {"sha256": "1c7209d668eeb0afccaed1e7a7dff0b4d813d4dca12a440e657a1cbf895a90cc"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-3.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-3.out": {"sha256": "3dd39a3d8eacf4e1770b22fd55bed88d03a01b44d7f592981e66279707bff3ee"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-4.exit": {"sha256": "25d4f2a86deb5e2574bb3210b67bb24fcc4afb19f93a7b65a057daa874a9d18e"},
    ".claude/skills/statechart/scripts/test/corpus/FirstRule/verdict-4.out": {"sha256": "6a6efbdf26c39e43588e2c4662cefea87a869d3700096347e2064ff9db439002"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/ChartRun.out": {"sha256": "263a6666f3bd0a91020bdc2e674285889db6160e62aeeabf81d3fd6c80ad5898"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/HiddenClock.cfg": {"sha256": "1ff2a58417639cdb8fd7fe134d9acc49badc7ddefae309e8a49343550bb37dc7"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/HiddenClock.tla": {"sha256": "1cdb3a20c553557f60fddc93d0c2a57dcd815f0028020a58110ff92ae5e6ef1b"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/chart.mmd": {"sha256": "7d29b01c2bc123ec82c9ccf12a082b2bd700afa6ae5f5e4451c08fba553b317f"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/graph.dot": {"sha256": "abfe48a392e3f5217684882942261deb1a117e63e3e3836f037a551019fff710"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/report.md": {"sha256": "bb7e070ee6e8b332ab4a4166c33989a5aa38bc0e0ecf75a93c8935d0680c8b82"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/sany.out": {"sha256": "86bc954e5dffa1c9516ccb8064610f66668db25a34be69cc03bb4a5736c2a566"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/verdict-1.exit": {"sha256": "1a252402972f6057fa53cc172b52b9ffca698e18311facd0f3b06ecaaef79e17"},
    ".claude/skills/statechart/scripts/test/corpus/HiddenClock/verdict-1.out": {"sha256": "3719bbe9a22627acc9684a503de82250dba80ed9ce0859b1fb09b6d30db2553e"},
    ".claude/skills/statechart/scripts/test/corpus/Login/ChartRun.out": {"sha256": "69e092decc546972f84ff731b24cb5d2f4d75eb373dbedde38b8aa136f2bfdb8"},
    ".claude/skills/statechart/scripts/test/corpus/Login/Login.cfg": {"sha256": "97707bb4e8fb4a42465bade63b9be92dae0ebcc877530d588e5bdefb3687655e"},
    ".claude/skills/statechart/scripts/test/corpus/Login/Login.tla": {"sha256": "25aa3c50791c7f24fe96243baeef4cc4281d9fa37f29abb78533862bd6b6e9de"},
    ".claude/skills/statechart/scripts/test/corpus/Login/chart.mmd": {"sha256": "2aba56af645f56e371a87c22908e110ab259bed055a979d348220209d89b9862"},
    ".claude/skills/statechart/scripts/test/corpus/Login/graph.dot": {"sha256": "f120b5583e931755578032d87cedf5bcadc4cb4c4ef497605b4290e1de704673"},
    ".claude/skills/statechart/scripts/test/corpus/Login/report.md": {"sha256": "e0132cf83d5637c96747873fa6ecdea23961b6b3b818e6db65748013580fe87d"},
    ".claude/skills/statechart/scripts/test/corpus/Login/sany.out": {"sha256": "e102731bbbf16d04bce331007e37f29c9f90e0f1371eb5a9cc88f65bc7d56979"},
    ".claude/skills/statechart/scripts/test/corpus/Login/verdict-1.out": {"sha256": "92ff242b55fc6763a13988a98481a54a1ab19eb3f0a4514d30efe3a48e45b581"},
    ".claude/skills/statechart/scripts/test/corpus/Login/view.mjs": {"sha256": "f59cef65025cb9aacade3fa5027c5cba15a44cabbfe64084f6dedcb173cf93e7"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/ChartRun.out": {"sha256": "b9578b274bf3458ac3b721eca7638f48e97874a32765e0db95807cbb7f9609aa"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/LoginGuarded.cfg": {"sha256": "7877ce4ca1c561150cf6a447f61f273742f4b7112ed84f10e827b38f032ec6cd"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/LoginGuarded.tla": {"sha256": "c62583af14b40df94a4276438edecfdf482d2b185eb6b302c3db2dfe71c129e1"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/chart.mmd": {"sha256": "298760e9f3334c9807f2c3698c1f487981e9cb67c2688e6d910a2904321383f8"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/graph.dot": {"sha256": "3e2ffcda3ccb6fa266b13f6f19d18d81d819f9e0e9809e91868edf77d9663237"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/report.md": {"sha256": "6476c58f4938e059179774f90a7cd1829b2c7c38903223c81a193034ebae83db"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/sany.out": {"sha256": "e8e73f621775ea526e48dc565b3cc0010a22a90ca075e0fb0ca2f73c0522840f"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/verdict-1.out": {"sha256": "46b5c3b2cdbf05571417d8aff407d103d0d4755e8e8c0ba46186391a611a6364"},
    ".claude/skills/statechart/scripts/test/corpus/LoginGuarded/view.mjs": {"sha256": "9a45c5718c3eb1171b0a2271e79612e6af833038f13ab8e16b37f15947d53cca"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/ChartRun.out": {"sha256": "2dda75ca79ff432a8f74fa504c8876f01441f8196b274f4f834959c49576c87b"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/LoginParallel.cfg": {"sha256": "ab2bc033be4345d363d5845fb6bf573c4b79b477bdee965625e2a4af44fd9c44"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/LoginParallel.tla": {"sha256": "8f93509fca05425c054e7ec518e9653097ac9464c98fbf426fee551f940b2e51"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/chart.mmd": {"sha256": "d00f84c57486de54bde56ee75ad223e6936bd1b0334319cef60ebbee899a2480"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/graph.dot": {"sha256": "8f4d20009e23824b0bfbeddd2ca9d1c12e764599a7e179018c98d432d091ab86"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/report.md": {"sha256": "ed54afd8a979fb2c7eedf28b0bbdd1bfc91b360d883eacd8254483f1db5155d0"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/sany.out": {"sha256": "9906450ef11cc5c94325cef0b648736135708d37ee3a41841b55035f41e43309"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/verdict-1.out": {"sha256": "dcfd62876aa6e62fd08d8dad9b38a5f54ec86725f92c48e8328ac0461dd4be67"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/verdict-2.out": {"sha256": "bad6cc9bf2bce357642aba04e7fd952800b718e7a518b9679764a4058465d1d0"},
    ".claude/skills/statechart/scripts/test/corpus/LoginParallel/view.mjs": {"sha256": "9a45c5718c3eb1171b0a2271e79612e6af833038f13ab8e16b37f15947d53cca"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/ChartRun.out": {"sha256": "2460f0f517117836b5a02e70e4ef2f9889061f1b2cb83ac4bf8fc41532fa2b1d"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/MediaPlayer.cfg": {"sha256": "0f1a86e105cf1c303cedc510b4fe080175fc77eb88fe98c1eba163d04436ffad"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/MediaPlayer.tla": {"sha256": "ace4961900ceb44281c94879c05550123a74c5427e9fcfaf3dfb134f51c38390"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/chart.mmd": {"sha256": "e3a6e6987bd8c6aa9fcc480a5f19e1c8c954804935f2d5f938279e6e7c2f6ceb"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/graph.dot": {"sha256": "881d999fa6e60ba7698ea8633f16a315be97a370aa300cdea885d04333028534"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/report.md": {"sha256": "ef407dcd4e536034ec7512076364831c7f904912cba5ed6f53659db02e13d82a"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/sany.out": {"sha256": "6385013e3e792b0404acc8ae8c42718fba4a626ff83590bb680318c08d497e88"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/verdict-1.out": {"sha256": "b6f6af48489b17cc9d21ccaf851a555ec8e51d29bc76486b11801b4ae1c11b86"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/verdict-2.out": {"sha256": "d9eaa58bbc7364560b1365ef1fe74454ab97ca093cbf05a9bb14d530145165cf"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayer/view.mjs": {"sha256": "019383f6b4f753b5721485f3cff9b3762e046f4cea134f26a709e9ce4c43dde9"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/ChartRun.out": {"sha256": "1050612e030b11a1f6e1942880bfcfb634913e0123fe04133e38554553cb79f6"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/MediaPlayerFixed.cfg": {"sha256": "2d6715915152436fc1016313ef8dd55251c0f712417226c47345228527acff83"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/MediaPlayerFixed.tla": {"sha256": "59c4c86bfa1f38e0a01e8675d9936558d9a3899c3de8243483e633674a6bccfc"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/chart.mmd": {"sha256": "1a77aeca211f5469041f03c6d149beec17f300d6cb5e5386e5f73d6a214f73ae"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/graph.dot": {"sha256": "cb6b2d85fb70cfa6aefe16e3fdcb686b60f6593ec755e04ed5c4ec15867766f7"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/report.md": {"sha256": "ea569763d18889ff07c5be90ac6fb74ca83f4a19f1ba79000fa151c692d38d54"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/sany.out": {"sha256": "22f3486dbbfc11c5ae0f62e25aab9742b0875285c5de8e490f5cd84b1b948bf0"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/verdict-1.out": {"sha256": "442c9923009f88f8f462a2bb4533987b6797495bdfee359a74c49b1a360fe386"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerFixed/view.mjs": {"sha256": "019383f6b4f753b5721485f3cff9b3762e046f4cea134f26a709e9ce4c43dde9"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/ChartRun.out": {"sha256": "4a67e04e5c801f92ce4a9fe7bf48fdc3a800abe6754d75c0df2ac0f7fa85af68"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/MediaPlayer.tla": {"sha256": "ace4961900ceb44281c94879c05550123a74c5427e9fcfaf3dfb134f51c38390"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/MediaPlayerProps.cfg": {"sha256": "d9995ff6b04506d0531f7264a85c932fe0e4ea2017608952d6908ef9ed31f828"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/MediaPlayerProps.tla": {"sha256": "31f510c61062eaede29be56efd920aa0cfdb9851e09cdbb0c971468c48e54985"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/chart.mmd": {"sha256": "40e8330310aa4ec838ad4bf99b12e5eb0ddc7b6ec99bf21d764c05ab05217d9b"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/graph.dot": {"sha256": "881d999fa6e60ba7698ea8633f16a315be97a370aa300cdea885d04333028534"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/report.md": {"sha256": "5a68beff9cbd182489e784b065f588a48ec61c60f87ed70dafe80ee0fde56ef3"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/sany.out": {"sha256": "dc86d7c73175b68cf92d65d35758da6836a38e0ef3d5dba209c80b90df6a53d4"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-1.out": {"sha256": "364c7dfbf9cabaea6f15e96811df209ee272800f5d5b671ce27532346dc3215d"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-2.out": {"sha256": "e01f79327c1e8a2978629ad8e5486baf95dfb0dd4ffd44152b159b8d35fb0bc9"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-3.out": {"sha256": "8f9d8deff62a9625782caff95aa89f03607aa50bd31f31b5d26f459c04757f09"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-4.exit": {"sha256": "1a252402972f6057fa53cc172b52b9ffca698e18311facd0f3b06ecaaef79e17"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-4.out": {"sha256": "04579153733514c4c7bb351a04764e1a9dc5f6815b7dc056fb51ee0dec5ef48a"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-5.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-5.out": {"sha256": "274b0b70a9e7cf8d6c140a968b8674be5fe8073252db78ec6b823cc7f40f7538"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/verdict-6.out": {"sha256": "8f03e3f3afb0378a13715c9f90a3b59c1f46a53f295f8eb74f1b61c62d832a43"},
    ".claude/skills/statechart/scripts/test/corpus/MediaPlayerProps/view.mjs": {"sha256": "019383f6b4f753b5721485f3cff9b3762e046f4cea134f26a709e9ce4c43dde9"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/ChartRun.out": {"sha256": "caeb61ac10b01bf2e6044cebd316b599793eb075fb0256aa81c696e4e5c7a7ce"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/PickWorker.cfg": {"sha256": "0da0617d4459668020b0bf88a29b1eee01882c88f204728eb9a38493b60bd4b3"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/PickWorker.tla": {"sha256": "8cd92057affd06b367a85c1d87c81b827cfdfd41a2bea10989ce911ed2fd3124"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/chart.mmd": {"sha256": "5fff795e5d0da737cdf1fef95c993ea6ca45fd9f5fb61e163d2e292c40186a64"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/graph.dot": {"sha256": "1d60f0497f939134c6cb91f5e869445aa7da04ba8caad5128f1509a28c31f245"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/report.md": {"sha256": "87546454dfa4b96d15c53dbdc6eef469e0390f14b4ff1eb370d4437508f90da8"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/sany.out": {"sha256": "866b218db376118471b5635ad1b050c14552c1cc7df37d65f9a5ce5b4734dbaf"},
    ".claude/skills/statechart/scripts/test/corpus/PickWorker/verdict-1.out": {"sha256": "e994e9457f86627fe3db72c80f63513931b75d192b3387b2ef6132c398780b55"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/ChartRun.out": {"sha256": "e01704359d955974f20afee7ea1d5f4f120a5319c219929d747c9e9bc2c9b36d"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/Shadow.cfg": {"sha256": "4f0262dfe7368f4c8df45c47e912fca78885a24053b31cd67c3b33f49e61f7a1"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/Shadow.tla": {"sha256": "c7ed4c7ab82d7ed8515621d4ff88d349920cd1a4783a2ee47a71278af9dfe148"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/ShadowLib.tla": {"sha256": "3590a4185a432b4fbaa867d7d717482a0d57e2374711bf3bb65244cc936bc666"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/ShadowSub.tla": {"sha256": "b84408d4b14dc56402b7cc8e0e11589f8b0f7bb3dc3f1408afcc7518f3fb7f1f"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/chart.mmd": {"sha256": "386fbbc905c7c89c4457a3d48f4b76bdf42861093188dc7369c32aef7b48658c"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/graph.dot": {"sha256": "a1b348348bf032ff81cfd796ae19f8cdcf491d5af18eab73ebfca3058a15691b"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/report.md": {"sha256": "16788146e79b669a06152e69fbb0b3ef738bab2bd37c6c278137e7b96373dd97"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/sany.out": {"sha256": "e7396792c0a425651e9765498b6922a95fa63c37d3fa9927137b3c35596eb310"},
    ".claude/skills/statechart/scripts/test/corpus/Shadow/verdict-1.out": {"sha256": "b6df6a9904d6b1fbe9fb20ae1d7f2e52aded6a7884e6e2514db4e984d6d2c4b9"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/ChartRun.out": {"sha256": "68bb08c06e2c22ec57dd84e595c2895f01bf6c7be3cadb8ae3a942c662888f0c"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/SpacedNames.cfg": {"sha256": "e32044a2d32c9e2c9c9459b257ff062bd33028914d392b0ec1d25815772dfbfa"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/SpacedNames.tla": {"sha256": "0685a3f78ae2d30bc883201b3c9fc16f9f590b15d02a62295da3cc48566d777b"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/chart.mmd": {"sha256": "de161c72bdfa1feff2ccbebbc39db5fee3bd4b1d789945802b310838875a2bf1"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/graph.dot": {"sha256": "1f9e6cbdfd8b30ca4ec376261e8fb6114a7efe4ef1a5ec01ebeeaaddcabce211"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/report.md": {"sha256": "62126c7b8928173a53952a5372c703b6c6af5155331f6b8547b21e957319540d"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/sany.out": {"sha256": "415faa44484371020747737d57b69bec28640dce60adf5cbeac26d0a79f89953"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/verdict-1.out": {"sha256": "05335eac8e0ae5eeda209c59bf7b000c411592022f9afd452847b1d6688319d6"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/verdict-2.exit": {"sha256": "25d4f2a86deb5e2574bb3210b67bb24fcc4afb19f93a7b65a057daa874a9d18e"},
    ".claude/skills/statechart/scripts/test/corpus/SpacedNames/verdict-2.out": {"sha256": "abf2a12c671af7ef26fb4a0a0f59accff35b36251c278bdde7067f00558f7e5c"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/ChartRun.out": {"sha256": "aed20dee26285d007a0529727c67ff86d52c1eaa3e1ea4c56472df4f2c5b1b92"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/TwoPhase.cfg": {"sha256": "a4e4546592e8e5d361ccbeb4808338e15fb61338fdbc84c358e9b0a41a58a704"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/TwoPhase.tla": {"sha256": "c27868893c2f4de82a0c561af6fc65d2abe233e840d9a2d830920d1487ab793d"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/chart.mmd": {"sha256": "e8761c527163b1d15d699da7f7e026337c939e51b2f82feea82a93ce1d67482c"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/graph.dot": {"sha256": "0276d507b1457de02d25cacced67c19b3442764225bc183e90c8c6745ba5f680"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/report.md": {"sha256": "6b847fe8dc3e043d17c1ec3df7b18c7d618a1b7a351eb8f1943fa5d70a1b640b"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/sany.out": {"sha256": "3944566b6d4e0b3457c9b30320041e19e97d45f40a01b9a868ddeb9d7ad6304e"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/verdict-1.out": {"sha256": "f22ad5c0f211bf7ad01aa04bd2f461c9e48ed394d1814a7445b990c0f91eec75"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/verdict-2.out": {"sha256": "bd8a217318a09cd985601e9483dcc061d502348cfc3e33a684ed35240b7cb5ba"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhase/view.mjs": {"sha256": "25bc78b0ee8c7ab24ed1f0dbe78ed60adce0f086579c03bf8c97d02c448c7f26"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/ChartRun.out": {"sha256": "73094c6a6b78588569eef707f88ce7d6f7da4505a4882a2ff0cc1dcffc72b0f0"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/TwoPhaseFixed.cfg": {"sha256": "a4e4546592e8e5d361ccbeb4808338e15fb61338fdbc84c358e9b0a41a58a704"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/TwoPhaseFixed.tla": {"sha256": "9d9459496de208594596804e0a70faad6390286c7b3fc2b9ae173e61d25ade57"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/chart.mmd": {"sha256": "d7a0b12bfc62b60507334c045369ef53bbeba7e432f0c335a5c0a72e0b667fe7"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/graph.dot": {"sha256": "2a9a55c417ecf703035dce21c7ba347ad6cb3dc50a0a634a6b60f4bfb727a773"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/report.md": {"sha256": "598a1594b7768b770d1c4df3b304ac26c2890bbf5bc9610541c5dcbd26c12d9f"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/sany.out": {"sha256": "2eb698b9b60b3ec587f382e5a6398b32da62e08e9803e1121e627a697bfaf061"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/verdict-1.out": {"sha256": "a85d46fa117924eec003fe28749f71bee520016d65e3d4cad671768635157600"},
    ".claude/skills/statechart/scripts/test/corpus/TwoPhaseFixed/view.mjs": {"sha256": "25bc78b0ee8c7ab24ed1f0dbe78ed60adce0f086579c03bf8c97d02c448c7f26"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/ChartRun.exit": {"sha256": "461144ccfd56ee3cf0f9a9d80e520c5b872166b23092d5fd838ecbdb46d64dab"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/ChartRun.out": {"sha256": "d3a2f8df56c31c081e5c0b27da754180cdb5b2a62073467421a90fc8514c4a08"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/TypeGuard.cfg": {"sha256": "ddd3b43e9455ebfe7ed7c487867352b9466bf60fb35900b84ad5281fe6763766"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/TypeGuard.tla": {"sha256": "ccda004cd0e3c40a7c39c200095a12eb3e0cc7c40f9ecabff24026c1cdfc53b4"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/chart.mmd": {"sha256": "e180050487251de907e1a25c34a3acf28159d28a3166afd0786c7f8bd1bb52d5"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/graph.dot": {"sha256": "a35107023f5a7a2e9833c3c0f67b69e163a7331038510b3dafcd4f4092db7251"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/report.md": {"sha256": "4c954c446383fcaad78deb5ac19f70fa74fc028f90b576f1d91b2c45e09e0108"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/sany.out": {"sha256": "cf58712d31a0daab97eb960e7820c7b0c4326dfe785937eef9f7ed2476347ee3"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/verdict-1.out": {"sha256": "3e60feb2884f636dd1ea5cd1459fcef8a1db34e5f9f801ccfe6735203969ec84"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/verdict-2.exit": {"sha256": "461144ccfd56ee3cf0f9a9d80e520c5b872166b23092d5fd838ecbdb46d64dab"},
    ".claude/skills/statechart/scripts/test/corpus/TypeGuard/verdict-2.out": {"sha256": "4ff80d714ae9e9ac57e54645b92aaac286ded5b5ce119b8d25c54ec53856bbc4"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/ChartRun.out": {"sha256": "acd62745ae91ce9250ed32bb84a084f7a7327232f0e96a599eb49ed4f74c2388"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/UserNoDeadlock.cfg": {"sha256": "2cf30ce46c41f9d6978b8080f2e0cdd627e0b034e367f98b351882fb0277b748"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/UserNoDeadlock.tla": {"sha256": "b4ebd22cce4480f25812ea31f67447df520fb554ed9bd0114641c261f4e2b804"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/chart.mmd": {"sha256": "730f79185a86f0345440cfbbcd05eb4b6b9b6e4653e00073708432e341c5fea7"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/graph.dot": {"sha256": "a1b348348bf032ff81cfd796ae19f8cdcf491d5af18eab73ebfca3058a15691b"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/report.md": {"sha256": "53433b379971530176a5e150a14c466c4452d07c523b3207e8b6c2b55c68b0cf"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/sany.out": {"sha256": "b11bbc9d4985f64b11b09f48029c1c6a84089835cebf4211a56ee6e70e4c226c"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/verdict-1.exit": {"sha256": "a1fb50e6c86fae1679ef3351296fd6713411a08cf8dd1790a4fd05fae8688164"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/verdict-1.out": {"sha256": "f014279be781ee6e9daebaccdea137b13b21f563b1ca5107bd1172d29c3a0884"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/verdict-2.exit": {"sha256": "25d4f2a86deb5e2574bb3210b67bb24fcc4afb19f93a7b65a057daa874a9d18e"},
    ".claude/skills/statechart/scripts/test/corpus/UserNoDeadlock/verdict-2.out": {"sha256": "cd7c28af45d5bc12ba9e0f148e25b5234b781bbb21ddb0194d5cd1b661c7b800"},
    ".claude/skills/statechart/scripts/test/corpus.test.ts": {"sha256": "b280d27ca7c33bb9a8df2fbbd6d59c5b8c41e3ceaad0c7c73fba4ce9af85824b"},
    ".claude/skills/statechart/scripts/test/differential.test.ts": {"sha256": "d4d64a7d17b4630616e797f1b184848c2a8b7712777d9982cafee81dc6046a9f"},
    ".claude/skills/statechart/scripts/test/drawn.ts": {"sha256": "369ac67009b9ddfa19e080b9f99e2eeb59fc3616c2b374a92b5b1e653df55919"},
    ".claude/skills/statechart/scripts/test/grid/Grid.cfg": {"sha256": "41d15a4d5bef6385c00b30f2126204e74a779d835d37f1ea73669afcfb579ef5"},
    ".claude/skills/statechart/scripts/test/grid/Grid.tla": {"sha256": "e52e75d6fccff01cfe385140cbac3339b5820faeb1e567c7edc1267fa99f989e"},
    ".claude/skills/statechart/scripts/test/grid/sany.out": {"sha256": "e42a575f90275de315767d9f46ab0881349ebc53206e191aee57501494a5aba9"},
    ".claude/skills/statechart/scripts/test/java.ts": {"sha256": "4fef906fe1dcfdb98dafbd3ecdae1e82589908529ffc11b6bbdcfb8aef505932"},
    ".claude/skills/statechart/scripts/test/labels.ts": {"sha256": "12c8403517b423ea7af0ed5c5d788ff872f9ba127ca11555ae128076a27a83ca"},
    ".claude/skills/statechart/scripts/test/lean-attribute.test.ts": {"sha256": "1d47b3c4e09f66a98548466b91dfda90540b278d65ed2563943e6fef0969b74c"},
    ".claude/skills/statechart/scripts/test/lean-cli.test.ts": {"sha256": "e5b12c3cbb50cf60f8dc2cc90060d3623922ee39b0599062d63443228391b067"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/BranchFold.lean": {"sha256": "f75965305bf0eae6b2cf25bce77a2cf56a8b2f795a867f051bcdb189ccdb5703"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/facts.json": {"sha256": "a82340e6f704788191288fd3427e64d72f80ad4402ececfed8c9587fcefb1a52"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/lemmas.mmd": {"sha256": "23a26d6f947480d8408932343c091af24158f3ed80f9321ff1483fcb148a0edb"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/proof.mmd": {"sha256": "66bc702eb4116daf4333edcf721c8a22d20a552c112edaad0f23a95d55d8b643"},
    ".claude/skills/statechart/scripts/test/lean-corpus/BranchFold/report.md": {"sha256": "b7b3813baaa966bffe900382ca8a0c19a61166eae798f7a0b0862d152dbc4caa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/Clean.lean": {"sha256": "53aae0d03209c54a3d221cb237061f10a0471db462c08714cad9b24039925086"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/facts.json": {"sha256": "6dc559d07add0d4703001a00825c58301d104ca5e4ea22ff8f33956fde3fa518"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/lemmas.mmd": {"sha256": "0d62d7ad9d629502ba7754986389338cd33628a6d1600cece882ec7ab3cd6ad1"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/proof.mmd": {"sha256": "0452d60b29b8392e2b38cf6afbd10654289db3ebb787b8079c1465fa5645c6c8"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Clean/report.md": {"sha256": "549810aa2bbdfd4ac72ff3b8f549e485e6466fb658a71336e52bd093f5502103"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/CustomAxiom.lean": {"sha256": "dadaea4efce31360a86c6b286bbb93056699441441849549ff9d58c1aeb8858b"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/expected.exit": {"sha256": "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/facts.json": {"sha256": "a4406ac1604aec18728995821d7e5bea5f6604f819bb8a31d3531a9f2178e709"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/lemmas.mmd": {"sha256": "21b4f82bd00ccfff8ed7732d4ad34b3dc952d105085fc193c43592197e375a90"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/proof.mmd": {"sha256": "64c2568b90949e5a503a228cf747a1684bb2b1b0e00008280b472eefd4ef8c01"},
    ".claude/skills/statechart/scripts/test/lean-corpus/CustomAxiom/report.md": {"sha256": "250e861134f2c08c1bf69c1c0e3bb69002ac71c90a1c771d46fed38da0db63f3"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/EquationArms.lean": {"sha256": "269f41e897aead427f85a963b51d745c660ac2a9820233d60fd2151f563a4919"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/facts.json": {"sha256": "94b51a4730c819a22ec856b43cc2dbd8dac06c7165b23ead0a1d38b2305a6de7"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/lemmas.mmd": {"sha256": "23a26d6f947480d8408932343c091af24158f3ed80f9321ff1483fcb148a0edb"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/proof.mmd": {"sha256": "24606913213762943b3f1389da34d84f86a032aeaf452ec0797bcca9aa971d04"},
    ".claude/skills/statechart/scripts/test/lean-corpus/EquationArms/report.md": {"sha256": "efdf8f59e2de22c6a099f82deeca86e8a5c553011361115b343c2d81e672301d"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/ErrorTactic.lean": {"sha256": "d61491532c67098e4034a3c617c6595d0866a61ddd3a6e358ac61eab2170393c"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/expected.exit": {"sha256": "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/facts.json": {"sha256": "eea7b072dce25abb07d9123ddf50baed523da2e8c7a1b2f6fb691d6447dd070c"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/lemmas.mmd": {"sha256": "5f0374849709cb115bbf10d3a07f168eefb8a01536c37e2d1c614c281e193e05"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/proof.mmd": {"sha256": "11f365ed65a15db04fe476df46f2916bd4706714e3c58b26382f6a95e4ee9d5c"},
    ".claude/skills/statechart/scripts/test/lean-corpus/ErrorTactic/report.md": {"sha256": "7158dfb17ecf56712e4413f950f79911b0cf931fdaa89830de15db54b42d2b91"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/InlineSubproof.lean": {"sha256": "f6ea3ac328fc2878a9a9d5faf06ece1efde91cf4f80104d99df6974002e96c59"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/facts.json": {"sha256": "468fed97e7a0c5227a5f4a0eaf9193d42130033e5bca1b34423354708a6c1ab6"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/lemmas.mmd": {"sha256": "23a26d6f947480d8408932343c091af24158f3ed80f9321ff1483fcb148a0edb"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/proof.mmd": {"sha256": "edbb3aeffbf4ac61006a0185cdd1d957b4e57afdc1174f8cc7d642f6f52fa967"},
    ".claude/skills/statechart/scripts/test/lean-corpus/InlineSubproof/report.md": {"sha256": "9af8f3004d42413eecbda96e2637a3eef3ad415c5327d666c3edad8e31f08afd"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/Mutual.lean": {"sha256": "1af31b0a53e7ac75b8cf363cf27ad18818c1ce4e870bd76a1ee2cfe71f01ee2e"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/facts.json": {"sha256": "344a485cf2c17282c61fed675db0b4b417ba90682755919583ce9be942913a6e"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/lemmas.mmd": {"sha256": "2f4f33fe078c581a11d0665a5d97c92b324e99356aabdedc2ea0c6c1439af6bf"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/proof.mmd": {"sha256": "2bf12895f873e729a699b32e31da8352e2575842c7716c4d8f53514976cf461a"},
    ".claude/skills/statechart/scripts/test/lean-corpus/Mutual/report.md": {"sha256": "b67d7a57f4809add4d8e33c1e89d76959af42922afcc77a8d3039d33c0c21d09"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/NativeDecide.lean": {"sha256": "54f4b7144282b9a07cd2d789a07b2d3d73219460a03010c5bfbb4920a599665c"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/expected.exit": {"sha256": "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/facts.json": {"sha256": "3a78309d07368054e08ee9f975cf9f97e089f85cfe8c963d89232f94ec7ea916"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/lemmas.mmd": {"sha256": "8db6b8334ec1b07b0be9f4c71e0e88cb341a8241f7e7af6538ef1ccd595a8370"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/proof.mmd": {"sha256": "29a5b6c8065a45016cd31746b3ef78b4f07be0e09c2ec7e53b77786664194c98"},
    ".claude/skills/statechart/scripts/test/lean-corpus/NativeDecide/report.md": {"sha256": "a6a5ca2ebb11dd2be54cb411b73eb8c3b355c930a4fc1736e788c54b96d89939"},
    ".claude/skills/statechart/scripts/test/lean-corpus/TermMode/TermMode.lean": {"sha256": "755cd2fba4d7c25fba68e83b75273cc84207c11302bb0016b8696adf20163164"},
    ".claude/skills/statechart/scripts/test/lean-corpus/TermMode/expected.exit": {"sha256": "9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa"},
    ".claude/skills/statechart/scripts/test/lean-corpus/TermMode/facts.json": {"sha256": "1dcdf0d00cb9da6cd2a0e01e4e43a2b1548c83f9d89acf1ed94ed7ab1269b8ff"},
    ".claude/skills/statechart/scripts/test/lean-corpus/TermMode/lemmas.mmd": {"sha256": "8d1d4942fe8908637c9baa8974b1f7b69be1adb20660738f9394f7584639b747"},
    ".claude/skills/statechart/scripts/test/lean-corpus/TermMode/report.md": {"sha256": "87b39fc5472c2b9dffca1ab99d63291bf2d89bfe1d18d86d3146d2c977ae4143"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/WithSorry.lean": {"sha256": "badd9631cbeb1444946630c24f55b10427714e7c3068a3714001982d3b9ca499"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/expected.exit": {"sha256": "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/facts.json": {"sha256": "60eab0c02c3ef3b40bfa5c9150bdd3b884319f1cf40078ba237e8c83586d1690"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/lemmas.mmd": {"sha256": "d3bc8088575f93962e55d28c66e0936f4048566e1d855267b635270965a13fd4"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/proof.mmd": {"sha256": "d80609eefe9918bbbdbcde8f2d184c6b599c1ff45d4734e190a1a6d93a1a4fd8"},
    ".claude/skills/statechart/scripts/test/lean-corpus/WithSorry/report.md": {"sha256": "fcc0e88539c33834c4db59c54851fd92e930f6cf54fe48c3ed4fc62341e4adfe"},
    ".claude/skills/statechart/scripts/test/lean-deps.test.ts": {"sha256": "9cd77c18d07ef598642835e45542ade78988b206ecdad5520ffda0bc8e78527f"},
    ".claude/skills/statechart/scripts/test/lean-live.test.ts": {"sha256": "22dbeea6bbfb9c1c14e077d6c41af0e978ac61526157725472fb037c304b0121"},
    ".claude/skills/statechart/scripts/test/lean-render.test.ts": {"sha256": "7dc81448fcf93cd6d73b65158813f7e964cd0ddb54faa684572ffd6dfe0a8576"},
    ".claude/skills/statechart/scripts/test/lean-steps.test.ts": {"sha256": "0b69522214bef8a7fc7c40f3db13d8e3764498d0aef2ce85ae11056f29766497"},
    ".claude/skills/statechart/scripts/test/lean-view.test.ts": {"sha256": "a61ac178d51a68ba70cd1d81e7a8c09416f539c04767df6759037b2d72594443"},
    ".claude/skills/statechart/scripts/test/messages.test.ts": {"sha256": "70dc23d0a9c76e9949f052c8f426d35463a1416aca2457d09de544654d0f5721"},
    ".claude/skills/statechart/scripts/test/pipeline.test.ts": {"sha256": "e2f6bc9809abad6036bf9993ab423150e04a4f6e57d0c9d02bddc6099a316803"},
    ".claude/skills/statechart/scripts/test/plain-tlc.test.ts": {"sha256": "f6b042300e66840809e26ba8fef0c7e2bc8bb6b59f3b910ea65dea176e97bf1c"},
    ".claude/skills/statechart/scripts/test/render.test.ts": {"sha256": "717d36625f0ed5edb5086b9bf1993b79801700f9889b58aa7faa38e3fa0d50a2"},
    ".claude/skills/statechart/scripts/test/tlc-out.test.ts": {"sha256": "8a87d6cf32e7225aa0c8031e61b8a2912d8fbb3847a7ec2cd76e26c14e931478"},
    ".claude/skills/statechart/scripts/test/tlc.ts": {"sha256": "73f5cf9dca5ca55aa65d5b342405e31f6eff858ed2bc2124c3e3fbb328259cca"},
    ".claude/skills/statechart/scripts/tsconfig.json": {"sha256": "6bb2af53f7b251328e6117cd4fb761468dc4d4b96085d31a19304ccb73c32cc1"},
    ".claude/skills/statechart/scripts/worker.ts": {"sha256": "9a2ef071a41d68a93d67b4723558307d09bfbf9ff7c17591d5d797710a589f58"},
    ".claude/skills/swarm/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/swarm/SKILL.md": {"sha256": "8558089df5320e4ddf61126ca3d638404341584c8307dd6d20f8984e5ae3bbd1"},
    ".claude/skills/tdd/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/tdd/SKILL.md": {"sha256": "5505d25bbaa8fc14a79e4d20163936958992a2995b7f1dd1d6197edc9ed722e0"},
    ".claude/skills/tdd/agents/openai.yaml": {"sha256": "ea6f01cf1b8c06a4b0f5b649d74b1b8ce8685e72af1b38d70d877693e092af0b"},
    ".claude/skills/tdd/mocking.md": {"sha256": "3ceb807fdf4a47d6a93d4d9a891e5ba6d362a6247bd08adc451feebfc17361ef"},
    ".claude/skills/tdd/tests.md": {"sha256": "859f9e592c188fda4fc7277dd180e4ce9c7a2e13f6efe1f6f29eccc9d28c106a"},
    ".claude/skills/teach/GLOSSARY-FORMAT.md": {"sha256": "9b99859ec28437668130d8f2ce5a342938970f8a1ed4fd38c3eab4f4b5fff210"},
    ".claude/skills/teach/LEARNING-RECORD-FORMAT.md": {"sha256": "701fa34b6748aa89e6c960ffb815257f481a7d77fb2900f9028f7edf3fdd6052"},
    ".claude/skills/teach/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/teach/MISSION-FORMAT.md": {"sha256": "8cacbb3c0644d3ae0ea4965564797099401a6930a23f7cf462918576587f2418"},
    ".claude/skills/teach/RESOURCES-FORMAT.md": {"sha256": "e9cacf34026e11a8d1c8f9de88abe5bcbf654f4ebdb25cae8c0de0d5f48f44ec"},
    ".claude/skills/teach/SKILL.md": {"sha256": "550482c2d674b085c9043b87bfdc14a8f2ec453c736119e7fcbb1e9332bffeba"},
    ".claude/skills/teach/agents/openai.yaml": {"sha256": "5856f3ae8aec742f1499c640aecdd5f1d6af5fa210a7c6ec794de8263a6f733f"},
    ".claude/skills/technical-writing/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/technical-writing/SKILL.md": {"sha256": "0a620885599cdde5a0a31fa39878144c10f61c894b56bf4a9ff779496e718b14"},
    ".claude/skills/to-questionnaire/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/to-questionnaire/SKILL.md": {"sha256": "b5eb929842ee0e93d867c5e906d183d350f2f2d149eaeaa86967d94d8eda1d3b"},
    ".claude/skills/to-questionnaire/agents/openai.yaml": {"sha256": "9e8a06c38c8842eea8d4922cb9d1ead8e3ace647bab259b943c994a1b4742bc2"},
    ".claude/skills/to-spec/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/to-spec/SKILL.md": {"sha256": "43ad9cf318e5e7d3d1fa360253a37021796dc87a0c2e595ad262661a10f85088"},
    ".claude/skills/to-spec/agents/openai.yaml": {"sha256": "1c5b4d1e3d8e52287ef19cc2742fdbbfae1914ac75d33af3e4c8174f08cc55bb"},
    ".claude/skills/to-tickets/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/to-tickets/SKILL.md": {"sha256": "56ec23c5b2782785d4e65bff9e315b6d3aeb4ef977c174a219e99489fada1995"},
    ".claude/skills/to-tickets/agents/openai.yaml": {"sha256": "21bc6215fffcd7614e9f772bb1760e87cc5fc7dcc707e7d282bc9414267a6090"},
    ".claude/skills/triage/AGENT-BRIEF.md": {"sha256": "7f5f87fed3033df1b06e083c480f3e847b1fbb0647746b8a4c6a50f9f26ef44f"},
    ".claude/skills/triage/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/triage/OUT-OF-SCOPE.md": {"sha256": "1fbf9b432130c6380aa65813b55553cfda150309b27c595e183f8e335b8a190d"},
    ".claude/skills/triage/SKILL.md": {"sha256": "917b0baf74be583e74f110857ed45df2766617f75c00baf61fd136d7af515edf"},
    ".claude/skills/triage/agents/openai.yaml": {"sha256": "2e683717720cf456d165d0bb1a68bb600d0b6a8ccb61841c172e50d26f95351c"},
    ".claude/skills/typescript-best-practices/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/typescript-best-practices/SKILL.md": {"sha256": "ec1dac086d3708e5940d45d250c30a37dd953b4e3cb2ca0692f5851d7a039e27"},
    ".claude/skills/typescript-best-practices/references/patterns.md": {"sha256": "12e70c9419a8b3f5d6a1ab80e272c1f00a43ac0b3bbf72d68199033570e5de77"},
    ".claude/skills/unslop/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/unslop/SKILL.md": {"sha256": "2b823fd069e031c1420180be8e0d4f5e2fd25bf2c428049e5c835c59a489b5e0"},
    ".claude/skills/wait-what/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/wait-what/SKILL.md": {"sha256": "d961bb37defd975c539427edb8f450cdbccdcdd552e213c1ece46676a7970905"},
    ".claude/skills/wait-what/agents/openai.yaml": {"sha256": "b41faadf741d51e4ea184148b2d1854d93f947aaf754c7844f70a00f04194999"},
    ".claude/skills/wayfinder/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/wayfinder/SKILL.md": {"sha256": "0c9fa96791aebf3b7d654cf35c6aadde97d81f57c17b07d13b27c14d9c46561f"},
    ".claude/skills/wayfinder/agents/openai.yaml": {"sha256": "88bc81a11a6d52ac67aeaa76b8b619e387020d47c5133a4dd4927fd15c4ad073"},
    ".claude/skills/why/LICENSE": {"sha256": "bc957ca6bee02792566a1a028d105e02e247c6e77cf057061674273da77b200e"},
    ".claude/skills/why/SKILL.md": {"sha256": "6b65b3180f1f1bd3b696d7933daf900747410c82931d220a3f57a98addb1c0fd"},
    ".claude/skills/wizard/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/wizard/SKILL.md": {"sha256": "bdf31d48211ea559878f95a4f344aeabf8d85897488ba564382bab0b000daac1"},
    ".claude/skills/wizard/agents/openai.yaml": {"sha256": "98f44d682d58e262f160dc59a8befc365e0aa65820dd0261864af26aa8e59d83"},
    ".claude/skills/wizard/template.sh": {"sha256": "6566f147299bc6f1d941e64591ed04385416d543e11f96f564c7228f5018d0ed"},
    ".claude/skills/writing-beats/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/writing-beats/SKILL.md": {"sha256": "a96abafa2372eede8267d770138b322d6125da8adaa7ccf0a5e08e4ee13ee71e"},
    ".claude/skills/writing-beats/agents/openai.yaml": {"sha256": "ddaef01da61d8e3c5f482c4403033c20cf5823f08a1dbf1d4c871670831d01e2"},
    ".claude/skills/writing-for-agents/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/writing-for-agents/SKILL-MECHANICS.md": {"sha256": "c768e6307c7c10728c401c213f2c4ba71c542127eeb7ad2956aabd15a0fa0059"},
    ".claude/skills/writing-for-agents/SKILL.md": {"sha256": "551adca942227b44192edba88acd4e8db911f0121ce58ad16944ccf6a896a74a"},
    ".claude/skills/writing-for-agents/agents/openai.yaml": {"sha256": "eacb24b2a618cfb81dacb0416f4fdd75ddf3a8060f8ddb99aae1b1e301907e4b"},
    ".claude/skills/writing-fragments/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/writing-fragments/SKILL.md": {"sha256": "298b0edd23df229183630de592ed8aa4289233560f2040691f6eb77caeaad4ea"},
    ".claude/skills/writing-fragments/agents/openai.yaml": {"sha256": "81167f25ee8ea1bb4b4958f12b6702ea972ad31b05e03ec91e39fa4bae0c2641"},
    ".claude/skills/writing-shape/LICENSE": {"sha256": "0e7ac423bf2c6e223b7c5b156f8cf72da49d748e56a1641402c31f22ad07dbb5"},
    ".claude/skills/writing-shape/SKILL.md": {"sha256": "f5e6c57bdd85178ace4a260c92f46da6b64ddee18215b461d875739c68976f72"},
    ".claude/skills/writing-shape/agents/openai.yaml": {"sha256": "56de45430e23104ff178415f5ecf7821d51a9cfabd8814b1607ebf39da2ef5cd"},
    ".claude/agents/comment-sicko.md": {"sha256": "0fb37221ab2a9159714d38f1528898e82b9758b5750f244bbe2e575bb593a1de"},
    ".claude/agents/poteto-agent.md": {"sha256": "369065b46c217a5898cb1a400652c3399449252f4d5dbf8937eb8d4922d3cf6b"},
}
# The github profile's workflows of this version: consumer path -> sha256 of github/<name>. Not managed: check
# does not need them. upgrade swaps a copy that still has these bytes for the tag's. test_baseline.py keeps them equal to github/.
WORKFLOWS = {
    ".github/workflows/ci.yml": "c38fcd970d47fa11437a188dabaf49298f56adcd21aeb57e1b2b5f34a98fa381",
    ".github/workflows/claude-review.yml": "6b8bff12dae8e860f97b7cbd6c986dddf67b7b4d7252cf7eb9166079d4bdf23d",
    ".github/workflows/enqueue.yml": "57ee176b7a481d985763e1ada9f423650a4ee0d15227eacf6f43aaf087ce8818",
    ".github/workflows/merge-queue-dequeued.yml": "a82c84646edf1a13eefaa48778d91090a96e3eae4a8a4866d72c85e6fd9b0ce6",
}
SKILLS = ".claude/skills/"  # skill copies: managed files whose source is skills/ (skills-bump)
# Codex, Antigravity and Gemini CLI read skills from .agents/skills/, not .claude/skills/. One link keeps one copy.
AGENTS_SKILLS = ".agents/skills"
AGENTS_LINK = "../.claude/skills"
# Agent copies a skill spawns (the lock's "agents"): managed core files that skills-bump moves with their source's pin.
AGENT_COPIES = ".claude/agents/"
COMMANDS = ("setup", "check", "test", "build")
DEFAULT_COMMANDS = {
    "setup": "N/A: 아직 정하지 않았다",
    "check": ["python3", "-I", ".baseline/baseline.py", "check"],
    "test": "N/A: 아직 정하지 않았다",
    "build": "N/A: 아직 정하지 않았다",
}
# Shell syntax only through `sh -c`, so every command runs the same on macOS, Linux and WSL2.
OTHER_SHELLS = {"bash", "zsh", "fish", "ksh", "dash", "csh", "tcsh"}
# What an easy-PR reviewer reads before the diff. prompts/review.md lives in repo-baseline only.
REVIEW_READ = ("AGENTS.md", "REVIEW.md", "prompts/review.md")
# Each file must stay under the limit an official doc gives for that kind of file (checked
# 2026-11-25, issue #175). No doc gives a limit for the reviewer's total, so it is printed only,
# and none gives a byte limit for AGENTS.md alone (Codex's 32 KiB counts all AGENTS.md together).
BUDGET = {
    # https://code.claude.com/docs/en/memory "target under 200 lines per CLAUDE.md file"
    "AGENTS.md": (200, "줄"),
    # https://code.claude.com/docs/en/code-review-customize "keep REVIEW.md and the files it
    # includes under 150,000 bytes combined". An include is an `@<file>` line naming a root file
    # or `.claude/skills/<folder>/SKILL.md` ("counts toward the limits of eight files and 150,000 bytes").
    "REVIEW.md": (150000, "바이트"),
    # https://code.claude.com/docs/en/skills "Keep SKILL.md under 500 lines"
    "prompts/review.md": (500, "줄"),
}
MAX_READ = 1 << 20

# review-preflight
BASELINE_REPO, TAG = "minjunkim-labs/repo-baseline", "v{}"
BOT = "dependabot[bot]"
INSTRUCTIONS = {"AGENTS.MD", "CLAUDE.MD", "REVIEW.MD"}
DOC_SUFFIXES = (".md", ".rst", ".adoc")  # not .mdx (a build runs it as JSX), not .txt (build and dependency lists)
AGENT_DIRS = {".claude", ".agents", ".codex", ".cursor"}
# shortcut: common manifest and lockfile names only; add a name when a repo's Dependabot touches another.
MANIFESTS = {
    "package.json", "package-lock.json", "npm-shrinkwrap.json", "yarn.lock", "pnpm-lock.yaml", "bun.lock",
    "pyproject.toml", "poetry.lock", "uv.lock", "Pipfile", "Pipfile.lock", "setup.py", "setup.cfg",
    "Gemfile", "Gemfile.lock", "go.mod", "go.sum", "Cargo.toml", "Cargo.lock", "composer.json", "composer.lock",
    "pom.xml", "build.gradle", "build.gradle.kts", "gradle.lockfile", "libs.versions.toml",
    "gradle-wrapper.properties", "Package.swift", "Package.resolved", "Podfile", "Podfile.lock",
    "pubspec.yaml", "pubspec.lock", "mix.exs", "mix.lock", "packages.lock.json", "Directory.Packages.props",
}
# enqueue
GRADES = ("문서", "쉬움", "일반", "어려움")
# POLICY §3: ordinary code. Reviewed exactly like a hard PR; the agent may queue it when ordinary_problems() finds nothing.
FULL_REVIEW = ("일반", "어려움")
ORDINARY_STANDING = "- 상시 지시(일반 등급):"  # a repo opts in with this line in its base AGENTS.md
ORDINARY_LINES, ORDINARY_FILES = 300, 15  # added + removed lines, and files, outside docs and binary assets
# POLICY §3: the reviewer's model tier and effort per grade. Never model names (ADR 0002).
REVIEW_TIERS = {"문서": None, "쉬움": {"model": "보통", "effort": "보통"}, "일반": {"model": "무거움", "effort": "보통"},
                "어려움": {"model": "무거움", "effort": "보통"}}
STANDING = "- 상시 지시:"
STANDING_COMMAND = "`python3 -I .baseline/baseline.py enqueue <PR> <리뷰한 head>`"
SHA_RE = re.compile(r"[0-9a-f]{40}")
SKILL_NAME = re.compile(r"[a-z0-9][a-z0-9-]*")  # a lock skill name; skip and new-skill reports use it too
# A cloud session cannot call GraphQL, so it asks the enqueue workflow with a PR comment and reads the reply.
ENQUEUE_WORKFLOW = ".github/workflows/enqueue.yml"
# The request is one line. A cloud session's tooling may append a signature (a rule and one italic link line such as
# `_Generated by [name](https://…)_`), the only text allowed after it: anything else could be a review finding hiding in a
# request. The link label is at most 40 characters and no `<` `>` fit in the signature, so no HTML comment can hide there.
ENQUEUE_COMMENT = re.compile(r"/enqueue ([0-9a-f]{40})(?:(?:\r?\n)+---[ \t]*\r?\n_Generated by \[[^\]\r\n<>]{1,40}\]\(https://[^\s)<>]{1,100}\)_)?")
ENQUEUE_MARK = "<!-- baseline-enqueue:{id} result={result} -->"
ENQUEUE_REPLY = re.compile(r"<!-- baseline-enqueue:(\d+) result=(queued|refused|error) -->\n?(.*)", re.DOTALL)
ENQUEUE_RESULTS = {"queued": 0, "refused": 1, "error": 2}
ACTIONS_BOT = "github-actions[bot]"
CLOUD_WAIT, CLOUD_POLL = 100, 10  # seconds to wait for the workflow's reply, and between looks (under an agent shell's 120 s limit)
PASSED = {"success", "neutral", "skipped"}
PR_QUERY = ("query($owner:String!,$name:String!,$number:Int!){repository(owner:$owner,name:$name){pullRequest("
            "number:$number){id body createdAt userContentEdits(last:100){nodes{editedAt editor{__typename}}} "
            "reviewThreads(first:100){totalCount nodes{id isResolved comments(first:100){nodes{databaseId}}}}}}}")
REVIEW_FIX_FIELD = "리뷰어 수정 커밋:"
REPORT_FIELDS = ("리뷰어", "리뷰한 head:", "리뷰한 모델:", "검토 범위:", "등급:", "고친 것:", REVIEW_FIX_FIELD,
                 "남은 지적:", "외부 리뷰 판정:", "재리뷰 예외:")
# The Review section shows 「등급」 and 「남은 지적」; review-report folds the other fields into this block. section()
# drops the two wrapper lines, so every parser reads a folded section and an older unfolded one alike.
REVIEW_FOLD = ("<details><summary>리뷰 기록</summary>", "</details>")
# POLICY §5: a commit after the reviewed head of a hard PR that is not re-reviewed (docs only, or a reported finding fixed
# as written) is recorded as one `재리뷰 예외: <sha> <까닭>` line in the Review section, by `review-report --exception`.
EXCEPTION_RE = re.compile(r"재리뷰 예외: `?([0-9a-f]{7,40})`? +(\S.*)")
SCOPE_RE = re.compile(r"(\d+)/(\d+)(?: \(건너뜀: (.+)\))?")
# Binary or generated files: an easy PR may be made of them (POLICY §3), and 「검토 범위」 may skip a whole extension at once
# (`*.png 25개`, `*.png.import 25개`). An allow list, so an extension that can hold logic is read file by file. svg is XML a
# viewer can run: not here.
ASSET_SUFFIXES = frozenset(
    "png jpg jpeg gif webp bmp ico icns tga ttf otf woff woff2 mp3 ogg wav flac mp4 webm mov pdf".split())
SKIP_GROUP_RE = re.compile(r"\*\.([A-Za-z0-9]+(?:\.import)?) (\d+)개")
# `path:line` or `path:start-end` in a finding. A path that is not a changed file is left alone: a finding may cite a caller.
CITE_RE = re.compile(r"(?<![\w/.-])([\w.-]+(?:/[\w.-]+)*):(\d+)(?:-(\d+))?(?!\d)")
RESOLVE = "mutation($id:ID!){resolveReviewThread(input:{threadId:$id}){thread{isResolved}}}"
ENQUEUE = ("mutation($id:ID!,$sha:GitObjectID!){enqueuePullRequest(input:{pullRequestId:$id,expectedHeadOid:$sha})"
           "{mergeQueueEntry{position}}}")
HASH_RE = re.compile(r"\b[0-9a-f]{32,}\b|sha(?:1|256|384|512)-[A-Za-z0-9+/]+=*")
VERSION_RE = re.compile(r"\d+(?:\.\d+)+")


def linked(root, rel):
    """Is any part of root/rel a symlink?"""
    path = root
    for part in Path(rel).parts:
        path = path / part
        if path.is_symlink():
            return True
    return False


def read_file(root, rel):
    """check and budget read a PR tree in CI: regular files only, at most MAX_READ bytes.
    No symlink anywhere on the way: git ignores a symlinked .gitattributes, a linked .github moves the
    PR template, and a link to /dev/zero never ends."""
    path = root / rel
    if linked(root, rel) or not path.is_file():
        raise OSError("없거나 일반 파일이 아니다(symlink는 안 된다)")
    with path.open("rb") as f:
        data = f.read(MAX_READ + 1)
    if len(data) > MAX_READ:
        raise OSError(f"{MAX_READ}바이트를 넘는다")
    return data


def dump_json(obj):
    """Same bytes on every OS: sorted keys, LF, one final newline."""
    return (json.dumps(obj, indent=2, sort_keys=True, ensure_ascii=False) + "\n").encode("utf-8")


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def block(data):
    """The bytes between the managed-block markers, or None unless there is exactly one block."""
    lines = data.splitlines(keepends=True)
    if lines.count(START) != 1 or lines.count(END) != 1:
        return None
    start, end = lines.index(START), lines.index(END)
    return b"".join(lines[start + 1:end]) if start < end else None


KINDS = ("sha256", "block_sha256", "prefix_sha256", "seed_sha256")


def digest(data, kind):
    """The hash a source file is recorded with. Only a managed block hashes part of the file."""
    if kind != "block_sha256":
        return sha256(data)
    inner = block(data)
    return None if inner is None else sha256(inner)


def after_prefix(data, want):
    """The bytes after the leading lines whose sha256 is want, or None when data does not start with them."""
    h, at = hashlib.sha256(), 0
    for line in (data or b"").splitlines(keepends=True):
        h.update(line)
        at += len(line)
        if h.hexdigest() == want:
            return data[at:]
    return None


def kind_of(rel, managed=None):
    """The MANAGED kind of a path, or None when it is not managed."""
    spec = (MANAGED if managed is None else managed).get(rel)
    return next(iter(spec)) if isinstance(spec, dict) and len(spec) == 1 else None


def source(rel):
    """Where repo-baseline keeps a managed file: skill copies in skills/, the rest in core/."""
    here = Path(__file__).resolve().parent
    return here / "skills" / rel[len(SKILLS):] if rel.startswith(SKILLS) else here / "core" / rel


def source_root():
    """repo-baseline clone root when core/ is next to this script (or its .baseline/ copy)."""
    here = Path(__file__).resolve().parent
    root = here.parent if here.name == ".baseline" else here
    return root if (root / "core").is_dir() else None


def repo_rel(rel):
    """Path of a managed file inside minjunkim-labs/repo-baseline."""
    return "skills/" + rel[len(SKILLS):] if rel.startswith(SKILLS) else "core/" + rel


def managed_rel_ok(rel):
    """Refuse path escape in managed keys (.github / .gitattributes stay allowed)."""
    return (isinstance(rel, str) and rel.isprintable() and "\\" not in rel and not rel.startswith("/")
            and not any(part in ("", ".", "..") for part in rel.split("/")))


def repo_root():
    # No resolve(): a symlinked .baseline/baseline.py must not move the root (check then refuses it).
    here = Path(os.path.abspath(__file__)).parent
    return here.parent if here.name == ".baseline" else Path.cwd()


def command_problem(name, value):
    # Control characters can make a printed command look like another one (hooks, CI and the cloud run it).
    parts = [value] if isinstance(value, str) else value if isinstance(value, list) else []
    if not all(not isinstance(a, str) or a.isprintable() for a in parts):
        return f"{name}: 출력할 수 없는 문자가 있다"
    if isinstance(value, str):
        return None if value.startswith("N/A: ") and len(value) > 5 else f"{name}: 문자열이면 'N/A: <이유>'여야 한다"
    if not isinstance(value, list) or not value or not all(isinstance(a, str) and a for a in value):
        return f"{name}: 빈 문자열이 없는 argv 배열이어야 한다"
    if Path(value[0]).name in OTHER_SHELLS:
        return f"{name}: 셸은 [\"sh\", \"-c\", ...]로만 쓴다"
    return None


def command_line(name, value):
    return f"- {name}: `{value if isinstance(value, str) else shlex.join(value)}`"


def load_commands(root):
    """(commands, problems). Problems are messages; commands is None when the file is unusable."""
    try:
        commands = json.loads(read_file(root, ".baseline/commands.json"))
    except (OSError, ValueError) as error:
        return None, [f"commands.json을 읽지 못했다: {error}"]
    if not isinstance(commands, dict):
        return None, ["commands.json은 객체여야 한다"]
    problems = []
    for name in COMMANDS:
        problem = f"commands.json에 {name}이 없다" if name not in commands else command_problem(name, commands[name])
        if problem:
            problems.append(problem)
    return commands, problems


def core_files(commands, repo=None):
    """Every file init writes, keyed by repo path; repo is the origin repository the hook is pinned to.
    core/ must sit next to this script."""
    core = Path(__file__).resolve().parent / "core"
    files = {p.relative_to(core).as_posix(): p.read_bytes() for p in sorted(core.rglob("*")) if p.is_file()}
    files.update({rel: source(rel).read_bytes() for rel in MANAGED if rel.startswith(SKILLS)})
    files[".baseline/baseline.py"] = Path(__file__).read_bytes()
    # core/ holds a placeholder pin, so a change to this script never has to touch core/.claude/settings.json.
    files[".claude/settings.json"] = pin_settings(files[".claude/settings.json"], sha256(files[".baseline/baseline.py"]),
                                                repo)
    files[".baseline/commands.json"] = dump_json(commands)
    files[".baseline/baseline.json"] = dump_json({"version": VERSION, "profiles": [], "managed": MANAGED})
    return files


def symlinks(target, rels):
    """Symlinks on the way to any of rels. Writing through one (even a broken one) lands outside the repo."""
    links = set()
    for rel in rels:
        path = target
        for part in (".", *Path(rel).parts):
            path = path / part
            if path.is_symlink():
                links.add(path.as_posix())
    return sorted(links)


def agents_link(root):
    """None when .agents/skills is the link to the skill copies, "missing" when nothing is there, else what is wrong."""
    path = root / AGENTS_SKILLS
    if linked(root, ".agents"):
        return ".agents가 symlink다. 폴더여야 한다"
    if path.is_symlink():
        got = os.readlink(path)
        return None if got == AGENTS_LINK else f"{AGENTS_SKILLS}가 {got}를 가리킨다. {AGENTS_LINK}여야 한다"
    if path.exists():
        return f"{AGENTS_SKILLS}가 symlink가 아니다. 안의 스킬을 {SKILLS}로 옮기고 지운 뒤 다시 한다"
    return "missing"


def make_agents_link(root):
    (root / AGENTS_SKILLS).parent.mkdir(parents=True, exist_ok=True)
    (root / AGENTS_SKILLS).symlink_to(AGENTS_LINK)


def need_core(command, target):
    if not target.is_dir():
        sys.exit(f"{command}: 폴더가 아니다: {target}")
    if not (Path(__file__).resolve().parent / "core").is_dir():
        sys.exit(f"{command}: core/가 없다. repo-baseline 클론의 baseline.py로 돌린다")


def cmd_init(args):
    target = Path(args.path)
    need_core("init", target)
    files = core_files(DEFAULT_COMMANDS, remote_repo(cwd=target)[0])
    links = symlinks(target, (*files, ".gitignore", ".agents"))
    if links:
        sys.exit("init: symlink는 따라가지 않는다: " + ", ".join(links))
    if agents_link(target) != "missing":
        sys.exit(f"init: 이미 있다(기존 저장소는 migrate로 옮긴다): {AGENTS_SKILLS}")
    kept = {rel for rel in files if kind_of(rel) == "seed_sha256" and (target / rel).exists()}
    existing = sorted(rel for rel in files if (target / rel).exists() and rel not in kept)
    if existing:
        sys.exit("init: 이미 있다(기존 저장소는 migrate로 옮긴다): " + ", ".join(existing))
    # Read it before any write.
    try:
        ignore = with_env_ignore(target)
    except (OSError, ValueError) as error:
        sys.exit(f"init: .gitignore를 읽지 못했다(아무것도 쓰지 않았다): {error}")
    for rel, data in files.items():
        if rel in kept:
            print(f"init: {rel}: 시작 파일이 이미 있어 둔다")
            continue
        (target / rel).parent.mkdir(parents=True, exist_ok=True)
        (target / rel).write_bytes(data)
        print(f"init: {rel}")
    make_agents_link(target)
    print(f"init: {AGENTS_SKILLS} -> {AGENTS_LINK}")
    if ignore is not None:
        (target / ".gitignore").write_bytes(ignore)
        print("init: .gitignore (비밀값 줄 추가)")
    return 0


def with_env_ignore(target):
    """target's .gitignore with the secret lines it lacks added, or None when it has them all.
    It is the project's file, so nothing else changes. OSError or ValueError when it cannot be read as UTF-8."""
    ignore = target / ".gitignore"
    old = ignore.read_bytes().decode("utf-8") if ignore.exists() else ""  # bytes: read_text turns CRLF into LF
    added = [line for line in ENV_IGNORE if line not in old.splitlines() and line != "!.env.example"]
    # The last matching rule wins, so the exception goes after .env.*, also when only the exception is missing.
    added += ["!.env.example"] if added or "!.env.example" not in old.splitlines() else []
    if not added:
        return None
    nl = "\r\n" if "\r\n" in old else "\n"  # keep the file's own line endings
    lead = ("" if old.endswith("\n") else nl) + nl if old else ""
    text = lead + "# 비밀값은 커밋하지 않는다(repo-baseline POLICY §7)" + nl + "".join(line + nl for line in added)
    return (old + text).encode("utf-8")


def ignore_problems(root):
    """Secret file names the repository's own .gitignore does not ignore (POLICY §7).

    Checked in an empty repo holding only that file, so this machine's global ignore and
    .git/info/exclude cannot make it pass here and fail in CI."""
    path = root / ".gitignore"
    try:
        data = read_file(root, ".gitignore") if path.exists() or path.is_symlink() else b""
    except OSError as error:
        return [f".gitignore: {error}"]
    with tempfile.TemporaryDirectory() as tmp:
        (Path(tmp) / ".gitignore").write_bytes(data)
        # No GIT_* from the caller: a git hook sets GIT_DIR, and git would then use that repo and its info/exclude.
        env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        result = subprocess.run(["git", "init", "-q", "--template=", tmp], capture_output=True, env=env)  # no info/exclude
        if not result.returncode:
            result = subprocess.run(["git", "-c", f"core.excludesFile={os.devnull}", "check-ignore", "--no-index",
                                     "--stdin"], cwd=tmp, capture_output=True, env=env,
                                    input="\n".join(ENV_SAMPLES + (".env.example",)).encode())
    if result.returncode not in (0, 1):
        return [f".gitignore를 확인하지 못했다: {result.stderr.decode('utf-8', 'replace').strip()}"]
    ignored = result.stdout.decode("utf-8", "replace").splitlines()
    problems = []
    missing = [name for name in ENV_SAMPLES if name not in ignored]
    if missing:
        problems.append(f".gitignore: 비밀값 파일을 ignore하지 않는다({', '.join(missing)}). "
                        f"이 줄을 더한다: {' '.join(ENV_IGNORE)}")
    if ".env.example" in ignored:
        problems.append(".gitignore: `.env.example`까지 ignore한다. `!.env.example`을 `.env.*` 뒤에 둔다")
    return problems


# migrate
OLD_MANIFEST = ".github/repo-baseline.json"  # v1 hash-copy
OTHER_INSTRUCTIONS = ("GEMINI.md", ".cursorrules", ".cursor/rules", ".windsurfrules", ".github/copilot-instructions.md")
SHELL_SYNTAX = re.compile(r"[|&;<>()$*?~{}\[\]\\'\"#]")
COMMAND_CELL = re.compile(r"- (setup|check|test|build): (.*)")
MOVED_CLAUDE = "## CLAUDE.md에서 옮긴 것\n\n".encode("utf-8")


def draft_command(cell):
    """(commands.json value, prose left out) for an old command cell such as "`make test`  (CI도)".
    The value is None when the cell has no backticks and no N/A: it may be a command or prose."""
    cell = cell.strip()
    code = re.fullmatch(r"`([^`]*)`(.*)", cell)
    cmd, prose = (code.group(1).strip(), code.group(2).strip()) if code else (cell, "")
    if cmd.startswith("N/A") or not cmd:
        return "N/A: " + (cmd[3:].lstrip(":").strip() or "이유를 쓴다"), prose
    if code is None:
        return None, cell
    argv = cmd.split()
    if SHELL_SYNTAX.search(cmd) or "=" in argv[0] or Path(argv[0]).name in OTHER_SHELLS:
        return ["sh", "-c", cmd], prose
    return argv, prose


def insert_before_block(data, extra):
    lines = data.splitlines(keepends=True)
    at = lines.index(START) if START in lines else len(lines)
    head = b"".join(lines[:at]).rstrip(b"\n")
    return (head + b"\n\n" if head else b"") + extra.rstrip(b"\n") + b"\n\n" + b"".join(lines[at:])


def with_block(data, core_data):
    """data with this version's managed block (replaced, or appended when there is none), or None."""
    lines = data.splitlines(keepends=True)
    if START not in lines and END not in lines:
        head = data.rstrip(b"\n")
        return (head + b"\n\n" if head else b"") + START + block(core_data) + END
    return None if block(data) is None else replace_block(data, block(core_data))


def overlapping_headings(data, core_data):
    """Headings of the core block that the project already has outside its block (v1 copied them by hand)."""
    lines = data.splitlines(keepends=True)
    if block(data) is not None:
        lines = lines[:lines.index(START)] + lines[lines.index(END) + 1:]
    ours = {line for line in block(core_data).splitlines(keepends=True) if line.startswith(b"#")}
    return sorted(line.decode("utf-8", "replace").strip() for line in set(lines) & ours)


def migrate_agents(data, core_data, extra, blocks, notes):
    """(new AGENTS.md or None, drafted commands or None). Each None comes with a reason in blocks.
    extra is the text moved from CLAUDE.md; migrate_plan has made sure it holds no command cell."""
    try:
        lines = (insert_before_block(data, extra) if extra else data).decode("utf-8").splitlines(keepends=True)
    except UnicodeDecodeError:
        blocks.append("AGENTS.md: UTF-8이 아니다")
        return None, None
    drafts, last = {}, None
    marks = START.decode(), END.decode()
    inside = range(lines.index(marks[0]), lines.index(marks[1])) if all(m in lines for m in marks) else range(0)
    for i, line in enumerate(lines):
        match = COMMAND_CELL.fullmatch(line.rstrip("\n"))
        if not match:
            continue
        name, cell = match.groups()
        if not cell.strip().isprintable():
            blocks.append(f"AGENTS.md 명령 칸 {name}에 출력할 수 없는 문자가 있다. 지운 뒤 다시 migrate한다")
            return None, None
        if name in drafts:
            blocks.append(f"AGENTS.md: 명령 칸 {name}이 여러 줄이다. 한 줄만 남긴다")
            return None, None
        drafts[name], prose = draft_command(cell)
        if drafts[name] is None:
            blocks.append(f"AGENTS.md 명령 칸 {name}: 명령을 backtick으로 감싸거나 `N/A: <이유>`로 쓴다: {cell!r}")
            return None, None
        # The prose stays, one line below, where check does not read it.
        lines[i] = command_line(name, drafts[name]) + "\n" + (f"  - {prose}\n" if prose else "")
        last = last if i in inside else i  # a cell inside the old block goes with it; the check below says so
        if "`" in prose:
            notes.append(f"AGENTS.md 명령 칸 {name}의 산문에 명령이 더 있다: {prose!r}. 초안에 넣을지 정한다")
        elif prose:
            notes.append(f"AGENTS.md 명령 칸 {name}에 산문이 섞였다: {prose!r}. 명령에서 빼 아래 줄로 옮긴다")
        if drafts[name][:2] == ["sh", "-c"]:
            notes.append(f"AGENTS.md 명령 칸 {name}에 셸 문법이 있어 sh -c로 감쌌다")
    missing = [name for name in COMMANDS if name not in drafts]
    drafts.update({name: DEFAULT_COMMANDS[name] for name in missing})
    added = "".join(command_line(name, drafts[name]) + "\n" for name in missing)
    if missing:
        notes.append("AGENTS.md에 명령 칸이 없다: " + ", ".join(missing) + ". 기본값을 쓴다")
    if last is not None:
        lines[last] += added
    new = "".join(lines).encode("utf-8")
    if last is None and missing:
        new = insert_before_block(new, ("## 명령\n\n`python3 -I .baseline/baseline.py run test`처럼 부른다. "
                                        "이 칸은 `.baseline/commands.json`과 같아야 한다.\n\n" + added).encode("utf-8"))
    new = with_block(new, core_data)
    if new is None:
        blocks.append("AGENTS.md: 관리 블록 표시가 하나씩 있어야 한다")
        return None, drafts
    # The line is core's default (POLICY: the owner deletes it to opt out); enqueue reads it from base.
    standing = [line for line in new.decode("utf-8").splitlines() if line.startswith(STANDING)]
    if not standing:
        core = core_data.decode("utf-8")
        new = insert_before_block(new, core[core.index("## 병합\n"):core.index(START.decode())].encode("utf-8"))
        notes.append("AGENTS.md: 상시 지시 줄이 없어 코어의 「병합」 절을 블록 앞에 더한다. 끄려면 그 줄을 지운다")
    elif not any(STANDING_COMMAND in line for line in standing):
        notes.append(f"AGENTS.md: 상시 지시 줄에 {STANDING_COMMAND}이 없어 enqueue가 모든 PR을 거절한다. "
                     "켜려면 그 명령을 줄에 넣는다")
    # check's own rule, so --apply never writes what check then refuses.
    got = new.decode("utf-8").splitlines()
    for name in COMMANDS:
        if [line for line in got if line.startswith(f"- {name}: ")] != [command_line(name, drafts[name])]:
            blocks.append(f"AGENTS.md: 명령 칸 {name}이 관리 블록 안에 있다. 블록 밖으로 옮긴 뒤 다시 migrate한다")
            return None, drafts
    return new, drafts


def recorded_hashes(target):
    """{path: sha256} that the v1 hash-copy manifest recorded. A file still at its hash is a pristine v1 copy."""
    try:
        files = json.loads(read_file(target, OLD_MANIFEST)).get("files", {})
        return {rel: entry["sha256"] for rel, entry in files.items() if isinstance(entry.get("sha256"), str)}
    except (OSError, ValueError, AttributeError, TypeError):
        return {}


def migrate_plan(target):
    """(blocks, notes, writes, drafts). Any block stops --apply; writes maps repo path -> new bytes."""
    blocks, notes, writes = [], [], {}
    if (target / ".baseline").exists() or (target / ".baseline").is_symlink():
        return [".baseline/: 이미 v2다. upgrade로 판을 올린다"], notes, writes, None
    files = core_files(DEFAULT_COMMANDS, remote_repo(cwd=target)[0])
    links = symlinks(target, (*files, ".gitignore"))
    if links:
        hint = ". CLAUDE.md는 지우면 migrate가 `@AGENTS.md` 파일로 만든다" if any(
            Path(link).name == "CLAUDE.md" for link in links) else ""
        return ["symlink는 따라가지 않는다: " + ", ".join(links) + hint], notes, writes, None
    in_the_way = sorted({parent.as_posix() for rel in files for parent in Path(rel).parents
                         if parent != Path(".") and (target / parent).exists() and not (target / parent).is_dir()})
    if in_the_way:
        return [f"{rel}: 폴더여야 하는데 파일이다" for rel in in_the_way], notes, writes, None

    read = {}

    def have(rel):
        try:
            read[rel] = read_file(target, rel)
            return read[rel]
        except OSError as error:
            blocks.append(f"{rel}: {error}")
            return None

    clashing = set()
    for name in sorted({rel[len(SKILLS):].split("/")[0] for rel in MANAGED if rel.startswith(SKILLS)}):
        if not (target / SKILLS / name).exists():
            continue
        found = {p.relative_to(target).as_posix() for p in (target / SKILLS / name).rglob("*")
                 if p.is_symlink() or not p.is_dir()}
        want = {rel for rel in MANAGED if rel.startswith(f"{SKILLS}{name}/")}
        if found != want or any(have(rel) != files[rel] for rel in want):
            clashing.add(name)
            blocks.append(f"{SKILLS}{name}/: 같은 이름 스킬이 있다. 이름을 바꾸거나 지운 뒤 다시 migrate한다")

    extra, moved_cells = b"", []
    claude =have("CLAUDE.md") if (target / "CLAUDE.md").exists() else files["CLAUDE.md"]
    if not (target / "CLAUDE.md").exists():
        writes["CLAUDE.md"] = claude
    elif claude is not None and claude != files["CLAUDE.md"]:
        body = b"".join(line for line in claude.splitlines(keepends=True) if line.strip() != b"@AGENTS.md")
        try:
            body.decode("utf-8")
        except UnicodeDecodeError:
            blocks.append("CLAUDE.md: UTF-8이 아니다")
        if {START, END} & set(body.splitlines(keepends=True)):
            # Moved into AGENTS.md, the markers would make with_block replace that text with the core block.
            blocks.append("CLAUDE.md: 관리 블록 표시가 있다. 표시를 지우거나 내용을 옮긴 뒤 다시 migrate한다")
        extra = MOVED_CLAUDE + body.strip() + b"\n" if body.strip() else b""
        # Checked on the moved text itself (strip() can turn an indented line into a cell).
        # A moved cell would clash with or replace an AGENTS.md cell; a human picks the one to keep.
        moved_cells = [f"CLAUDE.md: 명령 칸 {match.group(1)}이 있다. AGENTS.md의 명령 칸으로 옮긴 뒤 다시 migrate한다"
                       for match in map(COMMAND_CELL.fullmatch, extra.decode("utf-8", "replace").splitlines()) if match]
        blocks += moved_cells
        notes.append("CLAUDE.md: 내용을 AGENTS.md로 옮기고 `@AGENTS.md` 한 줄로 바꾼다")
        writes["CLAUDE.md"] = files["CLAUDE.md"]

    agents = have("AGENTS.md") if (target / "AGENTS.md").exists() else files["AGENTS.md"]
    drafts = None
    if agents is not None and not moved_cells:  # else every moved cell would also report as an AGENTS.md clash
        new, drafts = migrate_agents(agents, files["AGENTS.md"], extra, blocks, notes)
        if new is not None and (new != agents or not (target / "AGENTS.md").exists()):
            writes["AGENTS.md"] = new
    files[".baseline/commands.json"] = dump_json(drafts or DEFAULT_COMMANDS)

    try:
        ignore = with_env_ignore(target)
    except (OSError, ValueError) as error:
        blocks.append(f".gitignore를 읽지 못했다: {error}")
    else:
        if ignore is not None:
            writes[".gitignore"] = ignore
            notes.append(".gitignore: 비밀값 줄이 빠져 있어 더한다")

    recorded = recorded_hashes(target)
    for rel, data in files.items():
        if rel in ("AGENTS.md", "CLAUDE.md") or rel.startswith(SKILLS):
            if rel.startswith(SKILLS) and not (target / rel).exists() and rel.split("/")[2] not in clashing:
                writes[rel] = data
            continue
        if not (target / rel).exists():
            writes[rel] = data
            continue
        old = have(rel)
        if old is None or old == data:
            continue
        if kind_of(rel) == "seed_sha256":
            notes.append(f"{rel}: 코어 판과 다르다. 시작 파일이라 저장소 판을 둔다")
        elif kind_of(rel) == "prefix_sha256":
            if after_prefix(old, MANAGED[rel]["prefix_sha256"]) is None:
                first = data.splitlines(keepends=True)[0]  # the line-ending rule: already there means no renormalize
                if old.startswith(first):
                    writes[rel] = data + old[len(first):]
                    notes.append(f"{rel}: 코어 줄 아래에 이 판의 코어 줄을 더한다")
                else:
                    writes[rel] = data + old
                    notes.append(f"{rel}: 맨 앞에 코어 줄을 넣는다. `git add --renormalize .`로 줄 끝을 다시 맞춰 커밋한다")
        elif kind_of(rel) == "block_sha256":
            new = with_block(old, data)
            if new is None:
                blocks.append(f"{rel}: 관리 블록 표시가 하나씩 있어야 한다")
            else:
                writes[rel] = new
        elif rel in MANAGED and recorded.get(rel) == sha256(old):
            writes[rel] = data
            notes.append(f"{rel}: 옛 hash-copy 사본 그대로라 이 판으로 바꾼다")
        elif rel in MANAGED:
            blocks.append(f"{rel}: 프로젝트 내용이 있다. 덮어쓰면 잃으니 손으로 옮기거나 지운 뒤 다시 migrate한다")
        else:
            notes.append(f"{rel}: 이미 있어 둔다. core/{rel}과 손으로 합친다"
                         + ("(훅의 --sha256은 .baseline/baseline.py의 해시, --repo는 origin의 owner/name이어야 한다)" if rel == ".claude/settings.json" else ""))
    blocks += [f"{rel}: 쓸 내용이 {MAX_READ}바이트를 넘는다. check가 읽지 못하니 줄인 뒤 다시 migrate한다"
               for rel, data in writes.items() if len(data) > MAX_READ]
    for rel in ("AGENTS.md", "REVIEW.md"):
        if rel in writes and rel in read:
            notes += [f"{rel}: 관리 블록과 겹치는 절 {heading!r}이 블록 밖에 있다. 확인 뒤 지운다"
                      for heading in overlapping_headings(read[rel], files[rel])]

    workflows = sorted(p.relative_to(target).as_posix() for p in (target / ".github/workflows").glob("*.y*ml"))
    notes.append("CI: " + (", ".join(workflows) + "에서 `python3 -I .baseline/baseline.py check`를 돌리게 고친다"
                           if workflows else "workflow가 없다. check를 돌리는 workflow를 더한다")
                 + "(migrate는 workflow를 바꾸지 않는다)")
    if (target / OLD_MANIFEST).exists():
        notes.append(f"{OLD_MANIFEST}: 옛 hash-copy manifest다. v2 check가 대신하니 그 check를 부르는 CI 단계와 함께 지운다")
    notes += [f"{rel}: 도구별 지침 파일이다. 내용을 AGENTS.md로 옮기고 지운다"
              for rel in OTHER_INSTRUCTIONS if (target / rel).exists()]
    return blocks, notes, writes, drafts


def replace_file(path, data):
    """Write through a new file in the same folder, then rename it over path. A link at path (hard or
    symbolic, even one made after the plan) is replaced, not written through, and a failed write leaves no half file."""
    tmp = path.with_name(f".{path.name}.migrate-{os.getpid()}")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o666)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        if path.is_file() and not path.is_symlink():
            os.chmod(tmp, path.stat().st_mode & 0o7777)
        os.replace(tmp, path)
    except BaseException:
        if tmp.exists():
            tmp.unlink()
        raise


def cmd_migrate(args):
    target = Path(args.path)
    need_core("migrate", target)
    blocks, notes, writes, drafts = migrate_plan(target)
    link = agents_link(target)
    if link not in (None, "missing"):
        blocks.append(link)
    print("충돌:")
    for line in [f"- 막힘 {b}" for b in blocks] + [f"- 확인 {n}" for n in notes]:
        print(line)
    print("계획:")
    for rel in sorted(rel for rel in writes if not rel.startswith(SKILLS)):
        print(f"- {'고친다' if (target / rel).exists() else '새로 쓴다'} {rel}")
    skills = sorted({rel.split("/")[2] for rel in writes if rel.startswith(SKILLS)})
    if skills:
        print(f"- 새로 쓴다 {SKILLS}: " + ", ".join(skills))
    if link == "missing":
        print(f"- 새로 쓴다 {AGENTS_SKILLS} (symlink -> {AGENTS_LINK})")
    if drafts is not None:
        print("commands.json 초안(사람이 확인한다. check는 Stop 훅에서, setup·check·test는 CI와 클라우드에서 돈다):")
        for name in COMMANDS:
            print(command_line(name, drafts[name]))
    if blocks:
        print("migrate: 막힘을 풀기 전에는 --apply도 아무것도 쓰지 않는다", file=sys.stderr)
        return 1
    if not args.apply:
        print("migrate: 계획을 받아들이려면 --apply를 붙여 다시 돌린다")
        return 0
    # CLAUDE.md last: its text is in the new AGENTS.md only once that write has landed.
    for rel in sorted(writes, key=lambda rel: rel == "CLAUDE.md"):
        (target / rel).parent.mkdir(parents=True, exist_ok=True)
        replace_file(target / rel, writes[rel])
    if link == "missing":
        make_agents_link(target)
    print(f"migrate: 파일 {len(writes)}개를 썼다. commands.json 초안을 확인하고 check를 돌린다")
    return 0


def coderabbit_problems(root):
    """`.coderabbit.yaml`, when there is one, turns the automatic review off (POLICY §3). Read line by line: stdlib only."""
    data, refused = repo_bytes(root, ".coderabbit.yaml")
    if refused:
        return [".coderabbit.yaml: 일반 파일이 아니거나 읽을 수 없다(symlink는 안 된다)"]
    if data is None:
        return []
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        return [".coderabbit.yaml: UTF-8이 아니다"]
    stack, enabled = [], None
    for raw in text.splitlines():
        if not raw.strip() or raw.lstrip().startswith("#"):
            continue
        indent = len(raw) - len(raw.lstrip(" "))
        while stack and stack[-1][0] >= indent:  # a line at this depth closes the keys that are as deep or deeper
            stack.pop()
        found = re.match(r" *([A-Za-z0-9_.-]+):[ \t]*(.*)", raw)
        if not found:
            continue
        key, value = found[1], re.sub(r"\s+#.*", "", found[2]).strip()
        path = [k for _, k in stack] + [key]
        if path == ["reviews", "auto_review", "enabled"]:
            enabled = value  # exactly `false`: a quoted "false" is a string, not the boolean
        elif path == ["reviews", "auto_review"] and value.startswith("{"):
            flow = re.search(r"\benabled:\s*([^,}\s]+)", value)
            enabled = flow[1] if flow else enabled
        stack.append((indent, key))
    if enabled != "false":
        return [".coderabbit.yaml: reviews.auto_review.enabled가 false가 아니다. 키가 없으면 CodeRabbit이 모든 PR을 리뷰해 "
                "문서·쉬움 PR에도 스레드가 남는다(POLICY §3). `reviews:`는 줄을 바꿔 쓰고 그 아래 `auto_review:`에 따옴표 없는 `enabled: false`(또는 `{enabled: false}`)를 합친다"]
    return []


CI_CHECK = re.compile(r"\s*(?:-\s*)?(?:run:\s*)?python3 -I \.baseline/baseline\.py check\s*(?:#.*)?")


def ci_check_problems(root):
    """`.github/workflows/ci.yml` must still run `check`. A text match on one line, no YAML; no ci.yml (not on GitHub) is skipped."""
    rel = ".github/workflows/ci.yml"
    if not ((root / rel).exists() or linked(root, rel)):
        return []
    try:
        lines = read_file(root, rel).decode("utf-8", "replace").splitlines()
    except OSError as error:
        return [f"{rel}: {error}"]
    if any(CI_CHECK.fullmatch(line) for line in lines):
        return []
    return [f"{rel}: `python3 -I .baseline/baseline.py check`를 도는 단계가 없다. github/ci.yml의 check 단계를 되살린다"]


def cmd_check(args):
    root = repo_root()
    problems = []
    if Path(os.path.abspath(__file__)).parent.name == ".baseline":
        try:
            read_file(root, ".baseline/baseline.py")
        except OSError as error:
            problems.append(f".baseline/baseline.py: {error}")
    try:
        recorded = json.loads(read_file(root, ".baseline/baseline.json"))
    except (OSError, ValueError) as error:
        problems.append(f"baseline.json을 읽지 못했다: {error}")
    else:
        if not isinstance(recorded, dict):
            problems.append("baseline.json은 객체여야 한다")
        elif recorded.get("version") != VERSION:
            problems.append(f"baseline.json의 판 {recorded.get('version')!r}이 baseline.py의 판 {VERSION!r}과 다르다")
        if isinstance(recorded, dict) and recorded.get("managed") != MANAGED:
            problems.append("baseline.json의 관리 해시가 baseline.py 안의 해시와 다르다")
        if isinstance(recorded, dict) and isinstance(recorded.get("profiles"), list) and "ops" in recorded["profiles"]:
            problems += ops_problems(root)
    for rel, expected in MANAGED.items():
        (kind, want), = expected.items()
        if kind == "seed_sha256":
            if (root / rel).exists() or (root / rel).is_symlink():
                try:  # the content is the repo's; a link would make the skills read a file outside it
                    read_file(root, rel)
                except OSError as error:
                    problems.append(f"{rel}: {error}")
            continue
        try:
            data = read_file(root, rel)
        except OSError as error:
            problems.append(f"{rel}: {error}")
            continue
        got = digest(data, kind)
        if kind == "prefix_sha256":
            if after_prefix(data, want) is None:
                problems.append(f"{rel}: 맨 앞 줄이 이 판과 다르다")
        elif got is None:
            problems.append(f"{rel}: 관리 블록 표시가 하나씩 있어야 한다")
        elif got != want:
            problems.append(f"{rel}: {'관리 블록이' if kind == 'block_sha256' else '파일이'} 이 판과 다르다")
    link = agents_link(root)
    if link == "missing":
        problems.append(f"{AGENTS_SKILLS}: {AGENTS_LINK}를 가리키는 symlink가 없다(`ln -s {AGENTS_LINK} {AGENTS_SKILLS}`)")
    elif link:
        problems.append(f"{AGENTS_SKILLS}: {link}")
    problems += ignore_problems(root)
    problems += coderabbit_problems(root)
    problems += settings_problems(root)
    # A file added to a skill copy changes the skill too. Other folders in .claude/skills/ are the project's.
    for name in sorted({rel[len(SKILLS):].split("/")[0] for rel in MANAGED if rel.startswith(SKILLS)}):
        if linked(root, SKILLS + name):  # os.walk opens a linked top folder; read_file above already reported it
            continue
        for folder, dirs, names in os.walk(root / SKILLS / name):
            for entry in names + [d for d in dirs if Path(folder, d).is_symlink()]:
                rel = Path(folder, entry).relative_to(root).as_posix()
                if rel not in MANAGED:
                    problems.append(f"{rel}: 이 판의 스킬 사본에 없는 파일이다")
    problems += ci_check_problems(root)
    commands, command_problems = load_commands(root)
    problems += command_problems
    if commands is not None:
        try:
            lines = read_file(root, "AGENTS.md").decode("utf-8").splitlines()
        except (OSError, ValueError):
            lines = []
        for name in COMMANDS:
            if name not in commands:
                continue
            found = [line for line in lines if line.startswith(f"- {name}: ")]
            if found != [command_line(name, commands[name])]:
                problems.append(f"AGENTS.md 명령 칸 {name}이 commands.json과 다르다. 이 한 줄이어야 한다: "
                                + command_line(name, commands[name]))
    for problem in problems:
        print(f"check: {problem}", file=sys.stderr)
    if problems:
        return 1
    print("check: 통과")
    return 0


def mise_prefix(root):
    """argv prefix for the pinned toolchain: [] without settings in .mise.toml, else `mise exec --`."""
    data, refused = repo_bytes(root, ".mise.toml")
    try:
        text = "" if data is None else data.decode("utf-8")
    except UnicodeDecodeError:
        refused = True
    if refused:
        sys.exit("run: .mise.toml을 읽지 못했다")
    if not any(section != "settings" for section, _ in mise_keys(text)):
        return []
    if not shutil.which("mise"):
        sys.exit("run: .mise.toml이 툴체인 판을 정하는데 mise가 없다. doctor가 설치 명령을 출력한다")
    # mise install and mise exec trust their own config (https://mise.jdx.dev/cli/trust.html, 2026-11-24).
    return ["mise", "exec", "--"]


def mise_keys(text):
    """(section, key) of every key line in .mise.toml; "" is the top level."""
    keys, section = [], ""
    for raw in text.splitlines():
        line = raw.split("#", 1)[0].strip()
        if line.startswith("[") and line.endswith("]"):
            section = line.strip("[]").strip()
        elif "=" in line:
            keys.append((section, line.split("=", 1)[0].strip()))
    return keys


def mise_failed(root, code):
    """Name `mise trust` after a failed mise step: paranoid mode and older mise still refuse the file."""
    if code:
        print("run: mise가 .mise.toml을 신뢰하지 않는다는 오류면 고치는 명령: mise trust "
              + shlex.quote(root.joinpath(".mise.toml").as_posix()), file=sys.stderr)
    return code


def cmd_run(args):
    root = repo_root()
    commands, problems = load_commands(root)
    if commands is None:
        sys.exit(f"run: {problems[0]}")
    if args.name not in commands:
        sys.exit(f"run: commands.json에 {args.name}이 없다")
    value = commands[args.name]
    problem = command_problem(args.name, value)
    if problem:
        sys.exit(f"run: {problem}")
    if isinstance(value, str) and args.name != "setup":  # N/A needs no toolchain
        print(f"run: {args.name}은 {value}")
        return 0
    prefix = mise_prefix(root)
    if prefix and args.name == "setup":
        try:
            code = subprocess.run(["mise", "install"], cwd=root).returncode
        except OSError as error:
            sys.exit(f"run: mise install을 시작하지 못했다: {error}")
        if code:
            return mise_failed(root, code)
    if isinstance(value, str):
        print(f"run: {args.name}은 {value}")
        return 0
    try:
        return subprocess.run(prefix + value, cwd=root).returncode
    except OSError as error:
        sys.exit(f"run: {args.name}을 시작하지 못했다: {error}")


def cmd_budget(args):
    root = repo_root()
    read = {}
    for rel in REVIEW_READ:
        if rel.startswith("prompts/") and not (root / rel).exists() and not (root / rel).is_symlink():
            continue
        try:
            read[rel] = read_file(root, rel)
        except OSError as error:
            sys.exit(f"budget: {rel}: {error}")
    over = False
    for rel, data in read.items():
        limit, unit = BUDGET[rel]
        if rel == "REVIEW.md":
            # Each name once, and stop at the limit: repeated lines must not make CI read without end.
            for name in dict.fromkeys(re.findall(rb"^@([^/\s]+|\.claude/skills/[^/\s]+/SKILL\.md)[ \t\r]*$",
                                                 data, re.M)):
                if len(data) >= limit:
                    break
                if (root / name.decode()).is_file():
                    try:
                        data += read_file(root, name.decode())
                    except OSError as error:
                        sys.exit(f"budget: {name.decode()}: {error}")
        size = len(data) if unit == "바이트" else data.count(b"\n") + (1 if data and not data.endswith(b"\n") else 0)
        print(f"budget: {rel} {size}{unit}(상한 {limit}{unit} 미만)" + (f", {len(data)}바이트" if unit == "줄" else ""))
        over |= size >= limit
    print(f"budget: 리뷰어 읽기 {sum(map(len, read.values()))}바이트(출력만): {', '.join(read)}")
    if over:
        print("budget: 상한을 넘었다", file=sys.stderr)
        return 1
    return 0


def gh_api(path, raw=False):
    """GitHub REST through `gh api`. Never GraphQL: the cloud sessions' proxy blocks it.
    raw returns file bytes, or None when the file is not there."""
    # raw+json makes gh reformat the body: it rewrote "\u0085" in a pstack test file, so the blob SHA no longer matched.
    accept = "application/vnd.github.raw" if raw else "application/vnd.github+json"
    result = subprocess.run(["gh", "api", "-H", f"Accept: {accept}", path], capture_output=True)
    code, stdout, stderr = result.returncode, result.stdout, result.stderr
    if code and b"IP allow list" in stderr:  # e.g. cursor/plugins refuses the Actions token (#175)
        refused = stderr.strip()
        code, stdout, stderr = anonymous_api(path, accept)
        if code:  # keep why the token failed: a private repo answers 404 without one
            stderr += b"; " + refused
    if code:
        if raw and b"(HTTP 404)" in stderr:
            return None
        raise OSError(f"gh api {path}: {stderr.decode('utf-8', 'replace').strip()}")
    if len(stdout) > MAX_READ * 32:
        raise OSError(f"gh api {path}: 응답이 너무 크다")
    if raw:
        if len(stdout) > MAX_READ:
            raise OSError(f"{path}: {MAX_READ}바이트를 넘는다")
        return stdout
    return json.loads(stdout)


def anonymous_api(path, accept):
    """(code, body, error) of the same REST call without a token. An org's IP allow list refuses tokens
    from other IPs; its public repos stay readable without one (60 calls an hour, so only as a retry)."""
    from urllib.error import HTTPError
    from urllib.request import Request, urlopen
    request = Request(f"https://api.github.com/{path}", headers={"Accept": accept, "User-Agent": "repo-baseline"})
    try:
        with urlopen(request, timeout=30) as response:
            return 0, response.read(MAX_READ * 32 + 1), b""
    except HTTPError as error:
        return 1, b"", f"토큰 없이: {error.reason} (HTTP {error.code})".encode()
    except OSError as error:  # URLError: network failure or timeout
        return 1, b"", f"토큰 없이: {error}".encode()


def pages(path, key=None, page=1):
    """Every item of a paginated REST list (key: the list inside an object response), from page on."""
    items = []
    while True:
        data = gh_api(f"{path}{'&' if '?' in path else '?'}per_page=100&page={page}")
        chunk = data.get(key) if key else data
        if not isinstance(chunk, list):
            raise ValueError(f"{path}: 목록이 아니다")
        items += chunk
        if len(chunk) < 100:
            return items
        page += 1


def contents(repo, rel, ref):
    if (repo, ref) in GIT_TREES:  # the commit was read over git (git_files): so are its files
        git_dir, tree = GIT_TREES[repo, ref]
        if rel not in tree:
            return None
        mode, oid = tree[rel]
        if mode in ("100644", "100755"):  # REST follows a symlink, so a link (or a folder) still goes there
            sizes = GIT_SIZES.get((repo, ref), {})
            if oid in sizes:
                if sizes[oid] is None:
                    parent = rel.rpartition("/")[0]
                    sizes.update(tree_blob_sizes(repo, tree[parent][1] if parent else ref))
                    if sizes[oid] is None:
                        raise OSError(f"{rel}: 크기를 확인하지 못했다")
                if sizes[oid] > MAX_READ:
                    raise OSError(f"{rel}: {MAX_READ}바이트를 넘는다")
            try:
                size = bare_git(git_dir, "cat-file", "-s", oid, repo=repo)
            except OSError:
                size = None
            if size is not None:
                if int(size.stdout) > MAX_READ:
                    raise OSError(f"{rel}: {MAX_READ}바이트를 넘는다")
                try:
                    return bare_git(git_dir, "cat-file", "blob", oid, repo=repo).stdout
                except OSError:
                    pass  # The object could not be read. Use the same REST fallback as for a missing object.
    return gh_api(f"repos/{repo}/contents/{quote(rel)}?ref={quote(ref)}", raw=True)


def env_file_names(paths):
    """(hits, examples): any folder or file name starting with .env is a hit, except .env.example files."""
    hits, examples = set(), set()
    for path in paths:
        *folders, name = path.split("/")
        if any(f.startswith(".env") for f in folders) or (name.startswith(".env") and name != ".env.example"):
            hits.add(path)
        elif name == ".env.example":
            examples.add(path)
    return sorted(hits), sorted(examples)


def is_manifest(name, fold=False):
    """fold also matches case variants (grading); the Dependabot exception keeps exact names."""
    key = str.casefold if fold else str
    name = key(name)
    return (name in {key(m) for m in MANIFESTS} or name.endswith(".csproj")
            or any(fnmatch.fnmatchcase(name, p) for p in ("requirements*.txt", "constraints*.txt")))


def is_mise_config(path):
    """Files mise reads as config (https://mise.jdx.dev/configuration.html, 2026-11-24)."""
    *folders, name = path.split("/")
    return (fnmatch.fnmatchcase(name, "*mise*.toml") or name in {".tool-versions", "mise.lock"}
            or any(folder in {".mise", "mise"} for folder in folders))


# Paths compare casefolded: a case-insensitive checkout (macOS, Windows) writes `.Claude/x` into `.claude/`.
def is_sensitive(path, patterns):
    low = path.casefold()
    parts = low.split("/")
    # .gitattributes can hide a file's diff from review (`-diff`, `binary`), wherever its lines are.
    return (parts[-1] in {".mcp.json", "codeowners", ".gitattributes"} or is_manifest(parts[-1], fold=True)
            or is_mise_config(low) or any(part in AGENT_DIRS or part in {".github", ".baseline"} for part in parts)
            or any(fnmatch.fnmatchcase(low, p.casefold()) or low.startswith(p.casefold().rstrip("*").rstrip("/") + "/")
                   for p in patterns))


def is_plain_path(path):
    # Dot folders hold tool settings; `~`, a trailing dot or space can name another file on Windows.
    return (path.isascii() and path.isprintable() and "\\" not in path
            and not any(part.startswith(".") or "~" in part or part.endswith((".", " ")) for part in path.casefold().split("/")))


def is_doc(path, anywhere=False):
    """POLICY §3: only listed doc paths grade 문서. Callers also rule out sensitive paths (base REVIEW.md).

    anywhere: any plain markup file at the root counts, listed or not (GLOSSARY.md, NOTICES.md). A deeper one can be code
    (a prompt a build compiles in), so it is not. Instructions, skills, prompts, docs/agents and managed files never do."""
    low = path.casefold()
    *folders, name = low.split("/")
    # docs/agents/ holds skill settings, so even a README there is not a doc.
    listed = folders[:2] != ["docs", "agents"] and (name.startswith(("readme", "changelog", "contributing")) or anywhere and not folders
                                                    or folders == ["changelog.d"] or folders[:1] == ["docs"])
    instructions = {n.casefold() for n in INSTRUCTIONS} | {r.rsplit("/", 1)[-1].casefold() for r in OTHER_INSTRUCTIONS}
    instruction = name in instructions or any(fnmatch.fnmatchcase(name, p) for p in ("agent*.md", "claude*.md", "gemini*.md"))
    return (is_plain_path(path) and listed and name.endswith(DOC_SUFFIXES) and not instruction and name != "skill.md"
            and low not in {m.casefold() for m in MANAGED} and "prompts" not in folders and "skills" not in folders)


def needs_no_review(path):
    """POLICY §3: markup docs (listed or not) and binary assets, which an easy PR may be made of. Callers rule out sensitive paths first."""
    return is_doc(path, anywhere=True) or (is_plain_path(path) and asset_key(path) is not None)


def ordinary_on(agents):
    """Did the repo opt in to the 일반 grade? agents: the base AGENTS.md bytes, or None."""
    return any(line.startswith(ORDINARY_STANDING) and STANDING_COMMAND in line
               for line in (outside(agents) or b"").decode("utf-8", "replace").splitlines())


def not_ordinary(logic, files):
    """Why a PR that touches no sensitive file is still 어려움 and not 일반 (POLICY §3). Empty: it is 일반.

    logic: its paths outside docs and binary assets. files: the REST file list, whose patches are counted. A file with
    no patch (binary, too large) was not readable in the diff, so it stays the owner's."""
    why = [f"지침·프롬프트·스킬이거나 특수한 경로: {p}" for p in logic
           if not is_plain_path(p) or p.casefold().endswith(DOC_SUFFIXES) or {"prompts", "skills"} & set(p.casefold().split("/")[:-1])]
    listed = {p: f for f in files for p in (f["filename"], f.get("previous_filename")) if p}
    lines = 0
    for path in logic:
        item = listed.get(path)
        if item is None:
            why.append(f"변경 파일 목록에 없다: {path}")
        elif item["filename"] != path:
            continue  # the old name of a renamed file: counted at its new name
        elif not item.get("patch"):
            if item.get("status") != "renamed" or item.get("changes") != 0:
                why.append(f"diff를 읽을 수 없는 파일: {path}")
        else:
            lines += sum(line.startswith(("+", "-")) for line in item["patch"].splitlines())
    count = len({listed[p]["filename"] for p in logic if p in listed})
    if lines > ORDINARY_LINES or count > ORDINARY_FILES:
        why.append(f"일반 등급 크기({ORDINARY_LINES}줄·파일 {ORDINARY_FILES}개)를 넘는다: {lines}줄·파일 {count}개")
    return why


def outside(data):
    """The bytes around the managed block, which the project writes."""
    if data is None or block(data) is None:
        return data
    lines = data.splitlines(keepends=True)
    return b"".join(lines[:lines.index(START) + 1] + lines[lines.index(END):])


def section(data, title):
    """Non-empty lines of a `## title` section outside the managed block, without the REVIEW_FOLD wrapper lines."""
    found, inside = [], False
    for line in (outside(data) or b"").decode("utf-8", "replace").splitlines():
        if line.startswith("## "):
            inside = line == f"## {title}"
        elif inside and line.strip() and line.strip() not in REVIEW_FOLD:
            found.append(line.strip())
    return found


def sensitive_patterns(review):
    """The `path` globs in REVIEW.md 「민감한 파일」, in list items or prose: a missed path lowers the grade."""
    return [p for line in section(review, "민감한 파일") for p in re.findall(r"`([^`]+)`", line)]


def embedded_assign(source, name):
    """Literal value of a top-level assignment in a baseline.py, or None. The tag's code is never run."""
    try:
        tree = ast.parse(source)
    except (SyntaxError, ValueError):
        return None
    for node in tree.body:
        if isinstance(node, ast.Assign) and [getattr(t, "id", None) for t in node.targets] == [name]:
            try:
                return ast.literal_eval(node.value)
            except ValueError:
                return None
    return None


def embedded_managed(source):
    """MANAGED of a baseline.py, read with ast. The tag's code is never run."""
    value = embedded_assign(source, "MANAGED")
    if isinstance(value, dict) and all(isinstance(v, dict) and len(v) == 1 and
                                       next(iter(v)) in KINDS for v in value.values()):
        return value
    return None


def replace_block(data, inner):
    """data with the managed-block body replaced. data must already have one marker pair."""
    lines = data.splitlines(keepends=True)
    start, end = lines.index(START), lines.index(END)
    return b"".join(lines[:start + 1]) + inner + b"".join(lines[end:])


GIT_TREES = {}  # (repo, commit SHA) -> (bare repo that holds it, {path: (mode, object SHA)}); see git_files
GIT_DIRS = {}  # (GIT_HOST, repo) -> the bare repo git_files fetches its commits into
GIT_SIZES = {}  # (repo, head SHA) -> {blob SHA: REST size or None if still unknown}


def bare_git(git_dir, *args, check=True, stdin=None, repo=BASELINE_REPO, config=()):
    """git in a bare repo with no prompt. BASELINE_REPO is public and gets no login. Another repo can be private:
    git asks gh for a login only when GitHub answers 401, so a public one still goes without a token (#175)."""
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0", GIT_LITERAL_PATHSPECS="1")
    login = [] if repo == BASELINE_REPO else ["-c", "credential.helper=!gh auth git-credential"]
    try:  # credential.helper= : an empty list, so no other helper's token or login goes with the request
        run = subprocess.run(["git", "-c", "credential.helper=", *login, *config, "--git-dir", git_dir, *args],
                             input=stdin, capture_output=True, env=env, timeout=120)
    except subprocess.TimeoutExpired as error:
        raise OSError(f"git {args[0]}: 120초 안에 끝나지 않았다") from error
    if check and run.returncode:
        raise OSError(f"git {args[0]} {repo}: {run.stderr.decode('utf-8', 'replace').strip()}")
    return run


def git_tree(git_dir, sha, repo):
    """{path: (mode, object SHA)} of every file and folder in commit sha. Reads no blob."""
    listing = bare_git(git_dir, "ls-tree", "-r", "-t", "-z", sha, repo=repo).stdout.decode("utf-8", "surrogateescape")
    tree = {}
    for record in filter(None, listing.split("\0")):
        meta, path = record.split("\t", 1)
        mode, _, oid = meta.split(" ")
        tree[path] = (mode, oid)
    return tree


def repo_git_dir(repo):
    """The bare repo git_files and git_changes fetch repo into, made on first use."""
    if (GIT_HOST, repo) not in GIT_DIRS:
        import atexit
        git_dir = tempfile.mkdtemp(prefix="baseline-read-")
        atexit.register(shutil.rmtree, git_dir, True)
        bare_git(git_dir, "init", "-q", "--bare", repo=repo)
        bare_git(git_dir, "remote", "add", "origin", f"{GIT_HOST}/{repo}.git", repo=repo)
        GIT_DIRS[GIT_HOST, repo] = git_dir
    return GIT_DIRS[GIT_HOST, repo]


def git_changes(repo, base, head):
    """(paths, names, commit count) of a PR over git, or None when git cannot read it (REST then). paths: what the diff
    base...head changes, as the PR's file list. names adds every path a commit in base..head touches, so a .env
    added and then renamed inside the PR shows too. --no-renames lists a rename's old and new names, as REST does.
    shortcut: fetches every commit and tree (no blob) for the merge base and the log; cheap for small repos.
    Fetch only base..head (refs/pull/<n>/head with a depth) if a long history makes this slow."""
    if not (SHA_RE.fullmatch(base) and SHA_RE.fullmatch(head)):  # never read as an option
        return None
    try:
        git_dir = repo_git_dir(repo)
        bare_git(git_dir, "fetch", "-q", "--no-tags", "--filter=blob:none", "origin", base, head, repo=repo)
        listed = lambda *args: set(bare_git(git_dir, *args, repo=repo).stdout.decode(  # noqa: E731
            "utf-8", "surrogateescape").split("\0")) - {""}
        # --ignore-submodules=none: a user's diff.ignoreSubmodules must not hide a submodule change
        paths = listed("diff", "--name-only", "--no-renames", "--ignore-submodules=none", "-z", f"{base}...{head}")
        count = int(bare_git(git_dir, "rev-list", "--count", f"{base}..{head}", repo=repo).stdout)
        return paths, paths | listed("log", "--name-only", "--no-renames", "--ignore-submodules=none",
                                     "--diff-merges=first-parent", "-z", "--format=", f"{base}..{head}"), count
    except OSError as error:
        print(f"{repo}: PR 변경을 git으로 읽지 못해 REST로 읽는다: {error}", file=sys.stderr)
        return None


def tree_blob_sizes(repo, sha, recursive=False):
    path = f"repos/{repo}/git/trees/{sha}" + ("?recursive=1" if recursive else "")
    try:
        response = gh_api(path)
    except ValueError as error:
        raise OSError(f"{path}: 트리를 읽지 못했다") from error
    if not isinstance(response, dict) or not isinstance(response.get("tree"), list):
        raise OSError(f"{path}: 트리 목록이 아니다")
    return {e["sha"]: e["size"] for e in response["tree"] if isinstance(e, dict) and e.get("type") == "blob"
            and isinstance(e.get("sha"), str) and type(e.get("size")) is int and e["size"] >= 0}


def git_files(repo, sha, paths=None, limit=False):
    """Read commit sha of repo over git, so contents() reads its files with no REST call: one fetch of the
    commit's trees, then one fetch of the blobs of paths (every file when None) not here yet. Reading a blob
    one by one would fetch it alone, once per file. When git fails, contents() keeps reading over REST.
    limit: check missing blob sizes against MAX_READ before fetching. If the recursive tree does not give a size,
    contents() reads the containing tree on demand."""
    if not re.fullmatch(r"[0-9a-f]{40}", sha or ""):  # a branch name stays on REST; also never read as an option
        return
    try:
        if (repo, sha) not in GIT_TREES:
            git_dir = repo_git_dir(repo)
            if bare_git(git_dir, "cat-file", "-e", f"{sha}^{{commit}}", check=False, repo=repo).returncode:
                bare_git(git_dir, "fetch", "-q", "--no-tags", "--depth=1", "--filter=blob:none", "origin", sha, repo=repo)
            GIT_TREES[repo, sha] = git_dir, git_tree(git_dir, sha, repo)
        git_dir, tree = GIT_TREES[repo, sha]
        if paths == ():  # the caller only needed the tree
            return
        if limit:  # keep the size guard even if listing the local objects fails
            GIT_SIZES[repo, sha] = dict.fromkeys(oid for mode, oid in tree.values() if mode in ("100644", "100755"))
        # --missing=print lists the blobs not here without fetching them
        listed = bare_git(git_dir, "rev-list", "--objects", "--no-object-names", "--no-walk", "--missing=print",
                          sha, repo=repo).stdout.decode("ascii")
        missing = {line[1:].strip() for line in listed.splitlines() if line.startswith("?")}
        want = sorted({oid for path, (mode, oid) in tree.items() if oid in missing and (paths is None or path in paths)})
        if limit:
            sizes = GIT_SIZES[repo, sha] = dict.fromkeys(missing)
            if missing:  # contents() may read a blob outside paths
                sizes.update(tree_blob_sizes(repo, sha, recursive=True))
                want = [oid for oid in want if sizes.get(oid) is not None and sizes[oid] <= MAX_READ]
        if want:  # noop: send no commits we have, or GitHub leaves out the blobs the filter left out
            bare_git(git_dir, "fetch", "-q", "--no-tags", "--no-write-fetch-head", "--filter=blob:none", "origin",
                     "--stdin", stdin="".join(f"{oid}\n" for oid in want).encode(), repo=repo,
                     config=("-c", "fetch.negotiationAlgorithm=noop"))
    except OSError as error:
        problem = "파일을 미리 받지 못했다" if limit else "git으로 읽지 못해 REST로 읽는다"
        print(f"{repo}@{sha[:7]}: {problem}: {error}", file=sys.stderr)


def git_tag(tag):
    """tag_commit over anonymous git, for a session whose GitHub API scope leaves out BASELINE_REPO.
    The tag's commit from ls-remote must be the one fetched, and main must hold it (the REST path's checks)."""
    import atexit
    git_dir = tempfile.mkdtemp(prefix="baseline-tag-")
    atexit.register(shutil.rmtree, git_dir, True)
    bare_git(git_dir, "init", "-q", "--bare")
    url = f"{GIT_HOST}/{BASELINE_REPO}.git"
    bare_git(git_dir, "remote", "add", "origin", url)
    listed = bare_git(git_dir, "ls-remote", "origin", f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}").stdout.decode()
    refs = dict(line.split("\t")[::-1] for line in listed.splitlines())
    want = refs.get(f"refs/tags/{tag}^{{}}") or refs.get(f"refs/tags/{tag}")  # a tag only: a branch can share the name
    if not want:
        raise OSError(f"태그 {tag}가 {BASELINE_REPO}에 없다")
    bare_git(git_dir, "fetch", "-q", "--no-tags", "--filter=blob:none", "origin",
             f"+refs/tags/{tag}:refs/tags/{tag}", "+refs/heads/main:refs/heads/main")
    sha = bare_git(git_dir, "rev-parse", f"refs/tags/{tag}^{{commit}}").stdout.decode().strip()
    if sha != want:
        raise OSError(f"태그 {tag}: ls-remote의 커밋 {want}과 받은 커밋 {sha}가 다르다")
    if bare_git(git_dir, "merge-base", "--is-ancestor", sha, "refs/heads/main", check=False).returncode:
        raise OSError(f"태그 {tag}가 {BASELINE_REPO} main에 없는 커밋이다")
    GIT_TREES[BASELINE_REPO, sha] = git_dir, git_tree(git_dir, sha, BASELINE_REPO)
    return sha


def tag_commit(tag):
    """Commit SHA of a tag that main already holds: REST, or git when REST refuses (#344)."""
    try:
        return rest_tag_commit(tag)
    except (OSError, KeyError, TypeError) as error:
        print(f"{BASELINE_REPO} REST 읽기 실패, git으로 읽는다: {error}", file=sys.stderr)
        return git_tag(tag)


def rest_tag_commit(tag):
    target = gh_api(f"repos/{BASELINE_REPO}/git/ref/tags/{tag}")["object"]
    if target["type"] == "tag":
        target = gh_api(f"repos/{BASELINE_REPO}/git/tags/{target['sha']}")["object"]
    if target["type"] != "commit":
        raise OSError(f"태그 {tag}가 커밋을 가리키지 않는다")
    if gh_api(f"repos/{BASELINE_REPO}/compare/{target['sha']}...main")["status"] not in ("ahead", "identical"):
        raise OSError(f"태그 {tag}가 {BASELINE_REPO} main에 없는 커밋이다")
    return target["sha"]


def pristine_block_file(rel, version, want):
    """Bytes of a managed block file as recorded for `version`, for the stop-and-diff path."""
    home = source_root()
    if home is not None:
        try:
            data = read_file(home, repo_rel(rel))
        except OSError:
            data = None
        if data is not None and digest(data, "block_sha256") == want:
            return data
    match = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)", version)
    if not match:
        raise OSError(f"{rel}: 판 {version!r}의 원본 관리 블록을 찾지 못했다")
    path, sha = repo_rel(rel), tag_commit(TAG.format(version))
    git_files(BASELINE_REPO, sha, {path})
    data = contents(BASELINE_REPO, path, sha)
    if data is None or digest(data, "block_sha256") != want:
        raise OSError(f"{rel}: 원본 관리 블록을 읽지 못했다")
    return data

# Only the managed hook's pin: a project hook with the same arguments keeps its own hash (#299).
PIN = re.compile(rb'("\$\{CLAUDE_PROJECT_DIR\}/\.claude/hooks/allow_enqueue\.py",(\s*)"--sha256",\s*")[0-9a-f]{64}"'
                 rb'(,\s*"--repo",\s*"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")?')


def pin_settings(data, pin, repo=None):
    """The managed hook pinned to pin. An existing --repo stays: the origin is the agent's to change, so it only
    fills a missing one (owner/name), and the diff shows it."""
    def sub(match):
        tail = match.group(3) or (b"" if repo is None else
                                  b"," + match.group(2) + b'"--repo",' + match.group(2) + b'"' + repo.encode() + b'"')
        return match.group(1) + pin.encode() + b'"' + tail
    return PIN.sub(sub, data)


def unique_keys(pairs):
    keys = [key for key, _ in pairs]
    if len(set(keys)) != len(keys):
        raise ValueError("같은 키가 두 번 있다: " + ", ".join(sorted({k for k in keys if keys.count(k) > 1})))
    return dict(pairs)


def load_settings(data):
    """json.loads that refuses a repeated key: rewriting would keep only the last one and drop rules."""
    return json.loads(data, object_pairs_hook=unique_keys)


def settings_fix(data, pin, deny, repo=None):
    """settings.json with the hook pinned to pin, OLD_ASK dropped and the missing deny lines added at the end.
    Rewritten as dump_json only when a rule changes. ValueError when the file is not an object whose
    permissions is an object with list ask and deny: a person fixes that, no rule is guessed."""
    data = pin_settings(data, pin, repo)
    obj = load_settings(data)
    if not isinstance(obj, dict):
        raise ValueError("JSON 객체가 아니다")
    rules = obj.setdefault("permissions", {})
    if not isinstance(rules, dict) or not isinstance(rules.get("deny", []), list) \
            or not isinstance(rules.get("ask", []), list):
        raise ValueError("permissions가 객체가 아니거나 ask·deny가 목록이 아니다")
    ask = [rule for rule in rules.get("ask", []) if rule not in OLD_ASK]
    have = rules.get("deny", [])
    add = [rule for rule in deny if rule not in have]
    if ask == rules.get("ask", []) and not add:
        return data
    if "ask" in rules:
        rules["ask"] = ask
    rules["deny"] = have + add
    return dump_json(obj)


def upgraded_settings(data, pin, deny, repo=None):
    """What upgrade writes and upgrade_problem expects: settings_fix with the tag's CORE_DENY, or only the
    pin when the tag has none or the file is malformed (check then names the problem)."""
    if isinstance(deny, tuple):
        try:
            return settings_fix(data, pin, deny, repo)
        except ValueError:
            pass
    return pin_settings(data, pin, repo)


def settings_problems(root):
    """What fix-settings would change in .claude/settings.json: v1 ask lines left over, core deny lines missing."""
    rel = ".claude/settings.json"
    if not (root / rel).exists() and not (root / rel).is_symlink():
        return [f"{rel}: 없다. 코어 deny가 하나도 없다. repo-baseline의 core/{rel}을 복사하고 훅 --sha256을 "
                ".baseline/baseline.py의 해시로 바꾼다"]
    try:
        obj = load_settings(read_file(root, rel))
    except (OSError, ValueError) as error:
        return [f"{rel}: 읽지 못했다: {error}"]
    rules = obj.get("permissions", {}) if isinstance(obj, dict) else None
    if not isinstance(rules, dict) or not isinstance(rules.get("ask", []), list) \
            or not isinstance(rules.get("deny", []), list):
        return [f"{rel}: permissions가 객체가 아니거나 ask·deny가 목록이 아니다. 손으로 고친다"]
    fix = "고치기: python3 -I .baseline/baseline.py fix-settings"
    ask, deny = rules.get("ask", []), rules.get("deny", [])
    problems = []
    left = [rule for rule in ask if rule in OLD_ASK]
    if left:
        problems.append(f"{rel}: v1 ask 줄이 남아 여기에 걸리는 gh api 명령마다 확인을 묻는다: {', '.join(left)}. {fix}")
    missing = [rule for rule in CORE_DENY if rule not in deny]
    if missing:
        problems.append(f"{rel}: 코어 deny 줄이 없다: {', '.join(missing)}. {fix}")
    data = read_file(root, rel)
    if PIN.search(data) and not any(m.group(3) for m in PIN.finditer(data)) and remote_repo(cwd=root)[0]:
        problems.append(f"{rel}: 허용 훅에 --repo가 없어 훅이 아무 명령도 허용하지 않는다. {fix}")
    return problems


def cmd_fix_settings(args):
    root = repo_root()
    rel = ".claude/settings.json"
    try:
        data = read_file(root, rel)
        new = settings_fix(data, sha256(read_file(root, ".baseline/baseline.py")), CORE_DENY, remote_repo(cwd=root)[0])
    except (OSError, ValueError) as error:
        print(f"fix-settings: {rel}: {error}", file=sys.stderr)
        return 2
    if not any(m.group(3) for m in PIN.finditer(new)) and PIN.search(new):
        print(f"fix-settings: {rel}: origin이 GitHub 저장소가 아니라 허용 훅의 --repo를 채우지 못했다. "
              "훅은 아무 명령도 허용하지 않는다. origin을 고친 뒤 다시 돌린다", file=sys.stderr)
    if new == data:
        print(f"fix-settings: {rel}: 바꿀 것이 없다")
        return 0
    if len(new) > MAX_READ:  # check could not read it back
        print(f"fix-settings: {rel}: 쓸 내용이 {MAX_READ}바이트를 넘어 쓰지 않는다", file=sys.stderr)
        return 2
    replace_file(root / rel, new)
    print(f"fix-settings: {rel}: 훅 고정값을 맞추고 v1 ask 줄과 빠진 코어 deny 줄을 고쳤다. diff를 읽고 커밋한다")
    return 0


def upgrade(root, tag_name, worktree=False):
    """Replace managed blocks, managed files and skill copies with the tag's bytes; refresh baseline.json.
    Skill files and unedited agent copies that left the managed list are deleted.
    With the ops profile, docs/agents/ops.md takes the tag's wording and keeps its `뺀 도구:` lines.
    worktree: repo-baseline's own release PR, before the tag exists. The source files come from root itself,
    whose baseline.py already holds the tag's VERSION; release-tag tags that PR's merge commit."""
    match = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", tag_name or "")
    if not match:
        raise ValueError(f"태그는 vX.Y.Z 형태여야 한다: {tag_name!r}")
    version = ".".join(match.groups())
    tag = TAG.format(version)
    recorded = json.loads(read_file(root, ".baseline/baseline.json"))
    if not isinstance(recorded, dict) or not isinstance(recorded.get("managed"), dict):
        raise ValueError("baseline.json이 객체가 아니거나 managed가 없다")
    current = re.match(r"(\d+)\.(\d+)\.(\d+)", str(recorded.get("version")))
    if current and (tuple(map(int, match.groups())) < tuple(map(int, current.groups()))
                    or (recorded.get("version") == version and not worktree)):
        raise ValueError("판을 올리지 않는다")  # --worktree may rerun at the same version after a rebase
    if worktree:
        origin = remote_repo(cwd=root)[0]
        if origin != BASELINE_REPO:
            raise ValueError(f"--worktree는 {BASELINE_REPO} 클론에서만 쓴다: origin {origin!r}")

        def fetch(rel):
            return None if not (root / rel).exists() and not linked(root, rel) else read_file(root, rel)
    else:
        sha = tag_commit(tag)
        git_files(BASELINE_REPO, sha)  # every managed file of the tag in one fetch, not one REST call each

        def fetch(rel):
            return contents(BASELINE_REPO, rel, sha)
    source = fetch("baseline.py")
    managed = embedded_managed(source) if source is not None else None
    if source is None or managed is None:
        raise OSError(f"{BASELINE_REPO}의 태그 {tag}에서 baseline.py의 관리 해시를 읽지 못했다")
    if embedded_assign(source, "VERSION") != version:
        raise OSError(f"태그 {tag}의 VERSION이 {version!r}이 아니다")
    bad = sorted({rel for rel in list(managed) + list(recorded["managed"]) if not managed_rel_ok(rel)})
    if bad:
        raise OSError("쓸 수 없는 관리 경로: " + ", ".join(bad))
    # Stop before any write when a managed block was edited in the consumer.
    for rel, spec in sorted(recorded["managed"].items()):
        if "block_sha256" not in spec:
            continue
        want = spec["block_sha256"]
        try:
            local = read_file(root, rel)
        except OSError as error:
            raise OSError(f"{rel}: {error}") from error
        local_hash = digest(local, "block_sha256")
        new_spec = managed.get(rel) or {}
        # local_hash is None when markers are gone — do not treat None == None as "already applied".
        if local_hash is not None and (local_hash == want or new_spec.get("block_sha256") == local_hash):
            continue  # recorded, or a partial upgrade that already wrote the tag block
        if "sha256" in new_spec and digest(local, "sha256") == new_spec["sha256"]:
            continue  # partial upgrade already wrote the whole-file tag bytes
        try:
            expected = pristine_block_file(rel, str(recorded.get("version")), want)
        except OSError as error:
            print(f"upgrade: {rel}: 관리 블록이 고쳐져 있다", file=sys.stderr)
            print(f"upgrade: {error}", file=sys.stderr)
            return 1
        before = (block(expected) or b"").decode("utf-8", "replace").splitlines(True)
        after = (block(local) or b"").decode("utf-8", "replace").splitlines(True)
        diff = "".join(difflib.unified_diff(before, after, fromfile=f"a/{rel}", tofile=f"b/{rel}"))
        print(f"upgrade: {rel}: 관리 블록이 고쳐져 있다", file=sys.stderr)
        if diff:
            print(diff, end="" if diff.endswith("\n") else "\n", file=sys.stderr)
        return 1
    files = {}
    for rel in managed:
        if kind_of(rel, managed) == "seed_sha256":
            continue  # the repo owns it after init or migrate
        data = fetch(repo_rel(rel))
        if data is None:
            raise OSError(f"{repo_rel(rel)}: 태그 {tag}에 없다")
        (kind, want), = managed[rel].items()
        if digest(data, kind) != want:
            raise OSError(f"{repo_rel(rel)}: 태그 {tag}의 기록과 다르다")
        files[rel] = data
    writes = {".baseline/baseline.py": source}
    for rel, data in files.items():
        (kind, _), = managed[rel].items()
        if kind == "sha256":
            writes[rel] = data
            continue
        if not (root / rel).exists() and not linked(root, rel):
            writes[rel] = data
            continue
        local = read_file(root, rel)
        if kind == "prefix_sha256":
            old_spec = recorded["managed"].get(rel)
            old_want = next(iter(old_spec.values()), None) if isinstance(old_spec, dict) else None
            # Both versions can match (a partial upgrade, core lines that grow or shrink): the longer
            # core lines win, so the shorter rest is the repo's.
            rests = [r for r in (after_prefix(local, old_want), after_prefix(local, managed[rel]["prefix_sha256"]))
                     if r is not None]
            rest = min(rests, key=len) if rests else None
            if rest is None:
                raise OSError(f"{rel}: 맨 앞 줄이 판 {recorded.get('version')}의 코어 줄과 다르다. check를 통과하게 고친 뒤 다시 upgrade한다")
            writes[rel] = data + rest
            continue
        if block(local) is None:
            raise OSError(f"{rel}: 관리 블록 표시가 하나씩 있어야 한다")
        writes[rel] = replace_block(local, block(data))
    profiles = recorded.get("profiles")
    if isinstance(profiles, list) and "ops" in profiles:  # the tag's wording, the repo's `뺀 도구:` lines
        try:
            local = read_file(root, OPS_PATH)
        except OSError as error:
            raise OSError(f"{OPS_PATH}: {error}") from error
        data = upgraded_ops(local, source)
        if data != local:  # before .baseline/baseline.py: a retry runs that copy, which knows only the tag's text
            writes = {OPS_PATH: data, **writes}
    # The github profile's workflows: only a copy with the recorded version's bytes. Before .baseline/baseline.py,
    # like ops.md: a retry runs that copy, and a copy already at the tag's bytes is left alone.
    old_flows = embedded_assign(read_file(root, ".baseline/baseline.py"), "WORKFLOWS") or {}
    new_flows = embedded_assign(source, "WORKFLOWS") or {}
    for rel, want in sorted(new_flows.items()):
        if not WORKFLOW_PATH.fullmatch(rel) or (not (root / rel).exists() and not linked(root, rel)):
            continue
        try:
            have = sha256(read_file(root, rel))
        except OSError as error:
            print(f"upgrade: {rel}: 그대로 둔다: {error}", file=sys.stderr)
            continue
        if have == want:
            continue
        if have != old_flows.get(rel):
            print(f"upgrade: {rel}: 판 {recorded.get('version')}의 사본과 달라 그대로 둔다. 손으로 맞춘다", file=sys.stderr)
            continue
        data = fetch("github/" + rel.rsplit("/", 1)[1])
        if data is None or sha256(data) != want:
            raise OSError(f"github/{rel.rsplit('/', 1)[1]}: 태그 {tag}의 기록과 다르다")
        writes = {rel: data, **writes}
    settings = ".claude/settings.json"
    touch_settings = (root / settings).exists() or linked(root, settings)
    skill_names = sorted({rel[len(SKILLS):].split("/")[0]
                          for rel in list(managed) + list(recorded["managed"]) if rel.startswith(SKILLS)})
    stale_agents = sorted(rel for rel in recorded["managed"] if rel.startswith(AGENT_COPIES) and rel not in managed)
    targets = (list(writes) + [".baseline/baseline.json"] + ([settings] if touch_settings else [])
               + [SKILLS + name for name in skill_names] + stale_agents)
    links = [rel for rel in targets if linked(root, rel)]
    if links:
        raise OSError("symlink는 따라가지 않는다: " + ", ".join(links))
    link = agents_link(root)
    if link not in (None, "missing"):
        raise OSError(f"{AGENTS_SKILLS}: {link}")
    if touch_settings:  # the tag's CORE_DENY: rules this copy does not know yet still arrive
        deny = embedded_assign(source, "CORE_DENY")
        local = read_file(root, settings)
        writes[settings] = upgraded_settings(local, sha256(source), deny, remote_repo(cwd=root)[0])
    big = sorted(rel for rel, data in writes.items() if len(data) > MAX_READ)
    if big:  # check could not read them
        raise OSError(f"쓸 내용이 {MAX_READ}바이트를 넘는다: " + ", ".join(big))
    record = dump_json(dict(recorded, version=version, managed=managed))
    for rel, data in writes.items():
        path = root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        print(f"upgrade: {rel}")
    for name in skill_names:
        folder = root / SKILLS / name
        if not folder.is_dir():
            continue
        for path in sorted(folder.rglob("*"), reverse=True):
            rel = path.relative_to(root).as_posix()
            if path.is_symlink() or (path.is_file() and rel not in managed):
                path.unlink()
            elif path.is_dir() and not any(path.iterdir()):
                path.rmdir()
    if link == "missing":
        make_agents_link(root)
        print(f"upgrade: {AGENTS_SKILLS} -> {AGENTS_LINK}")
    for rel in stale_agents:  # an agent copy that left the managed list: delete it only while it is the recorded bytes
        if not (root / rel).exists():
            continue
        want = recorded["managed"][rel].get("sha256") if isinstance(recorded["managed"][rel], dict) else None
        try:
            same = want is not None and sha256(read_file(root, rel)) == want
        except OSError as error:
            print(f"upgrade: {rel}: 그대로 둔다: {error}", file=sys.stderr)
            continue
        if same:
            (root / rel).unlink()
            print(f"upgrade: {rel} 삭제")
        else:
            print(f"upgrade: {rel}: 관리 목록에서 빠졌지만 고쳐져 있어 그대로 둔다. 손으로 지운다", file=sys.stderr)
    # After every other write, so a failure does not record a version the tree does not match.
    path = root / ".baseline/baseline.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(record)
    print("upgrade: .baseline/baseline.json")
    return 0

def cmd_upgrade(args):
    root = repo_root()
    try:
        return upgrade(root, args.tag, args.worktree)
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"upgrade: {error}", file=sys.stderr)
        return 2


def upgrade_problem(paths, old, new, repo=None):
    """None when every changed path holds the bytes recorded by the baseline tag that the PR's
    baseline.json names. old/new read a path at base/head; repo is the base repository, as upgrade pins it."""
    try:
        before, after = json.loads(old(".baseline/baseline.json") or b""), json.loads(new(".baseline/baseline.json") or b"")
    except ValueError:
        return "baseline.json을 읽지 못했다"
    if not isinstance(before, dict) or not isinstance(after, dict) or not isinstance(after.get("version"), str):
        return "baseline.json이 객체가 아니거나 판이 없다"
    version = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)", after["version"])
    current = re.match(r"(\d+)\.(\d+)\.(\d+)", str(before.get("version")))
    if not version:
        return f"판 {after['version']!r}이 X.Y.Z가 아니다"
    if current and (tuple(map(int, version.groups())) < tuple(map(int, current.groups()))
                    or before.get("version") == after["version"]):
        return "판을 올리지 않는다"
    tag = TAG.format(after["version"])
    try:  # a tag only (a branch can have the same name), and one that main already holds
        sha = tag_commit(tag)
    except (OSError, KeyError, TypeError) as error:
        return f"태그 {tag}를 읽지 못했다: {error}"
    git_files(BASELINE_REPO, sha)
    source = contents(BASELINE_REPO, "baseline.py", sha)
    managed = embedded_managed(source) if source is not None else None
    if managed is None:
        return f"{BASELINE_REPO}의 태그 {tag}에서 baseline.py의 관리 해시를 읽지 못했다"
    want = {".baseline/baseline.py": source,
            ".baseline/baseline.json": dump_json(dict(before, version=after["version"], managed=managed))}
    old_managed = before.get("managed") if isinstance(before.get("managed"), dict) else {}
    skill_names = {rel[len(SKILLS):].split("/")[0]
                   for rel in list(managed) + list(old_managed) if isinstance(rel, str) and rel.startswith(SKILLS)}
    for path in sorted(paths):
        data = new(path)
        if path in want:
            same = data == want[path]
        elif path == ".claude/settings.json" and data is not None and old(path) is not None:
            deny = embedded_assign(source, "CORE_DENY")
            same = data == upgraded_settings(old(path), sha256(source), deny, repo)
        elif path in managed and data is not None and kind_of(path, managed) != "seed_sha256":
            (kind, hash_), = managed[path].items()
            if kind == "prefix_sha256":
                old_spec = old_managed.get(path)
                old_want = next(iter(old_spec.values()), None) if isinstance(old_spec, dict) else None
                rest = after_prefix(data, hash_)
                same = rest is not None and (rest == b"" if old(path) is None else rest == after_prefix(old(path), old_want))
            elif digest(data, kind) != hash_:
                same = False
            elif kind == "sha256":
                same = True
            elif old(path) is None:
                tagged = contents(BASELINE_REPO, repo_rel(path), sha)
                same = tagged is not None and data == tagged
            else:
                same = outside(data) == outside(old(path))
        elif path == OPS_PATH and isinstance(before.get("profiles"), list) and "ops" in before["profiles"]:
            # upgrade's own rule with the base copy's wording, whichever copy of this code runs the review.
            base_ops, same = tag_ops(old(".baseline/baseline.py") or b""), False
            if base_ops is not None and data is not None and old(path) is not None:
                try:
                    same = data == upgraded_ops(old(path), source, base_ops)
                except ValueError:
                    pass
        elif data is None and path.startswith(SKILLS):
            name = path[len(SKILLS):].split("/")[0]
            same = name in skill_names and path not in managed
        elif data is None and path.startswith(AGENT_COPIES):  # upgrade deletes only the recorded bytes
            old_spec = old_managed.get(path)
            old_hash = old_spec.get("sha256") if isinstance(old_spec, dict) else None
            old_data = old(path) if path not in managed and isinstance(old_hash, str) else None
            same = old_data is not None and sha256(old_data) == old_hash
        elif WORKFLOW_PATH.fullmatch(path):  # upgrade may swap it for the tag's, but a workflow is the owner's to merge
            return f"{path}: workflow는 upgrade 예외에 들지 않는다. 소유자가 병합한다"
        else:
            same = False
        if not same:
            return f"{path}: 태그 {tag}의 기록과 다르다"
    return None

def bump_problem(patch):
    """None when each changed line only swaps a version or a hash and no major version changes."""
    if not patch:
        return "diff가 없다(바이너리이거나 너무 크다)"
    removed, added = [], []

    def pair():
        if len(removed) != len(added):
            return "더하거나 지운 줄이 있다(새 의존성 등)"
        for old, new in zip(removed, added):
            old, new = HASH_RE.sub("#", old), HASH_RE.sub("#", new)
            before, after = VERSION_RE.findall(old), VERSION_RE.findall(new)
            if VERSION_RE.sub("V", old) != VERSION_RE.sub("V", new) or len(before) != len(after):
                return f"버전·해시 밖의 변경: {new.strip()}"
            if any(a.split(".")[0] != b.split(".")[0] for a, b in zip(before, after)):
                return f"major 업데이트: {new.strip()}"
        removed.clear()
        added.clear()
        return None

    for line in patch.splitlines() + [""]:
        if line.startswith("-") and not added:
            removed.append(line[1:])
            continue
        if line.startswith("+"):
            added.append(line[1:])
            continue
        problem = pair()
        if problem:
            return problem
        if line.startswith("-"):
            removed.append(line[1:])
    return None


def dependabot_problem(repo, pr, fork, files):
    """None when the PR author login and every push to the head branch are dependabot[bot] (git author
    names are free text, so they do not count) and the PR only bumps minor or patch versions."""
    if pr["user"]["login"] != BOT:
        return f"작성자가 {BOT}이 아니다"
    if fork:
        return "fork PR이다"
    # One page only: this endpoint pages by cursor and ignores `page`, so pages() would loop forever.
    pushes = gh_api(f"repos/{repo}/activity?ref={quote(pr['head']['ref'], safe='')}&per_page=100")
    if not isinstance(pushes, list) or len(pushes) >= 100:
        return "head 브랜치의 push 기록을 다 읽지 못했다(100개 이상)"
    if not any(p.get("after") == pr["head"]["sha"] for p in pushes) or any(
            (p.get("actor") or {}).get("login") != BOT for p in pushes):
        return f"head 브랜치에 {BOT}이 아닌 push가 있거나 head를 push한 기록이 없다"
    for f in files:
        name = f["filename"].rsplit("/", 1)[-1]
        if not is_manifest(name) or f.get("status") != "modified":
            return f"{f['filename']}: manifest·lockfile 수정이 아니다"
        problem = bump_problem(f.get("patch"))
        if problem:
            return f"{f['filename']}: {problem}"
    return None


# The same pattern is in core/.claude/hooks/allow_enqueue.py: keep the two in step.
GITHUB_REMOTE = re.compile(r"github\.com[:/]([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+?)(?:\.git)?/?$")


def remote_repo(remote="origin", cwd=None):
    """(owner/name of the GitHub repository the remote names or None, its URL).
    No system git config, as the allow hook reads it: the two must see the same URL."""
    try:
        url = subprocess.run(["git", "remote", "get-url", remote], cwd=cwd, capture_output=True, text=True,
                             env=dict(os.environ, GIT_CONFIG_NOSYSTEM="1"), timeout=15).stdout.strip()
    except (OSError, subprocess.TimeoutExpired):
        return None, ""
    match = GITHUB_REMOTE.search(url)
    return (match.group(1) if match else None), url


def pr_target(pr, remote):
    match = re.fullmatch(r"https://github\.com/([\w.-]+/[\w.-]+)/pull/(\d+)/?", pr)
    if match:
        return match.group(1), match.group(2)
    if not pr.isdigit():
        raise ValueError("PR은 번호나 https://github.com/<owner>/<repo>/pull/<번호>다")
    repo, url = remote_repo(remote)
    if not repo:
        raise ValueError(f"remote {remote}가 GitHub 저장소가 아니다: {url!r}")
    return repo, pr


class PRReads:
    """The reads a PRSnapshot makes, over the REST and git helpers. Each looks its helper up at call time, so a test
    that patches gh_api, pages or bare_git still reaches it. Tests pass an in-memory one instead."""

    def get(self, path):
        return gh_api(path)

    def pages(self, path, *args):
        return pages(path, *args)

    def changes(self, repo, base, head):
        return git_changes(repo, base, head)

    def fetch(self, repo, sha, paths, limit=False):
        git_files(repo, sha, paths, limit=limit)

    def tree(self, repo, sha):
        """{path: (mode, object SHA)} of a commit git has read, else None."""
        return GIT_TREES[repo, sha][1] if (repo, sha) in GIT_TREES else None

    def file(self, repo, rel, ref):
        return contents(repo, rel, ref)

    def log(self, repo, base, head):
        """{SHA: (parents, [{"filename": path}])} of the commits base..head, as REST's commit reads give them, from the
        repo git_changes fetched. {} when git cannot read them, so the caller reads each commit over REST.
        --raw -z puts each path after a `:` record, so a path is never read as a commit line."""
        git_dir = GIT_DIRS.get((GIT_HOST, repo))
        if not (git_dir and SHA_RE.fullmatch(base or "") and SHA_RE.fullmatch(head)):  # never read as an option
            return {}
        try:
            out = bare_git(git_dir, "log", "--raw", "--no-renames", "--no-show-signature",
                           "--ignore-submodules=none", "--diff-merges=first-parent",
                           "-z", "--format=%H %P", f"{base}..{head}", repo=repo).stdout.decode("utf-8", "surrogateescape")
        except OSError:
            return {}
        found, tokens, i = {}, out.split("\0"), 0
        while i < len(tokens) and tokens[i]:
            sha, *parents = tokens[i].split()
            files, i = [], i + 1
            while i + 1 < len(tokens) and tokens[i].lstrip("\n").startswith(":"):
                files.append({"filename": tokens[i + 1]})
                i += 2
            found[sha] = parents, files
        return found


PR_READS = PRReads()
REST_LIMIT = "REST가 보여 주는 한도(파일 3000개, 커밋 250개)에 닿아 다 볼 수 없다"


class PRSnapshot:
    """One pull request as one command reads it (GLOSSARY 「PR 스냅숏」). Each read happens once, on first ask, and is
    kept. head and base stay as first read; moved() says whether the PR has moved on since. io: the reads (PRReads)."""

    def __init__(self, repo, number, pr=None, io=None):
        self.repo, self.number, self.io = repo, number, io or PR_READS
        self.pr = pr or self.io.get(f"repos/{repo}/pulls/{number}")
        self.head, self.base = self.pr["head"]["sha"], self.pr["base"]["sha"]
        self.fork = (self.pr["head"].get("repo") or {}).get("full_name") != self.pr["base"]["repo"]["full_name"]
        self.over_git = None  # changes() sets it: whether git read the changes, so the trees and files are there too
        self.compared = {}  # reported head -> the compare answer from it to head
        self._changes = self._files = self._commits = self._count = self._commit_files = self._linked = None
        self._read, self._logs, self._rest_commits, self._from_base = {}, {}, {}, {}

    def changes(self):
        """(paths, names): what the diff base...head changes, as the PR's file list, and that plus every path a commit
        touches, so a .env added and then renamed inside the PR shows too. git first: a fixed number of REST calls,
        whatever the PR's size. Raises at the REST limits that later reads of the commit list would hit."""
        if self._changes is None:
            found = self.io.changes(self.repo, self.base, self.head)
            self.over_git = bool(found)
            if found:
                paths, names, self._count = found
                if self._count >= 250:  # the REST limit of the commit list that review-status and enqueue read later
                    raise OSError(REST_LIMIT)
            else:
                files = self.files()
                commits = self._commits = self.io.pages(f"repos/{self.repo}/pulls/{self.number}/commits")
                if len(files) >= 3000 or len(commits) >= 250:
                    raise OSError(REST_LIMIT)
                paths = {p for f in files for p in (f["filename"], f.get("previous_filename")) if p}
                names = set(paths)
                self._commit_files = {}
                for commit in commits:  # a .env added and renamed inside the PR shows only in its commit
                    sha = commit["sha"]
                    path = f"repos/{self.repo}/commits/{sha}"
                    first = self.io.get(f"{path}?per_page=100&page=1")
                    changed = self._commit_pages(path, first)
                    if len(changed) >= 3000:
                        raise OSError(f"커밋 {sha}의 파일이 REST 한도(3000개)에 닿아 다 볼 수 없다")
                    self._commit_files[sha] = first.get("parents"), changed
                    names |= {p for f in changed for p in (f["filename"], f.get("previous_filename")) if p}
            self._changes = paths, names
        return self._changes

    def files(self):
        """The PR's file list as REST gives it (at most 3000)."""
        if self._files is None:
            self._files = self.io.pages(f"repos/{self.repo}/pulls/{self.number}/files")
        return self._files

    def commits(self):
        """The PR's commits over git's count, with the GitHub accounts git does not have: one compare call (which lists
        up to 250 commits, where pulls/<n>/commits needs a page per 100), falling back to the paged list when compare
        does not list them all."""
        if self._commits is None:
            try:
                compared = self.from_base(self.head)
            except (OSError, ValueError):
                compared = {}
            commits = compared.get("commits") if isinstance(compared, dict) else None
            if (not isinstance(commits, list) or compared.get("total_commits") != len(commits)
                    or (self._count is not None and self._count != len(commits))):
                commits = self.io.pages(f"repos/{self.repo}/pulls/{self.number}/commits")
            self._commits = commits
        return self._commits

    def from_base(self, sha):
        """The compare answer base...sha: the PR's own change at sha, read once."""
        if sha not in self._from_base:
            self._from_base[sha] = self.io.get(f"repos/{self.repo}/compare/{self.base}...{sha}")
        return self._from_base[sha]

    def same_change(self, reported):
        """True only when the PR's own change is byte for byte the same at the reviewed head and at head, and the base
        branch did not touch any file the PR changes in between, so only merges of other work came after the review.
        The PR's change is base...sha against its merge base. When the two merge bases differ, compare between them must
        list every file and name none of the PR's (either name): a base change next to the PR's lines moves its hunks.
        False when it differs or cannot be read for sure: not an ancestor, a file without a patch, a cut file list, a
        missing merge base or a failed read."""
        def files_of(answer):
            files = answer.get("files")
            if not isinstance(files, list) or len(files) >= 300:  # compare lists at most 300 files
                return None
            return files

        try:
            _, why = self.compare(reported)
            if why:
                return False
            old, new = self.from_base(reported), self.from_base(self.head)
            old_files, new_files = files_of(old), files_of(new)
            if old_files is None or new_files is None:
                return False
            if any(not isinstance(f.get("patch"), str) for f in old_files + new_files):  # binary, too large, bare rename
                return False
            change = lambda files: sorted((f["filename"], f.get("previous_filename") or "", f.get("status"), f["patch"])  # noqa: E731
                                          for f in files)
            if change(old_files) != change(new_files):
                return False
            old_base, new_base = old["merge_base_commit"]["sha"], new["merge_base_commit"]["sha"]
            if not (SHA_RE.fullmatch(old_base) and SHA_RE.fullmatch(new_base)):
                return False
            if old_base == new_base:
                return True
            between = files_of(self.io.get(f"repos/{self.repo}/compare/{old_base}...{new_base}"))
            if between is None:
                return False
            ours = {n for f in old_files + new_files for n in (f["filename"], f.get("previous_filename")) if n}
            return not any(n in ours for f in between for n in (f["filename"], f.get("previous_filename")) if n)
        except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError):
            return False

    def linked(self):
        """The symlink and submodule paths of base and head. The contents API follows symlinks, so the bytes alone
        cannot show a link or a submodule. Both sides count: a PR that turns a link into a file changes what the link
        used to reach."""
        if self._linked is not None:
            return self._linked
        linked = set()
        for sha in (self.base, self.head):
            if self.over_git:
                self.io.fetch(self.repo, sha, ())  # the tree only: no blob yet, as a .env hit reads nothing
            tree = self.io.tree(self.repo, sha)
            if tree is not None:
                linked |= {path for path, (mode, _) in tree.items() if mode in ("120000", "160000")}
                continue
            tree = self.io.get(f"repos/{self.repo}/git/trees/{sha}?recursive=1")
            if tree.get("truncated"):
                raise OSError("트리가 커서 REST가 다 보여 주지 않는다")
            linked |= {e["path"] for e in tree["tree"] if e["mode"] in ("120000", "160000")}
        self._linked = linked
        return linked

    def prefetch(self, paths):
        """Fetch paths of base and head in one git fetch each, not one REST call each, when git read the changes.
        read() reads files outside them on demand."""
        for sha in (self.base, self.head) if self.over_git else ():
            self.io.fetch(self.repo, sha, paths, limit=sha == self.head)

    def read(self, ref, rel):
        """The bytes of rel at ref, or None when it is not there."""
        if (ref, rel) not in self._read:
            self._read[ref, rel] = self.io.file(self.repo, rel, ref)
        return self._read[ref, rel]

    def compare(self, reported):
        """(The SHAs of the PR's own commits from the reviewed head to head, None) or (None, why they cannot stand as POLICY §5
        exceptions). The compare answer stays in compared."""
        if not reported or not SHA_RE.fullmatch(reported):
            return None, "「리뷰한 head」가 40자 SHA가 아니다"
        if reported == self.head:
            return None, "「리뷰한 head」가 지금 head다. 뒤 커밋이 없다"
        if reported not in self.compared:
            self.compared[reported] = self.io.get(f"repos/{self.repo}/compare/{reported}...{self.head}")
        compared = self.compared[reported]
        if compared.get("status") != "ahead":
            return None, f"「리뷰한 head」가 지금 head의 조상이 아니다({compared.get('status')}). 새 head를 다시 리뷰받는다"
        commits = [c["sha"] for c in compared.get("commits") or []]
        if not commits:  # ahead with no commit listed: nothing could stand as the exception, so do not pass it
            return None, "리뷰한 head 뒤 커밋 목록이 비어 있다"
        if compared.get("total_commits", len(commits)) > len(commits):  # compare lists at most 250 commits
            return None, f"리뷰한 head 뒤 커밋 {compared['total_commits']}개를 다 읽지 못했다"
        listed = self.commits()
        if len(listed) >= 250:  # the PR's commit list may be cut: a later commit missing there must not drop out
            return None, "PR 커밋 목록이 250개에서 잘렸을 수 있어 PR 자신의 커밋을 가리지 못했다"
        own = {c["sha"] for c in listed}  # a commit the base branch already has came in by a merge: not the PR's own
        commits = [sha for sha in commits if sha in own]
        if not commits:
            return None, "리뷰한 head 뒤 커밋 가운데 PR 자신의 커밋이 없다"
        return commits, None

    def commit(self, sha, since):
        """(parents, changed files) of a commit after since: changes()'s REST read, else git log since..head, else REST.
        A merge's files past the first page are not read: docs_after_review refuses a merge first."""
        if not self._commit_files and since not in self._logs:
            self._logs[since] = self.io.log(self.repo, since, self.head)
        known = self._commit_files or self._logs[since]
        if sha in known:
            return known[sha]
        if sha not in self._rest_commits:
            path = f"repos/{self.repo}/commits/{sha}"
            first = self.io.get(f"{path}?per_page=100&page=1")
            parents = first.get("parents")
            self._rest_commits[sha] = parents, self._commit_pages(path, first) if len(parents or []) == 1 else first.get("files")
        return self._rest_commits[sha]

    def _commit_pages(self, path, first):
        """The changed files of a commit, starting with its already-read first page."""
        changed = first.get("files")
        if not isinstance(changed, list):
            raise ValueError(f"{path}: 파일 목록이 아니다")
        return changed + self.io.pages(path, "files", 2) if len(changed) >= 100 else changed

    def moved(self, head_only=False):
        """Read the PR again (pr is then that read) and say whether its head or base is not this snapshot's.
        head_only: only the head counts, for a write that a base move does not make wrong."""
        self.pr = self.io.get(f"repos/{self.repo}/pulls/{self.number}")
        return self.pr["head"]["sha"] != self.head or not head_only and self.pr["base"]["sha"] != self.base


def preflight(snap, remote):
    """The report, or None when the head or base moved during the run. snap.pr is then the PR as last read."""
    repo, number, pr, head, base, fork = snap.repo, snap.number, snap.pr, snap.head, snap.base, snap.fork
    paths, names = snap.changes()
    hits, examples = env_file_names(names)
    linked = snap.linked()
    links = sorted({q for p in paths for q in ("/".join(p.split("/")[:i + 1]) for i in range(p.count("/") + 1))
                    if q in linked})
    report = {"pr": int(number), "fork": fork, "head": head, "base": base, "branch": pr["head"]["ref"],
              "author": pr["user"]["login"], "base_branch": pr["base"]["ref"],
              "env_file_hits": hits, "unreviewed_examples": examples, "grade": None, "review_tier": None, "reasons": [],
              "fetch_argv": None, "diff_argv": None}
    if not hits:
        # Grade inputs come from base: the PR cannot list itself out of the sensitive paths.
        # The files grading reads, in one fetch per side, not one REST call each. An asset PR downloads no asset;
        # contents() reads files outside the batch on demand.
        read = paths & (set(MANAGED) | {"AGENTS.md"})
        if ".baseline/baseline.json" in paths:  # what the upgrade exception reads; an asset it stops at is read alone
            read |= {p for p in paths if p.startswith((".baseline/", ".claude/", ".github/", "docs/agents/"))}
        snap.prefetch(read | {"REVIEW.md", "AGENTS.md"})  # base: the branch the PR merges into
        old, new = (lambda rel: snap.read(base, rel)), (lambda rel: snap.read(head, rel))
        patterns = sensitive_patterns(old("REVIEW.md"))
        reasons = [f"민감한 파일: {p}" for p in sorted(paths) if is_sensitive(p, patterns)]
        reasons += [f"symlink·submodule: {p}" for p in links]
        reasons += [f"출력할 수 없는 문자가 있는 경로: {json.dumps(p)}" for p in sorted(paths) if not p.isprintable()]
        managed = {rel.casefold() for rel in MANAGED}
        reasons += [f"관리 파일과 대소문자만 다른 경로: {p}" for p in sorted(paths)
                    if p not in MANAGED and p.casefold() in managed]
        for rel, spec in MANAGED.items():
            (kind, want), = spec.items()
            if rel not in paths or kind == "seed_sha256":  # a seed file is the repo's own
                continue
            if kind == "prefix_sha256":
                hard = any(after_prefix(data, want) is None for data in (old(rel), new(rel)))
            else:
                hard = kind == "sha256" or old(rel) is None or new(rel) is None or block(old(rel)) != block(new(rel))
            if hard:
                reasons.append(f"관리 {'블록' if kind == 'block_sha256' else '파일'}: {rel}")
        # Seed files instruct the skills too, so a new standing line there is as hard as in AGENTS.md.
        for rel in ["AGENTS.md"] + [rel for rel in MANAGED if kind_of(rel) == "seed_sha256"]:
            if rel not in paths:
                continue
            before = set((old(rel) or b"").decode("utf-8", "replace").splitlines())
            if any(("enqueue" in line or "상시 지시" in line) and line not in before
                   for line in (new(rel) or b"").decode("utf-8", "replace").splitlines()):
                reasons.append(f"상시 지시 줄을 만들거나 바꿨다: {rel}")
        if "REVIEW.md" in paths and set(patterns) - set(sensitive_patterns(new("REVIEW.md"))):
            reasons.append("「민감한 파일」 경로를 지웠다: REVIEW.md")
        exceptions = []
        if reasons and not links and ".baseline/baseline.json" in paths:
            exceptions.append(("upgrade", upgrade_problem(paths, old, new, repo)))
        if reasons and pr["user"]["login"] == BOT:
            files = snap.files()
            # The exception reads each file's patch from REST, which lists at most 3000: only a list that holds every path counts.
            listed = {p for f in files for p in (f["filename"], f.get("previous_filename")) if p}
            exceptions.append(("Dependabot", dependabot_problem(repo, pr, fork, files)
                               if len(files) < 3000 and paths <= listed else "변경 파일 목록을 다 읽지 못했다(REST 한도 3000개)"))
        passed = [name for name, problem in exceptions if problem is None and not links]
        if passed:
            report["grade"], reasons = "쉬움", [f"{passed[0]} 예외"]
        else:
            logic = sorted(p for p in paths if not needs_no_review(p))
            report["grade"] = "어려움" if reasons else "문서" if all(map(is_doc, paths)) else "쉬움" if not logic else "어려움"
            if not reasons:
                reasons += [f"검토 불필요 목록(문서·바이너리 에셋)에 없는 파일: {p}" for p in logic]
                if logic and ordinary_on(old("AGENTS.md")):
                    bigger = not_ordinary(logic, snap.files())
                    report["grade"] = "어려움" if bigger else "일반"
                    reasons += [f"일반 등급 아님: {why}" for why in bigger]
            reasons += [f"{name} 예외 아님: {problem}" for name, problem in exceptions]
        report["reasons"] = reasons
        report["review_tier"] = REVIEW_TIERS[report["grade"]]
        report["fetch_argv"] = ["git", "fetch", "--no-tags", remote, base,
                                f"+refs/pull/{number}/head:refs/review-preflight/{remote}/pr/{number}"]
        report["diff_argv"] = ["git", "diff", f"{base}...{head}", "--", ".", ":!.env*", ":!**/.env*"]
    return None if snap.moved() else report


def cmd_review_preflight(args):
    try:
        report = preflight(PRSnapshot(*pr_target(args.pr, args.remote)), args.remote)
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        print(f"review-preflight: 실행 실패: {error}", file=sys.stderr)
        return 2
    if report is None:
        print("review-preflight: head나 base가 실행 중에 바뀌었다. 다시 실행한다.", file=sys.stderr)
        return 2
    code = 1 if report["env_file_hits"] else 0
    if args.json:
        print(json.dumps(report))  # ASCII only, so a non-UTF-8 stdout cannot fail after the checks
        return code
    print(f"PR: {report['pr']}  fork: {'예' if report['fork'] else '아니요'}  branch: {report['branch']}")
    print(f"head: {report['head']}")
    print(f"base: {report['base']}")
    show = lambda paths: ", ".join(p if p.isprintable() else json.dumps(p) for p in paths)  # noqa: E731
    print("미검토(.env.example): " + (show(report["unreviewed_examples"]) or "없음"))
    if code:
        print("리뷰 미완(비밀값 파일): " + show(report["env_file_hits"]))
        return code
    print(f"등급: {report['grade']}")
    tier = report["review_tier"]
    print("리뷰 층: " + (f"{tier['model']}·{tier['effort']}" if tier else "없음"))
    for reason in report["reasons"]:
        print(f"이유: {show([reason])}")
    print("fetch: " + shlex.join(report["fetch_argv"]))
    print("diff: " + shlex.join(report["diff_argv"]) + "  (저장소 루트에서)")
    return 0


def checked_preflight(repo, number, remote):
    """(snap, report) for the commands that judge or post: preflight at one head and base, with no secret file name (OSError)."""
    snap = PRSnapshot(repo, number)
    report = preflight(snap, remote)
    if report is None:
        raise OSError("head나 base가 실행 중에 바뀌었다. 다시 실행한다")
    if report["env_file_hits"]:
        raise OSError("비밀값 파일 이름이 있어 판정하지 않는다")
    return snap, report


def pr_grade(report, fields):
    """The PR's grade: preflight's, raised by the Review section's 「등급」 when that names a grade."""
    return max(report["grade"], fields["등급"] if fields["등급"] in GRADES else "문서", key=GRADES.index)


def gh_graphql(query, token=None, **fields):
    """GitHub GraphQL, for local runs. Only the merge queue and review threads need it (no REST endpoint). Cloud
    proxies block it: a cloud session asks the enqueue workflow and uses the proxy's `ccr` review-thread routes.
    token, when given, replaces GH_TOKEN for this one call."""
    argv = ["gh", "api", "graphql", "-f", f"query={query}"]
    for key, value in fields.items():
        argv += ["-F" if isinstance(value, int) else "-f", f"{key}={value}"]
    env = {**os.environ, "GH_TOKEN": token} if token else None
    result = subprocess.run(argv, capture_output=True, env=env)
    data = json.loads(result.stdout or b"{}") if not result.returncode else {}
    if result.returncode or data.get("errors") or "data" not in data:
        raise OSError(f"gh api graphql: {data.get('errors') or result.stderr.decode('utf-8', 'replace').strip()}")
    return data["data"]


def review_fields(body):
    """The `## Review` fields enqueue reads, each from exactly one `name: value` line.

    None: no line, or one line left blank as the PR template has it. "": two lines, so neither is read."""
    lines = section(body.encode("utf-8"), "Review")
    fields = {}
    for name in ("리뷰한 head", "등급", "남은 지적"):
        at = [i for i, line in enumerate(lines) if line.startswith(f"{name}:")]
        if len(at) != 1:
            fields[name] = None if not at else ""
            continue
        value = lines[at[0]][len(name) + 1:].strip().strip("`")
        if at[0] + 1 < len(lines) and lines[at[0] + 1].startswith(("- ", "* ")):  # `*강조*` is not a list
            fields[name] = value + " (목록이 이어진다)"  # 「남은 지적: 없음」 followed by a list is not 없음
        else:
            fields[name] = value or None
    return fields


BOT_MARK = re.compile(r"<!--(?:(?!-->).)*coderabbit(?:(?!-->).)*-->\s*")  # a bot's one-line marker; findings_block skips it
OWNER_ITEM = re.compile(r"\[소유자 판단\] P1:")  # a hard PR's P1 left to the owner (POLICY §3): not 예, not 아니요


# A P2 whose handling is written down: `… (처리: #12로 옮김)` or `… (처리: 넘김, <까닭>)` at the end of the item (POLICY §3 일반).
HANDLED = re.compile(r"\(처리: *(?!<)[^()\s][^()]*\)$")


def findings_block(body, relax=False, required=False, owner=False):
    """(blocks, soft): whether the 「남은 지적」 keeps the PR from merging, and the items that print but do not.

    Only `- [Spec|Standards] P2:` items do not block (REVIEW.md: P2 is a suggestion). With relax (a hard PR whose later
    commits all carry a 재리뷰 예외, POLICY §5) `P1` items do not block either. With owner (hard PRs only, which the
    owner merges) `- [소유자 판단] P1:` items do not block: the caller reports them as 소유자 판단 대기. P0, 보안 지적, 외부 리뷰 미판정 and
    items without a recognizable severity always do. required: a missing line blocks too. A line right after the list
    that is not the next field (or the `---` or `🤖` footer line) blocks: `보안 지적(비공개 전달)` written without `- `
    is still a finding, and so is `- [Spec] P2: 보안 지적(비공개 전달)`. Blank lines and one-line HTML comments that
    contain `coderabbit` (the bot's trailing markers) are skipped first; a multi-line or other comment is stray."""
    left = review_fields(body)["남은 지적"]
    if left is None:
        return required, []
    lines = section(body.encode("utf-8"), "Review")
    items = finding_items(lines) if left == " (목록이 이어진다)" else []
    at = [i for i, line in enumerate(lines) if line.startswith("남은 지적:")]
    after = lines[at[0] + 1 + len(items):] if len(at) == 1 else []
    bot = BOT_MARK
    after = list(itertools.dropwhile(lambda line: not line.strip() or bot.fullmatch(line), after))
    stray = bool(after) and not after[0].startswith(REPORT_FIELDS + ("---", "🤖"))  # 🤖: the tool's attribution line
    if left == "없음":
        return stray, []
    soft = re.compile(r"\[(?:Spec|Standards)\] " + (r"P[12]:" if relax else "P2:") + (r"|" + OWNER_ITEM.pattern if owner else ""))
    marked = any(mark in item for item in items for mark in ("보안 지적", "외부 리뷰 미판정"))  # a marker blocks at any severity
    return stray or marked or not items or not all(soft.match(item) for item in items), items


def required_checks(repo, branch):
    """(context, app id or None) pairs that branch protection and rulesets require on the base branch."""
    need = set()
    protection = (gh_api(f"repos/{repo}/branches/{quote(branch, safe='')}").get("protection") or {})
    checks = protection.get("required_status_checks") or {}
    need |= {(c["context"], c.get("app_id")) for c in checks.get("checks") or []}
    need |= {(c, None) for c in checks.get("contexts") or [] if all(c != n for n, _ in need)}
    for rule in pages(f"repos/{repo}/rules/branches/{quote(branch, safe='')}"):
        if rule.get("type") == "required_status_checks":
            need |= {(c["context"], c.get("integration_id")) for c in rule["parameters"]["required_status_checks"]}
    return need


def sha_checks(repo, sha):
    """(check runs, commit statuses) of sha: ci_problems and bot_review_runs both read them, so read them once."""
    return (pages(f"repos/{repo}/commits/{sha}/check-runs?filter=latest", "check_runs"),
            pages(f"repos/{repo}/commits/{sha}/status", "statuses"))


def ci_problems(repo, sha, need, checks=None):
    if not need:
        return ["필수 CI가 정해져 있지 않다"]
    runs, statuses = checks or sha_checks(repo, sha)
    statuses = {s["context"]: s["state"] for s in statuses}
    problems = []
    for context, app in sorted(need, key=lambda n: (n[0], str(n[1]))):
        mine = [r for r in runs if r["name"] == context and (app in (None, -1) or (r.get("app") or {}).get("id") == app)]
        status = statuses.get(context) if app in (None, -1) else None
        if not mine and status is None:
            problems.append(f"필수 CI {context}: 결과가 없다")
            continue
        if mine:
            run = max(mine, key=lambda r: r["id"])
            if run["status"] != "completed" or run["conclusion"] not in PASSED:
                problems.append(f"필수 CI {context}: {run['conclusion'] or run['status']}")
        if status not in (None, "success"):  # a check run and a status of one name: both must pass
            problems.append(f"필수 CI {context}: {status}")
    return problems


# Claude Code's cloud sessions commit as this address. GitHub maps it to an account that cannot push here.
CLOUD_COMMIT_EMAIL = "noreply@anthropic.com"


def account_problems(repo, report, commits):
    """The author and every commit author must be able to push (Dependabot PRs: dependabot[bot] only).

    A commit made by a cloud session (CLOUD_COMMIT_EMAIL) is not held to that: the PR is not a fork and its author
    can push, so the person who pushed the branch can push. The address is as easy to claim as any other commit
    email, so this check says who the commit is credited to, not who pushed it."""
    allowed = {}

    def can_push(login):
        if login not in allowed:
            allowed[login] = (login == BOT if report["author"] == BOT else
                              gh_api(f"repos/{repo}/collaborators/{quote(login, safe='')}/permission")
                              .get("permission") in ("admin", "write"))
        return allowed[login]
    problems = [] if can_push(report["author"]) else [f"작성자 {report['author']}에게 쓰기 권한이 없다"]
    for commit in commits:
        if report["author"] != BOT and (((commit.get("commit") or {}).get("author") or {}).get("email") or "").lower() == CLOUD_COMMIT_EMAIL:
            continue  # not on a Dependabot PR: there every commit has to be Dependabot's
        login = (commit.get("author") or {}).get("login")
        if not login:
            problems.append(f"커밋 {commit['sha'][:7]}의 작성자를 GitHub 계정으로 알 수 없다")
        elif not can_push(login):
            problems.append(f"커밋 {commit['sha'][:7]}의 작성자 {login}에게 쓰기 권한이 없다")
    return problems


def is_bot(user):
    """GitHub App accounts: type Bot, or a login ending in [bot] (people cannot use [ ] in a login)."""
    return (user or {}).get("type") == "Bot" or ((user or {}).get("login") or "").endswith("[bot]")


def changes_requested(reviews):
    """People whose last review state is CHANGES_REQUESTED. Comments do not change a state; bots are left out."""
    last = {}
    for review in sorted(reviews, key=lambda r: r.get("submitted_at") or ""):
        user = review.get("user") or {}
        if not is_bot(user) and review.get("submitted_at") and review.get("state") != "COMMENTED":
            last[user.get("login") or "ghost"] = review["state"]
    return sorted(login for login, state in last.items() if state == "CHANGES_REQUESTED")


def enqueue_traffic(comment):
    """The `/enqueue <sha>` request (that line and at most the signature, so a finding cannot hide in it) or the workflow's answer to one."""
    body = (comment.get("body") or "").strip()
    return bool(ENQUEUE_COMMENT.fullmatch(body)
                or (body.startswith("<!-- baseline-enqueue:") and (comment.get("user") or {}).get("login") == ACTIONS_BOT))


def external_reviews(repo, number, reported, reviews, settled=frozenset(), comments=None):
    """Reviews and comments written after the review report, or edited by a person after it: nobody judged them.

    An edit to a bot's comment does not count: CodeRabbit rewrites its summary comment after every body edit,
    so the report could never come last (#215). Its line findings arrive as new reviews and comments, but the
    summary's pre-merge checks are re-scored in place, and REST does not say who edited a comment.
    A bot's reply in a thread already resolved (settled: ids of the replies, never a thread's first comment) does
    not count either, nor a bot review holding only such replies: CodeRabbit answers the reviewer's judgment after
    the report, each answer its own review (#216). A thread's first comment always counts, so resolving a new
    thread does not hide its finding. shortcut: a new finding a bot posts as a reply inside a resolved thread goes
    unseen; reopen such threads if that happens. comments: (line comments, issue comments) the caller already read."""
    line_comments, issue_comments = comments or (pages(f"repos/{repo}/pulls/{number}/comments"),
                                                 pages(f"repos/{repo}/issues/{number}/comments"))
    by_review = {}
    for c in line_comments:
        by_review.setdefault(c.get("pull_request_review_id"), []).append(c.get("id") in settled)
    items = [(r.get("submitted_at"), r) for r in reviews
             if not (is_bot(r.get("user")) and not (r.get("body") or "").strip()  # a review body is a finding
                     and by_review.get(r.get("id")) and all(by_review[r.get("id")]))]
    for path, found in (("pulls", line_comments), ("issues", issue_comments)):
        for c in found:
            if is_bot(c.get("user")) and path == "pulls" and c.get("id") in settled:
                continue
            if path == "issues" and enqueue_traffic(c):  # the cloud's request and the workflow's answer hold no finding
                continue
            if path == "issues" and (c.get("user") or {}).get("login") == ACTIONS_BOT \
                    and (c.get("body") or "").startswith(("<!-- claude-review-state:v1 ", "<!-- merge-queue-dequeued:v1 -->\n")):
                # the claude-review workflow's state comment and the merge-queue-dequeued workflow's notice (the
                # marker is the whole first line) hold no finding (claude[bot]'s tracking comment may)
                continue
            if path == "issues" and bot_notice(c):
                continue  # "review skipped", "rate limit": the bot says it did not review, so there is nothing to judge
            # shortcut: a finding added only by editing a bot's old comment (by the bot, or by a person with
            # write access) goes unseen, e.g. a pre-merge check turning red; count those edits if that happens.
            items.append((c["created_at"] if is_bot(c.get("user")) else max(c["created_at"], c.get("updated_at") or ""), c))
    return sorted({(item.get("user") or {}).get("login") or "ghost" for at, item in items if at and at > reported})


HAND_WRITTEN = "(Review 칸은 손으로 쓰지 않고 `review-report`로 쓴다)"
BOT_REVIEW = "coderabbit"  # shortcut: the check's name is matched, not its app id (not checked against the app's docs)
BOT_WAIT = timedelta(minutes=15)  # a bot review running longer than this is no longer waited for
CROSS_WAIT = timedelta(minutes=30)  # a cross-family review app silent this long after the ask has failed (POLICY §3)
# A bot's own status notice (review skipped, rate limit) holds no finding. The first marker is read from a real
# comment (2026-11-29); the second is from memory and not confirmed.
BOT_NOTICE = re.compile(r"<!-- This is an auto-generated comment: (?P<why>skip review|rate limited) by coderabbit\.ai -->")


def bot_notice(comment):
    """Why a bot's status notice says it did not review ("skip review", "rate limited"), or None for any other comment."""
    found = is_bot(comment.get("user")) and BOT_NOTICE.search(comment.get("body") or "")
    return found.group("why") if found else None


def parse_time(text):
    try:
        return datetime.strptime(text or "", "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def bot_review_runs(repo, sha, checks=None):
    """[(name, state, since)] of the CodeRabbit check runs and commit statuses of sha. state: 진행 중, 통과, 건너뜀, 리뷰 없음, 실패.

    A skipped or neutral check (auto review off, rate limit) is not a review: it never counts as 통과."""
    found = []
    runs, statuses = checks or sha_checks(repo, sha)
    for run in runs:
        if BOT_REVIEW in (run.get("name") or "").lower():
            found.append((run["name"], "진행 중" if run.get("status") != "completed"
                          else "건너뜀" if run.get("conclusion") == "skipped"
                          else "리뷰 없음" if run.get("conclusion") == "neutral"  # the bot did not review (seen on a rate limit)
                          else "통과" if run.get("conclusion") in PASSED else "실패", parse_time(run.get("started_at"))))
    for status in statuses:
        if BOT_REVIEW in (status.get("context") or "").lower():
            found.append((status["context"], {"pending": "진행 중", "success": "통과"}.get(status.get("state"), "실패"),
                          parse_time(status.get("created_at"))))
    return found


def waiting_for_bot(runs, now=None):
    """The bot reviews that are still worth waiting for: running, and started less than BOT_WAIT ago.

    No start time: not waited for, since nothing says when the wait would end."""
    now = now or datetime.now(timezone.utc)
    return [name for name, state, since in runs if state == "진행 중" and since is not None and now - since < BOT_WAIT]


BOT_REQUEST = re.compile(r"^\s*@coderabbitai\s+(?:full\s+)?review\s*$", re.MULTILINE | re.IGNORECASE)
# A run that passed, is running, did not review (neutral) or failed shows the bot was asked (a request by checkbox
# leaves no comment): only a missing or skipped check can mean nobody asked. A failure (a free plan's limit) never holds the PR.
BOT_RAN = ("통과", "진행 중", "리뷰 없음", "실패")


def bot_review_requested(comments):
    """True when a person asked the bot for a review (a PR comment line `@coderabbitai review`)."""
    return any(BOT_REQUEST.search(c.get("body") or "") for c in comments if not is_bot(c.get("user")))


def open_review_threads(repo, number, comments=None, node=None):
    """[(first comment id, path, line, login, comment URL)] of the review threads not resolved yet.

    The comment text is left out: it is written by anyone and this output is read by an agent."""
    if os.environ.get("CLAUDE_CODE_REMOTE") == "true":  # the proxy blocks GraphQL: its REST route for threads
        resolved = {cid: t["resolved"] for t in gh_api(f"repos/{repo}/pulls/{number}/ccr/review_threads") for cid in t["comment_ids"]}
    else:  # node: PR_QUERY's pullRequest the caller already read
        owner, name = repo.split("/")
        threads = (node or gh_graphql(PR_QUERY, owner=owner, name=name, number=int(number))["repository"]["pullRequest"])["reviewThreads"]
        if threads["totalCount"] > len(threads["nodes"]):  # first:100 only: do not call a PR ready on a partial list
            raise OSError(f"리뷰 스레드가 {threads['totalCount']}개라 처음 {len(threads['nodes'])}개만 읽었다. GitHub 화면에서 본다")
        resolved = {c["databaseId"]: t["isResolved"] for t in threads["nodes"] for c in t["comments"]["nodes"]}
    comments = pages(f"repos/{repo}/pulls/{number}/comments") if comments is None else comments
    firsts = [c for c in comments if not c.get("in_reply_to_id")]
    unknown = [c["id"] for c in firsts if c["id"] not in resolved]
    if unknown:  # a cut-off thread list would count these as resolved: do not call the PR ready on it
        raise OSError(f"스레드 목록에 없는 리뷰 댓글이 {len(unknown)}개다(목록이 잘렸을 수 있다). GitHub 화면에서 본다")
    return [(c["id"], c.get("path"), c.get("line") or c.get("original_line"), (c.get("user") or {}).get("login") or "ghost",
             c.get("html_url") or "")
            for c in firsts if resolved[c["id"]] is False]


def cmd_review_status(args):
    """Read only: what is left before the PR can be called ready to merge (POLICY §3). 0 when nothing is left.

    A bot review that fails, never starts or runs longer than BOT_WAIT never holds the PR (a free plan's limit)."""
    try:
        repo, number = pr_target(args.pr, args.remote)
        snap, report = checked_preflight(repo, number, args.remote)
        head, pr = report["head"], snap.pr  # pr: preflight's last read, at this head and base; moved() below reads again
        node = None if os.environ.get("CLAUDE_CODE_REMOTE") == "true" else gh_graphql(  # the proxy blocks GraphQL
            PR_QUERY, owner=repo.split("/")[0], name=repo.split("/")[1], number=int(number))["repository"]["pullRequest"]
        checks, line_comments = sha_checks(repo, head), pages(f"repos/{repo}/pulls/{number}/comments")
        runs, threads = bot_review_runs(repo, head, checks), open_review_threads(repo, number, line_comments, node)
        ci = ci_problems(repo, head, required_checks(repo, report["base_branch"]), checks)
        reviews = pages(f"repos/{repo}/pulls/{number}/reviews")
        blocked = changes_requested(reviews)
        issue_comments = pages(f"repos/{repo}/issues/{number}/comments")
        commits = snap.commits()
        shas = {c["sha"] for c in commits}
        crossed, failed, earlier = cross_counted(head, shas, issue_comments, reviews)  # a failed app is not counted (POLICY §3)
        fields = review_fields(pr.get("body") or "")
        grade = pr_grade(report, fields)
        reported, extra = fields["리뷰한 head"], None  # extra: the commits after the reviewed head (POLICY §5 exception check below)
        docs = None  # easy PRs: why the commits after the reviewed head are not docs only; None counts as reviewed (POLICY §5)
        same = grade in FULL_REVIEW and reported != head and snap.same_change(reported)
        if same:  # POLICY §5: only merges of the base branch came after the review, so the review stands at head
            same, reported = reported, head
        if grade in FULL_REVIEW and reported != head:
            extra, _ = snap.compare(reported)
        if grade == "쉬움" and reported != head:
            docs = docs_after_review(snap, reported)
        requested, bot_config = False, False
        if grade in FULL_REVIEW and not any(state in BOT_RAN for _, state, _ in runs):
            bot_config = snap.read(report["base"], ".coderabbit.yaml") is not None
            requested = bot_review_requested(issue_comments)
        moved = snap.moved()  # read again after the last call: a push during the reads above is caught too
        last = snap.pr
        if last["head"]["sha"] != head:
            raise OSError(f"실행 중에 head가 {last['head']['sha']}로 바뀌었다. 다시 실행한다")
        if moved or last["base"]["ref"] != report["base_branch"]:
            raise OSError(f"실행 중에 base가 {last['base']['ref']}로 바뀌었다({last['base']['sha']}). 다시 실행한다")
        if (last.get("body") or "") != (pr.get("body") or ""):
            raise OSError("실행 중에 PR 본문이 바뀌었다. 다시 실행한다")
        pr = last  # its state and draft are the latest
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        print(f"review-status: 실행 실패: {error}", file=sys.stderr)
        return 2
    show = lambda text: text if str(text).isprintable() else json.dumps(text)  # noqa: E731
    left, notes, covered = list(ci), [], False  # covered: every commit after the reviewed head has a 재리뷰 예외 line
    if same:
        notes.append(f"리뷰한 head {show(same)} 뒤 PR 자신의 변경(diff 줄)이 같다. 지금 head를 리뷰한 것으로 본다. 재리뷰 예외 줄은 필요 없다")
    if pr["state"] != "open":
        left.append("PR이 열려 있지 않다(닫혔거나 병합됐다)")
    if pr.get("draft"):
        left.append("draft PR이다. 리뷰를 맡길 준비가 되면 ready로 바꾼다")
    if blocked:
        left.append("사람의 변경 요청이 남아 있다: " + ", ".join(blocked))
    heard, wait = cross_heard_on(head, issue_comments, reviews), int(CROSS_WAIT.total_seconds() // 60)
    for app, sha, cid, state in earlier:  # POLICY §3: an app asked on an earlier head counts for the PR; never blocks
        said = f"다른 모델 패밀리 리뷰({app})를 앞 head {sha[:7]}에 요청했다(표시 댓글 {cid}): "
        if state in ("실패", "무응답") and app in crossed:  # the same app answered on another head: it counts there
            notes.append(said + f"이 head에서는 {'실패했다' if state == '실패' else f'{wait}분 안에 답이 없었다'}. "
                         f"이 PR의 리뷰로 센다({crossed[app]}). 다른 앱을 부르지 않는다(POLICY §3)")
            continue
        notes.append(said + {
            "완료": "끝났다. 이 PR의 리뷰로 센다. 뒤 커밋은 소유자가 diff로 본다. 다시 부르지 않는다",
            "대기": f"요청한 지 {wait}분 안이다. 이 PR의 리뷰로 센다. 기다리되 막지 않는다. 다시 부르지 않는다",
            "실패": "실패했다. 세지 않는다. 다음 순서의 앱을 지금 head에 `cross-review`로 부를 수 있다",
            "무응답": f"{wait}분이 넘도록 끝나지 않았다(진행 중에 멈췄거나 답이 없다). 실패로 보고 세지 않는다. "
                    "다음 순서의 앱을 지금 head에 `cross-review`로 부를 수 있다"}[state] + "(POLICY §3)")
    for app in sorted(failed - {app for app, _, _, _ in earlier}):
        notes.append(f"다른 모델 패밀리 리뷰({app})가 이 head에서 실패했거나 요청한 지 {wait}분이 넘도록 답이 없다. 세지 않는다. "
                     "다음 순서의 앱을 `cross-review`로 부를 수 있다(POLICY §3)")
    for app in sorted({app for app, _ in cross_marks_on(head, issue_comments)} - heard - failed):  # never holds the PR
        notes.append(f"다른 모델 패밀리 리뷰({app})를 이 head에 요청했고 앱 리뷰가 아직 없다. 요청한 지 "
                     f"{wait}분 안이면 기다린다. 넘도록 답이 없으면 실패로 보고 다음 순서 앱을 지금 head에 "
                     "`cross-review`로 부른다. 쓸 수 있는 앱을 다 썼을 때만 「외부 리뷰 판정」에 "
                     "「다른 회사 모델 리뷰 없음: <이유>」를 적는다. 막지 않는다")
    active_crossed = ({a: h for a, h in crossed.items() if a not in cross_failed_on(head, issue_comments, reviews)}
                      if grade == "일반" else crossed)
    if len(active_crossed) > 1:
        left.append("다른 모델 패밀리 리뷰가 이 PR에 둘 이상이다: " + ", ".join(f"{app}({how})" for app, how in sorted(active_crossed.items()))
                    + ". PR마다 앱 하나만 `cross-review`로 부른다(POLICY §3)")
    if grade in FULL_REVIEW:  # POLICY §3: a reviewer of an implementer's family needs a review app or the 「없음」 line
        lines = section((pr.get("body") or "").encode("utf-8"), "Review")
        none_line = has_no_cross_reason(lines)
        families = implementation_families(commits, lines)
        known, whole = set().union(*(f for f in families if f)), all(families)  # whole: cmd_cross_review's rule
        reviewer = reviewer_family(lines)
        if reviewer is None or not whole:
            notes.append("리뷰어나 구현자의 모델 패밀리를 알 수 없다(Review 칸 「리뷰한 모델」이나 커밋 trailer에서 가리지 못했다). "
                         "막지 않는다(POLICY §3)")
        elif reviewer in known and not crossed and not none_line:
            left.append(f"리뷰어의 모델 패밀리({reviewer})가 구현자 패밀리와 같은데 이 PR에 다른 모델 패밀리 리뷰 앱이 없다. "
                        "남은 첫 앱을 `cross-review`로 부르거나, 쓸 수 있는 앱을 다 썼으면 「외부 리뷰 판정」에 "
                        "「다른 회사 모델 리뷰 없음: <이유>」를 적는다(POLICY §3)" + HAND_WRITTEN)
        if none_line:
            asked = {app for sha in cross_pr_heads(head, shas, issue_comments) for app, _ in cross_marks_on(sha, issue_comments)}
            unasked = [app for app, (f, _, _, _) in CROSS_APPS.items() if f not in known and app not in asked | set(crossed) | failed]
            if unasked:
                notes.append("「다른 회사 모델 리뷰 없음」이 적혀 있는데 이 PR에서 아직 부르지 않은 앱이 있다: " + ", ".join(unasked)
                             + ". 설치되지 않았거나 쓸 수 없는 앱이면 이유에 적는다. 막지 않는다(POLICY §3)")
    print(f"review-status: {repo}#{number} head {head} 등급 {grade}")
    if runs:
        # The bot edits an old comment into a notice too: the notice updated last says why there was no review.
        latest = max((c for c in issue_comments if bot_notice(c)), default=None,
                     key=lambda c: c.get("updated_at") or c.get("created_at") or "")
        limited = latest is not None and bot_notice(latest) == "rate limited"
        print("CodeRabbit: " + ", ".join(f"{name} {state}" + ("(한도 초과)" if state == "리뷰 없음" and limited else "") for name, state, _ in runs))
    else:
        print("CodeRabbit: 이 head에 check가 없다(자동 리뷰가 꺼져 있고 요청하지 않았으면 정상이다)")
    if waiting_for_bot(runs):
        left.append(f"CodeRabbit이 아직 리뷰 중이다. 시작한 지 {int(BOT_WAIT.total_seconds() // 60)}분 안이면 기다린다. 10분 뒤에 다시 본다")
    elif any(state == "진행 중" for _, state, _ in runs):
        notes.append("CodeRabbit이 15분 넘게 끝나지 않았거나 시작 시각을 알 수 없다. 기다리지 않는다")
    if any(state == "실패" for _, state, _ in runs):
        notes.append("CodeRabbit이 실패로 끝났다(무료 계정 한도일 수 있다). 막지 않는다")
    if any(state == "리뷰 없음" for _, state, _ in runs):
        notes.append("CodeRabbit이 리뷰하지 않았다(한도 초과일 수 있다). 막지 않는다. 리뷰 없이 병합 준비여도 봇 리뷰를 거친 것은 아니다")
    if grade in FULL_REVIEW and not any(state in BOT_RAN for _, state, _ in runs):
        if bot_config and not requested:  # .coderabbit.yaml turns the automatic review off: the bot runs only when asked
            left.append(f"{grade} PR인데 CodeRabbit 리뷰 요청이 없다. `python3 -I .baseline/baseline.py bot-review <PR>`로 "
                        "`@coderabbitai review` 한 줄을 한 번 단다(POLICY §3)")
        else:
            notes.append("CodeRabbit이 이 head를 리뷰하지 않았다(check가 없거나 건너뜀). 요청했는데도 리뷰가 없으면 "
                         "봇이 막힌 것이다. 기다리지 않는다")
    print(f"열린 리뷰 스레드: {len(threads)}개")
    for cid, path, line, login, url in threads:
        print(f"  댓글 {cid} {show(path)}:{line} {show(login)} {url}".rstrip())
    if threads:
        left.append("열린 스레드가 있다. 판정마다 `review-report <PR> --file <git rev-parse --git-path baseline-review.md가 출력한 경로> --thread "
                    f"{threads[0][0]}=<판정>`(판정한 스레드마다 `--thread`를 더한다)으로 답하고 해결한다")
    if grade == "문서":
        print("Review 칸: 문서 등급이라 필요 없다")
    else:
        if grade == "쉬움" and reported != head and docs is None:
            print(f"Review 칸의 리뷰한 head: 다름({show(reported)}). 그 뒤 커밋이 문서만 바꿨거나 PR 자신의 변경이 같아 "
                  "지금 head를 리뷰한 것으로 본다(POLICY §5)")
        else:
            print("Review 칸의 리뷰한 head: " + ("일치" if reported == head else "비어 있음" if not reported else f"다름({show(reported)})"))
        if reported != head and docs is not None:
            left.append(f"Review 칸의 「리뷰한 head」가 지금 head가 아니다({show(docs)}). 리뷰한 뒤 `review-report`로 쓴다" + HAND_WRITTEN)
        elif reported != head and grade != "쉬움":
            if extra is not None:  # POLICY §5: after the review only docs changed or the reported findings were fixed
                named = excepted(extra, exception_reasons(section((pr.get("body") or "").encode("utf-8"), "Review")))
                missing = [sha[:7] for sha in extra if sha not in named]
                if missing:  # the tool cannot judge the exception, but the commit and its reason must be written down
                    left.append("리뷰한 head 뒤 커밋의 `재리뷰 예외:` 줄이 Review 칸에 없다: " + ", ".join(missing)
                                + ". POLICY §5의 재리뷰 예외(문서뿐이거나 지적을 그대로 고침)이면 `review-report <PR> --exception "
                                + f"{missing[0]}=<까닭>`으로 쓴다(커밋마다 `--exception`을 더한다)")
                else:
                    covered = True
                    notes.append(f"리뷰한 head 뒤에 커밋이 있고 Review 칸에 적혀 있다. 재리뷰 예외인지 소유자가 `git diff {reported}..{head}`로 본다")
            else:
                left.append("Review 칸의 「리뷰한 head」가 지금 head가 아니다. 리뷰한 뒤 `review-report`로 쓴다" + HAND_WRITTEN)
        if grade == "쉬움" and fields["등급"] is None:  # the same rules as enqueue: an easy PR needs the field and 「없음」
            left.append("Review 칸에 「등급」이 없다" + HAND_WRITTEN)
    # enqueue checks these for every grade, docs included
    if fields["등급"] is not None and fields["등급"] not in GRADES:
        left.append(f"Review 칸의 「등급」이 {'·'.join(GRADES)} 중 하나가 아니다" + HAND_WRITTEN)
    left += body_problems(pr.get("body"), report)
    if grade in ("쉬움", "일반"):  # the same check as enqueue: a review nobody judged after the report
        if node is None:
            notes.append("클라우드는 본문 수정 시각을 읽지 못해 보고 뒤의 외부 리뷰를 판정하지 않는다. enqueue workflow가 판정한다")
        else:
            try:
                late = late_external_reviews(repo, number, node, reviews, (line_comments, issue_comments))
            except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
                print(f"review-status: 실행 실패: {error}", file=sys.stderr)
                return 2
            if late:
                left.append("리뷰 보고 뒤의 판정하지 않은 외부 리뷰: " + ", ".join(late))
    blocks, soft = findings_block(pr.get("body") or "", covered, grade == "쉬움", grade in FULL_REVIEW)
    owner = [] if blocks else [item for item in soft if OWNER_ITEM.match(item)]
    if blocks:
        left.append("Review 칸의 「남은 지적」이 「남은 지적: 없음」 한 줄이 아니다(막지 않는 지적 P2"
                    + (", 재리뷰 예외가 덮은 P1" if covered else "") + (", 어려움 PR의 `[소유자 판단] P1`" if grade in FULL_REVIEW else "")
                    + "뿐인 목록도 아니다). 고친 뒤 `review-report`로 다시 쓴다" + HAND_WRITTEN)
    elif len(soft) > len(owner):
        notes.append(f"「남은 지적」에 막지 않는 지적이 {len(soft) - len(owner)}개 있다(P2는 개선 제안이다. 재리뷰 예외가 덮은 P1은 소유자가 diff로 고쳤는지 본다)")
    for note in notes:
        print(f"알림: {note}")
    print("병합 준비: " + ("아니요" if left else "소유자 판단 대기" if owner else "예"))
    if grade == "일반" and not left and not owner:  # ready like a hard PR; who queues it is another question
        why = ordinary_problems(snap, fields, pr.get("body") or "", commits, reviews, issue_comments)
        print("큐에 넣는 사람: " + ("소유자(GitHub 화면)" if why else f"에이전트(`enqueue {number} {head}`)"))
        for item in why:
            print(f"  - 에이전트가 넣지 못하는 까닭: {show(item)}")
    for item in left:
        print(f"  - {show(item)}")
    if owner and not left:  # POLICY §3: the owner decides these, reads the diff and merges; the session reports this state
        print(f"  소유자가 판단할 지적(리뷰한 head {show(reported)}" + (f", 뒤 커밋은 `git diff {show(reported)}..{head}`" if reported != head else "") + "):")
        for item in owner:
            print(f"  - {show(item)}")
    return 1 if left or owner else 0


# The cross-family review apps in priority order (POLICY §3): app -> (family, trigger, bot login, efforts below the top one).
# Bugbot's model is set in Cursor and not seen here: it is taken as xai (the owner sets Grok there). Its effort is only
# recorded in the marker:
# shortcut: the trigger comment does not set Bugbot's effort (unverified whether a comment can); set it in Cursor too.
CROSS_APPS = {"claude": ("anthropic", "@claude review", "claude[bot]", ()),
              "codex": ("openai", "@codex review", "chatgpt-codex-connector[bot]", ()),
              "gemini": ("google", "/gemini review", "gemini-code-assist[bot]", ()),
              "cursor": ("xai", "@cursor review", "cursor[bot]", ("low", "default"))}
CROSS_TOP_EFFORT = {"cursor": "high"}
CROSS_MARK = re.compile(r"<!-- baseline:cross-review head=([0-9a-f]{40}) app=(\w+)[^>]*-->")
# Model families, read only from model names and session links in commit trailers (not the message text, which may
# name an app it is about, nor email domains or the author, whose names may be a person's). A trailer from a bot,
# Cursor or Grok Build without a model name leaves the family unknown.
FAMILY_SIGNS = {"anthropic": re.compile(r"\bclaude(?:-|\s+(?:opus|sonnet|haiku|fable|mythos|code)\b)|claude\.ai/", re.I),
                "openai": re.compile(r"\bgpt-|\bcodex\b|chatgpt\.com/codex", re.I),
                "google": re.compile(r"\bgemini\b", re.I),
                "xai": re.compile(r"\bgrok[\s-]*\d", re.I)}
MULTI_FAMILY_TOOL = re.compile(r"cursor|grok build", re.I)
TRAILER = re.compile(r"^(?:co-authored-by|generated-by|assisted-by|made-with|[\w-]*-session):.*$", re.I | re.M)
EMAIL = re.compile(r"<[^<>\s]*@[^<>\s]*>|\S+@\S+")


def commit_families(commit):
    """The model families that wrote a PR commit (a REST pulls/<n>/commits item). None when a bot, Cursor or
    Grok Build wrote it and no model name shows the family. A commit with no model name or session link adds none."""
    info = commit.get("commit") or {}
    who = info.get("author") or {}
    trailers = "\n".join(EMAIL.sub("", line) for line in TRAILER.findall(info.get("message") or ""))
    families = {f for f, sign in FAMILY_SIGNS.items() if sign.search(trailers)}
    tool = MULTI_FAMILY_TOOL.search(trailers + "\n" + (who.get("name") or ""))
    bot = is_bot(commit.get("author")) or (who.get("name") or "").endswith("[bot]")
    return None if (tool or bot) and not families else families


def implementation_families(commits, review_lines):
    """Read implementation families after excluding the reviewer's named fix commits (POLICY §3)."""
    fixes = [i for i, line in enumerate(review_lines) if line.startswith("고친 것:")]
    recorded = (itertools.takewhile(lambda line: line.startswith(REVIEW_FIX_FIELD), review_lines[fixes[0] + 1:])
                if len(fixes) == 1 else ())
    reviewed_fixes = {line[len(REVIEW_FIX_FIELD):].strip() for line in recorded}
    families = [(commit["sha"], commit_families(commit)) for commit in commits]
    implementers = [models for sha, models in families if sha not in reviewed_fixes or len(models or ()) != 1]
    return implementers or [models for _, models in families]


def ordinary_problems(snap, fields, body, commits, reviews, comments):
    """Why an agent may not queue a 일반 PR (POLICY §3). The owner then queues it like a hard PR.

    No person reads this diff, so nothing here rests on 「the owner sees it」: no 재리뷰 예외, no P2 without a written
    handling, and at this very head both the independent reviewer's report and a review by an app of a model family other
    than the implementer's. The report is text the PR's session can write; the app's account it cannot. CodeRabbit is an
    optional bot, not an independent review: it never counts. An app's review of an earlier commit does not count: the
    real change may have come after it. The Claude app does not count: its state comment is written by
    github-actions[bot], as any workflow can."""
    why = []
    if not ordinary_on(snap.read(snap.base, "AGENTS.md")):
        why.append(f"base의 AGENTS.md에 `{ORDINARY_STANDING}` 줄이 없다")
    if fields["등급"] != "일반":
        why.append("리뷰 보고의 「등급」이 일반이 아니다")
    if fields["리뷰한 head"] != snap.head:
        why.append("리뷰 보고의 「리뷰한 head」가 지금 head가 아니다(일반 등급은 재리뷰 예외를 받지 않는다)")
    blocks, soft = findings_block(body, required=True)
    waiting = [item for item in soft if not (m := HANDLED.search(item.strip())) or "소유자" in m[0]]
    if blocks or waiting:
        why.append("「남은 지적」에 처리를 적지 않았거나 소유자가 정할 항목이 있다(P2 끝에 `(처리: <Issue 번호나 넘기는 까닭>)`을 적는다)")
    families = implementation_families(commits, section(body.encode("utf-8"), "Review"))
    if not families or not all(families):
        why.append("구현자의 모델 패밀리를 알 수 없다(커밋 trailer에 모델 이름이 없다)")
    elif not {CROSS_APPS[app][0] for app in cross_heard_on(snap.head, comments, reviews) - {"claude"}} - set().union(*families):
        why.append("지금 head를 리뷰한 다른 모델 패밀리 앱이 없다(`cross-review`로 부른다. 리뷰 봇의 리뷰는 세지 않는다)")
    return why


NO_CROSS = re.compile(r"(?:[-*] )?다른 회사 모델 리뷰 없음:\s*(\S.*)")


def has_no_cross_reason(lines):
    """Whether the Review section's one 「외부 리뷰 판정」 field gives a reason why no app reviewed (POLICY §3)."""
    field = "외부 리뷰 판정:"
    starts = [i for i, line in enumerate(lines) if line.startswith(field)]
    if len(starts) != 1:
        return False
    at = starts[0]
    boundary = REPORT_FIELDS + ("---", "🤖", "<!--", "```", "~~~")
    rest = itertools.takewhile(lambda line: not line.startswith(boundary), lines[at + 1:])
    for line in itertools.chain((lines[at][len(field):].lstrip(),), rest):
        match = NO_CROSS.fullmatch(line)
        if not match:
            continue
        reason = match[1].strip().strip("`*_'\"‘’“”「」").strip()
        if reason and reason != "<이유>":
            return True
    return False


def reviewer_family(lines):
    """The model family of the Review section's one 「리뷰한 모델」 line (lines: section(body, "Review")), read with the
    commit trailers' FAMILY_SIGNS. None: no line, two lines, or not exactly one family named."""
    found = [line for line in lines if line.startswith("리뷰한 모델:")]
    families = {f for f, sign in FAMILY_SIGNS.items() if len(found) == 1 and sign.search(found[0])}
    return families.pop() if len(families) == 1 else None


# Apps that answer with a state comment (Codex when it has no findings; the claude-review workflow always, because
# its review is a tracking comment): app -> (pattern, login that writes it). Both carry {"code_review": {"commit_sha", "status"}}.
STATE_COMMENTS = {"codex": (re.compile(r"<!-- codex-review-state:v1 (\{.*?\}) -->", re.S), CROSS_APPS["codex"][2]),
                  "claude": (re.compile(r"<!-- claude-review-state:v1 (\{.*?\}) -->", re.S), ACTIONS_BOT)}


def state_comment_apps(head, comments, status):
    """{app: what shows it} of the apps whose bot comment holds a state JSON naming the full head with this
    code review status (completed or failed). Only the writing login's comments count."""
    found = {}
    for app, c in state_comments(head, comments, status):
        found.setdefault(app, f"댓글 {c.get('id')}")
    return found


def state_comments(head, comments, status):
    """(app, comment) of each app bot comment that holds a state JSON naming the full head with this status."""
    for c in comments:
        for app, (pattern, bot) in STATE_COMMENTS.items():
            if (c.get("user") or {}).get("login") != bot:
                continue
            for state in pattern.finditer(c.get("body") or ""):
                try:
                    review = json.loads(state[1]).get("code_review")
                except (ValueError, AttributeError):
                    continue
                if isinstance(review, dict) and review.get("commit_sha") == head and review.get("status") == status:
                    yield app, c


def cross_bot_reviews(head, reviews):
    """(app, review) of each review of head by an app's bot."""
    return [(app, r) for r in reviews for app, (_, _, bot, _) in CROSS_APPS.items()
            if r.get("commit_id") == head and (r.get("user") or {}).get("login") == bot]


def cross_heard_on(head, comments, reviews):
    """The apps that answered head: an app bot's review of head or a completed state comment."""
    return {app for app, _ in cross_bot_reviews(head, reviews)} | set(state_comment_apps(head, comments, "completed"))


def cross_answer_times(head, comments, reviews):
    """{app: the earliest time it answered head, or None}: its bot's review of head (submitted_at), or a state comment
    completed for head (updated_at: the app edits it from running to completed). None: no answer has a readable time."""
    found = {}
    answers = [(app, r.get("submitted_at")) for app, r in cross_bot_reviews(head, reviews)]
    answers += [(app, c.get("updated_at") or c.get("created_at")) for app, c in state_comments(head, comments, "completed")]
    for app, at in answers:
        at, was = parse_time(at), found.get(app)
        found[app] = at if was is None else was if at is None else min(at, was)
    return found


def cross_marks_on(head, comments):
    """[(app, comment)] of the `cross-review` markers naming head. Markers count only in comments by OWNER, MEMBER or
    COLLABORATOR, the same rule enqueue.yml applies to /enqueue."""
    return [(mark[2], c) for c in comments if c.get("author_association") in ("OWNER", "MEMBER", "COLLABORATOR")
            for mark in CROSS_MARK.finditer(c.get("body") or "") if mark[1] == head and mark[2] in CROSS_APPS]


# shortcut: this wording is matched as seen in minjunkim-labs/repo-baseline#401 (2026-12-10); if it changes, the 30-minute silence rule still
# fails the app, so match the new wording only when waiting that long hurts. The full sentence, not the bare phrase:
# the bot's own summary of a PR may quote "daily quota limit".
GEMINI_QUOTA = re.compile(r"you have reached your daily quota limit", re.I)


def gemini_quota_on(head, comments):
    """{"gemini"} when its bot posted the daily quota warning CROSS_WAIT or less after a gemini marker on head, else set().
    The warning names no commit, so only its time ties it to the ask; one posted before the ask does not count."""
    bot = CROSS_APPS["gemini"][2]
    warned = [parse_time(c.get("created_at")) for c in comments
              if (c.get("user") or {}).get("login") == bot and GEMINI_QUOTA.search(c.get("body") or "")]
    asked = (parse_time(c.get("created_at")) for app, c in cross_marks_on(head, comments) if app == "gemini")
    return {"gemini"} if any(a and w and a <= w <= a + CROSS_WAIT for a in asked for w in warned) else set()


def cross_said_failed(head, comments):
    """The apps that said they failed on head: a failed state comment, or Gemini's daily quota warning."""
    return set(state_comment_apps(head, comments, "failed")) | gemini_quota_on(head, comments)


def cross_failed_on(head, comments, reviews, now=None, pr_marks=None):
    """The apps that failed on head and gave no review of it: a state comment says so (e.g. a usage limit), Gemini's
    daily quota warning came within CROSS_WAIT after its ask (gemini_quota_on), or the app
    was asked CROSS_WAIT or more ago and did not answer within CROSS_WAIT of the ask (missing, blocked or stuck
    running; an answer with no readable time is not in time). Once a later app in priority has a marker on the PR
    (pr_marks: [(app, comment)] of every head of the PR; head's own markers when not given), such a silent app stays
    failed even if it answers late, and a Gemini that got the quota warning stays failed whenever it answers. Any
    other answer in time is never overridden by a later marker.
    POLICY §3: the next app in priority may be asked and a failed one is not counted."""
    now = now or datetime.now(timezone.utc)
    marks, answered = cross_marks_on(head, comments), cross_answer_times(head, comments, reviews)

    def silent(app, asked):
        return asked is not None and now - asked >= CROSS_WAIT and (answered.get(app) is None or answered[app] > asked + CROSS_WAIT)
    silent = {app for app, c in marks if silent(app, parse_time(c.get("created_at")))}
    order = list(CROSS_APPS)
    quota = gemini_quota_on(head, comments)
    passed = {app for app in silent | quota if any(order.index(o) > order.index(app) for o, _ in (pr_marks or marks))}
    said = set(state_comment_apps(head, comments, "failed")) | quota
    return ((said | silent) - cross_heard_on(head, comments, reviews)) | passed


def cross_pr_heads(head, shas, comments):
    """head, then the earlier heads of the PR that a `cross-review` marker names. shas: the PR's commits. A marker
    naming any other sha (a foreign one, or a head a force-push dropped) is ignored."""
    named = (mark[1] for c in comments for mark in CROSS_MARK.finditer(c.get("body") or ""))
    return [head] + [sha for sha in dict.fromkeys(named) if sha != head and sha in shas]


def cross_earlier(heads, pr_marks, shas, comments, reviews, now=None):
    """[(app, sha, comment id, state)] of the markers on earlier heads of the PR: cross_failed_on, plus a failed state
    comment updated after the ask on any commit of the PR.
    state: 완료, 실패 (the app said so, on that head or, after the ask, on another commit of the PR: a push before the
    app ran), 무응답 (no answer within CROSS_WAIT of the ask, and none at all or a later app in priority has a marker on
    the PR), 대기 (asked less than CROSS_WAIT ago, no answer yet). heads: cross_pr_heads; pr_marks: their markers."""
    failures = [(app, parse_time(c.get("updated_at") or c.get("created_at")))
                for sha in shas for app, c in state_comments(sha, comments, "failed")]
    found = []
    for sha in heads[1:]:
        gone, heard = cross_failed_on(sha, comments, reviews, now, pr_marks), cross_heard_on(sha, comments, reviews)
        said = cross_said_failed(sha, comments)
        for app, c in cross_marks_on(sha, comments):
            asked = parse_time(c.get("created_at"))
            later = asked is not None and any(a == app and at is not None and at >= asked for a, at in failures)
            found.append((app, sha, c.get("id"), ("실패" if app in said or later else "무응답") if app in gone
                          else "완료" if app in heard else "실패" if later else "대기"))
    return found


def cross_counted(head, shas, comments, reviews, now=None):
    """({app: what shows it}, failed apps, cross_earlier): POLICY §3 counts one cross-family review app per PR.

    An app counts when it was asked or heard on head, or asked on an earlier head of the PR and not failed there
    (finished, or still within CROSS_WAIT): the commits after it are the owner's diff, so it is not asked again.
    A failed app is not counted, and is skipped on every head of the PR unless it also counts."""
    now = now or datetime.now(timezone.utc)  # one clock for this head and the earlier ones
    heads = cross_pr_heads(head, shas, comments)
    pr_marks = [m for sha in heads for m in cross_marks_on(sha, comments)]
    failed = cross_failed_on(head, comments, reviews, now, pr_marks)
    counted = {app: how for app, how in cross_reviews_on(head, comments, reviews).items() if app not in failed}
    earlier = cross_earlier(heads, pr_marks, shas, comments, reviews, now)
    for app, sha, cid, state in earlier:
        if state in ("완료", "대기"):
            counted.setdefault(app, f"앞 head {sha[:7]}의 표시 댓글 {cid}")
        else:
            failed.add(app)
    return counted, failed - set(counted), earlier


def cross_reviews_on(head, comments, reviews):
    """{app: what shows it} of the cross-family review apps asked or heard on head: a `cross-review` marker naming
    head, an app bot's review of head, or a state comment that finished head (state_comment_apps). Trigger
    lines without a marker do not count (triggers go only through it)."""
    found = {}
    for app, c in cross_marks_on(head, comments):
        found.setdefault(app, f"표시 댓글 {c.get('id')}")
    for app, r in cross_bot_reviews(head, reviews):
        found.setdefault(app, f"리뷰 {r.get('id')}")
    for app, shown in state_comment_apps(head, comments, "completed").items():
        found.setdefault(app, shown)
    return found


def cmd_cross_review(args):
    """POLICY §3: post the one cross-family review trigger of a hard PR, on its head, for the app the PR's session chose.
    It does not pick the app: it refuses any app but the first in CROSS_APPS priority whose family is not an
    implementer's and that has not failed on the PR, and refuses any app once one counts on the PR (cross_counted)."""
    family, trigger, _, efforts = CROSS_APPS[args.app]
    effort = (args.effort or "").lower()
    if effort and effort == CROSS_TOP_EFFORT.get(args.app):
        print(f"cross-review: 달지 않는다: {effort}는 {args.app}의 최상위 effort다(POLICY §3)", file=sys.stderr)
        return 1
    if effort and effort not in efforts:
        print(f"cross-review: 달지 않는다: {args.app}는 "
              + (f"effort로 {'·'.join(efforts)}만 받는다" if efforts else "effort를 고를 수 없다"), file=sys.stderr)
        return 1
    why = " ".join(args.why.split())
    if not why or "--" in why or ">" in why:  # the reason goes inside an HTML comment that CROSS_MARK ends at ">"
        print("cross-review: --why는 `--`·`>`가 없는 빈칸 아닌 한 줄이다", file=sys.stderr)
        return 2
    try:
        repo, number = pr_target(args.pr, args.remote)
        login = gh_api("user")["login"]  # fails when gh is not logged in
        snap, report = checked_preflight(repo, number, args.remote)
        head = report["head"]
        pr = snap.pr  # preflight's last read
        body = pr.get("body") or ""
        fields = review_fields(body)
        grade = pr_grade(report, fields)
        commits = snap.commits()
        families = implementation_families(commits, section(body.encode("utf-8"), "Review"))
        comments, reviews = pages(f"repos/{repo}/issues/{number}/comments"), pages(f"repos/{repo}/pulls/{number}/reviews")
        found, failed, _ = cross_counted(head, {c["sha"] for c in commits}, comments, reviews)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        print(f"cross-review: 실행 실패: {error}", file=sys.stderr)
        return 2
    if grade not in FULL_REVIEW:
        print(f"cross-review: 달지 않는다: {grade} 등급이다. 다른 모델 패밀리 리뷰는 일반·어려움 PR만 한다(POLICY §3)", file=sys.stderr)
        return 1
    if None in families:
        print("cross-review: 달지 않는다: 구현자 패밀리를 알 수 없다(봇이나 Cursor·Grok Build 커밋에 모델 표시가 없다). "
              "「다른 회사 모델 리뷰 없음: 구현자 패밀리를 알 수 없다」를 적는다", file=sys.stderr)
        return 1
    # A commit with no model sign is unknown, not a person's: an agent that adds no trailer (or only "Claude <...>")
    # would otherwise drop out of the implementers in a PR where other commits name a model.
    unsigned = sum(1 for f in families if not f)
    if bool(unsigned) != (args.implementer == "human"):
        print("cross-review: 달지 않는다: " + ("모든 커밋에 모델 표시가 있어 --implementer human을 받지 않는다" if not unsigned else
              f"구현자 패밀리를 알 수 없다(커밋 {unsigned}개의 trailer에 모델 이름이나 세션 링크가 없다). 그 커밋을 모두 사람이 "
              "썼으면 --implementer human을 준다. 아니면 「다른 회사 모델 리뷰 없음: 구현자 패밀리를 알 수 없다」를 적는다"),
              file=sys.stderr)
        return 1
    implementers = sorted(set().union(*families)) + (["human"] if unsigned else [])
    if family in implementers:
        print(f"cross-review: 달지 않는다: {args.app}의 패밀리({family})가 구현자 패밀리({', '.join(implementers)})와 같다(POLICY §3)",
              file=sys.stderr)
        return 1
    if args.app == "cursor" and pr["user"]["login"] != login:
        print(f"cross-review: 달지 않는다: Bugbot은 PR 작성자가 트리거를 다는 gh 계정({login})일 때만 부른다(작성자 {pr['user']['login']})",
              file=sys.stderr)
        return 1
    # 일반: only a review of the last head counts (ordinary_problems), so a new head may ask the same app again (max 3 rounds)
    # or fall back if it failed on head. Claude's state comment is written by github-actions[bot], so 일반 skips claude.
    shas = {c["sha"] for c in commits}
    heads = cross_pr_heads(head, shas, comments)
    pr_marks = [m for sha in heads for m in cross_marks_on(sha, comments)]
    head_failed = cross_failed_on(head, comments, reviews, pr_marks=pr_marks)
    head_active = {app: how for app, how in cross_reviews_on(head, comments, reviews).items()
                   if app not in head_failed and (grade != "일반" or app != "claude")}
    if found and (grade != "일반" or head_active):
        print("cross-review: 달지 않는다: 이 PR에 이미 다른 모델 패밀리 리뷰가 있다(PR마다 앱 하나. 앞 head에서 끝났거나 "
              "기다리는 앱도 센다. 뒤 커밋은 소유자가 diff로 본다): " + ", ".join(f"{app}({how})" for app, how in sorted(found.items())))
        return 0
    skip = (failed | head_failed | {"claude"}) if grade == "일반" else failed
    order = [app for app, (f, _, _, _) in CROSS_APPS.items() if f not in implementers and app not in skip]
    if not order:
        print("cross-review: 달지 않는다: 네 앱이 모두 안 된다(구현자 패밀리 " + ", ".join(implementers) + (
              "를 건너뛰었고, 실패한 앱: " + ", ".join(sorted(failed | head_failed)) if (failed | head_failed) else "를 건너뛰었다") + "). "
              "「다른 회사 모델 리뷰 없음: <이유>」를 적는다", file=sys.stderr)
        return 1
    if args.app != order[0]:
        print(f"cross-review: 달지 않는다: 우선순위상 이 PR의 앱은 {order[0]}이다(순서 {' → '.join(CROSS_APPS)}, "
              "구현자 패밀리와 이 PR에서 실패한 앱은 건너뛴다, POLICY §3)", file=sys.stderr)
        return 1
    if grade == "일반" and sum(1 for sha in heads for app, _ in cross_marks_on(sha, comments) if app == args.app) >= 3:
        print(f"cross-review: 달지 않는다: 일반 PR에서 같은 앱({args.app})은 최대 3라운드까지만 다시 부른다(POLICY §3)", file=sys.stderr)
        return 1
    marker = (f"<!-- baseline:cross-review head={head} app={args.app} effort={effort or '-'} "
              f"implementers={','.join(implementers)} why={json.dumps(why, ensure_ascii=False)} -->")
    body = f"{trigger}\n\n{marker}"
    if args.dry_run:
        print(f"cross-review: --dry-run이라 달지 않는다. 달 댓글:\n{body}")
        return 0
    try:
        if snap.moved(head_only=True):
            raise OSError("실행 중에 head가 바뀌었다. 다시 실행한다")
        posted = github_post(f"repos/{repo}/issues/{number}/comments", {"body": body})
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print(f"cross-review: 실행 실패: {error}", file=sys.stderr)
        return 2
    print(f"cross-review: {args.app}(`{trigger}`)를 head {head}에 요청했다(댓글 {posted.get('id')})")
    return 0


def cmd_bot_review(args):
    """POLICY §3: ask the review bot once on a hard PR with the one comment line `@coderabbitai review`. It refuses a PR
    that is not hard, and posts nothing when the PR already has a request by OWNER, MEMBER or COLLABORATOR: the bot is
    asked once per PR, not again from round 2 (a request by anyone else does not count, so nobody can block it)."""
    try:
        repo, number = pr_target(args.pr, args.remote)
        snap, report = checked_preflight(repo, number, args.remote)
        fields = review_fields(snap.pr.get("body") or "")
        grade = pr_grade(report, fields)
        asked = [c.get("id") for c in pages(f"repos/{repo}/issues/{number}/comments")
                 if c.get("author_association") in ("OWNER", "MEMBER", "COLLABORATOR") and BOT_REQUEST.search(c.get("body") or "")]
        # A checkbox request leaves no comment: a bot run on this head is the request (review-status reads it the same way).
        ran = any(state in BOT_RAN for _, state, _ in bot_review_runs(repo, report["head"]))
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        print(f"bot-review: 실행 실패: {error}", file=sys.stderr)
        return 2
    if grade not in FULL_REVIEW:
        print(f"bot-review: 달지 않는다: {grade} 등급이다. 리뷰 봇은 일반·어려움 PR만 요청한다(POLICY §3)", file=sys.stderr)
        return 1
    if asked:
        print(f"bot-review: 달지 않는다: 이 PR에 이미 요청이 있다(댓글 {asked[0]}). 리뷰 봇은 PR마다 한 번만 요청한다(POLICY §3)")
        return 0
    if ran:
        print("bot-review: 달지 않는다: 리뷰 봇이 이 head에서 이미 돌았다(체크박스 요청 등). 리뷰 봇은 PR마다 한 번만 요청한다(POLICY §3)")
        return 0
    try:
        if snap.moved(head_only=True):
            raise OSError("실행 중에 head가 바뀌었다. 다시 실행한다")
        posted = github_post(f"repos/{repo}/issues/{number}/comments", {"body": "@coderabbitai review"})
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print(f"bot-review: 실행 실패: {error}", file=sys.stderr)
        return 2
    print(f"bot-review: head {report['head']}에 `@coderabbitai review`를 달았다(댓글 {posted.get('id')})")
    return 0


def body_problems(body, report):
    """PR 본문에서 비어 있는 「완료 기준」(Summary)·「실행 확인」(Evidence) 칸(POLICY §2). upgrade·Dependabot 예외 PR은 템플릿이 없어 건너뛴다.

    enqueue와 review-status가 같이 쓴다. 칸이 비었는지만 본다: 내용이 맞는지는 기계로 가릴 수 없다."""
    if report["reasons"][:1] in (["upgrade 예외"], ["Dependabot 예외"]):
        return []
    def filled(lines, name):  # the value on the label's line, or a list (`- `, `* `, `1. `) right under it
        for i, line in enumerate(lines):
            if line.startswith(f"{name}:"):
                return bool(line[len(name) + 1:].strip()) or (i + 1 < len(lines) and re.match(r"(?:[-*]|\d+[.)]) ", lines[i + 1]))
        return False
    problems = [f"PR 본문 {where}의 「{name}:」 칸이 비어 있다" for where, name in (("Summary", "완료 기준"), ("Evidence", "실행 확인"))
                if not filled(section((body or "").encode("utf-8"), where), name)]
    return problems


def late_external_reviews(repo, number, pr, reviews, comments=None):
    """Easy PRs: who reviewed after the report (the last body edit by a person) without a judged thread. pr: PR_QUERY's node.

    enqueue and review-status share it, so both give the same verdict (#286)."""
    threads = pr["reviewThreads"]["nodes"]
    # The report's time is the last body edit by a person: bots (CodeRabbit) also rewrite the body.
    edits = [e["editedAt"] for e in pr["userContentEdits"]["nodes"] if (e.get("editor") or {}).get("__typename") == "User"]
    settled = {c["databaseId"] for t in threads if t["isResolved"] for c in t["comments"]["nodes"][1:]}
    return external_reviews(repo, number, max(edits, default=pr["createdAt"]), reviews, settled, comments)


def enqueue_problems(repo, number, sha, remote, notes=None):
    """(PR node id, reasons not to queue). The checks POLICY §5 lists, all recomputed now.

    notes: a list that gets what does not stop the queue but the session should know (a bot review still running)."""
    first = gh_api(f"repos/{repo}/pulls/{number}")  # the cheap refusals first: they need no grading
    written = review_fields(first.get("body") or "")
    # Not when the reviewed head is sha on an easy body: grading decides if the docs-only hint below applies.
    hinted = written["등급"] == "쉬움" and written["리뷰한 head"] == sha
    early = [] if first["head"]["sha"] == sha or hinted else [f"head가 {sha}가 아니라 {first['head']['sha']}다"]
    if (first["head"].get("repo") or {}).get("full_name") != first["base"]["repo"]["full_name"]:
        early.append("fork PR이다")
    if written["등급"] == "어려움":
        early.append("어려움 등급이다(소유자가 GitHub 화면에서 넣는다)")
    if early:
        return None, early
    snap = PRSnapshot(repo, number, first)
    report = preflight(snap, remote)
    if report is None:
        return None, ["head나 base가 실행 중에 바뀌었다"]
    if report["env_file_hits"]:
        return None, ["비밀값 파일 이름: " + ", ".join(json.dumps(p) for p in report["env_file_hits"])]
    owner, name = repo.split("/")
    pr = gh_graphql(PR_QUERY, owner=owner, name=name, number=int(number))["repository"]["pullRequest"]
    problems = [] if report["head"] == sha else [f"head가 {sha}가 아니라 {report['head']}다"]
    if report["fork"]:
        problems.append("fork PR이다")
    agents = (snap.read(snap.base, "AGENTS.md") or b"").decode("utf-8", "replace").splitlines()
    if not any(line.startswith(STANDING) and STANDING_COMMAND in line for line in agents):
        problems.append("base의 AGENTS.md에 상시 지시 줄이 없다")
    problems += account_problems(repo, report, snap.commits())
    fields = review_fields(pr["body"] or "")
    if fields["등급"] is not None and fields["등급"] not in GRADES:
        problems.append(f"「등급」이 {'·'.join(GRADES)} 중 하나가 아니다")
    grade = pr_grade(report, fields)
    if grade == "어려움":
        problems.append("어려움 등급이다(소유자가 GitHub 화면에서 넣는다)")
    if grade == "쉬움" and fields["등급"] is None:
        problems.append("리뷰 보고에 「등급」이 없다" + HAND_WRITTEN)
    if grade == "쉬움" and fields["리뷰한 head"] != sha:
        # POLICY §5: only docs changed after the reviewed head, so the easy PR counts as reviewed at sha (the head).
        why = docs_after_review(snap, fields["리뷰한 head"]) if report["head"] == sha else "head가 다르다"
        if why:
            problems.append(f"리뷰 보고의 「리뷰한 head」가 {sha}가 아니다({why})" + HAND_WRITTEN)
    elif grade == "쉬움" and report["head"] != sha and docs_after_review(snap, sha) is None:
        problems.append(f"리뷰한 head 뒤 커밋이 문서만 바꿨다. 지금 head {report['head']}로 다시 부른다(POLICY §5)")
    if findings_block(pr["body"] or "", required=grade == "쉬움")[0]:
        problems.append("리뷰 보고의 「남은 지적」이 「없음」 한 줄이 아니고 P2뿐인 목록도 아니다")
    threads = pr["reviewThreads"]
    open_threads = sum(1 for t in threads["nodes"] if not t["isResolved"]) + threads["totalCount"] - len(threads["nodes"])
    if open_threads:  # GitHub refuses with "All comments must be resolved"; say which thing is missing
        ids = [str(t["comments"]["nodes"][0]["databaseId"]) for t in threads["nodes"] if not t["isResolved"] and t["comments"]["nodes"]]
        problems.append(f"해결하지 않은 리뷰 스레드 {open_threads}개" + (
            f"(스레드 첫 댓글 id: {', '.join(ids)}). 지적마다 수용·거절·범위 밖 이슈 중 하나로 판정해 "
            f"`review-report <PR> --file <git rev-parse --git-path baseline-review.md가 출력한 경로> --thread {ids[0]}=<판정>`으로 답하고 해결한다. 자세한 목록은 `review-status <PR>`" if ids else ""))
    problems += body_problems(pr["body"], report)
    checks = sha_checks(repo, report["head"])
    problems += ci_problems(repo, report["head"], required_checks(repo, report["base_branch"]), checks)
    if notes is not None:
        notes += [f"CodeRabbit이 아직 리뷰 중이다({name}). 기다리지 않는다. 뒤에 달리는 지적은 `review-status <PR>`로 보고 판정한다"
                  for name, state, _ in bot_review_runs(repo, report["head"], checks) if state == "진행 중"]
    reviews = pages(f"repos/{repo}/pulls/{number}/reviews")
    blocked = changes_requested(reviews)
    if blocked:
        problems.append("변경 요청: " + ", ".join(blocked))
    if grade == "일반":
        problems += [f"일반 등급: {why}(소유자가 GitHub 화면에서 넣는다)" for why in ordinary_problems(
            snap, fields, pr["body"] or "", snap.commits(), reviews, pages(f"repos/{repo}/issues/{number}/comments"))]
    if grade in ("쉬움", "일반"):  # docs PRs have no reviewer to judge bot comments: CI only (POLICY §3)
        late = late_external_reviews(repo, number, pr, reviews)
        if late:
            problems.append("리뷰 보고 뒤의 판정하지 않은 외부 리뷰: " + ", ".join(late))
    return pr["id"], problems


def enqueue_now(repo, number, sha, remote):
    """(exit code, lines to print): the checks of POLICY §5, then the queue entry. Needs GraphQL."""
    notes = []
    node, problems = enqueue_problems(repo, number, sha, remote, notes)
    heard = [f"enqueue: 알림: {note}" for note in notes]
    if problems:
        return 1, [f"enqueue: 넣지 않는다: {problem if problem.isprintable() else json.dumps(problem)}"
                   for problem in problems] + heard
    # GitHub starts no workflow for an event made with the workflow's own GITHUB_TOKEN, so a queue entry made with it
    # never gets its `merge_group` run and drops out at the check timeout. The enqueue workflow passes a GitHub App
    # token here for this one call; every other call (and the answer comment) stays the Actions bot's.
    gh_graphql(ENQUEUE, token=os.environ.get("BASELINE_QUEUE_TOKEN") or None, id=node, sha=sha)
    return 0, [f"enqueue: {repo}#{number}을 {sha}로 머지 큐에 넣었다"] + heard


def github_post(path, body):
    """REST POST with a JSON body; the parsed answer."""
    result = subprocess.run(["gh", "api", "--method", "POST", path, "--input", "-"], input=json.dumps(body), text=True,
                            capture_output=True, check=True, timeout=60)
    return json.loads(result.stdout)


def enqueue_by_comment(repo, number, sha):
    """Cloud sessions: ask the enqueue workflow (which runs the same checks on GitHub's side) and wait for its reply."""
    pr = gh_api(f"repos/{repo}/pulls/{number}")
    if pr["head"]["sha"] != sha:
        print(f"enqueue: 넣지 않는다: head가 {sha}가 아니라 {pr['head']['sha']}다")
        return 1
    if contents(repo, ENQUEUE_WORKFLOW, pr["base"]["ref"]) is None:
        print(f"enqueue: 넣지 않는다: base 브랜치에 {ENQUEUE_WORKFLOW}가 없다. 클라우드는 이 workflow로만 큐에 넣는다"
              "(github/README.md). 소유자가 화면에서 넣거나 로컬 세션에서 부른다")
        return 1
    asked = github_post(f"repos/{repo}/issues/{number}/comments", {"body": f"/enqueue {sha}"})
    print(f"enqueue: workflow에 요청했다(댓글 {asked['id']}). 답을 기다린다")
    deadline = time.monotonic() + CLOUD_WAIT
    while True:
        for c in pages(f"repos/{repo}/issues/{number}/comments?since={quote(asked['created_at'])}"):
            reply = ENQUEUE_REPLY.fullmatch(c.get("body") or "")
            # Only the Actions bot's words count: anyone can post the marker.
            if reply and int(reply[1]) == asked["id"] and (c.get("user") or {}).get("login") == ACTIONS_BOT:
                print(reply[3].strip())
                return ENQUEUE_RESULTS[reply[2]]
        if time.monotonic() >= deadline:
            print(f"enqueue: {CLOUD_WAIT}초 안에 workflow의 답이 없다. 요청 댓글 {asked['id']}은 이미 달렸다. "
                  "다시 부르지 말고 PR의 답 댓글(`<!-- baseline-enqueue:<댓글 id> ...`)과 Actions 실행을 먼저 본다", file=sys.stderr)
            return 2
        time.sleep(CLOUD_POLL)


def cmd_enqueue(args):
    if not SHA_RE.fullmatch(args.sha):
        print("enqueue: SHA는 40자 소문자 hex다", file=sys.stderr)
        return 2
    try:
        repo, number = pr_target(args.pr, args.remote)
        if os.environ.get("CLAUDE_CODE_REMOTE") == "true":  # the proxy blocks GraphQL there
            return enqueue_by_comment(repo, number, args.sha)
        code, lines = enqueue_now(repo, number, args.sha, args.remote)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        print(f"enqueue: 실행 실패: {error}", file=sys.stderr)
        return 2
    print("\n".join(lines))
    return code


def cmd_enqueue_comment(args):
    """The workflow's half: read the comment event, check who asked, run the checks, queue, answer in the PR."""
    try:
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
        comment, issue, repo = event["comment"], event["issue"], event["repository"]["full_name"]
        body = (comment.get("body") or "").strip()
        found = ENQUEUE_COMMENT.fullmatch(body)
        if "pull_request" not in issue or not body.startswith("/enqueue "):
            print("enqueue-comment: `/enqueue `로 시작하는 PR 댓글이 아니다. 하지 않는다")
            return 0
        number, actor = str(issue["number"]), comment["user"]["login"]
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        print(f"enqueue-comment: 이벤트를 읽지 못했다: {error}", file=sys.stderr)
        return 2
    try:
        if not found:  # a request that cannot be read is answered, never ignored: the cloud session is waiting
            code, lines = 1, ["enqueue: 넣지 않는다: 댓글 첫 줄이 `/enqueue <40자 소문자 hex SHA>`가 아니거나 그 뒤에 서명이 아닌 글이 있다. "
                              "서명은 `---` 줄과 `_Generated by [이름](https://…)_` 한 줄만 받는다"]
        elif gh_api(f"repos/{repo}/collaborators/{quote(actor, safe='')}/permission").get("permission") not in ("admin", "write"):
            code, lines = 1, [f"enqueue: 넣지 않는다: 요청한 {actor}에게 쓰기 권한이 없다"]
        elif os.environ.get("QUEUE_TOKEN_OUTCOME") == "failure" or not os.environ.get("BASELINE_QUEUE_TOKEN"):
            code, lines = 2, ["enqueue: 실행 실패: 큐 토큰(GitHub App)을 쓸 수 없다. App 설치·권한과 Actions 변수 "
                              "ENQUEUE_APP_CLIENT_ID, secret ENQUEUE_APP_PRIVATE_KEY를 확인한다(github/README.md 「큐 토큰」)"]
        else:
            code, lines = enqueue_now(repo, number, found[1], "origin")
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        code, lines = 2, [f"enqueue: 실행 실패: {error}"]
    result = next(name for name, value in ENQUEUE_RESULTS.items() if value == code)
    print("\n".join(lines))
    try:  # the cloud session waits for this answer
        github_post(f"repos/{repo}/issues/{number}/comments",
                    {"body": ENQUEUE_MARK.format(id=comment["id"], result=result) + "\n" + "\n".join(lines)})
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"enqueue-comment: 답 댓글을 쓰지 못했다: {error}", file=sys.stderr)
        return 2
    return code


def finding_items(lines):
    """The `- ` items right after the one 「남은 지적:」 line. None or two such lines: no items (it is refused)."""
    starts = [i for i, line in enumerate(lines) if line.startswith("남은 지적:")]
    items = []
    for line in lines[starts[0] + 1:] if len(starts) == 1 else ():
        if not line.startswith(("- ", "* ")):
            break
        items.append(line[2:].strip())
    return items


def asset_key(path):
    """`png` for a.png, `png.import` for a.png.import (Godot's generated settings), else None.

    A `.import` counts only behind an asset extension: the settings of a scene (`.glb.import`) can name a script to run."""
    stem, dot, ext = path.casefold().rsplit("/", 1)[-1].rpartition(".")
    if dot and ext == "import":
        stem, dot, ext = stem.rpartition(".")
        return f"{ext}.import" if dot and ext in ASSET_SUFFIXES else None
    return ext if dot and ext in ASSET_SUFFIXES else None


def scope_problems(text, paths):
    """Why 「검토 범위」 does not account for every changed file of the PR (paths).

    It cannot show a file was read, only that the reviewer wrote down how many were and which were skipped."""
    lines = section(("## Review\n" + text).encode("utf-8"), "Review")
    at = [line for line in lines if line.startswith("검토 범위:")]
    if len(at) != 1:
        return ["「검토 범위」가 한 줄이 아니다"]
    found = SCOPE_RE.fullmatch(at[0][len("검토 범위:"):].strip().strip("`"))
    if not found:
        return ["「검토 범위」는 `<검토한 수>/<전체 수>`이고, 건너뛰었으면 ` (건너뜀: <경로> — <이유>; …)`가 붙는다. "
                "바이너리·생성 파일은 `*.png 25개 — <이유>`처럼 확장자로 묶을 수 있다(바이너리·생성 파일 확장자만). 예: `검토 범위: 6/6`. 관점·설명은 이 줄에 쓰지 않는다"]
    done, total = int(found[1]), int(found[2])
    problems = [] if total == len(paths) else [f"「검토 범위」의 전체 수 {total}가 PR의 변경 파일 수 {len(paths)}와 다르다"]
    skipped = [item.strip() for item in (found[3] or "").split(";") if item.strip()]
    named, grouped, seen = set(), 0, set()
    items = []
    for item in skipped:
        path, arrow, reason = item.partition(" — ")
        if not arrow or not reason.strip():
            problems.append(f"「검토 범위」의 건너뜀 항목에 까닭이 없다: {item}")
        elif group := SKIP_GROUP_RE.fullmatch(path):
            suffix = group[1].casefold()
            if suffix.partition(".")[0] not in ASSET_SUFFIXES:
                problems.append(f"「검토 범위」는 `*.{group[1]}`를 묶어 건너뛸 수 없다. 바이너리·생성 파일 확장자({', '.join(sorted(ASSET_SUFFIXES))})만 묶을 수 있고, 나머지는 파일마다 경로로 적고 읽는다")
            elif suffix in seen:
                problems.append(f"「검토 범위」에 같은 확장자 묶음이 두 번 있다: *.{group[1]}")
            else:
                seen.add(suffix)
                items.append((group, suffix))
        elif path not in paths:
            problems.append(f"「검토 범위」의 건너뜀 경로가 PR의 변경 파일이 아니다: {path}")
        else:
            named.add(path)
    for group, suffix in items:  # a path named one by one is counted there, not again in a group
        count = sum(1 for p in paths if p not in named and asset_key(p) == suffix)
        if count != int(group[2]):
            problems.append(f"「검토 범위」의 `*.{group[1]} {group[2]}개`가 PR의 변경 파일과 다르다(실제 {count}개)")
        grouped += count
    singles = [item for item in skipped if not SKIP_GROUP_RE.fullmatch(item.partition(" — ")[0])]
    if done + len(named) + grouped != total or len(named) != len(singles):
        problems.append("「검토 범위」의 검토한 수와 건너뜀 파일 수를 더해도 전체 수가 되지 않는다(경로는 한 번씩)")
    return problems


def cite_problems(snap, text, paths):
    """Findings that cite `path:line` outside the head version of a changed file: the position drifted."""
    items = finding_items(section(("## Review\n" + text).encode("utf-8"), "Review"))
    problems, length = [], {}
    for item in items:
        for path, first, last in CITE_RE.findall(item):
            if path not in paths:
                continue
            if path not in length:
                try:
                    data = snap.read(snap.head, path)
                except OSError:  # too large to read: the position stays unchecked
                    data = None
                length[path] = None if data is None else len(data.splitlines())  # None: deleted in the PR
            start, end = int(first), int(last or first)
            if length[path] is not None and not 1 <= start <= end <= length[path]:
                problems.append(f"「남은 지적」이 {path}:{first}{'-' + last if last else ''}를 가리키는데 head의 그 파일은 {length[path]}줄이다")
    return problems


def report_problems(text, head):
    """Why a `## Review` section text is not one enqueue can read, checked with enqueue's own parser."""
    if any(line.startswith("## ") for line in text.splitlines()):
        return ["Review 칸 안에 `## ` 제목 줄이 있다"]
    lines = section(("## Review\n" + text).encode("utf-8"), "Review")
    fields = review_fields("## Review\n" + text)
    problems = [] if fields["리뷰한 head"] == head else [f"「리뷰한 head」가 지금 PR head {head}가 아니다"]
    if fields["등급"] not in GRADES:
        problems.append(f"「등급」이 {'·'.join(GRADES)} 중 하나 한 줄이 아니다")
    items = finding_items(lines)
    left = (fields["남은 지적"] or "").removesuffix(" (목록이 이어진다)")
    if not (left == "없음" and not items or left == "" and items and "없음" not in items
            or left and not left.startswith("없음") and not items):
        problems.append("「남은 지적」은 「남은 지적: 없음」 한 줄이거나 빈 값 뒤의 `- [Spec|Standards] …` 목록이다")
    return problems


def review_parts(body):
    """(lines before `## Review`, the report's paragraphs, the paragraphs kept after them, the lines after the section)."""
    lines = body.split("\n")
    at = [i for i, line in enumerate(lines) if line.rstrip() == "## Review"]
    if len(at) != 1:
        raise ValueError(f"본문에 `## Review` 제목이 {len(at)}개다(1개여야 한다)")
    end = next((i for i in range(at[0] + 1, len(lines)) if lines[i].startswith("## ")), len(lines))
    old = [p.strip("\n") for p in "\n".join(lines[at[0] + 1:end]).split("\n\n") if p.strip()]
    # Paragraphs after the last one with a field stay: the tool's attribution line, a bot's markers (CodeRabbit).
    last = max((i for i, p in enumerate(old) if any(line.startswith(REPORT_FIELDS + REVIEW_FOLD + ("- ", "* "))  # `*강조*` is not a list
                                                     for line in p.split("\n"))), default=-1)
    return lines[:at[0]], old[:last + 1], old[last + 1:], [""] + lines[end:] if end < len(lines) else []


def fold_review(text):
    """The report text as 「등급」, every other field inside REVIEW_FOLD in the order written, then 「남은 지적」 last.
    Last, because an older findings_block reads any line after the findings that is not a field as a finding.
    Fields are found on stripped lines, as section() reads them. GitHub renders markdown inside `<details>` only with a
    blank line after the summary line and before `</details>`."""
    blocks = []
    for line in text.strip("\n").split("\n"):
        if line.strip() in REVIEW_FOLD:  # a folded report read back: fold it again from its fields
            continue
        if line.strip().startswith(REPORT_FIELDS) or not blocks:
            blocks.append([])
        blocks[-1].append(line)

    def join(found):  # a field right after a list item would render inside that item: a blank line ends the list
        out = []
        for block in found:
            while block and not block[-1].strip():
                block.pop()
            if out and out[-1].lstrip().startswith(("- ", "* ")):
                out.append("")
            out += block
        return "\n".join(out).strip("\n")
    def kind(block):
        return next((name for name in ("등급:", "남은 지적:") if block[0].strip().startswith(name)), None)
    folded = join([b for b in blocks if kind(b) is None])
    parts = [join([b for b in blocks if kind(b) == "등급:"]),
             f"{REVIEW_FOLD[0]}\n\n{folded}\n\n{REVIEW_FOLD[1]}" if folded else "",
             join([b for b in blocks if kind(b) == "남은 지적:"])]
    return "\n\n".join(part for part in parts if part)


def replace_review(body, text):
    """The body with its one `## Review` section (heading up to the next `## ` heading) replaced by text."""
    before, _, keep, tail = review_parts(body)
    lines = text.strip("\n").split("\n")
    # findings_block (this one and older ones) reads the first line after 「남은 지적」 as a finding unless it is a field, a
    # bot marker, `---` or `🤖`: bot markers and footers stay where they were, other prose before the first footer is dropped.
    footer = next((i for i, k in enumerate(keep) if k.lstrip().startswith(("---", "🤖"))), len(keep))
    keep = [k for i, k in enumerate(keep) if i >= footer or all(BOT_MARK.fullmatch(x) for x in k.split("\n"))]
    out = before + ["## Review", ""] + lines + [x for k in keep for x in ("", k)] + tail
    return "\n".join(out) + ("" if tail else "\n")


def exception_reasons(lines):
    """{SHA as written: reason} of the `재리뷰 예외:` lines among the Review section's lines."""
    found = {}
    for line in lines:
        match = EXCEPTION_RE.fullmatch(line.strip())
        if match:
            found[match[1]] = match[2].strip()
    return found


def excepted(commits, written):
    """The commits that a written SHA (a `재리뷰 예외:` line or an `--exception`) names: it must match exactly one of them."""
    named = set()
    for key in written:
        hits = [sha for sha in commits if sha.startswith(key)]
        if len(hits) == 1:
            named.add(hits[0])
    return named


def docs_after_review(snap, reported):
    """POLICY §5: None when every file the commits after an easy PR's reviewed head touch grades as 문서, or the PR's own
    change is the same as at the reviewed head (PRSnapshot.same_change), else why not.

    Grade inputs come from base, as in preflight. Any doubt (not an ancestor, a cut list, a failed read) asks for a review."""
    try:
        commits, why = snap.compare(reported)
        if why:
            return why
        if snap.same_change(reported):  # only merges of the base branch came after the review
            return None
        patterns = sensitive_patterns(snap.read(snap.base, "REVIEW.md"))

        def not_doc(files, where):
            for path in (p for f in files for p in (f["filename"], f.get("previous_filename")) if p):
                if not (is_doc(path) and not is_sensitive(path, patterns)):
                    return f"{where}이 문서 아닌 파일을 바꿨다: {json.dumps(path, ensure_ascii=False)}"
            return None

        # The net diff: compare lists at most 300 files and only without paging, so 300 is a cut list.
        net = snap.compared[reported].get("files")
        if not isinstance(net, list) or len(net) >= 300:
            return "리뷰한 head 뒤 바뀐 파일 목록을 다 읽지 못했다"
        why = not_doc(net, "리뷰한 head 뒤 변경")
        if why:
            return why
        for sha in commits:  # each commit, renames' old names too: the net diff could hide a file changed and changed back
            parents, changed = snap.commit(sha, reported)
            if len(parents or []) != 1:  # a merge brings in unreviewed work
                return f"리뷰한 head 뒤 커밋 {sha[:7]}이 merge 커밋이다"
            if len(changed) >= 3000:
                return f"커밋 {sha[:7]}의 파일이 REST 한도(3000개)에 닿아 다 볼 수 없다"
            why = not_doc(changed, f"리뷰한 head 뒤 커밋 {sha[:7]}")
            if why:
                return why
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError) as error:
        return f"리뷰한 head 뒤 변경을 읽지 못했다: {error}"
    return None


def owner_decision(text):
    """(text, how many items moved): every `- [Spec|Standards] P1:` item of the 「남은 지적」 list relabeled
    `- [소유자 판단] P1:` (POLICY §3). Nothing else changes, so the reviewed head and the rest stay the reviewer's.
    Items marked 보안 지적 or 외부 리뷰 미판정 stay as they are: they block at any label."""
    lines = text.split("\n")
    at = [i for i, line in enumerate(lines) if line.startswith("남은 지적:")]
    moved = 0
    for i in range(at[0] + 1, len(lines)) if len(at) == 1 else ():
        if not lines[i].strip():  # finding_items reads section() lines, which drop blank lines
            continue
        if not lines[i].strip().startswith(("- ", "* ")):  # stripped, as section() reads it
            break
        if not any(mark in lines[i] for mark in ("보안 지적", "외부 리뷰 미판정")):
            lines[i], n = re.subn(r"\A(\s*[-*] )\[(?:Spec|Standards)\] P1:", r"\1[소유자 판단] P1:", lines[i])
            moved += n
    return "\n".join(lines), moved


def exception_problems(snap, text, given, grade):
    """(why `review-report --exception` cannot add these lines to the report text, {full SHA: reason} to write).

    given: {SHA as typed: reason}. grade: the higher of the diff's grade and the report's, as review-status reads it."""
    if grade not in FULL_REVIEW:
        return ["재리뷰 예외는 어려움 PR만 쓴다. 쉬움 PR은 리뷰한 head 뒤 변경이 문서뿐이면 도구가 리뷰한 것으로 보고, "
                "아니면 새 head를 다시 리뷰받는다(POLICY §5)"], {}
    reported = review_fields("## Review\n" + text)["리뷰한 head"]
    commits, why = snap.compare(reported)
    if why:
        return [why], {}
    if snap.same_change(reported):
        return ["리뷰한 head 뒤 PR 자신의 변경(diff 줄)이 같아 재리뷰 예외가 필요 없다. review-status가 지금 head를 리뷰한 것으로 본다"], {}
    problems, resolved = [], {}
    for typed, reason in given.items():
        hits = [sha for sha in commits if sha.startswith(typed)]
        if len(hits) != 1:
            problems.append(f"--exception {typed}는 리뷰한 head 뒤 커밋이 아니다" if not hits else
                            f"--exception {typed}가 리뷰한 head 뒤 커밋 {len(hits)}개와 겹친다. 더 긴 SHA를 준다")
        elif hits[0] in resolved:
            problems.append(f"--exception으로 커밋 {hits[0][:7]}를 두 번 줬다")
        else:
            resolved[hits[0]] = reason
    written = excepted(commits, exception_reasons(section(("## Review\n" + text).encode("utf-8"), "Review")))
    missing = [sha[:7] for sha in commits if sha not in resolved and sha not in written]
    if missing:
        problems.append("리뷰한 head 뒤 커밋마다 까닭이 있어야 한다. 빠진 커밋: " + ", ".join(missing))
    return problems, resolved


def read_report(path):
    """The text of a regular file with one link, checked on the open descriptor: a symlink or hard link could be another file."""
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    with os.fdopen(fd, "rb") as f:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_nlink != 1:
            raise ValueError(f"--file은 링크가 하나인 일반 파일이어야 한다: {path}")
        return f.read().decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")  # as text-mode open() reads


def cmd_review_report(args):
    """Write the `## Review` section last: thread replies and resolutions first, so the report is the latest record."""
    try:
        if bool(args.file) == bool(args.exception or args.owner_decision):
            raise ValueError("--file과 --exception·--owner-decision 가운데 한쪽만 준다")
        given = {}
        for item in args.exception:
            sha, _, reason = item.partition("=")
            # One line as section() splits lines (\r, \x85, \u2028 too), or the reason could add a field such as 등급.
            if not re.fullmatch(r"[0-9a-f]{7,40}", sha.strip()) or reason.strip().splitlines() != [reason.strip()]:
                raise ValueError(f"--exception은 <커밋 SHA>=<까닭 한 줄>이다: {item!r}")
            if sha.strip() in given:
                raise ValueError(f"--exception {sha.strip()}를 두 번 줬다")
            given[sha.strip()] = reason.strip()
        text = ""
        if args.file:
            if args.file == "-":  # stdin: no temporary file (mktemp fails under the macOS sandbox)
                text = sys.stdin.buffer.read().decode("utf-8")
            else:
                text = read_report(args.file)
            text = re.sub(r"\A\s*## Review[ \t]*\n", "", text)
        judged = []
        for item in args.thread:
            cid, _, reply = item.partition("=")
            if not cid.isdigit() or not reply.strip():
                raise ValueError(f"--thread는 <댓글 id>=<판정>이다: {item!r}")
            judged.append((int(cid), reply.strip()))
        repo, number = pr_target(args.pr, args.remote)
        snap = PRSnapshot(repo, number)
        head = snap.head
        report = None
        if given or args.owner_decision:  # POLICY §3·§5: the reviewer's report stays; only exception lines and labels change
            checked = preflight(snap, args.remote)
            if checked is None or checked["head"] != head:
                raise OSError("head나 base가 실행 중에 바뀌었다. 다시 실행한다")
            if checked["env_file_hits"]:
                raise OSError("비밀값 파일 이름이 있어 쓰지 않는다")
            _, report, _, _ = review_parts(snap.pr.get("body") or "")
            text = "\n\n".join(report)
            fields = review_fields("## Review\n" + text)
            grade = pr_grade(checked, fields)
            problems, resolved = exception_problems(snap, text, given, grade) if given else ([], {})
            if args.owner_decision:
                text, moved = owner_decision(text)
                problems += (["소유자 판단은 어려움 PR만 쓴다(쉬움·문서 PR은 소유자가 diff를 읽지 않는다, POLICY §3)"] if grade not in FULL_REVIEW
                             else [] if moved else ["「남은 지적」에 소유자 판단으로 옮길 `- [Spec|Standards] P1:` 항목이 없다"])
            problems += [] if problems else report_problems(text, fields["리뷰한 head"])
            text = "\n".join(line for line in text.split("\n")  # a rerun replaces the line of that commit, not repeats it
                             if not ((m := EXCEPTION_RE.fullmatch(line.strip())) and excepted(resolved, [m[1]])))
            text = text.rstrip("\n")
            # A blank line, unless the lines join earlier exception lines: a list item or its continuation would swallow them
            text += "\n" if EXCEPTION_RE.fullmatch(text.split("\n")[-1].strip()) else "\n\n"
            text += "".join(f"재리뷰 예외: {sha} {reason}\n" for sha, reason in resolved.items())
        else:  # the file list only here: preflight above lists the files its own way
            files = snap.files()
            if len(files) >= 3000:
                raise OSError("REST가 보여 주는 한도(파일 3000개)에 닿아 변경 파일을 다 셀 수 없다")
            paths = {f["filename"] for f in files}
            reviewed = review_fields("## Review\n" + text)["리뷰한 head"]
            # POLICY §5: a report on an earlier head stands when the commits after it changed only docs
            at = reviewed if reviewed != head and docs_after_review(snap, reviewed) is None else head
            problems = report_problems(text, at) + scope_problems(text, paths) + cite_problems(snap, text, paths)
        if problems:
            for problem in problems:
                print(f"review-report: 쓰지 않는다: {problem}")
            return 1
        cloud = os.environ.get("CLAUDE_CODE_REMOTE") == "true"
        threads = {}
        if judged:  # REST first, so a wrong id stops it before any write, in the cloud too
            comments = {c["id"]: c for c in pages(f"repos/{repo}/pulls/{number}/comments")}
            missing = [str(cid) for cid, _ in judged if cid not in comments]
            if missing:
                print(f"review-report: 쓰지 않는다: 리뷰 스레드에 없는 댓글 id: {', '.join(missing)}")
                return 1
            # The replies endpoint takes the thread's first comment, not a reply in it.
            judged = [(comments[cid].get("in_reply_to_id") or cid, reply) for cid, reply in judged]
            roots = [cid for cid, _ in judged]
            if len(set(roots)) != len(roots):
                print("review-report: 쓰지 않는다: 같은 스레드를 --thread로 두 번 줬다")
                return 1
            # Only a writer's reply counts: in a public repo anyone can post the same words first.
            # The cloud proxy blocks the collaborator permission lookup, so there the comment's own
            # author_association stands in (shortcut: it does not see write access, so it also admits a collaborator
            # with read or triage access and an organization member without write access).
            wanted = set(judged)
            posted = set()
            permissions = {}
            for c in comments.values():
                key = (c.get("in_reply_to_id"), (c.get("body") or "").strip())
                login = (c.get("user") or {}).get("login")
                if key not in wanted or not login or is_bot(c.get("user")):
                    continue
                if cloud:
                    may_write = c.get("author_association") in ("OWNER", "MEMBER", "COLLABORATOR")
                else:
                    if login not in permissions:
                        permissions[login] = gh_api(f"repos/{repo}/collaborators/{quote(login, safe='')}/permission").get("permission")
                    may_write = permissions[login] in ("admin", "write")
                if may_write:
                    posted.add(key)
        if judged:  # {first comment id of the thread: {"id": GraphQL id (local only), "resolved": bool}}
            if cloud:  # the proxy's REST routes for review threads (GraphQL is blocked)
                nodes = gh_api(f"repos/{repo}/pulls/{number}/ccr/review_threads")
                threads = {cid: {"resolved": t["resolved"]} for t in nodes for cid in t["comment_ids"]}
            else:
                owner, name = repo.split("/")
                nodes = gh_graphql(PR_QUERY, owner=owner, name=name, number=int(number))["repository"]["pullRequest"][
                    "reviewThreads"]["nodes"]
                threads = {c["databaseId"]: {"id": t["id"], "resolved": t["isResolved"]}
                           for t in nodes for c in t["comments"]["nodes"]}
            missing = [str(cid) for cid, _ in judged if cid not in threads]
            if missing:
                print(f"review-report: 쓰지 않는다: 리뷰 스레드에 없는 댓글 id: {', '.join(missing)}")
                return 1
        answered = []
        try:
            for cid, reply in judged:
                if threads[cid]["resolved"]:  # a rerun after a partial failure answers once
                    print(f"review-report: 댓글 {cid}의 스레드는 이미 해결됐다. 건너뛴다")
                    continue
                if (cid, reply) in posted:
                    print(f"review-report: 댓글 {cid}의 스레드에는 같은 판정이 이미 있다. 답은 다시 달지 않는다")
                    said = "의 스레드를"
                else:
                    github_write("POST", f"repos/{repo}/pulls/{number}/comments/{cid}/replies", {"body": reply})
                    answered.append(str(cid))
                    said = "에 답하고 스레드를"
                if cloud:
                    try:
                        github_write("POST", f"repos/{repo}/pulls/{number}/ccr/comments/{cid}/resolve", None)
                        # The route is the proxy's, not GitHub's: believe the thread list, not the exit code.
                        left = [t for t in gh_api(f"repos/{repo}/pulls/{number}/ccr/review_threads")
                                if cid in t["comment_ids"] and not t["resolved"]]
                    except (OSError, subprocess.SubprocessError):
                        left = True
                    if left:
                        print(f"review-report: 댓글 {cid}{said} 해결하지 못했다. 로컬 세션이나 GitHub 화면에서 해결한다")
                        continue
                else:
                    gh_graphql(RESOLVE, id=threads[cid]["id"])
                print(f"review-report: 댓글 {cid}{said} 해결했다")
        except (OSError, subprocess.SubprocessError) as error:
            raise OSError(f"{error} (이미 답한 댓글: {', '.join(answered) or '없음'}. 본문은 쓰지 않았다)") from error
        moved = snap.moved(head_only=True)  # read again: bots rewrite the body while threads are answered
        pr = snap.pr
        if moved:
            print(f"review-report: 쓰지 않는다: 실행 중에 head가 {pr['head']['sha']}로 바뀌었다")
            return 1
        if report is not None and review_parts(pr["body"] or "")[1] != report:  # do not write over a newer report
            print("review-report: 쓰지 않는다: 실행 중에 Review 칸이 바뀌었다. 다시 실행한다")
            return 1
        text = fold_review(text)
        new_body = replace_review(pr["body"] or "", text)
        if review_fields(new_body) != review_fields("## Review\n" + text):  # kept paragraphs must not add fields
            print("review-report: 쓰지 않는다: 본문의 남은 문단이 Review 칸 값을 바꾼다")
            return 1
        # shortcut: PR PATCH has no conditional write, so an edit between the read above and this write is lost.
        github_write("PATCH", f"repos/{repo}/pulls/{number}", {"body": new_body})
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        print(f"review-report: 실행 실패: {error}", file=sys.stderr)
        return 2
    print(f"review-report: {repo}#{number}의 Review 칸을 썼다(head {head})")
    return 0


def cmd_unlabel(args):
    """Take one label off an Issue or PR with the one REST call `DELETE repos/{repo}/issues/{n}/labels/{label}`.
    The deny list blocks `gh api -X DELETE` and the cloud proxy blocks GraphQL (`gh issue edit --remove-label`), so
    this is the allowed way. It never touches the repository's own label (`repos/{repo}/labels/...`)."""
    try:
        label = args.label
        if not label.strip() or label.splitlines() != [label] or label in (".", ".."):  # `.`·`..` survive quote() and normalize the path away
            raise ValueError("라벨은 한 줄이고 비어 있지 않으며 `.`·`..`이 아니다")
        repo, number = pr_target(re.sub(r"/issues/(\d+)/?$", r"/pull/\1", args.number), args.remote)  # only the segment before the number
    except ValueError as error:
        print(f"unlabel: {error}", file=sys.stderr)
        return 2
    path = f"repos/{repo}/issues/{number}/labels/{quote(label, safe='')}"
    try:
        result = subprocess.run(["gh", "api", "--method", "DELETE", path, "--silent"], capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"unlabel: 실행 실패: {error}. 라벨을 뗐는지 적용 여부를 모른다", file=sys.stderr)
        return 2
    if result.returncode and "Label does not exist" in result.stderr:  # a 404 for a missing issue stays a failure
        print(f"unlabel: {repo}#{number}에 {label!r} 라벨이 붙어 있지 않다")
        return 0
    if result.returncode:
        print(f"unlabel: 실행 실패: {result.stderr.strip()}", file=sys.stderr)
        return 2
    print(f"unlabel: {repo}#{number}에서 {label!r} 라벨을 뗐다")
    return 0


def blob_sha(data):
    """The git blob id, so files can be compared with a REST tree without downloading them."""
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def tag_version(name):
    match = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", name or "")
    return tuple(map(int, match.groups())) if match else None


def lock_problems(lock):
    if not isinstance(lock, dict) or not isinstance(lock.get("sources"), dict) or not isinstance(lock.get("skills"), dict):
        return ["skills.lock.json에 sources·skills 객체가 없다"]
    problems = []

    def source_of(skill):  # a malformed skills entry is reported below, not raised here
        entry = lock["skills"].get(skill)
        return entry.get("source") if isinstance(entry, dict) else None
    for name, src in lock["sources"].items():
        if not (isinstance(src, dict) and re.fullmatch(r"[\w.-]+/[\w.-]+", str(src.get("repo")))
                and src.get("update") in ("tag", "commit") and isinstance(src.get("days"), int) and src["days"] >= 7
                and all(isinstance(src.get(k), str) for k in ("license", "plugin"))
                and (src["update"] == "tag" or isinstance(src.get("branch"), str))):
            problems.append(f"출처 {name}: repo, update(tag·commit), days(7 이상), license, plugin"
                            "(commit이면 branch)가 있어야 한다")
        elif not (isinstance(src.get("skip", []), list)
                  and all(isinstance(s, str) and SKILL_NAME.fullmatch(s) for s in src.get("skip", []))):
            problems.append(f"출처 {name}: skip은 일부러 두지 않는 스킬 이름(소문자·숫자·-)의 목록이다")
        elif both := sorted(n for n in src.get("skip", []) if source_of(n) == name):
            problems.append(f"출처 {name}: skip과 skills에 함께 있다: {', '.join(both)}")
    agents = lock.get("agents", {})
    if not isinstance(agents, dict):
        return problems + ["agents는 객체여야 한다"]
    for name, agent in agents.items():
        if not SKILL_NAME.fullmatch(name) or not isinstance(agent, dict) \
                or agent.get("source") not in lock["sources"] or not isinstance(agent.get("path"), str) \
                or ".." in agent["path"].split("/") or not agent["path"].endswith(".md"):
            problems.append(f"에이전트 {name}: 이름(소문자·숫자·-), source, path(.md)가 맞지 않다")
    for name, skill in lock["skills"].items():
        if not SKILL_NAME.fullmatch(name) or not isinstance(skill, dict) \
                or skill.get("source") not in lock["sources"] or not isinstance(skill.get("path"), str) \
                or ".." in skill["path"].split("/") or not isinstance(skill.get("requires"), list):
            problems.append(f"{name}: 이름(소문자·숫자·-), source, path, requires가 맞지 않다")
            continue
        for need in skill["requires"]:  # one source moves as one pin, so its skills change together
            if source_of(need) != skill["source"]:
                problems.append(f"{name}: 의존 스킬 {need}가 lock에 없거나 출처가 다르다")
    return problems


def newest_pin(src, cutoff):
    """(tag or None, commit) of the newest version older than the cutoff that is newer than the pin, or None."""
    repo = src["repo"]

    def ahead(sha):  # never back, never sideways: a new tag can name an old commit
        return not src.get("commit") or gh_api(f"repos/{repo}/compare/{src['commit']}...{sha}")["status"] == "ahead"
    if src["update"] == "commit":
        found = gh_api(f"repos/{repo}/commits?sha={quote(src['branch'], safe='')}"
                       f"&until={cutoff:%Y-%m-%dT%H:%M:%SZ}&per_page=1")
        if not found:
            return None
        return (None, found[0]["sha"]) if ahead(found[0]["sha"]) else None
    current = tag_version(src.get("tag"))
    for tag in sorted({t["name"] for t in pages(f"repos/{repo}/tags") if tag_version(t["name"])},
                      key=tag_version, reverse=True):
        if current and tag_version(tag) <= current:
            return None
        target = gh_api(f"repos/{repo}/git/ref/tags/{quote(tag, safe='')}")["object"]
        if target["type"] != "tag":  # a lightweight tag has no date of its own: an old commit can get a new tag
            continue
        annotated = gh_api(f"repos/{repo}/git/tags/{target['sha']}")
        date, target = annotated["tagger"]["date"], annotated["object"]
        if target["type"] != "commit":
            raise ValueError(f"{repo} {tag}: 커밋을 가리키지 않는다")
        if datetime.fromisoformat(date.replace("Z", "+00:00")) <= cutoff and ahead(target["sha"]):
            return tag, target["sha"]
    return None


GIT_HOST = "https://github.com"


def git_pin(src, cutoff, names, skills, agents=None):
    """(pin, tree) of an `update: commit` source read over anonymous git, never REST: an org's IP allow list
    refuses the Actions token, and anonymous REST shares an hourly limit with every runner on that IP (#175).
    The lock needs the pin as a full SHA. pin is what newest_pin or the lock's own pin would give; tree has
    the REST shape, for the skill folders and the LICENSE, plus bare SKILL.md names beside them for unlisted(). Fetches commits and trees without blobs; cat-file then downloads the blobs of those
    files from the promisor remote for their sizes, so the size limit in snapshot comes after the download."""
    if src["update"] != "commit":
        raise OSError(f"{src['repo']}: git으로 읽기는 commit 출처만 된다")
    pinned = src.get("commit")
    if not (isinstance(pinned, str) and re.fullmatch(r"[0-9a-f]{40}", pinned)):  # also keeps it from reading as a git option
        raise OSError(f"{src['repo']}: git으로 읽으려면 lock의 commit이 40자 SHA여야 한다")
    with tempfile.TemporaryDirectory() as tmp:
        env = dict(os.environ, GIT_TERMINAL_PROMPT="0", GIT_LITERAL_PATHSPECS="1")

        def git(*args, stdin=None, check=True):
            try:  # credential.helper= : an empty list, so no token or login goes with the request
                run = subprocess.run(["git", "-c", "credential.helper=", "--git-dir", tmp, *args], input=stdin,
                                     capture_output=True, env=env, timeout=120)
            except subprocess.TimeoutExpired as error:
                raise OSError(f"git {args[0]}: 120초 안에 끝나지 않았다") from error
            if check and run.returncode:
                raise OSError(f"git {args[0]} {src['repo']}: {run.stderr.decode('utf-8', 'replace').strip()}")
            return run

        git("init", "-q", "--bare")
        git("remote", "add", "origin", f"{GIT_HOST}/{src['repo']}.git")
        fetch = ("fetch", "-q", "--no-tags", "--filter=blob:none", "origin")
        # the window starts a day before the pin so the pin is in it even with skewed commit dates
        git(*fetch, "--depth=1", pinned)
        since = datetime.fromtimestamp(int(git("show", "-s", "--format=%ct", pinned).stdout), timezone.utc) - timedelta(days=1)
        git(*fetch, f"--shallow-since={since:%Y-%m-%dT%H:%M:%SZ}", f"refs/heads/{src['branch']}")
        tip = git("rev-parse", "FETCH_HEAD").stdout.decode().strip()
        found = git("rev-list", "-1", f"--until={cutoff:%Y-%m-%dT%H:%M:%SZ}", tip).stdout.decode().strip()
        # never back, never sideways: the found commit has to descend from the pin
        newer = found and found != pinned and git("merge-base", "--is-ancestor", pinned, found, check=False).returncode == 0
        commit = found if newer else pinned
        paths = [skills[name]["path"].rstrip("/") for name in names] + [src["license"]] + list((agents or {}).values())
        listing = git("ls-tree", "-r", "-z", commit, "--", *paths).stdout.decode("utf-8", "surrogateescape")
        entries = []
        for record in filter(None, listing.split("\0")):
            meta, path = record.split("\t", 1)
            mode, kind, sha = meta.split(" ")
            entries.append({"path": path, "mode": mode, "type": kind, "sha": sha})
        blobs = [e["sha"] for e in entries if e["type"] == "blob"]
        sizes = {}
        for line in git("cat-file", "--batch-check", stdin="".join(f"{sha}\n" for sha in blobs).encode()).stdout.decode().splitlines():
            sha, kind, *size = line.split(" ")
            if kind == "blob" and size:
                sizes[sha] = int(size[0])
        for entry in entries:
            if entry["sha"] in sizes:
                entry["size"] = sizes[entry["sha"]]
        # names only (trees, no blobs) of the skill folders beside the lock's, for unlisted()
        known = {e["path"] for e in entries}
        parents = sorted({path.rsplit("/", 1)[0] for path in paths[:-1] if "/" in path})
        for path in git("ls-tree", "-r", "-z", "--name-only", commit, "--", *parents).stdout.decode("utf-8", "surrogateescape").split("\0"):
            if path.endswith("/SKILL.md") and path not in known:
                entries.append({"path": path, "type": "blob"})
    return (None, commit) if newer else (src.get("tag"), commit), {"truncated": False, "tree": entries}


def snapshot(src, names, skills, commit, tree=None, agents=None):
    """{"<skill>/<rel>": (path in the source, tree entry)} at the commit, with the source LICENSE in each skill,
    and {".claude/agents/<agent>.md": ...} for agents ({name: path}). tree: the REST tree shape when it was read
    some other way (git_pin)."""
    repo = src["repo"]
    tree = tree or gh_api(f"repos/{repo}/git/trees/{commit}?recursive=1")
    if tree.get("truncated"):
        raise OSError(f"{repo}@{commit[:7]}: 트리가 커서 REST가 다 보여 주지 않는다")
    entries = {e["path"]: e for e in tree["tree"]}
    out = {}
    for name in names:
        prefix = skills[name]["path"].rstrip("/") + "/"
        found = {p[len(prefix):]: p for p, e in entries.items() if p.startswith(prefix) and e.get("type") != "tree"}
        if "SKILL.md" not in found or "LICENSE" in found:
            raise OSError(f"{repo}@{commit[:7]} {prefix}: SKILL.md가 없거나 LICENSE가 이미 있다")
        found["LICENSE"] = src["license"]
        for rel, path in found.items():
            entry = entries.get(path) or {}
            if (not rel.isprintable() or "\\" in rel or any(part in ("", ".", "..") or part.lower().startswith(".git") for part in rel.split("/"))
                    or entry.get("type") != "blob" or entry.get("mode") not in ("100644", "100755")
                    or not isinstance(entry.get("size"), int) or entry["size"] > MAX_READ):
                raise OSError(f"{repo}@{commit[:7]} {json.dumps(path)}: 없거나 일반 파일이 아니다(symlink·submodule, "
                              f"{MAX_READ}바이트 넘음, 쓸 수 없는 이름)")
            out[f"{name}/{rel}"] = (path, entry)
    for name, path in (agents or {}).items():
        entry = entries.get(path) or {}
        if entry.get("type") != "blob" or entry.get("mode") not in ("100644", "100755") \
                or not isinstance(entry.get("size"), int) or entry["size"] > MAX_READ:
            raise OSError(f"{repo}@{commit[:7]} {json.dumps(path)}: 없거나 일반 파일이 아니다(symlink·submodule, {MAX_READ}바이트 넘음)")
        out[f"{AGENT_COPIES}{name}.md"] = (path, entry)
    return out


def unlisted(lock, name, tree):
    """Skills of a source at its pin that sit beside the lock's skill folders but are neither in the lock
    (under any source: pstack's tdd is Matt's) nor in the source's `skip`: a new upstream skill is not copied
    until someone adds it."""
    parents = {s["path"].rstrip("/").rsplit("/", 1)[0] for s in lock["skills"].values()
               if s["source"] == name and "/" in s["path"].rstrip("/")}  # like git_pin: a top-level skill has no parent folder
    found = {e["path"].rsplit("/", 2)[-2] for e in tree["tree"]
             if e["path"].endswith("/SKILL.md") and e["path"].count("/") >= 2 and e["path"].rsplit("/", 2)[0] in parents}
    # only names the lock could hold: the rest cannot be added, and these names go into an Issue code fence
    found = {n for n in found if SKILL_NAME.fullmatch(n)}
    return sorted(found - set(lock["skills"]) - set(lock["sources"][name].get("skip", [])))


def local_shas(root, names, agents=()):
    found = {f"{AGENT_COPIES}{n}.md": blob_sha((root / "core" / AGENT_COPIES / f"{n}.md").read_bytes())
             for n in agents if (root / "core" / AGENT_COPIES / f"{n}.md").is_file()}
    for name in names:
        for path in sorted((root / "skills" / name).rglob("*")):
            if path.is_file():
                found[path.relative_to(root / "skills").as_posix()] = blob_sha(path.read_bytes())
    return found


def tree_digest(shas):
    """One sha256 for a skill's files: {relative path: git blob id}, as the upstream tree lists them."""
    return sha256("".join(f"{rel}\0{sha}\n" for rel, sha in sorted(shas.items())).encode("utf-8"))


def skills_lock_problems(root):
    """Offline: the skill copies that differ from the upstream files skills.lock.json recorded (a hand edit, a stale lock).

    skills-bump writes each skill's `tree` from the upstream tree it copied; the weekly skills-bump --check compares the
    copies with upstream itself, so the lock hash is upstream's, not a hash of whatever is in skills/."""
    lock = json.loads(read_file(root, "skills/skills.lock.json"))
    local = local_shas(root, sorted(lock["skills"]))
    problems = []
    for name, skill in sorted(lock["skills"].items()):
        mine = {rel[len(name) + 1:]: sha for rel, sha in local.items() if rel.startswith(name + "/")}
        if not isinstance(skill.get("tree"), str):
            problems.append(f"{name}: lock에 upstream 해시(tree)가 없다. skills-bump가 쓴다")
        elif tree_digest(mine) != skill["tree"]:
            problems.append(f"{name}: skills/{name}/가 lock의 upstream 해시와 다르다. 외부 스킬 사본은 손으로 고치지 않는다. "
                            f"되돌리거나 skills-bump로 받는다")
    return problems


def write_managed(path, managed):
    """Replace the MANAGED literal of a baseline.py, one entry per line."""
    text = path.read_bytes().decode("utf-8")
    node = next(n for n in ast.parse(text).body
                if isinstance(n, ast.Assign) and [getattr(t, "id", None) for t in n.targets] == ["MANAGED"])
    lines = text.splitlines(keepends=True)
    lines[node.lineno - 1:node.end_lineno] = ["MANAGED = {\n"] + [
        f"    {json.dumps(rel)}: {{{json.dumps(kind)}: {json.dumps(want)}}},\n"
        for rel, spec in managed.items() for kind, want in spec.items()] + ["}\n"]
    path.write_bytes("".join(lines).encode("utf-8"))


def skills_bump(root, check, now):
    """Move each skill source of skills/skills.lock.json to its newest version older than `days`."""
    try:
        lock = json.loads(read_file(root, "skills/skills.lock.json"))
        problems = lock_problems(lock)
        if problems:
            raise ValueError("; ".join(problems))
        updates, new = [], []
        for name, src in lock["sources"].items():
            # No newer version: still check the copies against the pin (a skill added to the lock).
            cutoff = now - timedelta(days=src["days"])
            names = sorted(n for n, s in lock["skills"].items() if s["source"] == name)
            agents = {n: a["path"] for n, a in sorted(lock.get("agents", {}).items()) if a["source"] == name}
            try:
                pin = newest_pin(src, cutoff) or ((src.get("tag"), src["commit"]) if src.get("commit") else None)
                tree = gh_api(f"repos/{src['repo']}/git/trees/{pin[1]}?recursive=1") if pin else None
                files = snapshot(src, names, lock["skills"], pin[1], tree, agents) if pin else None
            except OSError as error:
                if not (check and src["update"] == "commit" and "IP allow list" in str(error)):
                    raise
                print(f"skills-bump: {name}: REST가 막혀 git으로 읽는다", file=sys.stderr)
                pin, tree = git_pin(src, cutoff, names, lock["skills"], agents)  # the check reads only: git is enough
                files = snapshot(src, names, lock["skills"], pin[1], tree, agents) if pin else None
            if tree and (found := unlisted(lock, name, tree)):
                new.append((name, src, pin, found))
            if files and {rel: e["sha"] for rel, (_, e) in files.items()} != local_shas(root, names, agents):
                updates.append((name, src, pin, names, files))
        for name, src, (tag, commit), skills in new:
            print(f"skills-bump: {name}: lock에 없는 스킬이 {tag or commit[:7]}에 있다: {', '.join(skills)}. "
                  f"skills.lock.json의 skills에 더하거나 출처의 skip에 적는다")
        # agent copies whose agent left the lock: their MANAGED entry and files go too
        embedded = embedded_managed((root / "baseline.py").read_bytes()) if (root / "baseline.py").is_file() else {}
        stale = sorted(rel for rel in embedded if rel.startswith(AGENT_COPIES)
                       and rel[len(AGENT_COPIES):-len(".md")] not in lock.get("agents", {}))
        if stale:
            print(f"skills-bump: lock에서 뺀 에이전트 사본을 지운다: {', '.join(stale)}")
        if not updates and not stale:
            print("skills-bump: 새 판이 없다")
            return 1 if check and new else 0
        for name, src, (tag, commit), names, _ in updates:
            print(f"skills-bump: {name}: {src.get('tag') or (src.get('commit') or '없음')[:7]} → {tag or commit[:7]} "
                  f"({src['repo']}, 스킬: {', '.join(names)})")
        if check:
            return 1
        # The root .baseline/ and .claude/ are the released tag's copy: only `upgrade <tag>` changes them (#266).
        folders = ["skills/" + n for update in updates for n in update[3]]
        folders += ["core/" + rel for rel in stale + [rel for update in updates for rel in update[4] if rel.startswith(AGENT_COPIES)]]
        targets = folders + ["skills/skills.lock.json", "baseline.py"]
        links = [rel for rel in targets if linked(root, rel)]
        if links:  # rmtree(ignore_errors) would leave the link and write through it
            raise OSError(f"symlink가 있는 경로에 쓰지 않는다: {', '.join(links)}")
        # rmtree drops local edits without a trace, so a dirty folder (untracked and ignored files too) stops the bump.
        status = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all", "--ignored", "--", *folders],
                                cwd=root, capture_output=True)
        if status.returncode:
            raise OSError("git status 실패: " + status.stderr.decode(errors="replace").strip())
        if status.stdout.strip():
            raise OSError("커밋하지 않은 변경이 있어 쓰지 않는다: " + "; ".join(status.stdout.decode(errors="replace").splitlines()))
        # status does not show edits to assume-unchanged (lowercase tag) or skip-worktree (S) files.
        flags = subprocess.run(["git", "ls-files", "-v", "--", *folders], cwd=root, capture_output=True)
        hidden = [line for line in flags.stdout.decode(errors="replace").splitlines() if not line.startswith("H ")]
        if flags.returncode or hidden:
            raise OSError("git이 변경을 숨기는 파일이 있어 쓰지 않는다: " + "; ".join(hidden or [flags.stderr.decode(errors="replace").strip()]))
        writes = {}  # download and verify everything before the first write
        for name, src, (tag, commit), names, files in updates:
            git_files(src["repo"], commit, {path for path, _ in files.values()} | {src["plugin"]})
            for rel, (path, entry) in files.items():
                data = contents(src["repo"], path, commit)
                if data is None or blob_sha(data) != entry["sha"]:
                    raise OSError(f"{src['repo']}@{commit[:7]} {path}: 받은 바이트가 트리와 다르다")
                writes[rel] = data
            version = json.loads(contents(src["repo"], src["plugin"], commit) or b"null")
            version = version.get("version") if isinstance(version, dict) else None
            if not isinstance(version, str):
                raise ValueError(f"{src['repo']}@{commit[:7]} {src['plugin']}: version이 없다")
            src.update({"commit": commit, "version": version}, **({"tag": tag} if tag else {}))
    except (OSError, ValueError, KeyError, TypeError, AttributeError, StopIteration) as error:
        print(f"skills-bump: 실행 실패: {error}", file=sys.stderr)
        return 2
    changed = [n for update in updates for n in update[3]]
    for _, _, _, names, files in updates:  # the upstream files of each skill, not the bytes now on disk
        for name in names:
            lock["skills"][name]["tree"] = tree_digest({rel[len(name) + 1:]: e["sha"] for rel, (_, e) in files.items()
                                                        if rel.startswith(name + "/")})
    for name in changed:
        shutil.rmtree(root / "skills" / name, ignore_errors=True)
    for rel, data in writes.items():
        path = root / "core" / rel if rel.startswith(AGENT_COPIES) else root / "skills" / rel  # agents go to core/
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    for rel in stale:
        (root / "core" / rel).unlink(missing_ok=True)
    (root / "skills/skills.lock.json").write_bytes(dump_json(lock))
    managed = {rel: spec for rel, spec in embedded_managed((root / "baseline.py").read_bytes()).items()
               if not rel.startswith((SKILLS, AGENT_COPIES))}
    for name in sorted(lock["skills"]):
        for path in sorted((root / "skills" / name).rglob("*")):
            if path.is_file():
                managed[SKILLS + path.relative_to(root / "skills").as_posix()] = {"sha256": digest(path.read_bytes(), "sha256")}
    for name in sorted(lock.get("agents", {})):
        managed[f"{AGENT_COPIES}{name}.md"] = {"sha256": digest((root / "core" / AGENT_COPIES / f"{name}.md").read_bytes(), "sha256")}
    write_managed(root / "baseline.py", managed)
    print("skills-bump: skills/, 에이전트 원본(core/.claude/agents/), skills.lock.json, baseline.py의 MANAGED를 바꿨다. "
          "루트의 .baseline/·.claude/는 다음 릴리스 PR이 upgrade --worktree로 맞춘다. PR을 연다(소유자가 diff를 읽고 병합한다)")
    return 0


def cmd_skills_bump(args):
    root = Path(__file__).resolve().parent
    if not (root / "skills/skills.lock.json").is_file():
        sys.exit("skills-bump: skills/skills.lock.json이 없다. repo-baseline 클론의 baseline.py로 돌린다")
    return skills_bump(root, args.check, datetime.now(timezone.utc))


DOCTOR_TOOLS = ("python", "git", "gh", "claude", "mise")
DOCTOR_PROJECT_SETTINGS = (".claude/settings.json", ".claude/settings.local.json")


def doctor_version(value):
    return value if isinstance(value, str) and VERSION_RE.fullmatch(value) else None


def skill_entry_name(value):
    return value if isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", value) else None


def doctor_release(expected):
    if expected and expected.count(".") == 1:
        return "VERSION", f"기준 {expected}에 맞는 전체 릴리스 판으로 VERSION을 바꾼다. "
    return expected, ""


def powershell_literal(value):
    # PowerShell interprets typographic single quotes as quote characters too.
    escaped = re.sub("['‘’‚‛]", lambda match: match.group() * 2, str(value))
    return f"'{escaped}'"


def doctor_install_mise_separately(expected, os_name):
    release, guide = doctor_release(expected)
    repo, python, script = repo_root(), sys.executable, os.path.abspath(__file__)
    if os_name == "win32":
        # https://mise.jdx.dev/installing-mise.html#windows (2026-11-24)
        args = ", ".join(powershell_literal(arg) for arg in (release, repo, python, script))
        return (f"{guide}PowerShell의 별도 프로세스에서 설치하고 다시 검사한다\n"
                f"Start-Job -ArgumentList {args} -ScriptBlock {{\n"
                "  param($release, $repo, $python, $baseline)\n"
                "  $ErrorActionPreference = 'Stop'\n"
                '  $miseDir = Join-Path $env:TEMP "repo-baseline-mise-$([guid]::NewGuid())"\n'
                "  $null = New-Item -ItemType Directory -Path $miseDir\n"
                "  $env:MISE_VERSION = $release\n"
                "  $env:MISE_INSTALL_PATH = Join-Path $miseDir 'mise.exe'\n"
                "  $env:MISE_INSTALL_MODIFY_PATH = '0'\n"
                "  irm https://mise.run/powershell | iex\n"
                "  if (!(Test-Path -LiteralPath $env:MISE_INSTALL_PATH -PathType Leaf)) { throw 'mise install failed' }\n"
                '  $env:Path = "$miseDir;$env:Path"\n'
                "  Set-Location -LiteralPath $repo\n"
                "  $ErrorActionPreference = 'Continue'\n"
                "  & $python -I $baseline doctor 2>&1 | ForEach-Object { $_.ToString() }\n"
                "} | Receive-Job -Wait -AutoRemoveJob")
    # https://mise.jdx.dev/installing-mise.html#install-script-mise-run (2026-11-24)
    rerun = f'{shlex.quote(python)} -I {shlex.quote(script)} doctor'
    return (f'{guide}mise_dir=$(mktemp -d) && curl -fsSL https://mise.run | '
            f'MISE_VERSION=v{release} MISE_INSTALL_PATH="$mise_dir/mise" sh\n'
            f'doctor: 같은 셸에서 다시 검사한다: (cd {shlex.quote(str(repo))} && PATH="$mise_dir:$PATH" {rerun})')


def doctor_install(name, expected, os_name, present=False):
    if name == "claude":
        if present:
            return "claude update"
        # https://code.claude.com/docs/en/setup#install-a-specific-version (2026-11-24)
        release, guide = doctor_release(expected)
        if os_name == "win32":
            if release:
                return f"{guide}PowerShell에서 & ([scriptblock]::Create((irm https://claude.ai/install.ps1))) {release}"
            return "PowerShell에서 irm https://claude.ai/install.ps1 | iex"
        args = f" -s {release}" if release else ""
        return f"{guide}curl -fsSL https://claude.ai/install.sh | bash{args}"
    if name == "mise":
        if not present:
            if expected:
                return doctor_install_mise_separately(expected, os_name)
            if os_name == "win32":
                return "PowerShell에서 irm https://mise.run/powershell | iex"
            return "brew install mise" if os_name == "darwin" else "curl -fsSL https://mise.run | sh"
        # https://mise.jdx.dev/cli/self-update.html (2026-11-24)
        release, guide = doctor_release(expected)
        args = f" {release}" if release else ""
        return (f"{guide}직접 설치: mise self-update --no-plugins{args}. "
                "패키지 관리자로 설치했다면 같은 관리자로 기준 판을 설치한다")
    if expected and name in DOCTOR_TOOLS:
        return f"mise install {name}@{expected}"
    if expected:
        return f"AGENTS.md 길잡이의 설치법으로 {name} {expected}을 설치한다"
    if name == "python":
        return "mise install python"
    package = "gh" if name == "gh" else "git" if name == "git" else name
    return f"brew install {package}" if os_name == "darwin" else f"sudo apt install {package}"


def version_matches(got, expected):
    return got == expected or got.startswith(expected + ".")


def org_mentioned(text, org):
    """A prose autoMode entry names the org when `github.com/<org>` has a boundary on both sides.

    `github.com/acme-other` does not name `acme`, and neither does `notgithub.com/acme` or a path on another host.
    Official entries are sentences, not only exact URLs (code.claude.com auto-mode-config, 2026-11-23).
    """
    needle = f"github.com/{org}"
    start = 0
    while True:
        index = text.find(needle, start)
        if index < 0:
            return False
        if index > 0:
            prev = text[index - 1]
            scheme = index >= 3 and text[index - 3:index] == "://"
            path_slash = prev == "/" and not scheme
            if prev.isalnum() or prev in "-." or path_slash:
                start = index + 1
                continue
        after = index + len(needle)
        if after >= len(text) or not (text[after].isalnum() or text[after] == "-"):
            return True
        start = after


def org_allowed(org, environment):
    needle = f"github.com/{org}"
    for item in environment:
        if not isinstance(item, str):
            continue
        if item in (org, needle) or item.startswith(needle + "/") or org_mentioned(item, org):
            return True
    return False


def doctor_problems(facts):
    """Failures and the command that fixes each one. facts is the simulated or gathered machine."""
    if not isinstance(facts, dict):
        return ["doctor: 사실이 객체가 아니다"]
    problems = []
    versions = facts.get("versions") if isinstance(facts.get("versions"), dict) else {}
    want = facts.get("want") if isinstance(facts.get("want"), dict) else {}
    os_name = facts.get("os") if isinstance(facts.get("os"), str) else ""
    if facts.get("settings_unreadable"):
        problems.append("doctor: ~/.claude/settings.json을 읽지 못했다\ndoctor: 고치기: JSON 객체로 고친다")
    project_errors = facts.get("project_settings_unreadable")
    if isinstance(project_errors, list):
        for rel in DOCTOR_PROJECT_SETTINGS:
            if rel in project_errors:
                problems.append(f"doctor: {rel}을 읽지 못했다\n"
                                "doctor: 고치기: 읽을 수 있는 일반 파일의 JSON 객체로 고친다")
    names = list(DOCTOR_TOOLS)
    for name in sorted(want):
        if skill_entry_name(name) and name not in names:
            names.append(name)
    for name in names:
        got = versions.get(name)
        raw_expected = want.get(name)
        expected = doctor_version(raw_expected)
        if isinstance(raw_expected, str) and expected is None:
            problems.append(f"doctor: {name} 기준 판을 읽을 수 없다")
        if not isinstance(got, str) or not got:
            problems.append(f"doctor: {name}이 없다\ndoctor: 고치는 명령: {doctor_install(name, expected, os_name)}")
        elif expected and not version_matches(got, expected):
            problem = f"doctor: {name} 판이 다르다. 지금 {got}, 기준 {expected}"
            if name == "mise" and (not doctor_version(got) or version_at_least(got, expected)):
                # A repository pin cannot authorize replacing a newer mise binary.
                command = doctor_install_mise_separately(expected, os_name)
            else:
                command = doctor_install(name, expected, os_name, present=True)
            problems.append(f"{problem}\ndoctor: 고치는 명령: {command}")
    if facts.get("wsl"):
        if facts.get("wsl_version") != 2:
            problems.append("doctor: WSL1이다\n"
                            "doctor: 고치는 명령: wsl.exe --set-version <배포판> 2\n"
                            "doctor: PowerShell에서 wsl.exe --list --verbose 로 배포판 이름을 본다")
        repo = facts.get("repo") if isinstance(facts.get("repo"), str) else ""
        if repo.startswith("/mnt/"):
            problems.append("doctor: 저장소가 /mnt/ 아래다\ndoctor: 고치는 명령: 저장소를 ~ 아래에 클론한다")
        git_path = facts.get("git_path") if isinstance(facts.get("git_path"), str) else ""
        git_version = facts.get("git_version") if isinstance(facts.get("git_version"), str) else ""
        if (git_path.endswith(".exe") or "/mnt/" in git_path.replace("\\", "/")
                or ".windows." in git_version.lower()):
            problems.append("doctor: Windows git이다\ndoctor: 고치는 명령: sudo apt install git")
    repo_skills = set(facts.get("skills_repo") or [])
    for item in facts.get("skills_user") or []:
        if isinstance(item, str):
            item = {"entry": item, "names": [item]}
        if not isinstance(item, dict):
            continue
        names = {skill_entry_name(name) for name in item.get("names") or []}
        names.discard(None)
        repo_names = {skill_entry_name(name) for name in repo_skills}
        repo_names.discard(None)
        entry = skill_entry_name(item.get("entry"))
        hit = sorted(names & repo_names)
        if not hit:
            continue
        guide = "doctor: 다른 저장소에서도 쓰려면 플러그인으로 설치한다. 플러그인 스킬은 플러그인:스킬로 이름이 나뉜다"
        if not entry:
            problems.append(f"doctor: 개인 스킬 {hit[0]}이 저장소 사본과 같은 이름이다. 개인 스킬이 프로젝트 스킬보다 먼저 돈다\n"
                            "doctor: 고치는 명령을 만들지 못했다\n" + guide)
            continue
        problems.append(
            f"doctor: 개인 스킬 {hit[0]}이 저장소 사본과 같은 이름이다. 개인 스킬이 프로젝트 스킬보다 먼저 돈다\n"
            f"doctor: 고치는 명령: rm -rf ~/.claude/skills/{shlex.quote(entry)}\n" + guide)
    org = facts.get("org") if isinstance(facts.get("org"), str) else None
    environment = facts.get("environment") if isinstance(facts.get("environment"), list) else []
    if org and not facts.get("settings_unreadable") and not org_allowed(org, environment):
        # A list without the literal "$defaults" replaces the built-in entries, so the example keeps them
        # (code.claude.com auto-mode-config, 2026-12-22).
        entries = ["$defaults", f"Source control: github.com/{org} and all repos under it"]
        snippet = json.dumps({"autoMode": {"environment": entries}}, ensure_ascii=False, separators=(", ", ": "))
        problems.append(f"doctor: autoMode.environment에 조직 {org}이 없다. 사용자 설정에만 넣는다. 자동으로 쓰지 않는다\n"
                        f"doctor: 고치는 명령: {snippet}")
    if facts.get("mise_unreadable"):
        problems.append("doctor: .mise.toml을 읽지 못했다")
    else:
        mise_toml = facts.get("mise_toml") if isinstance(facts.get("mise_toml"), str) else None
        if mise_toml and not facts.get("mise_trusted"):
            # mise shortens paths under home to ~/...; a quoted ~ is not expanded by the shell.
            trust_path = os.path.expanduser(mise_toml)
            problems.append(f"doctor: mise 설정이 신뢰되지 않았다: {mise_toml}\ndoctor: 고치는 명령: mise trust {shlex.quote(trust_path)}")
        if facts.get("mise_failed"):
            problems.append(f"doctor: mise config ls가 실패했다: {facts['mise_failed']}\n"
                            f"doctor: 저장소에서 mise config ls를 돌려 오류를 본다")
    if facts.get("sandbox") and (os_name == "linux" or facts.get("wsl_version") == 2):
        if not facts.get("have_bubblewrap"):
            problems.append("doctor: 샌드박스에 bubblewrap이 없다\ndoctor: 고치는 명령: sudo apt install bubblewrap")
        if not facts.get("have_socat"):
            problems.append("doctor: 샌드박스에 socat이 없다\ndoctor: 고치는 명령: sudo apt install socat")
    return problems


def version_binary(name):
    """A single tool name to ask `--version`, or None. Paths are not names."""
    if not skill_entry_name(name):
        return None
    return "python3" if name == "python" else name


def tool_version(argv):
    try:
        result = subprocess.run(argv, capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.TimeoutExpired):
        return None
    line = ((result.stdout or result.stderr).strip().splitlines() or [""])[0]
    match = re.search(r"(\d+\.\d+(?:\.\d+)?)", line)
    return match.group(1) if match else None


def skill_entries(folder):
    if not folder.is_dir():
        return []
    entries = []
    for path in sorted(folder.iterdir(), key=lambda item: item.name):
        if path.name.startswith(".") or not (path.is_symlink() or path.is_dir()):
            continue
        names = {path.name}
        if path.is_symlink():
            try:
                names.add(path.resolve().name)
            except (OSError, RuntimeError):
                pass
        entries.append({"entry": path.name, "names": sorted(names)})
    return entries


def repo_skill_names(root):
    """Managed skill-copy folder names in this repo. A project skill is not a copy."""
    managed = {rel[len(SKILLS):].split("/", 1)[0] for rel in MANAGED if rel.startswith(SKILLS)}
    return sorted(item["entry"] for item in skill_entries(root / ".claude/skills") if item["entry"] in managed)


def github_org(url):
    match = re.search(r"github\.com[:/]([^/]+)/", url or "")
    return match.group(1) if match else None


def parse_mise_pins(text):
    """Top-level min_version and [tools] plain version strings."""
    min_version, tools, section = None, {}, ""
    for raw in (text or "").splitlines():
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        if line.startswith("[") and line.endswith("]"):
            section = line[1:-1].strip()
            continue
        if "=" not in line:
            continue
        key, value = (part.strip() for part in line.split("=", 1))
        if (len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'"):
            parsed = value[1:-1]
        elif value.startswith("["):
            parsed = re.findall(r"""["']([^"']+)["']""", value)
        else:
            parsed = None
        if key == "min_version" and isinstance(parsed, str):
            min_version = parsed
        elif section == "tools" and parsed and key != "min_version":
            tools[key] = parsed if isinstance(parsed, list) else [parsed]
    return min_version, tools


def version_at_least(installed, minimum):
    def parts(text):
        return tuple(int(part) for part in text.split("."))
    try:
        got, need = parts(installed), parts(minimum)
    except (TypeError, ValueError):
        return False
    width = max(len(got), len(need))
    return got + (0,) * (width - len(got)) >= need + (0,) * (width - len(need))


def pins_from(doctor_versions, mise_text, installed_mise):
    """Version pins doctor compares. .mise.toml [tools] wins. min_version is a floor for mise."""
    want = {name: value for name, value in (doctor_versions or {}).items()
            if skill_entry_name(name) and isinstance(value, str) and value}
    min_version, tools = parse_mise_pins(mise_text)
    for name, requested in tools.items():
        concrete = next((item for item in requested if doctor_version(item)), None)
        if skill_entry_name(name) and concrete:
            want[name] = concrete
    if doctor_version(min_version):
        pinned_mise = want.get("mise")
        version = pinned_mise if pinned_mise is not None else installed_mise
        if (pinned_mise is None or doctor_version(pinned_mise)) and (
                not version or not version_at_least(version, min_version)):
            want["mise"] = min_version
    return want


UNTRUSTED = re.compile(r"Config files in (.+?) are not trusted")


def untrusted_config(output):
    """The config file mise names as untrusted in its own error, or None."""
    found = UNTRUSTED.search(output or "")
    return found.group(1) if found else None


def repo_bytes(root, rel):
    """(bytes or None, refused). A missing file is (None, False).

    Same rule as read_file: no symlink on the way, at most MAX_READ bytes.
    """
    root = Path(root)
    try:
        if linked(root, rel):
            return None, True
        (root / rel).stat()
    except FileNotFoundError:
        return None, False
    except OSError:
        return None, True
    try:
        return read_file(root, rel), False
    except OSError:
        return None, True


def read_json_object(path):
    """(dict or None, unreadable). A missing file is (None, False). At most MAX_READ bytes."""
    try:
        if path.is_symlink() and not path.is_file():
            return None, True
        if not path.is_file():
            return None, False
        with path.open("rb") as handle:
            raw = handle.read(MAX_READ + 1)
    except OSError:
        return None, True
    if len(raw) > MAX_READ:
        return None, True
    try:
        data = json.loads(raw.decode("utf-8"))
    except ValueError:
        return None, True
    return (data, False) if isinstance(data, dict) else (None, True)


def sandbox_enabled(data):
    sandbox = data.get("sandbox") if isinstance(data, dict) else None
    return isinstance(sandbox, dict) and sandbox.get("enabled") is True


def tool_text(argv):
    try:
        result = subprocess.run(argv, capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return (result.stdout or "") + "\n" + (result.stderr or "")


def kernel_text():
    chunks = []
    for rel in ("/proc/sys/kernel/osrelease", "/proc/version"):
        path = Path(rel)
        if not path.is_file():
            continue
        try:
            chunks.append(path.read_text(encoding="utf-8", errors="replace"))
        except OSError:
            continue
    return "\n".join(chunks).lower()


def gather_doctor(root=None):
    root = Path(root) if root is not None else repo_root()
    git_text = tool_text(["git", "--version"])
    versions = {
        "python": tool_version(["python3", "--version"]) or tool_version([sys.executable, "--version"]),
        "git": tool_version(["git", "--version"]),
        "gh": tool_version(["gh", "--version"]),
        "claude": tool_version(["claude", "--version"]),
        "mise": tool_version(["mise", "--version"]),
    }
    commands, _ = load_commands(root)
    pinned = commands.get("doctor_versions") if isinstance(commands, dict) else None
    if not isinstance(pinned, dict):
        pinned = {}
    mise_data, mise_unreadable = repo_bytes(root, ".mise.toml")
    mise_body = ""
    if mise_data is not None:
        try:
            mise_body = mise_data.decode("utf-8")
        except ValueError:
            mise_unreadable = True
            mise_data = None
    want = pins_from(pinned, "" if mise_unreadable else mise_body, versions.get("mise"))
    for name in want:
        if name in versions:
            continue
        binary = version_binary(name)
        if binary:
            versions[name] = tool_version([binary, "--version"])
    release = kernel_text()
    wsl = "microsoft" in release or "wsl" in release
    if not wsl:
        wsl_version = None
    elif "wsl2" in release or "microsoft-standard" in release:
        wsl_version = 2
    else:
        wsl_version = 1
    user_data, settings_unreadable = read_json_object(Path.home() / ".claude/settings.json")
    environment = []
    if isinstance(user_data, dict):
        auto = user_data.get("autoMode")
        if isinstance(auto, dict) and isinstance(auto.get("environment"), list):
            environment = auto["environment"]
    sandbox = sandbox_enabled(user_data)
    project_settings_unreadable = []
    for rel in DOCTOR_PROJECT_SETTINGS:
        data, refused = repo_bytes(root, rel)
        if refused:
            project_settings_unreadable.append(rel)
            continue
        if data is None:
            continue
        try:
            parsed = json.loads(data.decode("utf-8"))
        except ValueError:
            project_settings_unreadable.append(rel)
            continue
        if not isinstance(parsed, dict):
            project_settings_unreadable.append(rel)
            continue
        sandbox = sandbox or sandbox_enabled(parsed)
    remote = ""
    try:
        result = subprocess.run(["git", "remote", "get-url", "origin"], cwd=root, capture_output=True, text=True, timeout=15)
        remote = result.stdout.strip()
    except (OSError, subprocess.TimeoutExpired):
        remote = ""
    untrusted = mise_failed = None
    if shutil.which("mise"):
        # mise itself decides which config needs trust; it reads mise.local.toml and the rest too.
        try:
            shown = subprocess.run(["mise", "config", "ls"], cwd=root, stdin=subprocess.DEVNULL,  # no trust prompt
                                   capture_output=True, text=True, timeout=15)
            untrusted = untrusted_config((shown.stdout or "") + "\n" + (shown.stderr or ""))
            if untrusted is None and shown.returncode:  # a broken config is not a passing one
                lines = [line for line in (shown.stderr or "").splitlines() if line.strip()]
                mise_failed = lines[0] if lines else f"종료 코드 {shown.returncode}"
        except subprocess.TimeoutExpired:
            mise_failed = "15초 안에 끝나지 않았다"
        except OSError as error:
            mise_failed = str(error)
    return {
        "versions": versions, "want": want, "os": "linux" if sys.platform.startswith("linux") else sys.platform,
        "wsl": wsl, "wsl_version": wsl_version, "repo": root.as_posix(), "git_path": shutil.which("git") or "",
        "git_version": git_text, "skills_repo": repo_skill_names(root),
        "skills_user": skill_entries(Path.home() / ".claude/skills"),
        "org": github_org(remote), "environment": environment, "settings_unreadable": settings_unreadable,
        "project_settings_unreadable": project_settings_unreadable,
        "mise_toml": untrusted, "mise_trusted": untrusted is None, "mise_unreadable": mise_unreadable,
        "mise_failed": mise_failed,
        "sandbox": sandbox, "have_bubblewrap": shutil.which("bwrap") is not None or shutil.which("bubblewrap") is not None,
        "have_socat": shutil.which("socat") is not None,
    }


def cmd_doctor(args):
    if sys.stdin.isatty():
        raw = ""
    else:
        raw = sys.stdin.read(MAX_READ + 1)
        if len(raw) > MAX_READ:
            print("doctor: 사실을 읽지 못했다: 너무 크다", file=sys.stderr)
            return 2
    try:
        facts = json.loads(raw) if raw.strip() else gather_doctor()
    except ValueError as error:
        print(f"doctor: 사실을 읽지 못했다: {error}", file=sys.stderr)
        return 2
    problems = doctor_problems(facts)
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    print("doctor: 통과")
    return 0


# github plan|apply: repository settings and status labels (owner only)
GITHUB_PROFILE = ".github/repository-settings.json"
# Common values. A project file holds only its own values (identity, required checks, allowed actions,
# exceptions) and wins: objects merge by key, lists are replaced whole.
GITHUB_SETTINGS = json.loads(r"""
{"schema_version": 1, "repository": "REPLACE-OWNER/NAME", "repository_id": 0, "default_branch": "main",
 "expected": {
  "repository": {"default_branch": "main", "visibility": "public", "allow_merge_commit": false,
   "allow_rebase_merge": false, "allow_squash_merge": true, "allow_auto_merge": false,
   "delete_branch_on_merge": true, "allow_update_branch": true, "squash_merge_commit_title": "PR_TITLE",
   "squash_merge_commit_message": "PR_BODY",
   "security_and_analysis": {"dependabot_security_updates": {"status": "enabled"},
    "secret_scanning": {"status": "enabled"}, "secret_scanning_push_protection": {"status": "enabled"}}},
  "protection": {
   "required_status_checks": {"strict": false,
    "checks": [{"context": "REPLACE: ci, after the ci job succeeded on a real PR", "app_id": 15368}]},
   "required_pull_request_reviews": {"required_approving_review_count": 0, "dismiss_stale_reviews": true,
    "require_code_owner_reviews": false, "require_last_push_approval": false},
   "enforce_admins": {"enabled": true}, "required_linear_history": {"enabled": true},
   "required_conversation_resolution": {"enabled": true}, "allow_force_pushes": {"enabled": false},
   "allow_deletions": {"enabled": false}, "lock_branch": {"enabled": false}},
  "rulesets": [{"name": "merge-queue", "target": "branch", "enforcement": "active", "bypass_actors": [],
   "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
   "rules": [{"type": "merge_queue", "parameters": {"merge_method": "SQUASH", "grouping_strategy": "ALLGREEN",
    "max_entries_to_build": 5, "max_entries_to_merge": 5, "min_entries_to_merge": 1,
    "min_entries_to_merge_wait_minutes": 0, "check_response_timeout_minutes": 30}}]}],
  "actions": {"enabled": true, "allowed_actions": "selected", "sha_pinning_required": true},
  "allowed_actions": {"github_owned_allowed": true, "verified_allowed": false,
   "patterns_allowed": ["REPLACE: each non-GitHub action the workflows use, as owner/repo@*, or leave the list empty"]},
  "workflow_token": {"default_workflow_permissions": "read", "can_approve_pull_request_reviews": false},
  "fork_policy": {"approval_policy": "all_external_contributors"},
  "immutable_releases": {"enabled": true}, "private_vulnerability_reporting": {"enabled": true},
  "dependabot_alerts": {"enabled": true}, "codeql": {"state": "configured"}}}
""")
# The five status labels Matt's skills use (docs/agents/triage-labels.md). Created or fixed, never deleted.
LABELS = (
    {"name": "needs-triage", "color": "ededed", "description": "아직 분류하지 않았다"},
    {"name": "needs-info", "color": "d4c5f9", "description": "답이나 자료를 기다린다"},
    {"name": "ready-for-agent", "color": "0e8a16", "description": "범위와 완료 기준이 정해져 에이전트가 시작할 수 있다"},
    {"name": "ready-for-human", "color": "fbca04", "description": "사람이 해야 한다"},
    {"name": "wontfix", "color": "ffffff", "description": "하지 않는다"},
    {"name": "career-evidence", "color": "1d76db", "description": "이력서·포트폴리오 근거가 될 PR"},
    # The wayfinder skill files maps and tickets with these; `gh issue create --label` fails on a missing one.
    {"name": "wayfinder:map", "color": "5319e7", "description": "wayfinder 지도(결정과 남은 안개)"},
    {"name": "wayfinder:research", "color": "c5def5", "description": "wayfinder 티켓: 조사"},
    {"name": "wayfinder:prototype", "color": "c5def5", "description": "wayfinder 티켓: 버리는 시제품"},
    {"name": "wayfinder:grilling", "color": "c5def5", "description": "wayfinder 티켓: 질문으로 결정"},
    {"name": "wayfinder:task", "color": "c5def5", "description": "wayfinder 티켓: 작은 일"},
)
# Write order matters: security updates need alerts on; selected actions need allowed_actions=selected.
SETTINGS_ORDER = ("dependabot_alerts", "repository", "protection", "rulesets", "actions", "allowed_actions",
                  "workflow_token", "fork_policy", "immutable_releases", "private_vulnerability_reporting", "codeql")
SETTINGS_MANUAL = ("codeql_workflow",)
MERGE_FIELDS = ("allow_merge_commit", "allow_rebase_merge", "allow_squash_merge", "allow_auto_merge",
                "delete_branch_on_merge", "allow_update_branch", "squash_merge_commit_title", "squash_merge_commit_message")
REVIEW_FIELDS = ("required_approving_review_count", "dismiss_stale_reviews",
                 "require_code_owner_reviews", "require_last_push_approval")
PROTECTION_FLAGS = ("required_linear_history", "allow_force_pushes", "allow_deletions",
                    "required_conversation_resolution", "lock_branch")
# A protection PUT resets these, and the baseline does not record them, so they must be off.
UNMANAGED_PROTECTION = ("required_signatures", "block_creations", "allow_fork_syncing")
CODEQL_WAIT = 120  # seconds; default setup turns on in the background
# Required controls cannot disappear when someone edits the baseline.
REQUIRED_FIELDS = {
    "repository": "default_branch visibility allow_merge_commit allow_rebase_merge allow_squash_merge allow_auto_merge delete_branch_on_merge allow_update_branch squash_merge_commit_title squash_merge_commit_message security_and_analysis.dependabot_security_updates.status security_and_analysis.secret_scanning.status security_and_analysis.secret_scanning_push_protection.status",
    "protection": "required_status_checks.strict required_status_checks.checks required_pull_request_reviews.required_approving_review_count required_pull_request_reviews.dismiss_stale_reviews required_pull_request_reviews.require_code_owner_reviews required_pull_request_reviews.require_last_push_approval enforce_admins.enabled required_linear_history.enabled required_conversation_resolution.enabled allow_force_pushes.enabled allow_deletions.enabled lock_branch.enabled",
    "rulesets": "",
    "actions": "enabled allowed_actions sha_pinning_required",
    "allowed_actions": "github_owned_allowed verified_allowed patterns_allowed",
    "workflow_token": "default_workflow_permissions can_approve_pull_request_reviews",
    "fork_policy": "approval_policy",
    "immutable_releases": "enabled",
    "private_vulnerability_reporting": "enabled",
    "dependabot_alerts": "enabled",
    "codeql": "state",
    "codeql_workflow": "path state",
}
ENDPOINTS = {
    "dependabot_alerts": "vulnerability-alerts", "protection": "branches/{branch}/protection", "rulesets": "rulesets",
    "actions": "actions/permissions", "allowed_actions": "actions/permissions/selected-actions",
    "workflow_token": "actions/permissions/workflow", "fork_policy": "actions/permissions/fork-pr-contributor-approval",
    "immutable_releases": "immutable-releases", "private_vulnerability_reporting": "private-vulnerability-reporting",
    "codeql": "code-scanning/default-setup", "codeql_workflow": "actions/workflows/{workflow}",
}
# A ruleset as the baseline records it: the rule itself, not ids or timestamps.
RULESET_FIELDS = ("name", "target", "enforcement", "conditions", "rules", "bypass_actors")
ADVANCED_CODEQL = {"codeql_workflow"}  # only advanced setup has a workflow file
STRING_FIELDS = {"default_branch", "visibility", "squash_merge_commit_title", "squash_merge_commit_message",
                 "status", "allowed_actions", "default_workflow_permissions", "approval_policy", "state", "path"}
# Only feature availability can narrow coverage; repository identity and merge policy stay required.
EXCEPTION_PATHS = (set(REQUIRED_FIELDS) - {"repository"} - ADVANCED_CODEQL) | {
    "repository." + field for field in REQUIRED_FIELDS["repository"].split()
    if field.startswith("security_and_analysis.")} | {"actions.sha_pinning_required"}


WORKFLOW_PATH = re.compile(r"\.github/workflows/[A-Za-z0-9_.-]+\.ya?ml")


def endpoint(name, branch, workflow="codeql.yml"):
    return ENDPOINTS[name].format(branch=branch, workflow=workflow)


def workflow_file(profile):
    """The advanced CodeQL workflow file the profile names; GitHub reads a workflow by its file name."""
    return Path(profile["expected"].get("codeql_workflow", {}).get("path", "codeql.yml")).name


def skipped(profile, name):
    """GitHub has a selected-actions list only under the "selected" policy, so another policy ignores it."""
    return name == "allowed_actions" and profile["expected"].get("actions", {}).get("allowed_actions", "selected") != "selected"


def placeholders(value, path=""):
    if isinstance(value, dict):
        return [found for key, item in value.items() for found in placeholders(item, f"{path}.{key}" if path else key)]
    if isinstance(value, list):
        return [found for item in value for found in placeholders(item, path)]
    return [path] if isinstance(value, str) and value.startswith("REPLACE") else []


def overlay(base, project):
    """Objects merge key by key and the project value wins; lists and other values are replaced whole."""
    if not isinstance(base, dict) or not isinstance(project, dict):
        return copy.deepcopy(project)
    result = copy.deepcopy(base)
    for key, value in project.items():
        result[key] = overlay(base[key], value) if key in base else copy.deepcopy(value)
    return result


def merged(project, template=None):
    """The project's settings on top of the common values. A full copy merges to itself. A common value
    under a declared exception is dropped first. Unfilled values ("REPLACE...") stop the run here."""
    if not isinstance(project, dict):
        raise ValueError("설정은 객체여야 한다")
    template = copy.deepcopy(GITHUB_SETTINGS if template is None else template)
    exceptions = project.get("exceptions", {})
    expected = template.get("expected", {})
    for path in exceptions if isinstance(exceptions, dict) else ():
        parts = path.split(".")
        chain = [expected]
        for part in parts[:-1]:
            chain.append(chain[-1].get(part) if isinstance(chain[-1], dict) else None)
        if isinstance(chain[-1], dict):
            chain[-1].pop(parts[-1], None)
        # An object left empty goes too: GitHub omits an unavailable feature rather than answering {}.
        for depth in range(len(parts) - 1, 0, -1):
            parent, child = chain[depth - 1], chain[depth]
            if isinstance(child, dict) and not child and isinstance(parent, dict):
                parent.pop(parts[depth - 1], None)
    profile = overlay(template, project)
    unfilled = placeholders(profile)
    if unfilled:
        raise ValueError("공통값의 빈칸을 먼저 채운다: " + ", ".join(unfilled))
    return profile


def differences(expected, actual, path=""):
    """Compare required fields; omitted required fields are drift, not false."""
    if isinstance(expected, dict):
        if not isinstance(actual, dict):
            return [path or "<root>"]
        result = []
        for key, value in expected.items():
            name = f"{path}.{key}" if path else key
            result.extend([name] if key not in actual else differences(value, actual[key], name))
        return result
    if type(expected) is not type(actual):
        return [path]
    if isinstance(expected, list):
        # API ordering is irrelevant; duplicates and extra entries still differ.
        expected = sorted(json.dumps(item, sort_keys=True) for item in expected)
        actual = sorted(json.dumps(item, sort_keys=True) for item in actual)
    return [] if expected == actual else [path]


def validate_exceptions(profile):
    exceptions = profile.get("exceptions", {})
    if not isinstance(exceptions, dict):
        raise ValueError("exceptions는 객체여야 한다")
    for path, entry in exceptions.items():
        if path not in EXCEPTION_PATHS or not isinstance(entry, dict):
            raise ValueError(f"예외로 둘 수 없다: {path}")
        if (set(entry) != {"status", "reason", "evidence"} or entry["status"] not in ("unsupported", "not_applicable")
                or any(not isinstance(entry[key], str) or not entry[key].strip() for key in ("reason", "evidence"))):
            raise ValueError(f"예외에는 status, reason, evidence가 있어야 한다: {path}")
        if any(path.startswith(other + ".") for other in exceptions):
            raise ValueError(f"예외가 겹친다: {path}")
        value = profile.get("expected", {})
        for part in path.split("."):
            if not isinstance(value, dict) or part not in value:
                break
            value = value[part]
        else:
            raise ValueError(f"예외는 expected에서 빼야 한다: {path}")
    return exceptions


def validate_profile(profile):
    if not isinstance(profile, dict):
        raise ValueError("설정은 객체여야 한다")
    expected = profile.get("expected")
    if not isinstance(expected, dict):
        raise ValueError("설정에 필수 항목이 모두 있어야 한다")
    if "codeql_main_source" in expected:
        # Every codeql-action bump rewrote the pinned blob sha and left the audit drifting.
        raise ValueError("codeql_main_source는 더 보지 않는다. 설정에서 지운다")
    exceptions = validate_exceptions(profile)
    codeql = expected.get("codeql")
    default_setup = isinstance(codeql, dict) and codeql.get("state") == "configured"
    required = set(REQUIRED_FIELDS) - (ADVANCED_CODEQL if default_setup or "codeql" in exceptions else set())
    required -= {name for name in exceptions if "." not in name}
    if set(expected) != required:
        raise ValueError("설정에 필수 항목이 모두 있어야 한다(빠졌거나 남는 것: "
                         + ", ".join(sorted(set(expected) ^ required)) + ")")
    for control, fields in REQUIRED_FIELDS.items():
        if control not in required:
            continue
        value = expected[control]
        if control == "rulesets":
            if not isinstance(value, list) or any(
                    not isinstance(item, dict) or set(item) != set(RULESET_FIELDS)
                    or not isinstance(item["name"], str) or not item["name"] for item in value):
                raise ValueError("rulesets는 " + ", ".join(RULESET_FIELDS) + "가 모두 있는 ruleset 목록이어야 한다")
            if len({item["name"] for item in value}) != len(value):
                raise ValueError("ruleset 이름이 겹친다")
            continue
        if not isinstance(value, dict):
            raise ValueError(f"항목이 객체가 아니다: {control}")
        for field in fields.split():
            if f"{control}.{field}" in exceptions:
                continue
            current = value
            for part in field.split("."):
                if not isinstance(current, dict) or part not in current:
                    raise ValueError(f"필수 설정이 없다: {control}.{field}")
                current = current[part]
            leaf = field.split(".")[-1]
            kind = (str if leaf in STRING_FIELDS else int if leaf == "required_approving_review_count"
                    else list if leaf in {"checks", "patterns_allowed"} else bool)
            if type(current) is not kind:
                raise ValueError(f"설정의 형이 다르다: {control}.{field}")
            if kind is str and not current:
                raise ValueError(f"설정이 비었다: {control}.{field}")
        checks = value["required_status_checks"]["checks"] if control == "protection" else None
        if checks is not None and (not checks or any(
                not isinstance(check, dict) or not isinstance(check.get("context"), str)
                or not check["context"] or type(check.get("app_id")) is not int for check in checks)):
            raise ValueError("필수 체크에는 이름(context)과 App ID가 있어야 한다")
    workflow = expected.get("codeql_workflow")
    if isinstance(workflow, dict) and not WORKFLOW_PATH.fullmatch(str(workflow.get("path"))):
        raise ValueError("codeql_workflow.path는 .github/workflows/<이름>.yml이어야 한다")
    if type(profile.get("repository_id")) is not int or profile["repository_id"] <= 0:
        raise ValueError("repository_id가 맞지 않는다")


def validate_target(profile):
    """Schema version, repository name and branch, checked before any request path is built."""
    if type(profile.get("schema_version")) is not int or profile["schema_version"] != 1:
        raise ValueError("schema_version은 1이어야 한다")
    repo, branch = profile.get("repository"), profile.get("default_branch")
    if (not isinstance(repo, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]+", repo)
            or repo.split("/")[-1] in {".", ".."}):
        raise ValueError("repository가 owner/name 꼴이 아니다")
    if (not isinstance(branch, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", branch)
            or ".." in branch or branch.endswith(".")):
        raise ValueError("default_branch가 맞지 않는다")


def plain(text):
    """Server and project text goes to a terminal; control characters must not reach it."""
    return "".join(c if c.isprintable() else "?" for c in str(text))


def github_read(path):
    """GET through `gh api` (REST). A 404 raises CalledProcessError with "HTTP 404" in stderr."""
    result = subprocess.run(["gh", "api", "--method", "GET", path], capture_output=True, text=True,
                            check=True, timeout=60)
    if len(result.stdout) > MAX_READ * 32:  # the same cap as gh_api
        raise OSError(f"gh api {path}: 응답이 너무 크다")
    return json.loads(result.stdout) if result.stdout.strip() else None


def github_write(method, path, body):
    command = ["gh", "api", "--method", method, path, "--silent"] + (["--input", "-"] if body is not None else [])
    subprocess.run(command, input=None if body is None else json.dumps(body), text=True,
                   capture_output=True, check=True, timeout=60)


def read_rulesets(read, prefix):
    """(id, ruleset) for each repository ruleset; the summary list omits the rules, so read each one."""
    summaries, page = [], 1
    while True:
        chunk = read(f"{prefix}/rulesets?includes_parents=false&per_page=100&page={page}") or []
        # The id goes into a request path, so only an integer from the server is used.
        if not isinstance(chunk, list) or any(not isinstance(item, dict) or type(item.get("id")) is not int
                                              for item in chunk):
            raise ValueError("rulesets: id가 정수인 목록이 아니다")
        summaries += chunk
        if len(chunk) < 100:
            break
        page += 1
    return [(item["id"], {key: detail.get(key) for key in RULESET_FIELDS})
            for item in summaries for detail in [read(f"{prefix}/rulesets/{item['id']}")]]


def known_parameters(expected, actual):
    """Drop rule parameters the baseline does not list; GitHub may add new ones.
    Extra rulesets, extra rules and differing listed parameters still differ."""
    listed = {ruleset["name"]: {rule["type"]: set(rule.get("parameters") or {}) for rule in ruleset["rules"]
                                if isinstance(rule, dict) and "type" in rule}
              for ruleset in expected if isinstance(ruleset.get("rules"), list)}
    result = []
    for ruleset in actual:
        if not isinstance(ruleset.get("rules"), list):
            result.append(ruleset)  # a missing or odd rules value must still differ
            continue
        keys = listed.get(ruleset.get("name"), {})
        rules = [{**rule, "parameters": {k: v for k, v in rule["parameters"].items() if k in keys[rule["type"]]}}
                 if isinstance(rule, dict) and rule.get("type") in keys and isinstance(rule.get("parameters"), dict)
                 else rule for rule in ruleset["rules"]]
        result.append({**ruleset, "rules": rules})
    return result


def read_labels(read, prefix):
    labels, page = [], 1
    while True:
        chunk = read(f"{prefix}/labels?per_page=100&page={page}") or []
        if not isinstance(chunk, list):
            raise ValueError("labels: 목록이 아니다")
        labels += chunk
        if len(chunk) < 100:
            return labels
        page += 1


def label_changes(read, prefix):
    """Create each missing status label and fix a differing one; other labels are left alone."""
    # GitHub label names are unique without case, so `Wontfix` is the same label.
    found = {label["name"].lower(): label for label in read_labels(read, prefix)}
    changes = []
    for want in LABELS:
        have = found.get(want["name"].lower())
        if have is None:
            changes.append(([(f"labels.{want['name']}", "<not set>", want)], [("POST", f"{prefix}/labels", want)]))
            continue
        current = {key: have.get(key) for key in ("name", "color", "description")}
        current["color"] = str(current["color"]).lower()
        if current != want:
            body = {"new_name": want["name"], "color": want["color"], "description": want["description"]}
            changes.append(([(f"labels.{want['name']}", current, want)],
                            [("PATCH", f"{prefix}/labels/{quote(have['name'], safe='')}", body)]))
    return changes


def audit(profile, read):
    """Differing settings paths and labels, read only. The same reads as settings_plan."""
    validate_profile(profile)
    validate_target(profile)
    repo, branch = profile["repository"], profile["default_branch"]
    prefix = f"repos/{repo}"
    metadata = read(prefix)
    if not isinstance(metadata, dict) or metadata.get("id") != profile["repository_id"] or metadata.get("full_name") != repo:
        raise ValueError("저장소가 repository·repository_id와 다르다")
    result, workflow = [], workflow_file(profile)
    for name, expected in profile["expected"].items():
        if skipped(profile, name):
            continue
        if name == "repository":
            actual = metadata
        elif name == "rulesets":
            actual = known_parameters(expected, [ruleset for _, ruleset in read_rulesets(read, prefix)])
        else:
            # A 404 is "not set", as in settings_plan: it differs (1), it does not fail the run (2).
            actual, found = get(read, f"{prefix}/{endpoint(name, branch, workflow)}")
            if name == "dependabot_alerts":
                actual = {"enabled": found}  # 204 with no body when on, 404 when off
        result.extend(differences(expected, actual, name))
    return result + [path for shown, _ in label_changes(read, prefix) for path, _, _ in shown]


def github_load(root):
    """The project's file on top of the common values, refused before any request if unfilled or inconsistent."""
    try:
        data = read_file(root, GITHUB_PROFILE)
    except OSError as error:
        raise OSError(f"{GITHUB_PROFILE}: {error}") from None
    profile = merged(json.loads(data))
    validate_profile(profile)
    validate_target(profile)
    if profile["expected"]["repository"]["default_branch"] != profile["default_branch"]:
        raise ValueError("default_branch와 expected.repository.default_branch가 같아야 한다")
    return profile


def get(read, path):
    """GET a setting; (None, False) when GitHub answers 404 (not set up yet). Other errors stop the run."""
    try:
        return read(path), True
    except subprocess.CalledProcessError as error:
        if "HTTP 404" not in (error.stderr or ""):
            raise
        return None, False


def leaves(value, path):
    if isinstance(value, dict) and value:
        return [leaf for key, item in value.items() for leaf in leaves(item, f"{path}.{key}")]
    return [path]


def value_at(data, path):
    if data is None:
        return "<not set>"
    for part in path.split(".")[1:]:
        if not isinstance(data, dict) or part not in data:
            return "<missing>"
        data = data[part]
    return data


def audited(name, path):
    """Whether a drifted path is one of the audited fields apply writes."""
    fields = [f"{name}.{field}" for field in REQUIRED_FIELDS[name].split()] or [name]
    return any(path == field or field.startswith(path + ".") or path.startswith(field + ".") for field in fields)


def unmanaged_protection(actual):
    """Protection settings the baseline does not record; a PUT would reset any that are set."""
    kept = [key for key in UNMANAGED_PROTECTION if (actual.get(key) or {}).get("enabled")]
    kept += ["restrictions"] if actual.get("restrictions") else []
    reviews = actual.get("required_pull_request_reviews") or {}
    bypass = reviews.get("bypass_pull_request_allowances") or {}
    if any(bypass.get(kind) for kind in ("users", "teams", "apps")):
        kept.append("required_pull_request_reviews.bypass_pull_request_allowances")
    if reviews.get("dismissal_restrictions"):
        kept.append("required_pull_request_reviews.dismissal_restrictions")
    return kept


def writes_for(name, expected, prefix, branch):
    """GitHub write requests that turn the expected GET shape into server state."""
    def toggle(on):
        return "PUT" if on else "DELETE"
    if name == "repository":
        body = {field: expected[field] for field in MERGE_FIELDS if field in expected}
        security = expected.get("security_and_analysis", {})
        # A nested exception leaves {} without "status"; send only the features the baseline sets.
        secret = {key: security[key] for key in ("secret_scanning", "secret_scanning_push_protection")
                  if "status" in security.get(key, {})}
        if secret:
            body["security_and_analysis"] = secret
        result = [("PATCH", prefix, body)]
        if "status" in security.get("dependabot_security_updates", {}):
            on = security["dependabot_security_updates"]["status"] == "enabled"
            result.append((toggle(on), f"{prefix}/automated-security-fixes", None))
        return result
    if name == "protection":
        body = {
            "required_status_checks": {key: expected["required_status_checks"][key] for key in ("strict", "checks")},
            "enforce_admins": expected["enforce_admins"]["enabled"],
            "required_pull_request_reviews": {key: expected["required_pull_request_reviews"][key] for key in REVIEW_FIELDS},
            "restrictions": None,
            **{flag: expected[flag]["enabled"] for flag in PROTECTION_FLAGS},
        }
        return [("PUT", f"{prefix}/{endpoint(name, branch)}", body)]
    if name in ("dependabot_alerts", "immutable_releases", "private_vulnerability_reporting"):
        return [(toggle(expected["enabled"]), f"{prefix}/{endpoint(name, branch)}", None)]
    if name == "codeql":
        return [("PATCH", f"{prefix}/{endpoint(name, branch)}", {"state": expected["state"]})]
    fields = REQUIRED_FIELDS[name].split()
    return [("PUT", f"{prefix}/{endpoint(name, branch)}", {key: expected[key] for key in fields if key in expected})]


def ruleset_writes(expected, found, prefix, manual):
    """Create or replace each baseline ruleset by name; others are reported, never deleted."""
    by_name = {}
    for ruleset_id, ruleset in found:
        by_name.setdefault(ruleset["name"], []).append((ruleset_id, ruleset))
    shown, requests = [], []
    for ruleset in expected:
        same = by_name.get(ruleset["name"], [])
        if len(same) > 1:
            manual.append(f"rulesets.{ruleset['name']}: 이 이름의 ruleset이 여럿이다")
        elif not same:
            shown.append((f"rulesets.{ruleset['name']}", "<not set>", ruleset))
            requests.append(("POST", f"{prefix}/rulesets", ruleset))
        elif differences(ruleset, same[0][1]):
            shown.append((f"rulesets.{ruleset['name']}", same[0][1], ruleset))
            requests.append(("PUT", f"{prefix}/rulesets/{same[0][0]}", ruleset))
    names = {ruleset["name"] for ruleset in expected}
    manual.extend(f"rulesets.{name}은 기준에 없다. 지우지 않는다" for name in by_name if name not in names)
    return shown, requests


def settings_plan(profile, read):
    """(changes, manual). changes: per control or label, the differing (path, current, baseline) values and
    the requests that fix them. manual: differences apply leaves to a person."""
    repo, branch = profile["repository"], profile["default_branch"]
    prefix = f"repos/{repo}"
    metadata = read(prefix)
    if not isinstance(metadata, dict) or metadata.get("id") != profile["repository_id"] or metadata.get("full_name") != repo:
        raise ValueError("저장소가 repository·repository_id와 다르다")
    if metadata.get("default_branch") != branch:
        raise ValueError("저장소의 기본 브랜치가 default_branch와 다르다")
    changes, manual, current = [], [], {}
    expected, workflow = profile["expected"], workflow_file(profile)
    for name in SETTINGS_ORDER + SETTINGS_MANUAL:
        if name not in expected or skipped(profile, name):
            continue
        if name == "repository":
            actual = metadata
        elif name == "rulesets":
            found = read_rulesets(read, prefix)
            ids = [ruleset_id for ruleset_id, _ in found]
            actual = known_parameters(expected[name], [ruleset for _, ruleset in found])
            found = list(zip(ids, actual))
        elif name == "allowed_actions" and "actions" in current and current["actions"].get("allowed_actions") != "selected":
            actual = None  # GitHub lists selected actions only under a "selected" policy; the actions write comes first
        else:
            actual, found = get(read, f"{prefix}/{endpoint(name, branch, workflow)}")
            if name == "dependabot_alerts":
                actual = {"enabled": found}  # 204 with no body when on, 404 when off
            if name == "private_vulnerability_reporting" and not found:
                # Off answers {"enabled": false}; 404 means a private repository, which has no merge queue either.
                raise ValueError("private-vulnerability-reporting가 404다. 비공개 저장소는 기준 밖이다(POLICY §5)")
        current[name] = actual if isinstance(actual, dict) else {}
        # A control that is not set yet differs in every field; list them so unaudited ones still show.
        drift = leaves(expected[name], name) if actual is None else differences(expected[name], actual, name)
        if not drift:
            continue
        if name == "rulesets":
            shown, requests = ruleset_writes(expected[name], found, prefix, manual)
            if requests:
                changes.append((shown, requests))
            continue
        if name in SETTINGS_MANUAL:
            manual.extend(f"{path}가 다르다. apply는 바꾸지 않는다" for path in drift)
            continue
        if name == "repository" and "repository.visibility" in drift:
            manual.append("repository.visibility가 다르다. apply는 바꾸지 않는다")
            drift.remove("repository.visibility")
            if not drift:
                continue
        unaudited = [path for path in drift if not audited(name, path)]
        if unaudited:
            manual.extend(f"{path}가 다르다. apply는 필수 필드만 쓴다" for path in unaudited)
            drift = [path for path in drift if path not in unaudited]
            if not drift:
                continue
        if name == "protection" and actual is not None:
            kept = unmanaged_protection(actual)
            if kept:
                manual.extend(f"protection.{key}가 켜져 있다. protection을 쓰면 지워진다" for key in kept)
                continue
        if name == "codeql" and expected[name]["state"] == "not-configured" and "codeql_workflow" in expected:
            live = get(read, f"{prefix}/{endpoint('codeql_workflow', branch, workflow)}")[0]
            # The workflow must really run, whatever state the baseline records for it.
            ready = (live or {}).get("state") == "active" and not differences(
                expected["codeql_workflow"], live, "codeql_workflow")
            if not ready:
                manual.append("codeql.state: 고급 설정 workflow가 돌 때까지 기본 설정을 켜 둔다")
                continue
        shown = [(path, value_at(actual, path), value_at(expected[name], path)) for path in drift]
        changes.append((shown, writes_for(name, expected[name], prefix, branch)))
    return changes + label_changes(read, prefix), manual


def wait_for_codeql(profile, read, sleep, step=5):
    path = f"repos/{profile['repository']}/{endpoint('codeql', profile['default_branch'])}"
    for _ in range(CODEQL_WAIT // step):
        current, _ = get(read, path)  # may answer 404 while setup is still being created
        if (current or {}).get("state") == profile["expected"]["codeql"]["state"]:
            return
        sleep(step)


def github(root, apply, read=github_read, write=github_write, sleep=time.sleep):
    """plan: read only, 0 when nothing differs. apply: plan, write, then audit again. 2 on any error."""
    done, attempt, drift = [], None, []
    try:
        profile = github_load(root)
        print(f"github: 공통값은 baseline.py {VERSION}, 프로젝트 값은 {GITHUB_PROFILE}(프로젝트 값이 이긴다)")
        changes, manual = settings_plan(profile, read)
        for shown, requests in changes:
            for path, before, after in shown:
                print(f"github: 차이: {plain(path)}: {json.dumps(before, sort_keys=True, ensure_ascii=False)} -> "
                      f"{json.dumps(after, sort_keys=True, ensure_ascii=False)}")
            for method, path, body in requests:
                print(f"github: {'적용' if apply else '계획'}: {method} {path}"
                      + ("" if body is None else " " + json.dumps(body, sort_keys=True, ensure_ascii=False)))
                if apply:
                    attempt = f"{method} {path}"
                    write(method, path, body)
                    done.append(attempt)
                    attempt = None
        for line in manual:
            print(f"github: 사람이 할 일: {plain(line)}")
        if skipped(profile, "allowed_actions"):
            print("github: 건너뜀: actions.allowed_actions가 selected가 아니라 allowed_actions 목록은 쓰지도 보지도 않는다")
        for path, entry in sorted(profile.get("exceptions", {}).items()):
            print(plain(f"github: 예외({entry['status']}): {path}: {entry['reason']} ({entry['evidence']})")
                  + ". 쓰지도 보지도 않는다")
        if apply:
            if any(path.endswith("code-scanning/default-setup") for path in done):
                wait_for_codeql(profile, read, sleep)
            drift = audit(profile, read)
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as error:
        stderr = getattr(error, "stderr", None)
        if isinstance(stderr, bytes):
            stderr = stderr.decode("utf-8", "replace")
        detail = stderr.strip().splitlines()[-1] if stderr and stderr.strip() else f"{type(error).__name__}: {error}"
        print(f"github: 실패: {detail}", file=sys.stderr)
        if done:
            print("github: 이미 썼다: " + ", ".join(done) + ". 다시 하기 전에 github plan을 돌린다", file=sys.stderr)
        if attempt:
            print(f"github: 결과를 모른다: {attempt}. github plan으로 적용됐는지 본다", file=sys.stderr)
        return 2
    limited = "(선언한 예외는 확인하지 않았다)" if profile.get("exceptions") else ""
    if not apply:
        if changes:
            print("github: 계획만 했다. 아무것도 쓰지 않았다. 읽고 나서 github apply로 적용한다")
        elif manual:
            print("github: 쓸 것은 없고 사람이 할 일이 남았다")
        else:
            print(f"github: 차이 없음: {profile['repository']}{limited}")
        return 1 if changes or manual else 0
    if drift:
        print("github: 적용 뒤에도 다르다: " + ", ".join(drift))
    else:
        print(f"github: 통과: {profile['repository']} 설정과 라벨이 기준과 같다{limited}")
    return 1 if drift or manual else 0


def cmd_github(args):
    return github(repo_root(), args.action == "apply", read=github_read, write=github_write)


# ops profile: docs/agents/ops.md when baseline.json lists "ops" (ops/README.md)
OPS_PATH = "docs/agents/ops.md"
# OPS_TOOLS, OPS_NAMES and OPS_MD stay literals: an older copy's tag_ops reads them with embedded_assign.
# Tools of the ops/README.md table, in order. A rule line names at most one of them.
OPS_TOOLS = ("GitHub secret scanning, push protection, Dependabot, CodeQL", "GitGuardian", "Sentry", "PostHog",
             "UptimeRobot", "Cloudflare", "Grafana Cloud", "Infisical")
# Each secret name belongs to the tool whose name contains this word.
OPS_NAMES = {"SENTRY_DSN": "Sentry", "SENTRY_AUTH_TOKEN": "Sentry", "POSTHOG_KEY": "PostHog", "POSTHOG_HOST": "PostHog"}
OPS_EXCLUSION = re.compile(r"- 뺀 도구: (.+?) — (\S.*)")
# The bytes of ops/ops.md (test_github.py keeps them equal).
OPS_MD = """# ops

- repo-baseline ops 프로필의 도구를 모두 쓴다. 이 파일은 손으로 고치지 않는다. 빼는 도구는 이 파일 끝에 `- 뺀 도구: 도구 — 이유` 한 줄로 적고 그 도구의 줄을 지운다. 다른 도구를 더하려면 먼저 소유자에게 묻는다.
- 코드·의존성 보안(GitHub secret scanning, push protection, Dependabot, CodeQL)은 켜져 있다. CodeQL은 기본 설정을 먼저 쓰고, 기본 설정으로 분석이 안 될 때만 고급 설정 workflow를 쓴다. 그 이유는 저장소 문서에 적는다. 저장소에서 끄지 않는다.
- GitGuardian은 조직에 설치한 GitHub App으로 돈다. 저장소에서 끄지 않는다.
- 에러 추적은 Sentry다.
- 제품 분석은 PostHog다.
- SDK는 처음 배포하는 PR에서 붙인다. 이미 배포한 앱이면 이 파일을 더한 뒤 따로 여는 PR에서 붙인다.
- 배포한 URL은 UptimeRobot에 소유자가 등록한다.
- 도메인은 Cloudflare에 소유자가 연결한다. DNS와 Cloudflare 설정 변경도 소유자가 한다.
- 서버를 직접 운영하게 되면 Grafana Cloud를 켠다. 켜기 전에 소유자에게 알린다.
- 비밀값이 세 곳을 넘으면 Infisical을 켠다. 켜기 전에 소유자에게 알린다.
- Sentry 환경 변수 이름은 `SENTRY_DSN`, `SENTRY_AUTH_TOKEN`이다. `.env.example`에 빈 칸으로 둔다. 비밀값은 `SENTRY_AUTH_TOKEN`뿐이고 GitHub secrets에만 둔다.
- PostHog 환경 변수 이름은 `POSTHOG_KEY`, `POSTHOG_HOST`다. `.env.example`에 빈 칸으로 둔다. 둘 다 비밀값이 아니다.
- 개인 정보는 분석 이벤트에 넣지 않는다. 세션 녹화를 켜면 입력 필드와 개인 정보를 보여 주는 화면 요소를 가린다.
- SDK를 처음 붙이거나 보내는 데이터를 넓히는 PR은 되돌리기 어려움이다(POLICY §4 다른 사람 데이터의 노출).
- 감시 대상 변경은 소유자가 한다.
- 배포 직후 소유자가 배포한 URL을 열어 새 판과 부작용 없는 핵심 동작 하나(결제·발송이 아닌 것)가 되는지 확인한다. 결과는 그 배포를 낸 PR이나 Issue에 통과·실패만 적는다. 실패 내용은 소유자에게만 알린다.
- 데이터를 지우거나 복구가 어려운 migration을 돌리기 전에 소유자가 백업을 운영만큼 접근을 막은 환경이나 디스크를 암호화한 소유자 기기에 복원해 필요한 데이터가 있는지 확인한다. 다른 사람과 함께 쓰는 스테이징과 에이전트 샌드박스에는 복원하지 않는다. 확인한 직후 복원본을 지운다. 복원해 본 적 없는 백업은 없는 것으로 본다.
"""


def ops_mentions(tool, line, names=OPS_NAMES):
    return tool in line or any(owner in tool and name in line for name, owner in names.items())


def ops_text(exclude, md=OPS_MD, tools=OPS_TOOLS, names=OPS_NAMES):
    """docs/agents/ops.md for these exclusions ({tool: reason}, in any order). md, tools and names are
    another version's OPS_MD, OPS_TOOLS and OPS_NAMES (tag_ops)."""
    unknown = [tool for tool in exclude if tool not in tools]
    if unknown:
        raise ValueError(f"ops 표에 없는 도구를 뺐다: {', '.join(unknown)}")
    lines = [line for line in md.splitlines()
             if not (line.startswith("- ") and any(ops_mentions(tool, line, names) for tool in exclude))]
    return "\n".join(lines + [f"- 뺀 도구: {tool} — {exclude[tool]}" for tool in tools if tool in exclude]) + "\n"


def ops_exclusions(text):
    """({tool: reason} of the `뺀 도구:` lines, problems with lines of another form)."""
    excluded, problems = {}, []
    for line in text.splitlines():
        if line.startswith("- 뺀 도구:"):
            match = OPS_EXCLUSION.fullmatch(line)
            if match:
                excluded[match.group(1)] = match.group(2)
            else:
                problems.append(f"{OPS_PATH}: 형식이 `- 뺀 도구: <도구> — <이유>`가 아니다: {line}")
    return excluded, problems


def tag_ops(source):
    """(OPS_MD, OPS_TOOLS, OPS_NAMES) of a baseline.py, read with ast, or None. The tag's code is never run."""
    md, tools, names = (embedded_assign(source, name) for name in ("OPS_MD", "OPS_TOOLS", "OPS_NAMES"))
    if isinstance(md, str) and isinstance(tools, tuple) and all(isinstance(t, str) for t in tools) \
            and isinstance(names, dict) and all(isinstance(k, str) and isinstance(v, str) for k, v in names.items()):
        return md, tools, names
    return None


def upgraded_ops(data, source, base=()):
    """docs/agents/ops.md in the tag's wording with data's `뺀 도구:` lines: what upgrade writes and
    upgrade_problem expects. ValueError unless data is the base copy's (tag_ops; this copy when empty) or
    the tag's text for those lines."""
    tag = tag_ops(source)
    if tag is None:
        raise ValueError(f"{OPS_PATH}: 태그의 baseline.py에서 ops 문구를 읽지 못했다")
    text = data.decode("utf-8")
    excluded, problems = ops_exclusions(text)
    if problems:
        raise ValueError(problems[0])
    try:
        new = ops_text(excluded, *tag)
        if text not in (ops_text(excluded, *base), new):  # the tag's text: a partial upgrade already wrote it
            raise ValueError(f"판 {VERSION}의 ops 문구와 다르다. check를 통과하게 고친 뒤 다시 upgrade한다")
    except ValueError as error:
        raise ValueError(f"{OPS_PATH}: {error}") from error
    return new.encode("utf-8")


def ops_problems(root):
    """The ops file equals OPS_MD minus excluded tools' lines plus one `뺀 도구:` line each. Once .env.example
    names an ops secret (the first-deploy SDK PR), every kept tool's names are there and empty."""
    try:
        text = read_file(root, OPS_PATH).decode("utf-8")
    except (OSError, ValueError) as error:
        return [f"{OPS_PATH}: {error}"]
    excluded, problems = ops_exclusions(text)
    try:
        expected = ops_text(excluded)
    except ValueError as error:
        return problems + [f"{OPS_PATH}: {error}"]
    if text != expected:
        have, want = text.splitlines(), expected.splitlines()
        problems += [f"{OPS_PATH}에 없다: {line}" for line in want if line not in have]
        problems += [f"{OPS_PATH}에 있으면 안 된다: {line}" for line in have if line not in want]
        if not problems:
            problems.append(f"{OPS_PATH}: 줄 순서나 빈 줄이 ops/ops.md와 다르다")
    try:
        os.lstat(root / ".env.example")
    except FileNotFoundError:
        return problems
    except OSError:
        pass  # Path.exists() is False when stat is denied (a sandbox on .env.*); read_file below reports it
    try:
        lines = read_file(root, ".env.example").decode("utf-8").splitlines()
    except (OSError, ValueError) as error:
        return problems + [f".env.example: {error}"]
    # A framework prefix such as NEXT_PUBLIC_ is allowed in front of the name.
    found = {name: [line for line in lines if re.match(rf"\s*(?:export\s+)?(?:[A-Z0-9]+_)*{name}\s*=", line)]
             for name in OPS_NAMES}
    if not any(found.values()):
        return problems
    for name, owner in OPS_NAMES.items():
        if any(owner in tool for tool in excluded):
            continue
        if not found[name]:
            problems.append(f".env.example에 {name} 칸이 없다")
        elif any(line.split("=", 1)[1].strip().strip("'\"") for line in found[name]):
            problems.append(f".env.example의 {name}에 값이 있다. 빈 칸으로 둔다")
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(prog="baseline.py", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("init", help="빈 저장소에 코어를 복사한다").add_argument("path")
    migrate_parser = sub.add_parser("migrate", help="기존 저장소의 충돌과 옮길 계획을 출력한다(--apply면 쓴다)")
    migrate_parser.add_argument("path")
    migrate_parser.add_argument("--apply", action="store_true", help="막힘이 없으면 계획대로 쓴다")
    sub.add_parser("check", help="관리 파일·블록과 명령 칸이 이 판과 같은지 본다")
    sub.add_parser("run", help="commands.json의 명령을 돌린다").add_argument("name", choices=COMMANDS)
    sub.add_parser("budget", help="AGENTS.md와 리뷰어가 읽는 글의 크기를 잰다")
    upgrade_parser = sub.add_parser("upgrade", help="관리 블록·파일·스킬 사본을 그 태그 판으로 바꾼다")
    upgrade_parser.add_argument("tag")
    upgrade_parser.add_argument("--worktree", action="store_true",
                                help="repo-baseline 릴리스 PR에서 태그 대신 이 작업 트리의 파일로 맞춘다(VERSION이 태그 판이어야 한다)")
    sub.add_parser("fix-settings", help=".claude/settings.json에서 v1 ask 줄을 지우고 빠진 코어 deny 줄을 더한다")
    preflight_parser = sub.add_parser("review-preflight", help="REST로 PR의 등급과 리뷰 전 확인을 출력한다")
    preflight_parser.add_argument("pr", help="PR URL 또는 번호")
    preflight_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    preflight_parser.add_argument("--json", action="store_true", help="JSON 한 개로 출력한다")
    enqueue_parser = sub.add_parser("enqueue", help="문서·쉬움·일반 PR을 다시 확인하고 머지 큐에 넣는다(클라우드는 enqueue workflow에 댓글로 요청한다)")
    enqueue_parser.add_argument("pr", help="PR URL 또는 번호")
    enqueue_parser.add_argument("sha", help="리뷰한 head(40자 SHA)")
    enqueue_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    sub.add_parser("enqueue-comment", help="enqueue workflow가 부른다: `/enqueue <SHA>` 댓글 이벤트를 읽고 큐에 넣고 답한다")
    report_parser = sub.add_parser("review-report", help="스레드 판정에 답하고 해결한 뒤 PR 본문의 Review 칸만 바꾼다")
    report_parser.add_argument("pr", help="PR URL 또는 번호")
    report_parser.add_argument("--file", help="Review 칸의 줄(「리뷰한 head:」「등급:」「남은 지적:」 등). -면 stdin에서 읽는다. "
                               "에이전트는 `git rev-parse --git-path baseline-review.md`가 가리키는 파일을 준다(POLICY §5)")
    report_parser.add_argument("--exception", action="append", default=[], metavar="SHA=까닭",
                               help="어려움 PR의 리뷰한 head 뒤 커밋과 다시 리뷰하지 않는 까닭(POLICY §5, 여러 번). "
                                    "리뷰어가 쓴 칸은 두고 `재리뷰 예외:` 줄만 더한다. --file과 함께 쓰지 않는다")
    report_parser.add_argument("--owner-decision", action="store_true",
                               help="어려움 PR만: 리뷰어가 쓴 칸은 두고 「남은 지적」의 `[Spec|Standards] P1:` 항목을 모두 "
                                    "`[소유자 판단] P1:`로 바꾼다(POLICY §3, 라운드 상한 뒤). --file과 함께 쓰지 않는다")
    report_parser.add_argument("--thread", action="append", default=[], metavar="ID=판정",
                               help="판정한 리뷰 스레드 댓글 id와 답글(여러 번)")
    report_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    unlabel_parser = sub.add_parser("unlabel", help="Issue·PR에서 라벨 하나를 뗀다(REST DELETE 한 번. 저장소 라벨은 지우지 않는다)")
    unlabel_parser.add_argument("number", help="Issue·PR 번호 또는 URL")
    unlabel_parser.add_argument("label", help="뗄 라벨")
    unlabel_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    cross_parser = sub.add_parser("cross-review", help="어려움 PR head에 고른 다른 모델 패밀리 리뷰 앱의 트리거 댓글 하나를 단다(규칙만 검사한다)")
    cross_parser.add_argument("pr", help="PR URL 또는 번호")
    cross_parser.add_argument("--app", required=True, choices=tuple(CROSS_APPS), help="PR을 연 세션이 POLICY §3대로 고른 앱")
    cross_parser.add_argument("--effort", help="앱이 effort를 받을 때만(cursor: 층 표의 높음은 default, 보통은 low). "
                              "표시 댓글에 적힐 뿐 앱의 effort를 바꾸지 않으니 앱 설정의 값과 같게 준다")
    cross_parser.add_argument("--implementer", choices=("human",), help="모델 표시가 없는 커밋이 있을 때만: 그 커밋을 모두 사람이 썼다. "
                              "표시에 implementers=...human이 적힌다")
    cross_parser.add_argument("--why", required=True, help="고른 까닭 한 줄(표시 댓글에 남는다)")
    cross_parser.add_argument("--dry-run", action="store_true", help="검사만 하고 달 댓글을 출력한다")
    cross_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    bot_parser = sub.add_parser("bot-review", help="어려움 PR에 리뷰 봇 요청 댓글 `@coderabbitai review`를 PR마다 한 번 단다")
    bot_parser.add_argument("pr", help="PR URL 또는 번호")
    bot_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    status_parser = sub.add_parser("review-status", help="PR의 CodeRabbit check, 열린 리뷰 스레드, Review 칸의 head를 한 번에 보여 준다(읽기만 한다)")
    status_parser.add_argument("pr", help="PR URL 또는 번호")
    status_parser.add_argument("--remote", default="origin", help="base 저장소의 remote(번호만 줄 때)")
    bump_parser = sub.add_parser("skills-bump", help="스킬 출처마다 7일 지난 새 판으로 사본을 바꾼다(repo-baseline 전용)")
    bump_parser.add_argument("--check", action="store_true", help="바꾸지 않고 새 판이 있는지만 본다(있으면 1)")
    sub.add_parser("doctor", help="로컬 기기와 기준이 다른 곳을 보고 고치는 명령을 출력한다")
    sub.add_parser("github", help="저장소 설정과 상태 라벨을 기준과 비교한다(plan) 또는 적용한다(apply, 소유자만)"
                   ).add_argument("action", choices=("plan", "apply"))
    args = parser.parse_args(argv)
    return {"init": cmd_init, "migrate": cmd_migrate, "check": cmd_check, "run": cmd_run, "budget": cmd_budget, "upgrade": cmd_upgrade, "fix-settings": cmd_fix_settings,
            "review-preflight": cmd_review_preflight, "enqueue": cmd_enqueue, "enqueue-comment": cmd_enqueue_comment, "review-report": cmd_review_report, "unlabel": cmd_unlabel, "review-status": cmd_review_status, "cross-review": cmd_cross_review, "bot-review": cmd_bot_review,
            "skills-bump": cmd_skills_bump, "doctor": cmd_doctor, "github": cmd_github}[args.command](args)


if __name__ == "__main__":
    sys.exit(main())
