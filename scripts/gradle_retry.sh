#!/usr/bin/env bash
# 사용법: gradle_retry.sh <시도 횟수> <명령> [인자...]
# Maven Central이 CI 러너에 429를 돌려주면 Gradle이 의존성·플러그인을 "찾지 못했다"고만 보고하고 job이 실패한다(#437).
# 명령의 출력이 그런 다운로드 실패 문구를 담고 있을 때만 다시 실행한다. 테스트·컴파일 실패는 다시 실행하지 않는다.
set -u

if [ "$#" -lt 2 ]; then
  echo "usage: gradle_retry.sh <attempts> <command> [args...]" >&2
  exit 2
fi
attempts=$1
shift
delay=${GRADLE_RETRY_DELAY:-30}
pattern='status code 429|Could not (GET|HEAD|resolve)|was not found in any of the following sources|Read timed out|Connection reset|Connect timed out'
log=$(mktemp)
trap 'rm -f "$log"' EXIT

attempt=1
while :; do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -ge "$attempts" ] || ! grep -Eq "$pattern" "$log"; then
    exit "$status"
  fi
  echo "[gradle-retry] 의존성 다운로드 실패로 보여 ${delay}초 뒤 다시 실행한다 (${attempt}/${attempts})"
  sleep "$delay"
  attempt=$((attempt + 1))
done
