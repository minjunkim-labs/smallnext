#!/usr/bin/env python3
"""Send the urgent findings of `report-ai-metrics --recent 15` to the owner's Telegram chat.

`--failed-job` instead says that one scheduled job failed (smallnext-job-alert@.service).
Both services supply TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID from
/etc/smallnext/alert.env. The token is part of the request URL, so errors are fixed text only.
"""

import argparse
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request


API = "https://api.telegram.org"
SEND_TIMEOUT = 15
# The same command as smallnext-ai-health.service; a test keeps them equal.
REPORT = (
    "/usr/bin/docker", "compose", "--env-file", "infra/production/.env.production",
    "--env-file", "infra/production/.env.image", "-f", "infra/production/compose.yaml",
    "run", "--rm", "--no-deps", "--pull", "never", "-T", "api",
    "report-ai-metrics", "--recent", "15",
)
REPORT_TIMEOUT = 120
REPEAT_SECONDS = 6 * 60 * 60
REPORT_FAILED = "report_failed"
# The instance names of smallnext-job-alert@.service, with what the owner should do.
JOBS = {
    "backup": "[Smallnext] 예산 백업 실패\n"
              "할 일: 서버에서 journalctl -u smallnext-backup-ai-budget.service를 보고, "
              "고친 뒤 같은 서비스를 다시 실행하십시오.",
    "purge": "[Smallnext] 보관 기간이 지난 기록의 월 삭제 실패\n"
             "할 일: 서버에서 journalctl -u smallnext-purge-ai-budget.service를 보고, "
             "고친 뒤 같은 서비스를 다시 실행하십시오.",
}
MAX_TEXT = 4000  # sendMessage accepts 4096 characters.


class AlertError(Exception):
    """Carries fixed text only: no token, URL, response body or original exception."""


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def setting(name, pattern):
    value = os.environ.get(name, "").strip()
    if not re.fullmatch(pattern, value, re.ASCII):
        raise AlertError(f"{name} is missing or invalid in /etc/smallnext/alert.env")
    return value


