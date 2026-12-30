import argparse
import hashlib
import http.client
import io
import json
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import deploy_production as deploy
from draft_release import ASSETS, digest


SOURCE = "a" * 40
VERSION = "v0.1.0-alpha.1"


def bundle(directory):
    config = json.dumps({"Labels": {"org.opencontainers.image.revision": SOURCE}}).encode()
    image_id = "sha256:" + hashlib.sha256(config).hexdigest()
    manifest = json.dumps([{"Config": "config.json", "RepoTags": ["smallnext-api:fixture"], "Layers": []}]).encode()
    with tarfile.open(directory / ASSETS[0], "w:gz") as archive:
        for name, value in (("manifest.json", manifest), ("config.json", config)):
            entry = tarfile.TarInfo(name)
            entry.size = len(value)
            archive.addfile(entry, io.BytesIO(value))
    metadata = {"version": VERSION, "source_sha": SOURCE, "artifact": "api-container",
                "image_id": image_id, "os": "linux", "architecture": "arm64", "docker_version": "28",
                "dependency_sha256": {name: "b" * 64 for name in
                    ("services/api/Cargo.lock", "services/api/Dockerfile", "rust-toolchain.toml")},
                "ci": [{"workflow": "project-checks.yml", "run_id": 1, "attempt": 1},
                       {"workflow": "repository-checks.yml", "run_id": 2, "attempt": 1}]}
    (directory / ASSETS[1]).write_text(json.dumps(metadata))
    (directory / ASSETS[2]).write_text("".join(f"{digest(directory / name)}  {name}\n" for name in ASSETS[:2]))
    return metadata


