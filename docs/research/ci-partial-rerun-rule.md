# 실패한 job만 다시 돌리면 거절되는 규칙 #519

[#519](https://github.com/minjunkim-labs/smallnext/issues/519)의 조사 기록이다. 지도는 [#513](https://github.com/minjunkim-labs/smallnext/issues/513)이다.
조사 기준일은 2026-12-13이다. 이 문서는 workflow·설정·코드를 바꾸지 않는다.

## 결론

- 규칙은 이 저장소의 `scripts/trusted_ci.py`에 있다. repo-baseline이 관리하는 파일이 아니다.
- `Trusted CI aggregation`은 job 결과를 합치지 않고 "최신 attempt에서 실제로 실행한 결과"만 인정한다. GitHub가 부분 재실행 때 이전 성공 결과를 새 attempt로 복사하므로, 복사된 성공은 모두 거절한다.
- 보호 목적은 유지하면서 실패한 job만 다시 돌리게 하는 방법이 있다. 복사된 성공 job을 원래 attempt의 같은 job과 대조해 같은 실행임을 증명하면 된다. 이 방법은 읽기 전용 API 조회로 가능함을 확인했다. 구현은 하지 않았다.
- 규칙을 바꾸는 일은 민감한 파일 변경이라 어려움 등급이고 소유자 승인이 필요하다.

## 규칙은 어디에 있고 누가 관리하는가

| 항목 | 내용 | 근거 |
| --- | --- | --- |
| 거절 문구 | `scripts/trusted_ci.py`의 `aggregate()`가 `{job}: copied result from earlier attempt; re-run all jobs`를 낸다 | `scripts/trusted_ci.py` 154행 |
| 회귀 테스트 | `test_api_copied_success_with_new_job_id_and_attempt_is_not_a_fresh_result` | `scripts/test_trusted_ci.py` |
| 실행 workflow | `.github/workflows/trusted-aggregation.yml`. `Project checks` 완료 때 `workflow_run`으로 돌고 `python3 scripts/trusted_ci.py`만 실행한다 | 같은 파일 |
| 소유 | 이 저장소(smallnext)다 | 아래 두 줄 |

- `.baseline/baseline.json`(version 2.12.0)의 `managed` 목록에 `trusted_ci`, `trusted-aggregation`, `project-checks`, `ci_gate`, `ci_scope`가 없다. `grep`으로 0건이다.
- repo-baseline 저장소 트리 798개 경로에도 같은 이름이 없다. 가까운 파일은 `merge-queue-dequeued.yml`뿐이다. repo-baseline의 `README.md`·`POLICY.md`에는 `trusted`·`집계`·`attempt`·`재실행`에 해당하는 규칙이 없다.
- `REVIEW.md`는 `scripts/trusted_ci.py`와 `trusted-aggregation.yml`을 민감한 파일(독립 집계)로 적는다.

규칙이 들어온 과정은 `git log -S"earlier attempt"`로 확인했다. 도입 커밋은 하나다.

1. `a0e56b1` (#86): 기준 브랜치에서 실제 run·최신 attempt의 job을 검증하는 집계를 만든다. 이때 이미 "부분 재실행에 필요한 job이 없으면 전체 재실행을 요구한다. 이전 attempt 결과는 합치지 않는다"가 있었다.
2. `b31aedf` (#89): 실제 API 관찰 뒤에 복사된 성공을 거절하는 시각 비교를 추가한다.
3. 이후 `37d094f`(#319), `67b69c5`(#404)가 같은 파일을 고쳤지만 이 규칙은 그대로다.

## 왜 있는가

- 설계 확정 답([#83](https://github.com/minjunkim-labs/smallnext/issues/83))의 5번과 7번이 근거다. 필요한 job은 최신 attempt에서 모두 확인한다. 이전 attempt의 결과를 합치지 않는다.
- 설계 전제는 "PR의 workflow가 집계 호출과 입력을 바꿀 수 있다"이다([ADR-0001](adr/0001-trusted-ci-aggregation.md)). 그래서 PR이 만든 요약이 아니라 GitHub API의 실제 job 결과만 병합 근거로 쓴다.
- #89의 실제 관찰: GitHub는 부분 재실행 때 이전 성공 job을 새 job ID·새 `run_attempt`로 복사한다. 그래서 ID와 attempt만 보던 기존 검사는 이전 결과를 최신 실행으로 인정했다. 정상 PR #87에서 gate만 재실행했는데 `accepted`가 나왔다. #89는 이 오판정을 고친다.
- 이번 조사에서 같은 현상을 다시 확인했다. run `45999193236`의 attempt 2에서 `android / build`는 `run_attempt` 2, 새 job ID(`140509477566`)지만 시작·완료 시각(12:30:39~12:32:50)이 attempt 1의 원래 job(`140506317244`)과 같다. 새로 실행한 `android / device-tests`는 12:37:21에 시작한다.
- 문서에는 복사된 성공을 인정하면 어떤 구체적 피해가 나는지 적혀 있지 않다. 근거로 확인한 것은 "이전 결과를 최신 실행으로 잘못 인정할 수 있다"는 설계 원칙뿐이다. 이 점은 소유자 판단 여지가 있다.

### 막으려는 위험과 현재 규칙의 거리

같은 run은 재실행해도 `head_sha`와 `referenced_workflows`의 merge SHA가 같다. 위 예에서 attempt 1과 2 모두 head `b78a280`, workflow 참조 SHA `a760021`이다. 집계는 이미 최신 attempt의 `head_sha`와 merge SHA를 PR과 대조한다. 그래서 복사된 성공이 다른 코드의 결과일 가능성은 이 두 검사가 따로 막고 있다. 남는 질문은 "복사된 job이 정말 같은 run의 앞 attempt에서 실행된 것인가"이다. 현재 규칙은 이 질문을 증명하지 않고 전부 거절하는 방식으로 답한다.

## 규칙을 지키면서 실패한 job만 다시 돌리는 방법

### 방법 A: 복사된 성공을 원래 attempt와 대조해 인정한다 (보호 유지)

`scripts/trusted_ci.py`에서 시작 시각이 attempt 시작 전인 성공 job마다 다음을 모두 확인하면 인정한다.

- 이전 attempt(`actions/runs/{id}/attempts/{n}/jobs`, n이 현재보다 작은 값)에 같은 이름의 job이 있다.
- 그 job의 `conclusion`이 `success`이고 `started_at`·`completed_at`·`head_sha`가 복사본과 같다.
- 그 attempt의 run도 같은 `head_sha`·같은 `referenced_workflows` merge SHA다.
- 현재 규칙의 나머지 검사(최신 attempt의 `Project checks`·`ci`, 더 새 run 없음, PR head·base 재확인)는 그대로 둔다.

확인한 것: 복사본은 원본의 `started_at`·`completed_at`·`head_sha`를 그대로 가진다(위 run `45999193236`). 이전 attempt의 job 목록은 읽기 권한(`actions: read`)으로 조회된다. 기존 workflow 권한은 바꾸지 않아도 된다.
확인하지 않은 것: 복사가 여러 번 이어지는 경우(attempt 3이 attempt 2의 복사본을 다시 복사)의 모든 모양, 이전 attempt가 만료·삭제된 경우, API 호출 수 증가가 집계의 5분 `timeout-minutes`에 미치는 영향.
비용: 코드·테스트·`docs/CI.md`·ADR 문구를 바꾼다. 민감한 파일 변경이라 어려움 등급이며 소유자가 diff를 읽고 병합한다. 현재 문서는 "스크립트 변경의 새 규칙은 main 반영 후 적용"이라고 적는다.

### 방법 B: 규칙을 그대로 두고 전체 재실행을 절차로 쓴다 (코드 변경 없음)

실패한 job만 다시 돌리는 대신 "Re-run all jobs"를 쓴다. 보호는 그대로다. 비용은 성공한 job을 다시 도는 시간이다. 아래 표본에서 복사된 성공 job은 대부분 `android / build`, `scope`, `repository / Repository hygiene`, `ios / test`, `api / verify`였다. 정확한 낭비 시간은 계산하지 않았다.

### 방법 C: 복사된 성공을 그냥 인정한다 (비권장)

#89가 고친 오판정을 되살리고 ADR-0001의 "실제 최신 실행만 근거" 원칙을 약하게 한다. 위의 방법 A가 같은 효과를 더 적은 신뢰 손실로 얻는다.

방법 A와 B는 함께 쓸 수 있다. 어느 쪽을 택할지는 소유자 결정이다. 이 조사는 순서나 일정을 정하지 않는다.

## 최근 30일 부분 재실행 25회는 어떻게 처리됐는가

데이터는 `ci-stats/rr/*.json`(재실행 attempt 35개)과 `agg.json`이다. 복사된 성공 job이 있으면 부분 재실행이다(시작 시각이 attempt 시작보다 앞선 `success` job). 결과는 부분 25개, 전체 10개로 지시받은 수와 같다. 각 attempt에 대응하는 `Trusted CI aggregation` 실행은 로그의 `trigger_run_id`·`trigger_attempt`로 찾았다.

부분 재실행 25개의 집계 결과는 전부 `rejected`다. 이유별로 나누면 다음과 같다.

| 거절 이유 | 개수 | 뜻 |
| --- | --- | --- |
| `copied result from earlier attempt; re-run all jobs` | 13 | 이 조사의 규칙. 원래는 통과 가능한 attempt였다 |
| `PR base is not current main` | 8 | 재실행 사이에 `main`이 움직였다. 전체 재실행이어도 거절됐을 것이다 |
| `Stale head or ambiguous open PR association` | 2 | PR head·연결이 바뀌었다 |
| `android / device-tests: expected success` | 2 | 재실행한 attempt 자체가 실패했다 |

집계는 첫 실패에서 멈추므로, `PR base is not current main`으로 거절된 8건이 복사 규칙에도 걸렸을지는 알 수 없다.

복사 규칙으로 거절된 13건의 PR 경로를 `gh pr list --head`로 확인했다. 12개 PR은 병합됐고 1개(#457)는 닫혔다. 병합된 PR이 어떤 경로로 `accepted`를 받았는지는 확인하지 않았다. 후보는 전체 재실행, 새 push, [CI 문서의 예외](CI.md#기준-브랜치의-독립-집계)이며, 어느 것이었는지는 모른다. 전체 재실행 10건 중 5건은 대응하는 집계 실행을 같은 방법으로 찾지 못했다.

## 알 수 없는 것

- 복사된 성공을 인정했을 때 실제로 생기는 구체적 피해. #83·#89·ADR에는 원칙과 오판정 사례만 있다.
- 방법 A의 이전 attempt 만료·다중 복사 처리.
- 병합된 PR 12개가 `accepted`를 받은 경로.
- `PR base is not current main` 8건이 규칙 변경 뒤에도 남는지(별도 질문이다. 지도 #513의 범위가 아니다).

## 출처

- `scripts/trusted_ci.py`, `scripts/test_trusted_ci.py`, `.github/workflows/trusted-aggregation.yml`, `.baseline/baseline.json`, `docs/CI.md`, `docs/WORKFLOW.md`, `docs/adr/0001-trusted-ci-aggregation.md`, `REVIEW.md`.
- 커밋 `a0e56b1`(#86), `b31aedf`(#89, 본문에 실제 근거). Issue #83의 설계 확정 답과 구현 검증 기록.
- repo-baseline `README.md`, `POLICY.md`, 저장소 트리(2026-12-13 조회).
- GitHub REST API: run attempt, job 목록(읽기 전용 조회). 재실행·설정 변경은 하지 않았다.
- 통계: 세션 작업 폴더의 `ci-stats/rr`, `ci-stats/runs.json`. 이 폴더는 저장소에 없다.
