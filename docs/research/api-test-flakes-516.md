# API 테스트 두 건의 간헐 실패 원인 #516

[#516](https://github.com/minjunkim-labs/smallnext/issues/516)의 조사 기록이다.
대상은 [#466](https://github.com/minjunkim-labs/smallnext/issues/466)과 [#461](https://github.com/minjunkim-labs/smallnext/issues/461)이다.
고치지 않았다. 코드는 바꾸지 않았다.
"확인"은 로그나 실행으로 본 것이고 "추정"은 읽은 코드에서 추론한 것이다.

## 결론

두 실패는 공통 원인이 없다. 원인이 서로 다른 별개의 경쟁 상태(race)다.

| 테스트 | 원인 | 상태 |
| --- | --- | --- |
| `development_ai::tests::*` (#466) | 테스트가 방금 쓴 실행 파일을 다른 스레드의 프로세스 생성과 겹쳐 실행해 `ETXTBSY`("Text file busy")가 난다. | 확인(Linux에서 재현, 오류 코드 26 직접 관측) |
| `user_ai::tests::*` (#461) | 앞 요청의 advisory lock 트랜잭션 ROLLBACK이 비동기로 늦게 나가, 같은 사용자의 다음 요청이 본문 없는 409를 받는다. | 추정(소스와 로그가 맞아떨어지나 재현하지 못함) |

## 1. `checker_accepts_combined_payload_larger_than_original_limit` (#466)

### 실패 기록

- 머지 큐 실행 [47109833558](https://github.com/minjunkim-labs/smallnext/actions/runs/47109833558)(PR #465, 2026-12-03)에서 `api / verify`가 실패했다.
- 위치는 `services/api/src/development_ai/tests.rs:457`, `left: Failed`, `right: Accepted`다.
- 로그에서 이 테스트는 실행 시작 직후(`running 59 tests` 뒤 2ms)에 `FAILED`가 찍혔다. 결과 요약은 `35 passed; 1 failed; finished in 1.48s`다.
- 이 테스트의 가짜 CLI 제한 시간은 3초(`timeout: Duration::from_secs(3)`)다. 시간 초과는 `TimedOut`이지 `Failed`가 아니고 2ms 만에 날 수도 없다. 그래서 제한 시간 문제가 아니다.

### 코드 경로

- 테스트 `Fixture::new`는 파이썬 스크립트를 `fake-codex`로 `std::fs::write`하고 `chmod 0o700`한 뒤 그 파일을 실행 파일로 쓴다(`src/development_ai/tests.rs`).
- `SubscriptionAi::exec`는 `command.spawn().map_err(|_| Disposition::Failed)?`로 생성 오류를 모두 `Failed`로 바꾼다(`src/development_ai.rs`).
- 이 모듈의 `#[tokio::test]`와 `#[test]`는 한 프로세스의 여러 스레드에서 동시에 돈다. 각 테스트가 자기 스크립트를 쓰고 곧바로 실행한다.

### 원인

- 한 스레드가 `fake-codex`를 쓰는 동안(쓰기용 fd가 열린 동안) 다른 스레드가 자식 프로세스를 `fork`하면, 자식이 `exec`하기 전까지 그 쓰기 fd를 상속한다.
- 그 사이에 쓰기를 끝낸 스레드가 같은 파일을 실행하면 커널이 `ETXTBSY`를 돌려준다.
- 이 경쟁은 Rust 표준 라이브러리에 알려진 미해결 문제다: [rust-lang/rust#114554](https://github.com/rust-lang/rust/issues/114554) "`Command::spawn` on a newly-written file can fail with ETXTBSY due to racing with itself on Unix".

### 재현(확인)

- macOS arm64에서 `cargo test --lib development_ai`를 60번 돌렸고 모두 통과했다.
- Linux(arm64, `rust:1.100-bookworm` Docker, 같은 소스)에서 컴파일한 테스트 바이너리를 반복 실행했다.
  - 1차: 200번 중 1번 실패(`invalid_generation_never_starts_checker`, `left: Failed`).
  - 2차: 600번 중 8번 실패. 그중 한 번이 `checker_accepts_combined_payload_larger_than_original_limit`의 `tests.rs:457` `left: Failed, right: Accepted`로, 머지 큐 실패와 같은 줄·같은 값이다.
  - 3차: `spawn` 오류를 출력하게 고친 임시 사본으로 400번 중 4번 실패했다. 네 번 모두 `Os { code: 26, kind: ExecutableFileBusy, message: "Text file busy" }`였다.
- 임시 사본은 컨테이너 안에서만 고쳤고 저장소에는 반영하지 않았다.
- 실패한 테스트가 매번 달랐다(`timing_is_opt_in_...`, `wrong_context_status_...`, `invalid_generation_...`, `cli_failures_...`, `checker_accepts_combined_payload_...` 등). 특정 테스트의 문제가 아니라 이 모듈 전체의 문제다.
- 이 모듈의 가짜 CLI를 쓰는 테스트가 모두 같은 위험에 놓인다.

### 알 수 없는 것

- 머지 큐 실행 47109833558의 실제 오류가 `ETXTBSY`였는지는 로그에 남지 않아 직접 확인하지 못했다. `Failed`로만 기록된다. 같은 줄·같은 값의 실패를 같은 코드에서 재현했고 재현에서 오류 코드를 관측했으므로 같은 원인으로 본다.
- 고치는 방법은 정하지 않았다.

## 2. `user_ai::tests` (#461)

### 실패 기록

- 두 실행 모두 `services/api/src/user_ai/tests.rs:376:87`에서 `Error("EOF while parsing a value", line: 1, column: 0)`로 실패했다.
- 376줄은 테스트 도우미 `result()`의 `serde_json::from_slice(...).unwrap()`이다. 응답 본문이 비어 있었다는 뜻이다.
- 실행 [46275021196](https://github.com/minjunkim-labs/smallnext/actions/runs/46275021196)(2026-11-29): 실패 테스트는 `checker_reject_uncertain_and_structural_failure_never_return_a_candidate`.
- 실행 [43813219342](https://github.com/minjunkim-labs/smallnext/actions/runs/43813219342)(2026-11-16): 실패 테스트는 `insufficient_info_crosses_http_with_independent_checks_and_no_failure_conversion`. 즉 두 번이 같은 테스트가 아니다. 이슈 #516 제목의 "`user_ai::tests` 두 건"은 이 모듈의 서로 다른 두 테스트다.
- 두 테스트 모두 같은 사용자(`"allowed"`)로 `for` 루프 안에서 요청을 연달아 보낸다. 앞 요청의 응답 본문을 다 읽자마자 다음 요청이 시작된다.
- 두 실행 모두 같은 시각에 PostgreSQL 로그에 `unexpected EOF on client connection with an open transaction`이 있다. 실패 테스트가 끝나는 시각(`...05:55:44.0596`, 로그 `05:55:44.058`)과 맞는다. 이 줄은 패닉한 테스트의 풀이 열린 트랜잭션을 둔 채 닫힌 결과일 수 있어, 원인의 증거라기보다 일치하는 정황이다.

### 코드 경로

- `budget::reserve`는 사용자마다 `pg_try_advisory_xact_lock`을 잡은 트랜잭션(`Reservation::_active`)을 응답이 끝날 때까지 들고 있다. 잠금을 못 잡으면 `StatusCode::CONFLICT`(본문 없는 409)를 돌려준다(`src/user_ai/budget.rs`).
- 본문 없는 409의 `result()`는 정확히 이 EOF 오류를 낸다.
- `Reservation::settle`은 마지막에 `self`를 버린다. 주석은 "Drop rolls back the advisory-lock transaction"이라고 한다.
- sqlx 0.8.6의 `Transaction::drop`은 ROLLBACK을 연결의 큐에 쌓기만 한다(`sqlx-core-0.8.6/src/transaction.rs`, `sqlx-postgres-0.8.6/src/transaction.rs` `start_rollback`).
- 큐에 쌓인 ROLLBACK은 연결이 풀로 돌아가는 비동기 작업(`PoolConnection::return_to_pool` → `ping`)에서 서버로 나간다(`sqlx-core-0.8.6/src/pool/connection.rs`).
- 응답 본문은 `DeferredBody`가 모든 일을 끝낸 뒤 한 번에 내보낸다(`src/transport.rs`). 응답 본문이 완성되는 시점에 ROLLBACK이 서버에 도달했다는 보장이 없다.

### 추정한 원인

- 앞 요청의 응답이 끝난 직후 같은 사용자의 다음 요청이 `try_advisory_xact_lock`을 먼저 실행하면, 앞 요청의 잠금이 아직 풀리지 않아 `false`를 받고 409(빈 본문)를 돌려준다.
- 잠금 키가 `current_schema() || ':' || identity`이므로 다른 테스트와는 충돌하지 않는다(테스트마다 스키마가 다르다). 같은 테스트 안의 연속 요청만 겹친다.
- 테스트는 `#[tokio::test]`(현재 스레드 런타임 하나)에서 돈다. ROLLBACK을 보내는 작업이 다음 요청의 작업과 같은 스레드에서 번갈아 실행되므로, 서버가 바쁘거나 러너가 느리면 순서가 뒤집힐 수 있다. 그래서 가끔만 난다.
- 이 원인을 실행으로 확인하지 못했다.

### 재현 시도(확인하지 못함)

- macOS arm64, PostgreSQL 18(Docker, CI와 같은 이미지 digest): `cargo test --lib user_ai -- --ignored`를 40번 돌렸고 모두 통과했다(한 번에 약 3초). CPU를 포화시킨 상태로 약 8번 더 돌렸고 모두 통과했다. 부하를 건 반복은 느려서 40번을 채우지 못했다.
- Linux(arm64 Docker, CPU 2개 제한, 호스트의 PostgreSQL 18 사용): `user_ai` 그룹을 150번 반복했고 모두 통과했다. 이 환경에서도 재현하지 못했다.
- CI 실패 두 건은 한 번의 `user_ai` 그룹 실행이 3~5초(`finished in 5.57s`, `6.42s`)였다. 평소 로컬(약 3초)보다 길어 느린 러너였다는 정황은 있다. 이것이 원인임을 보이지는 못한다.

### 알 수 없는 것

- 위 추정이 실제 원인인지는 열려 있다. 재현하지 못했으므로 확정하지 않는다.
- 같은 사용자의 연속 요청이 409를 받는지를 직접 확인하는 방법(수정 전 실패하는 테스트)은 [#461](https://github.com/minjunkim-labs/smallnext/issues/461)의 완료 조건 후보에 있다. 이번 조사에서는 만들지 않았다.
- 실패한 테스트의 상태 코드는 로그에 없다. `result()`가 상태 코드를 단언하지 않아 409였는지 확인할 수 없다. 다른 상태(예: 503)도 본문이 없다. 이 점이 위 추정의 가장 큰 빈칸이다.

## 3. 공통 원인이 있는가

없다.

- 메커니즘이 다르다. 하나는 파일 시스템·프로세스 생성(`ETXTBSY`), 다른 하나는 PostgreSQL 연결과 트랜잭션 정리 순서다.
- 대상 코드가 다르다. `development_ai`는 DB를 쓰지 않는 가짜 CLI 하위 프로세스를 쓰고, `user_ai`는 DB를 쓴다.
- 공통점은 둘 다 "같은 프로세스에서 병렬로 도는 테스트"와 "비동기 정리가 끝나기 전에 다음 일이 시작되는 순서 가정"이라는 넓은 범주뿐이다. 하나의 수정으로 두 문제가 함께 사라질 근거는 찾지 못했다.
- 둘 다 포트 충돌과 테스트 DB 공유는 원인이 아니다. `user_ai`는 테스트마다 고유 스키마를 쓰고, 서버는 `127.0.0.1:0`에 바인딩한다. `development_ai`는 DB를 쓰지 않는다.

## 출처

- 실패 로그: `gh run view 47109833558 --log-failed`, `gh run view 46275021196 --attempt 1 --log-failed`, `gh run view 43813219342 --attempt 1 --log-failed`
- 코드: `services/api/src/development_ai.rs`, `services/api/src/development_ai/tests.rs`, `services/api/src/user_ai/budget.rs`, `services/api/src/user_ai/mod.rs`, `services/api/src/user_ai/tests.rs`, `services/api/src/transport.rs`
- sqlx 0.8.6 소스: `sqlx-core-0.8.6/src/transaction.rs`, `sqlx-core-0.8.6/src/pool/connection.rs`, `sqlx-postgres-0.8.6/src/transaction.rs`
- [rust-lang/rust#114554](https://github.com/rust-lang/rust/issues/114554)