class DeployTests(unittest.TestCase):
    def test_staged_backup_tool_has_its_imports_and_restore_schema(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            for name in deploy.SNAPSHOT:
                target = directory / name
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(deploy.ROOT / name, target)
            result = subprocess.run([sys.executable, str(directory / "scripts/backup_ai_budget.py"), "--help"],
                                    capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0)
            for name in ("0002_ai_budget.sql", "0003_ai_budget_blocked.sql"):
                self.assertTrue((directory / "services/api/migrations" / name).is_file())
            for path in (deploy.ROOT / "infra/production/systemd").iterdir():
                self.assertTrue((directory / "infra/production/systemd" / path.name).is_file(), path.name)

    def args(self, directory):
        return argparse.Namespace(target="local", bundle=str(directory / "bundle"), version=VERSION,
                                  source_sha=SOURCE, deploy_dir=str(directory), env_file=str(directory / "private.env"),
                                  project_name="local-check", compose_override=None, ssh_host=None,
                                  migration_env_file=str(directory / "migration.env"),
                                  url="http://127.0.0.1:8080", server_ai="off", new_api_may_run=False)

    def prepared(self, directory):
        (directory / "bundle").mkdir()
        (directory / "infra/production").mkdir(parents=True)
        migration = directory / "migration.env"
        migration.touch(mode=0o600)
        return bundle(directory / "bundle")

    def runner(self, metadata, *, environment=None, label=SOURCE):
        def run(args, **kwargs):
            output = ""
            if "config" in args:
                output = json.dumps({"services": {"api": {"environment": environment or {"USER_SERVER_AI": None}}}})
            elif args[:3] == ["docker", "image", "inspect"]:
                output = json.dumps([{"Id": metadata["image_id"], "Os": "linux", "Architecture": "arm64",
                                      "Config": {"Labels": {"org.opencontainers.image.revision": label}}}])
            elif args[:2] == ["docker", "run"]:
                output = "10001\n"
            elif "ps" in args:
                output = "test-container\n"
            elif args[:2] == ["docker", "inspect"]:
                output = metadata["image_id"]
            return subprocess.CompletedProcess(args, 0, output, "")
        return run

    def test_exact_image_starts_without_build_and_persists_private_pointer(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            with patch.object(deploy, "command", side_effect=self.runner(metadata)) as run, \
                 patch.object(deploy, "response_status", side_effect=[200, 200, 200, 404, 404, 404]) as status, \
                 patch("sys.stdout", new_callable=io.StringIO):
                deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
            up = next(call for call in run.call_args_list if "up" in call.args[0])
            self.assertEqual(up.args[0][-7:], ["up", "-d", "--no-build", "--pull", "never", "api", "caddy"])
            pointer = directory / "infra/production/.env.image"
            self.assertEqual(pointer.stat().st_mode & 0o777, 0o600)
            self.assertIn(metadata["image_id"][7:], pointer.read_text())
            self.assertIn(f"SENTRY_RELEASE={SOURCE}\n", pointer.read_text())
            self.assertEqual(up.kwargs["env"]["SENTRY_RELEASE"], SOURCE)
            self.assertEqual(up.args[0].count("--env-file"), 2)
            # An environment file without USER_SERVER_AI must not follow the image's flag default.
            self.assertEqual(up.kwargs["env"]["USER_SERVER_AI"], "0")
            migrate = next(call for call in run.call_args_list if "migrate" in call.args[0])
            self.assertLess(run.call_args_list.index(migrate), run.call_args_list.index(up))
            self.assertEqual(migrate.args[0][-4:], ["--rm", "-T", "--no-deps", "migrate"])
            self.assertEqual(status.call_args_list[-3].args, ("http://127.0.0.1:8080/v1/suggestions", "POST"))
            self.assertEqual(status.call_args_list[-2].args, ("http://127.0.0.1:8080/v1/suggestion-reports", "POST"))
            self.assertEqual(status.call_args_list[-1].args, ("http://127.0.0.1:8080/v1/account", "DELETE"))

    def test_migration_failure_keeps_previous_pointer_and_stops_startup(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            pointer = directory / "infra/production/.env.image"
            pointer.write_text("SMALLNEXT_API_IMAGE=previous\n")
            runner = self.runner(metadata)

            def fail(args, **kwargs):
                if args[-1] == "migrate":
                    raise RuntimeError("deployment command failed")
                return runner(args, **kwargs)

            with patch.object(deploy, "command", side_effect=fail) as run, self.assertRaises(RuntimeError):
                deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
            self.assertFalse(any("up" in call.args[0] for call in run.call_args_list))
            self.assertEqual(pointer.read_text(), "SMALLNEXT_API_IMAGE=previous\n")

    def test_wrong_source_stops_before_compose_up(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            with patch.object(deploy, "command", side_effect=self.runner(metadata, label="b" * 40)) as run:
                with self.assertRaises(ValueError):
                    deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
            self.assertFalse(any("up" in call.args[0] for call in run.call_args_list))

    ON = {"USER_SERVER_AI": "1", "ANTHROPIC_API_KEY": "synthetic-secret"}
    PUBLIC = {**ON, "AI_PUBLIC_ACCESS": "1"}
    # What the API prints when only the deliberately invalid database URL stops it.
    ACCEPTED = "Error: Configuration(RelativeUrlWithoutBase)\n"

    def ai_deploy(self, mode, environment, *, statuses=(), api_error=ACCEPTED):
        """Run one deployment; returns the error, the Docker commands and the printed text."""
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            args = self.args(directory)
            args.server_ai = mode
            runner = self.runner(metadata, environment=environment)

            def run(command, **kwargs):
                if "DATABASE_URL=invalid" in command:
                    return subprocess.CompletedProcess(command, 1, "", api_error)
                return runner(command, **kwargs)

            output = io.StringIO()
            error = None
            with patch.object(deploy, "command", side_effect=run) as docker, \
                 patch.object(deploy, "response_status", side_effect=list(statuses)), \
                 patch("sys.stdout", output), patch("sys.stderr", output):
                try:
                    deploy.apply(args, directory, metadata, ["smallnext-api:fixture"])
                except (RuntimeError, ValueError) as caught:
                    error = caught
            self.assertNotIn("synthetic-secret", output.getvalue())
            commands = [call.args[0] for call in docker.call_args_list]
            self.assertEqual(args.new_api_may_run, any("up" in command for command in commands))
            return error, commands, output.getvalue()

    def assert_running_api_untouched(self, commands):
        self.assertFalse(any("migrate" in command or "up" in command for command in commands))

    def test_server_ai_needs_the_same_mode_in_the_environment_and_the_command(self):
        for mode, environment in (("off", self.ON), ("off", self.PUBLIC), ("allowlist", None),
                                  ("allowlist", self.PUBLIC), ("public", None), ("public", self.ON)):
            with self.subTest(mode=mode, environment=environment):
                error, commands, output = self.ai_deploy(mode, environment)
                self.assertIsInstance(error, ValueError)
                self.assertEqual(output, f"The environment file does not match --server-ai {mode}\n")
                self.assertFalse(any("load" in command for command in commands))
                self.assert_running_api_untouched(commands)

    def test_compose_never_receives_the_settings_of_the_shell(self):
        shell = {"DATABASE_URL": "shell", "USER_SERVER_AI": "1", "AI_BUDGET_MICRO_USD": "1", "SMALLNEXT_API_IMAGE": "shell",
                 "COMPOSE_FILE": "shell", "PART_OF_A_PASSWORD": "shell", "DOCKER_HOST": "unix:///docker.sock",
                 "PATH": "/bin", "HOME": "/home/operator"}
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            with patch.dict(deploy.os.environ, shell, clear=True), \
                 patch.object(deploy, "command", side_effect=self.runner(metadata)) as run, \
                 patch.object(deploy, "response_status", side_effect=[200, 200, 200, 404, 404, 404]), \
                 patch("sys.stdout", new_callable=io.StringIO):
                deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
        compose = [call for call in run.call_args_list if call.args[0][:2] == ["docker", "compose"]]
        self.assertTrue(compose)
        for call in compose:
            environment = call.kwargs["env"]
            self.assertEqual(environment.keys() - {"USER_SERVER_AI"},
                             {"PATH", "HOME", "DOCKER_HOST", "SMALLNEXT_API_IMAGE", "SENTRY_RELEASE", "MIGRATION_ENV_FILE"})
            self.assertNotIn("shell", environment.values())
            self.assertIn(environment.get("USER_SERVER_AI"), (None, "0"))

    def test_a_failure_after_the_start_says_that_server_ai_can_be_on(self):
        def fail(started):
            def run(args):
                args.new_api_may_run = started or args.new_api_may_run
                raise RuntimeError("deployed API status check failed")
            return run

        for mode, started, warned in (("off", True, False), ("allowlist", False, False),
                                      ("allowlist", True, True), ("public", True, True)):
            argv = ["deploy_production.py", "--target", "local", "--bundle", "b", "--version", VERSION,
                    "--source-sha", SOURCE, "--deploy-dir", "/d", "--env-file", "/e", "--migration-env-file", "/m",
                    "--url", "http://127.0.0.1:8080", "--server-ai", mode]
            with self.subTest(mode=mode, started=started), patch.object(sys, "argv", argv), \
                 patch.object(deploy, "deploy", side_effect=fail(started)), \
                 patch("sys.stderr", new_callable=io.StringIO) as stderr:
                self.assertEqual(deploy.main(), 1)
                self.assertEqual("server AI ON" in stderr.getvalue(), warned)

    def test_an_invalid_http_answer_is_retried_and_never_printed(self):
        answers = [http.client.BadStatusLine("synthetic-secret"), 200, 200, 200, 404, 404, 404]
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            with patch.object(deploy, "command", side_effect=self.runner(metadata)), \
                 patch.object(deploy, "response_status", side_effect=answers), \
                 patch.object(deploy.time, "sleep"), patch("sys.stdout", new_callable=io.StringIO):
                deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
        argv = ["deploy_production.py", "--target", "local", "--bundle", "b", "--version", VERSION,
                "--source-sha", SOURCE, "--deploy-dir", "/d", "--env-file", "/e", "--migration-env-file", "/m",
                "--url", "http://127.0.0.1:8080"]
        with patch.object(sys, "argv", argv), patch.object(deploy, "deploy", side_effect=answers[0]), \
             patch("sys.stderr", new_callable=io.StringIO) as stderr:
            self.assertEqual(deploy.main(), 1)
            self.assertNotIn("synthetic-secret", stderr.getvalue())

    def test_settings_the_api_refuses_stop_before_the_running_api_is_replaced(self):
        environment = {**self.ON, "AI_USAGE_HASH_KEY": "", "AI_BUDGET_MICRO_USD": None}
        for api_error, reason in (('Error: "missing setting; see docs"\n', "missing setting; see docs"),
                                  ("thread panicked at synthetic-secret\n", "unknown reason"), ("", "unknown reason")):
            with self.subTest(api_error=api_error):
                error, commands, output = self.ai_deploy("allowlist", environment, api_error=api_error)
                self.assertIsInstance(error, ValueError)
                self.assertEqual(output, f"The API refuses the server AI settings: {reason}\n"
                                         "Empty settings (some are optional): AI_BUDGET_MICRO_USD, AI_USAGE_HASH_KEY\n")
                self.assert_running_api_untouched(commands)

    def test_public_ai_requires_finished_policy_pages(self):
        for page, finished in ((None, False), ("문의처: [확정 필요]", False), ('<a href="mailto:?subject=x">', False),
                               ('<a href="mailto:">', False), ('<a href="mailto:a@example.com?subject=x">', True)):
            with self.subTest(page=page), tempfile.TemporaryDirectory() as temporary:
                site = Path(temporary) / "infra/production/site"
                if page is not None:
                    (site / "privacy").mkdir(parents=True)
                    (site / "privacy/index.html").write_text(page, encoding="utf-8")
                args = self.args(Path(temporary))
                args.server_ai = "public"
                # verify() is the first step after the page check; nothing is copied before it.
                with patch.object(deploy, "ROOT", Path(temporary)), \
                     patch.object(deploy, "verify", side_effect=RuntimeError("reached")), \
                     patch("sys.stderr", new_callable=io.StringIO), \
                     self.assertRaises(RuntimeError if finished else ValueError):
                    deploy.deploy(args)
        error, commands, output = self.ai_deploy("public", self.PUBLIC, statuses=[200, 200, 200, 401, 401, 401])
        self.assertIsNone(error)
        self.assertTrue(any("up" in command for command in commands))
        self.assertIn("server AI public", output)

    def test_ssh_deployment_passes_the_server_ai_mode(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            self.prepared(directory)
            args = self.args(directory)
            args.target, args.ssh_host, args.url, args.server_ai = "ssh", "server.example", "https://a.example", "allowlist"
            with patch.object(deploy, "ssh") as ssh, patch("sys.stdout", new_callable=io.StringIO):
                deploy.deploy(args)
            remote = ssh.call_args.args[1]
            self.assertEqual(remote[remote.index("--server-ai") + 1], "allowlist")
            self.assertTrue(args.new_api_may_run)

    def test_server_ai_deployment_fails_unless_every_ai_route_refuses_an_anonymous_request(self):
        error, _, output = self.ai_deploy("allowlist", self.ON, statuses=[200, 200, 200, 401, 401, 401])
        self.assertIsNone(error)
        self.assertIn("PASS POST /v1/suggestions = 401", output)
        for statuses in ([200, 200, 200, 404], [200, 200, 200, 401, 401, 204]):
            with self.subTest(statuses=statuses):
                error, _, output = self.ai_deploy("allowlist", self.ON, statuses=statuses)
                self.assertIsInstance(error, RuntimeError)
                self.assertNotIn("Deployment completed", output)

    def test_corrupt_bundle_is_rejected_before_docker(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            self.prepared(directory)
            (directory / "bundle" / ASSETS[0]).write_bytes(b"changed")
            with patch.object(deploy, "command") as run, self.assertRaises(ValueError):
                deploy.deploy(self.args(directory))
            run.assert_not_called()

    def test_existing_different_tag_prevents_image_load(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            metadata = self.prepared(directory)
            runner = self.runner(metadata)

            def conflict(args, **kwargs):
                if args[:3] == ["docker", "image", "inspect"]:
                    return subprocess.CompletedProcess(args, 0, json.dumps([{"Id": "sha256:" + "f" * 64}]), "")
                return runner(args, **kwargs)

            with patch.object(deploy, "command", side_effect=conflict) as run, self.assertRaises(ValueError):
                deploy.apply(self.args(directory), directory, metadata, ["smallnext-api:fixture"])
            self.assertFalse(any("load" in call.args[0] for call in run.call_args_list))

    def test_oci_index_must_reference_the_saved_config(self):
        for related in (True, False):
            with self.subTest(related=related), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary)
                metadata = bundle(directory)
                with tarfile.open(directory / ASSETS[0]) as archive:
                    entries = [(member.name, archive.extractfile(member).read()) for member in archive]
                config_digest = metadata["image_id"] if related else "sha256:" + "f" * 64
                manifest = json.dumps({"config": {"digest": config_digest}}).encode()
                manifest_digest = "sha256:" + hashlib.sha256(manifest).hexdigest()
                index = json.dumps({"manifests": [{"digest": manifest_digest}]}).encode()
                metadata["image_id"] = "sha256:" + hashlib.sha256(index).hexdigest()
                entries += [("blobs/sha256/" + manifest_digest[7:], manifest),
                            ("blobs/sha256/" + metadata["image_id"][7:], index)]
                with tarfile.open(directory / ASSETS[0], "w:gz") as archive:
                    for name, value in entries:
                        member = tarfile.TarInfo(name)
                        member.size = len(value)
                        archive.addfile(member, io.BytesIO(value))
                if related:
                    self.assertEqual(deploy.archive_tags(directory, metadata), ["smallnext-api:fixture"])
                else:
                    with self.assertRaises(ValueError):
                        deploy.archive_tags(directory, metadata)

    def test_ssh_host_validation_and_remote_argv_quoting(self):
        for host in ("-oProxyCommand=bad", "host;echo bad", "user@host\ncommand"):
            with self.subTest(host=host), patch.object(deploy, "command") as run, self.assertRaises(ValueError):
                deploy.ssh(host, ["true"])
            run.assert_not_called()
        remote = ["python3", "/opt/a directory/script.py", "--env-file", "/safe/$(touch bad);x"]
        with patch.object(deploy, "command") as run:
            deploy.ssh("operator@server.example", remote)
        self.assertEqual(shlex.split(run.call_args.args[0][-1]), remote)

    def test_public_http_and_credential_origins_are_rejected(self):
        for url, local in (("http://example.com", True), ("http://localhost", False),
                           ("https://user:secret@example.com", False), ("https://example.com/path", False)):
            with self.subTest(url=url), self.assertRaises(ValueError):
                deploy.origin(url, local)
        self.assertEqual(deploy.origin("http://127.0.0.1:8080/", True), "http://127.0.0.1:8080")


if __name__ == "__main__":
    unittest.main()
