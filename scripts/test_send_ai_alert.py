import contextlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch

import send_ai_alert as alert


TOKEN = "123456:SECRET-token_value"
HOUR = 60 * 60
REJECTED = {"code": "capacity", "urgent": True,
            "evidence": {"samples": 9, "p95_ms": 2500, "slow_requests": 3, "rejections": 4},
            "threshold": {"p95_ms": 2000, "min_samples": 5, "min_events": 2, "rejections": 2},
            "action": "MAX_ACTIVE를 올리십시오."}
TIMEOUT = {"code": "provider_timeout", "urgent": True,
           "evidence": {"failures": {"timeout": 3}, "requests": 10},
           "threshold": {"share": 0.1, "min_samples": 5, "min_events": 2},
           "action": "출력량을 줄이십시오."}
BUDGET = {"code": "budget_day", "urgent": True,
          "evidence": {"used_micro_usd": 4_200_000, "limit_micro_usd": 5_000_000,
                       "in_flight_requests": 1, "rejections": 0},
          "threshold": {"share": 0.8, "rejections": 2}, "action": "사용량을 확인하십시오."}
SLOW = {"code": "slow_total", "urgent": False, "evidence": {}, "threshold": {}, "action": "x"}


class Telegram(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.calls.append((self.path, body))
        status, answer = self.server.answer
        self.send_response(status)
        if status == 302:
            self.send_header("Location", "/elsewhere")
        self.end_headers()
        self.wfile.write(answer if isinstance(answer, bytes) else json.dumps(answer).encode())

    def log_message(self, *_):
        pass


class SendAiAlertTests(unittest.TestCase):
    def setUp(self):
        self.server = HTTPServer(("127.0.0.1", 0), Telegram)
        self.server.calls, self.server.answer = [], (200, {"ok": True, "result": {}})
        thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01})
        thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.state = Path(directory.name) / "sent.json"
        self.now = 1_000_000
        self.report = (0, b"")
        for patcher in (
                patch.object(alert, "API", f"http://127.0.0.1:{self.server.server_port}"),
                patch.object(alert.time, "time", lambda: self.now),
                patch.object(alert.subprocess, "run", self.run_report),
                patch.dict(os.environ, {"TELEGRAM_BOT_TOKEN": TOKEN, "TELEGRAM_CHAT_ID": "-42",
                                        "STATE_DIRECTORY": directory.name})):
            patcher.start()
            self.addCleanup(patcher.stop)

    def run_report(self, args, *, env, **_):
        self.assertEqual(args, alert.REPORT)
        self.assertFalse([name for name in env if name.startswith("TELEGRAM_")])
        if isinstance(self.report, Exception):
            raise self.report
        return subprocess.CompletedProcess(args, *self.report)

    def found(self, *findings):
        self.report = (2, json.dumps({"findings": findings}).encode())

    def run_main(self, *arguments):
        """The exit code and output; no output may contain the token."""
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            code = alert.main(arguments)
        self.assertNotIn("SECRET", output.getvalue())
        self.assertNotIn("127.0.0.1", output.getvalue())
        return code, output.getvalue()

    def texts(self):
        return [body["text"] for _, body in self.server.calls]

    def test_message_has_each_urgent_code_number_threshold_and_action(self):
        self.found(REJECTED, SLOW, TIMEOUT, BUDGET)
        self.assertEqual(self.run_main()[0], 0)
        [(path, body)] = self.server.calls
        self.assertEqual(path, f"/bot{TOKEN}/sendMessage")
        self.assertEqual(set(body), {"chat_id", "text"})
        self.assertEqual(body["chat_id"], -42)
        for part in ("문제 3건", "capacity\np95 2,500ms, 기준 2,000ms / 거절 4건, 기준 2건\n"
                     "할 일: MAX_ACTIVE를 올리십시오.",
                     "provider_timeout\n실패 3/10건(30%), 기준 10%",
                     "budget_day\n사용 4.20/5.00 USD(84%), 기준 80%"):
            self.assertIn(part, body["text"])
        self.assertNotIn("slow_total", body["text"])

    def test_unknown_or_malformed_evidence_still_alerts(self):
        self.found({**TIMEOUT, "code": "later", "evidence": {"other": "text"}},
                   {**TIMEOUT, "evidence": {"failures": {"timeout": 2}, "requests": 0}})
        self.assertEqual(self.run_main()[0], 0)
        self.assertEqual(self.texts()[0].count("숫자는 report-ai-metrics로"), 2)

    def test_same_codes_wait_six_hours_and_a_new_code_sends_at_once(self):
        self.found(REJECTED, TIMEOUT)
        self.run_main()
        self.now += 6 * HOUR - 1
        self.run_main()
        self.found(REJECTED)
        self.run_main()
        self.assertEqual(len(self.server.calls), 1)
        self.found(REJECTED, BUDGET)
        self.run_main()
        self.assertEqual(len(self.server.calls), 2)
        self.now += 1
        self.found(TIMEOUT)
        self.run_main()
        self.assertEqual(len(self.server.calls), 3)

    def test_failed_send_is_not_recorded_and_exits_nonzero(self):
        self.found(REJECTED)
        for answer in ((401, {"ok": False, "description": TOKEN}), (200, {"ok": False}),
                       (200, b"not json"), (302, b"")):
            self.server.answer = answer
            code, output = self.run_main()
            self.assertEqual(code, 1, answer)
            self.assertIn("AI alert failed", output)
            self.assertFalse(self.state.exists())
        self.assertEqual(len(self.server.calls), 4, "a redirect is not followed")
        with patch.object(alert, "API", "http://127.0.0.1:1"):
            self.assertEqual(self.run_main()[0], 1)
        with patch.object(alert, "call", side_effect=RuntimeError(TOKEN)):
            self.assertEqual(self.run_main()[0], 1)
        self.assertFalse(self.state.exists())
        self.server.answer = (200, {"ok": True})
        self.assertEqual(self.run_main()[0], 0)
        self.assertEqual(json.loads(self.state.read_text()), {"capacity": self.now})

    def test_failed_report_sends_a_short_message_once(self):
        for report in ((1, b""), (2, b"not json"), (0, b"{}"),
                       subprocess.TimeoutExpired("docker", 1), OSError()):
            self.report = report
            self.assertEqual(self.run_main()[0], 0)
        [text] = self.texts()
        self.assertIn("점검 자체가 실패함", text)

    def test_nothing_urgent_sends_nothing(self):
        for findings in ((), (SLOW,)):
            self.report = (0, json.dumps({"findings": findings}).encode())
            self.assertEqual(self.run_main()[0], 0)
        self.assertEqual(self.server.calls, [])

    def test_broken_state_alerts_again_and_unsaved_state_fails(self):
        self.found(REJECTED)
        self.state.write_text("[broken")
        self.assertEqual(self.run_main()[0], 0)
        self.now += 7 * HOUR
        with patch.object(alert.os, "replace", side_effect=OSError):
            code, output = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("state was not saved", output)
        self.assertEqual([p.name for p in self.state.parent.iterdir()], ["sent.json"])

    def test_setup_commands_and_invalid_settings(self):
        self.assertEqual(self.run_main("--test"), (0, "Test message sent\n"))
        self.assertIn("알림 시험", self.texts()[0])
        self.assertFalse(self.state.exists())
        with patch.dict(os.environ, {"TELEGRAM_CHAT_ID": ""}):
            self.assertEqual(self.run_main("--test")[0], 1)
            self.server.answer = (200, {"ok": True, "result": [
                {"message": {"text": "private words", "chat": {
                    "id": 77, "type": "private", "first_name": "Private"}}}, {}]})
            self.assertEqual(self.run_main("--chat-id"), (0, "TELEGRAM_CHAT_ID=77 (private)\n"))
            self.server.answer = (200, {"ok": True, "result": []})
            self.assertEqual(self.run_main("--chat-id")[0], 1)
        for token in ("", "SECRET", TOKEN + "\nx", "1:SECRET/../x"):
            with patch.dict(os.environ, {"TELEGRAM_BOT_TOKEN": token}):
                self.assertEqual(self.run_main("--test")[0], 1)

    def test_report_command_matches_the_health_service(self):
        root = Path(alert.__file__).resolve().parents[1] / "infra/production/systemd"
        health = (root / "smallnext-ai-health.service").read_text()
        self.assertIn("ExecStart=" + " ".join(alert.REPORT) + "\n", health)
        self.assertIn("OnFailure=smallnext-ai-alert.service\n", health)

    def test_every_failure_handler_exists_and_names_its_own_job(self):
        root = Path(alert.__file__).resolve().parents[1] / "infra/production/systemd"
        handler = "smallnext-job-alert@"
        self.assertIn("--failed-job %i\n", (root / f"{handler}.service").read_text())
        jobs = {}
        for path in root.glob("*.service"):
            for name in re.findall(r"^OnFailure=(.+)$", path.read_text(), re.MULTILINE):
                if name.startswith(handler):
                    jobs[name.removeprefix(handler).removesuffix(".service")] = path.name
                else:
                    self.assertTrue((root / name).is_file(), name)
        self.assertEqual(jobs.keys(), alert.JOBS.keys())
        for job, unit in jobs.items():
            self.assertEqual(self.run_main("--failed-job", job), (0, "Alert sent\n"))
            self.assertIn(unit, self.texts()[-1])
        self.assertFalse(self.state.exists())


if __name__ == "__main__":
    unittest.main()