def call(method, payload):
    token = setting("TELEGRAM_BOT_TOKEN", r"\d+:[A-Za-z0-9_-]+")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    request = urllib.request.Request(
        f"{API}/bot{token}/{method}", data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"})
    failure = None
    try:
        with opener.open(request, timeout=SEND_TIMEOUT) as response:
            answer = json.loads(response.read(4 * 1024 * 1024))
        if isinstance(answer, dict) and answer.get("ok") is True:
            return answer.get("result")
        failure = "Telegram refused the request"
    except urllib.error.HTTPError as error:
        failure = f"Telegram refused the request with HTTP {int(error.code)}"
        error.close()
    except (OSError, http.client.HTTPException, ValueError):
        failure = "Telegram request failed"
    # Raised outside the handlers, so the original exception is not attached.
    raise AlertError(failure)


def send(text):
    chat = setting("TELEGRAM_CHAT_ID", r"-?\d+")
    call("sendMessage", {"chat_id": int(chat), "text": text[:MAX_TEXT]})


def chats():
    found = {}
    for update in call("getUpdates", {"allowed_updates": ["message"]}) or []:
        chat = update.get("message", {}).get("chat", {})
        if isinstance(chat.get("id"), int):
            found[chat["id"]] = chat.get("type")
    return found


def urgent_findings():
    """The current urgent findings, or None when the report itself failed."""
    # The report does not need the token.
    env = {k: v for k, v in os.environ.items() if not k.startswith("TELEGRAM_")}
    try:
        result = subprocess.run(REPORT, env=env, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=REPORT_TIMEOUT)
        if result.returncode not in (0, 2):
            return None
        return [{"code": str(f["code"]), "evidence": dict(f["evidence"]),
                 "threshold": dict(f["threshold"]), "action": str(f["action"])}
                for f in json.loads(result.stdout)["findings"] if f["urgent"] is True]
    except (OSError, subprocess.TimeoutExpired, ValueError, KeyError, TypeError):
        return None


def measured(evidence, threshold):
    """The number that crossed its threshold, by the shape of the finding."""
    parts = []
    if "failures" in evidence:
        failed, requests = sum(evidence["failures"].values()), evidence["requests"]
        parts.append(f"실패 {failed}/{requests}건({failed / requests:.0%}), "
                     f"기준 {threshold['share']:.0%}")
    if "p95_ms" in evidence:
        parts.append(f"p95 {evidence['p95_ms']:,}ms, 기준 {threshold['p95_ms']:,}ms")
    if "used_micro_usd" in evidence:
        used, limit = evidence["used_micro_usd"], evidence["limit_micro_usd"]
        parts.append(f"사용 {used / 1e6:.2f} USD, 상한 모름" if not limit else
                     f"사용 {used / 1e6:.2f}/{limit / 1e6:.2f} USD({used / limit:.0%}), "
                     f"기준 {threshold['share']:.0%}")
    if "blocked_now" in evidence:
        parts.append("지금 차단됨" if evidence["blocked_now"] else "지금은 차단 아님")
    if "max_in_five_minutes" in evidence:
        parts.append(f"5분에 {evidence['max_in_five_minutes']}건, "
                     f"기준 {threshold['max_in_five_minutes']}건")
    if "rejections" in evidence:
        parts.append(f"거절 {evidence['rejections']}건, 기준 {threshold['rejections']}건")
    if evidence.get("settlement_failed"):
        parts.append(f"정산 실패 {evidence['settlement_failed']}건")
    return " / ".join(parts)


def message(findings):
    lines = [f"[Smallnext] 급한 AI 문제 {len(findings)}건 (최근 15분)"]
    for finding in findings:
        try:
            numbers = measured(finding["evidence"], finding["threshold"])
        except (ArithmeticError, AttributeError, KeyError, TypeError, ValueError):
            numbers = ""
        lines += ["", finding["code"], numbers or "숫자는 report-ai-metrics로 확인하십시오.",
                  "할 일: " + finding["action"]]
    return "\n".join(lines)


def read_state(path, now):
    """When each code was last sent. An unreadable file only causes a repeated alert."""
    try:
        sent = json.loads(path.read_text())
        return {str(code): at for code, at in sent.items() if 0 <= now - at < REPEAT_SECONDS}
    except (OSError, ValueError, AttributeError, TypeError):
        return {}


def write_state(path, sent):
    temporary = None
    try:
        with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False) as stream:
            temporary = Path(stream.name)
            json.dump(sent, stream)
        os.replace(temporary, path)
    except OSError:
        if temporary:
            temporary.unlink(missing_ok=True)
        raise AlertError("alert was sent but its state was not saved; it can repeat") from None


def alert(state, now):
    findings = urgent_findings()
    if findings is None:
        codes = [REPORT_FAILED]
        text = ("[Smallnext] AI 지표 점검 자체가 실패함\n"
                "할 일: 서버에서 journalctl -u smallnext-ai-health.service와 "
                "Docker·DB 상태를 확인하십시오.")
    elif not findings:
        return "Nothing urgent now; no alert sent"
    else:
        codes, text = [f["code"] for f in findings], message(findings)
    sent = read_state(state, now)
    if all(code in sent for code in codes):
        return "Already sent within six hours; no alert sent"
    send(text)
    write_state(state, {**sent, **dict.fromkeys(codes, now)})
    return "Alert sent"


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--test", action="store_true", help="send one fixed test message")
    mode.add_argument("--chat-id", action="store_true",
                      help="print the ids of chats that messaged the bot")
    mode.add_argument("--failed-job", choices=JOBS, help="say that this scheduled job failed")
    args = parser.parse_args(arguments)
    try:
        if args.chat_id:
            found = chats()
            for chat, kind in found.items():
                print(f"TELEGRAM_CHAT_ID={chat} ({'private' if kind == 'private' else 'other'})")
            if not found:
                raise AlertError("no message found; send the bot a message and try again")
        elif args.test:
            send("[Smallnext] 알림 시험입니다. 이 메시지가 보이면 설정이 맞습니다.")
            print("Test message sent")
        elif args.failed_job:
            send(JOBS[args.failed_job])
            print("Alert sent")
        else:
            directory = os.environ.get("STATE_DIRECTORY")
            if not directory:
                raise AlertError("STATE_DIRECTORY is missing; run smallnext-ai-alert.service")
            print(alert(Path(directory) / "sent.json", int(time.time())))
    except AlertError as error:
        print(f"AI alert failed: {error}", file=sys.stderr)
        return 1
    except Exception:  # An unexpected exception can contain the request URL.
        print("AI alert failed: unexpected error", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
