#!/usr/bin/env bash
# 사용법: gradle_retry.sh <시도 횟수> <명령> [인자...]
# Maven Central이 CI 러너에 429를 돌려주면 Gradle이 의존성·플러그인을 "찾지 못했다"고만 보고하고 job이 실패한다(#437).
# 명령의 출력이 그런 다운로드 실패 문구를 담고 있을 때만 다시 실행한다.
# 테스트나 컴파일이 실패했다는 표시가 하나라도 있으면 다운로드 문구가 함께 있어도 다시 실행하지 않는다.
# 다시 실행해 통과하면 간헐적인 테스트 실패가 가려지기 때문이다.
set -u

if [ "$#" -lt 2 ]; then
  echo "usage: gradle_retry.sh <attempts> <command> [args...]" >&2
  exit 2
fi
attempts=$1
shift
if ! [[ $attempts =~ ^[1-9][0-9]*$ ]]; then
  echo "gradle_retry.sh: attempts must be a positive integer, got '$attempts'" >&2
  exit 2
fi
delay=${GRADLE_RETRY_DELAY:-30}
pattern='status code 429|Could not (GET|HEAD|resolve)|was not found in any of the following sources|Read timed out|Connection reset|Connect timed out'
# 테스트나 컴파일이 실제로 실행되어 실패했다는 표시.
executed_failure='There were failing tests|Tests on .* failed|Compilation error|^e: '
log=$(mktemp)
trap 'rm -f "$log"' EXIT

attempt=1
while :; do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -ge "$attempts" ] || ! grep -Eq "$pattern" "$log" || grep -Eq "$executed_failure" "$log"; then
    exit "$status"
  fi
  echo "[gradle-retry] 의존성 다운로드 실패로 보여 ${delay}초 뒤 다시 실행한다 (${attempt}/${attempts})"
  sleep "$delay"
  attempt=$((attempt + 1))
done
