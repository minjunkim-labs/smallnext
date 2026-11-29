import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("gradle_retry.sh")


class GradleRetryTests(unittest.TestCase):
    def run_script(self, attempts, output, final_status=1, succeed_on=None):
        """가짜 명령은 호출 횟수를 세고, succeed_on번째 호출부터 성공한다."""
        with tempfile.TemporaryDirectory() as directory:
            counter = Path(directory, "count")
            fake = Path(directory, "fake.sh")
            fake.write_text(
                f'n=$(cat "{counter}" 2>/dev/null || echo 0); n=$((n + 1)); echo $n > "{counter}"\n'
                f'echo "{output}"\n'
                f'if [ -n "{succeed_on or ""}" ] && [ "$n" -ge "{succeed_on or 0}" ]; then exit 0; fi\n'
                f'exit {final_status}\n')
            result = subprocess.run(
                ["bash", str(SCRIPT), str(attempts), "bash", str(fake)],
                capture_output=True, text=True, env={**os.environ, "GRADLE_RETRY_DELAY": "0"})
            calls = int(counter.read_text())
        return result, calls

    def test_retries_download_failure_until_success(self):
        result, calls = self.run_script(3, "Received status code 429 from server", succeed_on=2)
        self.assertEqual((result.returncode, calls), (0, 2))
        self.assertIn("[gradle-retry]", result.stdout)

    def test_gives_up_after_the_attempt_limit(self):
        result, calls = self.run_script(3, "Plugin was not found in any of the following sources", final_status=1)
        self.assertEqual((result.returncode, calls), (1, 3))

    def test_does_not_retry_test_failures(self):
        result, calls = self.run_script(3, "There were failing tests", final_status=1)
        self.assertEqual((result.returncode, calls), (1, 1))
        self.assertNotIn("[gradle-retry]", result.stdout)

    def test_does_not_retry_when_a_test_failure_shares_the_output_with_a_download_phrase(self):
        output = "Could not GET https://x; There were failing tests"
        result, calls = self.run_script(2, output, final_status=1)
        self.assertEqual((result.returncode, calls), (1, 1))
        self.assertNotIn("[gradle-retry]", result.stdout)

    def test_does_not_retry_on_a_bare_timeout_without_a_download_phrase(self):
        output = "java.net.SocketTimeoutException: Read timed out; There were failing tests"
        result, calls = self.run_script(2, output, final_status=1)
        self.assertEqual((result.returncode, calls), (1, 1))

    def test_does_not_retry_a_timeout_in_a_non_gradle_failure(self):
        result, calls = self.run_script(2, "java.net.SocketTimeoutException: Read timed out", final_status=1)
        self.assertEqual((result.returncode, calls), (1, 1))

    def test_does_not_retry_compilation_failures_with_a_download_phrase(self):
        result, calls = self.run_script(2, "Could not GET https://x; Compilation error", final_status=1)
        self.assertEqual((result.returncode, calls), (1, 1))

    def test_rejects_a_non_integer_attempt_count(self):
        for value in ("x", "0", "-1", "1.5", ""):
            result = subprocess.run(["bash", str(SCRIPT), value, "true"], capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 2, value)
            self.assertIn("positive integer", result.stderr)

    def test_success_runs_once(self):
        result, calls = self.run_script(3, "BUILD SUCCESSFUL", succeed_on=1)
        self.assertEqual((result.returncode, calls), (0, 1))

    def test_requires_a_command(self):
        result = subprocess.run(["bash", str(SCRIPT), "3"], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)


if __name__ == "__main__":
    unittest.main()
