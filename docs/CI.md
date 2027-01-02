# CI 구성과 캐시

Project checks는 PR 전체 변경 범위를 기준으로 검사할 프로젝트를 선택합니다.
머지 큐의 `merge_group` 실행, main push와 수동 실행도 지원합니다.
변경 이력을 확인할 수 없으면 모든 프로젝트를 검사합니다.
검사 선택기는 PR 기준 SHA, 머지 큐의 `merge_group.base_sha` 또는 main push의 before SHA에서 가져옵니다. PR이 수정한 선택기로 자신의 검사를 생략하지 않습니다.
머지 큐에서는 선택 결과와 관계없이 iOS 검사를 건너뜁니다. macOS 러너를 제때 받지 못하면 PR이 큐에서 빠지고, 큐 실행은 다시 실행해도 큐로 돌아가지 않기 때문입니다. iOS는 큐에 넣기 전 PR 실행과 병합 뒤 main push가 검사합니다. 따로 통과한 두 PR을 합쳤을 때만 생기는 iOS 실패는 main push에서 드러납니다.
기준 선택기가 없거나 수동 실행이면 모든 프로젝트를 검사합니다(머지 큐의 iOS는 제외). 선택기 변경의 새 규칙은 main 반영 뒤 후속 변경부터 사용합니다.
문서만 바뀌면 Repository hygiene를 실행합니다.
프로젝트 job이 읽지 않는 파일만 바뀌면 앱·API 빌드를 선택하지 않습니다. 머지 큐·집계 워크플로, `.baseline/`·`.claude/`, scripts 테스트, 사람이 직접 실행하는 평가·준비 스크립트가 여기에 해당합니다.
한 프로젝트만 쓰는 스크립트는 그 프로젝트만 선택합니다. 예를 들어 배포·백업 스크립트는 API 이미지 검사만 선택합니다.
Repository hygiene의 정책·권한 회귀 테스트와 actionlint는 계속 실행합니다.
이 규칙은 `scripts/ci_scope.py`의 `SCOPED_FILES`와 경로 접두어에만 적용합니다. 파일을 더할 때는 그 파일을 읽는 job을 먼저 확인합니다.
목록에 없는 새 스크립트·워크플로와 공통 CI 선택기·Makefile 변경은 모든 프로젝트를 검사합니다.
`codeql.yml`도 모든 프로젝트를 선택합니다. CodeQL이 같은 선택기로 언어를 고르므로, 좁히면 CodeQL 변경을 그 PR에서 검사하지 못합니다.
Swift는 PR에서 분석하지 않습니다([저장소 설정](REPOSITORY_SETUP.md)). `codeql.yml`의 Swift 부분을 바꾼 PR을 병합 전에 확인하려면 그 브랜치에서 CodeQL workflow를 수동 실행합니다.
프로젝트 사이에서 파일을 옮기면 이동 전·후 프로젝트를 모두 검사합니다.

## 병렬 실행

```mermaid
flowchart LR
    scope[변경 범위 확인] --> api[API 검사 · PostgreSQL 테스트]
    scope --> image[API 이미지 빌드 · Compose 검사]
    scope --> ios[iOS 빌드 · 저장 테스트]
    scope --> android[Android 검사]
    android --> build[APK 빌드 · lint · 단위 테스트]
    android --> device[새 에뮬레이터 · Room 테스트]
    api --> gate[Project checks]
    image --> gate
    ios --> gate
    build --> gate
    device --> gate
    hygiene[Repository hygiene] --> ci[ci]
    gate --> ci
```

API 검사와 이미지 빌드는 서로 기다리지 않습니다.
Android의 빌드·lint와 기기 테스트도 별도 실행기에서 수행합니다.
첫 실행에는 Android 컴파일 일부가 중복됩니다.
반복 실행에는 Gradle 작업 캐시가 이 비용을 줄입니다.
Gradle 캐시를 복원한 실행도 캐시에 없는 의존성을 받을 때 Maven Central의 `429`를 만날 수 있습니다(#437).
Android Gradle 설정은 플러그인과 앱 의존성을 찾을 때 Google의 Maven Central 미러를 원본보다 먼저 확인합니다.
미러에 모듈이 없으면 Gradle은 원본을 조회합니다. 미러가 응답하지 않거나 미러에서 모듈 정보를 찾은 뒤 파일을 받지 못하면 빌드가 실패할 수 있습니다.
Gradle은 재시도를 마친 뒤 해당 저장소를 끌 수 있습니다. 재시도 횟수와 대기는 `apps/android/gradle.properties`에서 늘렸습니다.
`scripts/gradle_retry.sh`는 Gradle 출력에 다운로드 실패 문구(`status code 429`, `Could not GET/HEAD/resolve`, 플러그인을 찾지 못함)가 있을 때만 같은 명령을 다시 실행합니다. 같은 출력에 테스트·컴파일 실패 표시(`There were failing tests`, `Tests on … failed`, `Compilation error`, `e: `)가 있으면 다운로드 문구가 함께 있어도 다시 실행하지 않습니다. `android / build`는 3번, 기기 테스트의 의존성 준비는 3번, 기기 테스트 실행은 2번까지 시도합니다.
기기 테스트 job은 에뮬레이터를 켜기 전에 `make android-device-build`로 테스트 APK(`assembleDebugAndroidTest`)를 먼저 만듭니다. 플러그인·컴파일 의존성을 받지 못하는 실패를 에뮬레이터 부팅(약 70초) 전에 알기 위해서입니다. 앱 APK 패키징과 연결 테스트용 의존성(UTP)은 에뮬레이터를 켠 뒤 실행 단계에서 받습니다. 이 단계가 앱 runtime classpath까지 앞당기는지는 확인하지 않았습니다.
기기 테스트 job은 빌드 job과 Gradle 캐시 키를 나눕니다. 키를 공유하면 빌드 job이 먼저 저장한 캐시에 기기 테스트용 의존성이 없어서, `connectedDebugAndroidTest`가 매번 Maven에서 의존성을 받아 왔고, `429`가 오면 테스트 시작 전에 실패했습니다.
`android-checks.yml`을 고치면 기기 테스트 캐시 키가 바뀝니다. 그 변경의 첫 PR·머지 큐·`main` 실행에서는 캐시 없이 돕니다. 실패한 실행은 캐시를 저장하지 않아서 처음 성공할 때까지 캐시 없이 돌고, 성공한 뒤부터 다시 쌓입니다.
Android 빌드·기기 테스트·CodeQL은 Gradle 의존성 검증(#365)을 거칩니다. 갱신 절차와 한계는 [개발 환경](DEVELOPMENT.md)에 있습니다.
기기 테스트 안에서는 에뮬레이터 부팅과 APK 준비가 끝난 후 테스트를 수행합니다.
Project checks는 선택한 모든 검사 결과를 확인합니다.
scope가 성공하고 네 프로젝트의 선택 출력이 모두 `true` 또는 `false`여야 합니다.
선택한 검사는 `success`, 선택하지 않은 검사는 `skipped`여야 통과합니다.
선택한 검사의 `skipped`, 결과 누락, 실패, 취소는 통과로 처리하지 않습니다.
`repository-checks.yml`은 `pull_request`·`merge_group`에서 따로 실행하지 않습니다. Project checks가 같은 run에서 호출하는 `repository / Repository hygiene`가 같은 검사를 하므로 단독 실행은 같은 일을 약 2분 더 반복할 뿐이었습니다. main push와 수동 실행은 남깁니다. 초안 릴리스가 main push의 이 실행을 CI 증거로 읽기 때문입니다(`scripts/draft_release.py`).
마지막 `ci`는 유일한 필수 검사입니다. 같은 run에서 다시 호출한 Repository hygiene(`repository / Repository hygiene`)와 Project checks가 모두 `success`여야 통과합니다.
집계 스크립트도 기준 SHA에서 가져옵니다. PR 작업 트리의 집계 스크립트는 실행하지 않습니다.
기준 SHA에 스크립트가 없는 첫 PR은 workflow에 고정한 검토 커밋을 사용합니다.
첫 main push는 검토 후 병합된 현재 main SHA를 사용합니다. 삭제한 PR 브랜치의 객체는 필요하지 않습니다.
기준 SHA나 고정 커밋을 읽지 못하면 실패합니다. 스크립트 변경의 새 규칙은 main 반영 후 적용합니다.

작업 절차는 [협업 규칙](WORKFLOW.md), 연결과 리뷰 근거는 [자동화 설정](REPOSITORY_SETUP.md)을 따릅니다.

## 기준 브랜치의 독립 집계

`Trusted CI aggregation`은 기본 브랜치의 `workflow_run`에서 실행합니다.
`Project checks`의 완료 이벤트를 받습니다. 선행 실행의 실패·취소도 검증합니다.
checkout은 집계 실행의 `github.sha`로 고정합니다. PR 코드와 artifact는 실행하지 않습니다.
토큰은 contents·actions·pull-requests 읽기 권한만 사용합니다. Secret과 쓰기 권한은 추가하지 않습니다.

`scripts/trusted_ci.py`는 GitHub API로 workflow ID/path, run ID, repository, event, head, 최신 attempt를 확인합니다.
열린 같은 저장소의 `main` PR 하나와 head SHA·브랜치를 연결합니다.
run의 `referenced_workflows` 다섯 개(플랫폼 네 개와 `repository-checks.yml`)가 같은 PR merge ref와 같은 SHA를 사용해야 합니다.
Git commit API에서 해당 merge SHA의 두 부모가 현재 base·PR head인지 확인합니다.
참조가 없거나 서로 다르거나 이전 base를 검사했으면 거부합니다. 이전 실행의 전체 재실행은 새 base 검사의 증거가 아닙니다.
PR 변경 파일의 전체 목록에 기준 브랜치의 `ci_scope.select` 정책을 적용합니다.
이동한 파일의 이전 경로도 포함합니다. PR의 scope 출력과 `NEEDS_JSON`은 사용하지 않습니다.
최신 attempt의 `scope`, `repository / Repository hygiene`, `Project checks`, `ci`와 선택한 플랫폼 job을 모두 확인합니다.
선택하지 않은 플랫폼의 실제 job은 `skipped`여야 합니다.
Android를 선택하면 `android / build`와 `android / device-tests`가 모두 성공해야 합니다.
job 이름의 중복·누락·예상 밖 변경, 불완전한 API 목록과 API 오류를 거부합니다.
부분 재실행에 필요한 job이 없으면 전체 재실행을 요구합니다. 이전 attempt 결과는 합치지 않습니다.
GitHub는 이전 성공 결과를 새 job ID·attempt로 복사할 수 있습니다.
성공해야 하는 job의 시작·완료 시각도 확인합니다. 해당 attempt의 시작보다 이전에 실행한 결과는 거부합니다.
수집 후 run attempt, PR head·base와 현재 `main`을 다시 확인합니다.

집계 실행의 Summary에는 판정과 대상 run ID·attempt, workflow ID/path, PR head·base·merge SHA, 정책 SHA, job ID를 기록합니다.
`accepted`만 병합 근거입니다. 예외는 이 절 끝의, 집계가 기대하는 목록을 바꾸는 PR의 규칙 하나입니다. `rejected`는 실패로 끝납니다.
push·수동 실행·머지 큐(`merge_group`)·fork·닫힌 PR과 삭제한 브랜치는 `out_of_scope`로 기록합니다.
`out_of_scope` 실행의 초록색 상태는 PR 집계 통과를 뜻하지 않습니다.
검사 이름만 확인하지 마십시오. 대상 run과 연결된 실제 집계 실행 ID를 확인하십시오.
집계 완료 후 head·attempt가 바뀌면 새 전체 검사와 집계가 필요합니다. base만 바뀌면 머지 큐의 `merge_group` 실행이 iOS를 뺀 합친 결과를 필수 검사로 확인합니다([병합 조건](WORKFLOW.md#병합-조건)).

첫 구현 PR에는 기본 브랜치의 집계 실행이 없습니다.
기존 필수 검사와 최신 SHA의 리뷰로 bootstrap PR을 검증합니다.
병합 후 별도 PR에서 실제 집계를 확인한 뒤 병합 절차에 적용합니다.

합성 테스트는 실제 도입 증거를 대신하지 않습니다.
실제 도입 검증 근거는 [자동화 설정](REPOSITORY_SETUP.md#현재-제한)에서 확인합니다.
확정 범위와 신뢰 한계는 [ADR-0001](adr/0001-trusted-ci-aggregation.md)을 따릅니다.

집계가 기대하는 job·workflow 목록(`scripts/trusted_ci.py`의 `ALWAYS_JOBS`·`PROJECT_JOBS`·`PROJECT_WORKFLOWS`)을 바꾸는 PR도 기준 브랜치의 집계가 거부합니다. 집계는 기준 브랜치의 옛 목록으로 판정하기 때문입니다.
이런 PR은 다음을 모두 갖추면 `accepted` 없이 큐에 넣을 수 있습니다.
- 최신 head의 집계가 이 PR이 바꾼 목록과의 불일치로 멈췄습니다(`Cannot prove source merge: missing or unexpected workflow references` 또는 `Unexpected job inventory; review workflow definitions`).
- 필수 검사 `ci`가 최신 head에서 통과했습니다.
- 소유자가 diff를 읽고 승인합니다.

집계는 처음 실패한 검사에서 멈춥니다. 그래서 그 뒤의 검사는 이 PR에서 돌지 않습니다. workflow 참조가 어긋나면 merge ref와 부모 SHA부터, job 목록이 어긋나면 job 결과부터 복사된 attempt와 더 새 run까지입니다.
그 몫은 필수 검사 `ci`(같은 run의 모든 job 결과)와 머지 큐의 `merge_group` 실행(현재 `main`과 합친 결과, iOS 제외)이 대신합니다.
job을 지우거나 이름을 바꾸는 PR은 이 규칙의 범위 밖입니다(소유자 판정, 2026-11-16). 집계가 `Required jobs missing from latest attempt`로 먼저 거부하고, 이 이유는 덜 끝난 attempt에서도 나오기 때문입니다. 그런 PR이 생기면 소유자가 최신 attempt 전체를 확인한다는 조건과 함께 규칙을 넓힙니다.

PR 본문 Evidence에 거부된 집계 run 링크와 거부 이유를 적고, 이 예외를 쓴다고 밝힙니다. 병합 뒤 다음 PR의 집계가 `accepted`인지 확인합니다.

## 러너를 받지 못한 실행의 자동 재실행

GitHub가 러너를 배정하지 못한 job은 단계를 하나도 실행하지 않고 취소됩니다([#610](https://github.com/minjunkim-labs/smallnext/issues/610)). annotation은 `The job was not acquired by Runner of type hosted even after multiple attempts`입니다.
`Re-run unacquired jobs`(`.github/workflows/rerun-unacquired.yml`)가 이 경우만 다시 실행합니다. 판정은 `scripts/rerun_unacquired.py`가 합니다.

- 대상은 같은 저장소 PR과 main push의 `Project checks`와 `CodeQL`입니다. 머지 큐(`merge_group`)는 대상이 아닙니다. 큐에서 빠진 PR은 재실행해도 큐로 돌아가지 않습니다.
- 성공·생략이 아닌 job이 모두 러너를 받지 못한 job이거나, 그 결과로 실패한 `Project checks`·`ci`일 때만 다시 실행합니다. 다른 실패나 취소가 하나라도 있거나 job 목록이 불완전하거나 API 오류가 나면 실행하지 않습니다.
- 10분 기다린 뒤 같은 attempt인지, head가 아직 열린 PR(또는 main)의 head인지 다시 확인합니다. 옛 head는 다시 실행하지 않습니다. 두 번째 확인 뒤에 새 push가 와도 다시 실행한 run은 돌고 있는 새 실행을 취소하지 않습니다(`cancel-in-progress`의 `github.run_attempt == 1`).
- `Project checks`는 집계가 부분 재실행을 거부하므로 전체를 다시 실행합니다. `CodeQL`은 실패한 분석만 다시 실행합니다. 수동 재실행을 포함해 6번째 attempt까지만 합니다.
- 판정과 이유는 그 실행의 Summary에 남습니다.

`GITHUB_TOKEN`으로 다시 실행한 run도 끝나면 `workflow_run` 이벤트를 냅니다. 다음 재시도와 `Trusted CI aggregation`이 이 이벤트로 시작합니다. GitHub 문서에는 이 동작이 명시돼 있지 않습니다. 2026-12-24에 공개 저장소의 실행 기록으로 확인했습니다([봇이 다시 실행한 run](https://github.com/laurentftech/ntfy-macos/actions/runs/51406319826), [그 완료로 시작한 run](https://github.com/laurentftech/ntfy-macos/actions/runs/51410953975)).

## 간헐 실패가 났을 때

결정 근거는 [#520](https://github.com/minjunkim-labs/smallnext/issues/520)입니다.

러너를 받지 못한 실패는 먼저 위의 자동 재실행이 처리합니다. 자동 재실행이 대기 중이거나 다시 실행한 run이 도는 동안에는 손으로 재실행하지 않습니다. 이 재실행은 아래 4번의 한 번 제한에 세지 않고 5번의 댓글도 남기지 않습니다. 6번째 attempt까지 러너를 받지 못하면 소유자에게 보고합니다. 머지 큐에서 러너를 받지 못해 빠지면 2번으로 다시 넣고, 이 재진입도 한 번 제한에 세지 않습니다.

1. PR의 `Project checks`가 간헐 실패하면 "Re-run all jobs"로 전체를 다시 돌립니다. 실패한 job만 다시 돌리지 않습니다. 집계는 이전 attempt 결과를 합치지 않으므로(위 집계 절의 부분 재실행 문장), 그렇게 돌린 attempt는 거절됩니다.
2. 머지 큐에서 간헐 실패로 빠지면 리뷰한 같은 head로 `python3 -I .baseline/baseline.py enqueue <PR> <SHA>`를 다시 실행합니다. head가 같으면 리뷰를 다시 받지 않습니다. 빠진 이유는 `merge-queue-dequeued` 댓글에서 봅니다.
3. 다음 두 경우만 간헐 실패로 봅니다. 실패한 테스트·단계가 열린 간헐 실패 버그 Issue에 해당하거나, 다운로드·러너 오류처럼 코드와 무관한 인프라 오류입니다. 그 밖의 실패는 진짜 실패로 보고 고칩니다.
4. 재실행과 재진입은 그 PR을 연 세션이 합니다. 사람이 연 PR은 소유자가 합니다. 같은 head에서 한 번까지만 합니다. 두 번째 실패는 진짜 실패로 다루고 소유자에게 보고합니다.
5. 재실행하거나 재진입할 때마다 해당 버그 Issue에 실행 링크를 한 줄 댓글로 남깁니다. 새 종류의 실패면 버그 Issue를 새로 엽니다.

## 도구와 공통 명령

API·Android는 Ubuntu 24.04, iOS는 [GitHub의 `xcode-27` 실행기](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md)를 사용합니다. iOS 실행기의 OS와 설치 도구 목록은 이 공식 문서를 따릅니다.
고정 기준은 `rust-toolchain.toml`과 `.ci/toolchains.json`입니다.
Xcode 버전·build, simulator SDK와 runtime을 확인합니다.
JDK는 patch와 build까지 확인합니다. Android compile SDK와 Build Tools도 명시적으로 설치합니다.
API와 로컬 개발 PostgreSQL은 같은 이미지 digest를 사용합니다.
버전 불일치는 앱·API 검사 전에 실패합니다.

| 검사 | 로컬과 CI의 공통 명령 |
| --- | --- |
| API·계약 | `make api-check api-spec-check` |
| PostgreSQL | `TEST_DATABASE_URL=... make api-test-db` |
| iOS | `make ios-check` |
| Android 빌드·lint·단위 테스트 | `make android-check` |
| Android 기기 테스트 | `make android-device-check` |
| API 이미지·템플릿 | `make api-image-build`, `make api-image-check` |

수동 `Project checks`에서 `use-cache=false`를 지정하면 모든 프로젝트를 캐시 복원 없이 검사합니다.
GitHub runner의 미리 설치한 SDK, OS 업데이트와 외부 패키지 저장소까지 고정한 환경은 아닙니다.
상세 설치와 남은 외부 의존성은 [개발 환경](DEVELOPMENT.md)을 따릅니다.

## 캐시 조건

| 대상 | 캐시 | 갱신 기준 |
| --- | --- | --- |
| Rust | Cargo 레지스트리·Git 의존성·Debug 컴파일 출력 | OS·CPU·Rust 도구 버전·Cargo 설정·잠금 파일 |
| Docker | BuildKit 레이어(의존성 빌드 레이어 중심) | OS·CPU·Dockerfile·Cargo.toml·잠금 파일·베이스 이미지 digest |
| iOS 패키지 | SwiftPM 소스 | OS·CPU·Xcode·SDK·Package.resolved |
| iOS 로직 패키지 | SmallnextCore의 SwiftPM 빌드 디렉터리 | OS·CPU·Xcode·SDK·패키지 manifest와 잠금 파일이 같으면 소스 변경 전 출력도 복원 |
| iOS 컴파일 | DerivedData의 Build·ModuleCache.noindex·SDKStatCaches.noindex·SDKExplicitPrecompiledModules | OS·CPU·Xcode·SDK·잠금 파일·프로젝트·빌드 스크립트·워크플로가 같으면 소스 변경 전 출력도 복원. Xcode가 변경 입력을 다시 빌드 |
| Android 빌드 | Gradle 의존성·작업 출력 | OS·CPU·Gradle Wrapper·빌드 설정·버전 목록; 작업 입력은 Gradle이 확인 |
| Android 기기 테스트 | Gradle 의존성·작업 출력(기기 테스트용 Unified Test Platform 의존성 포함) | Android 빌드 키에 `android-checks.yml`을 더한 값. 빌드 job과 키를 나눠야 기기 테스트용 의존성이 든 캐시가 저장된다 |

Android 기기 테스트 캐시 항목은 약 520MB이고, Android 캐시 항목이 키마다 둘이 됩니다.
iOS 컴파일 캐시 항목은 약 250MB입니다. 이 중 SDK 명시적 모듈이 약 98MB입니다.
저장소 캐시 합계가 10GB를 넘으면 GitHub가 오래 쓰지 않은 항목부터 삭제합니다.
캐시 명중 여부로 빌드나 테스트를 생략하지 않습니다.
Rust는 계속 `--locked`를 사용합니다.
iOS는 계속 커밋한 Package.resolved만 사용합니다.
Android CI의 단위 테스트와 connected 테스트는 결과 캐시와 up-to-date 생략을 사용하지 않습니다.
Gradle configuration cache는 이번 구성에 추가하지 않았습니다.

캐시에는 실제 사용자 DB, AVD 사용자 데이터, 서명 키, 운영 비밀정보와 테스트 결과를 넣지 않습니다.
Docker 캐시는 새 디렉터리에 내보낸 후 교체해 불필요한 과거 레이어가 누적되는 것을 줄입니다.
Dockerfile은 의존성을 별도 레이어에서 먼저 빌드합니다. Rust 소스가 바뀌면 앱 빌드 레이어만 다시 실행합니다.
이미지 캐시 키에는 소스 해시를 넣지 않습니다. 소스 변경마다 약 800MB 캐시가 새로 쌓여 저장소 캐시 한도 10GB를 넘기기 때문입니다.
main과 PR의 캐시 접근 범위는 GitHub 규칙을 따릅니다.
머지 큐에서는 iOS 검사가 돌지 않으므로 iOS 캐시를 복원하거나 저장하지 않습니다.
PR에서 만든 캐시는 main에서 바로 사용할 수 없으므로 main의 첫 실행도 준비 시간이 필요할 수 있습니다.

## 진단과 비교

iOS 검사는 먼저 `apps/ios/Packages/SmallnextCore`의 로직 테스트를 macOS에서 `swift test`로 실행합니다.
PR은 이어서 시뮬레이터 부팅 없이 `build-for-testing`만 수행합니다. 첫 부팅 부하(아래 측정)를 피하기 위해서입니다.
앱 호스트 테스트(번들 리소스·Info.plist·Supabase Auth·Keychain·Crashlytics)는 필요할 때만 시뮬레이터에서 실행합니다.

| 이벤트 | 시뮬레이터 테스트 |
| --- | --- |
| PR | 실행하지 않음 |
| 머지 큐(`merge_group`) | 실행하지 않음 |
| main push | 앱 껍데기 입력이 바뀐 경우만: `apps/ios`의 Sources·Tests·Config·scripts·Xcode 프로젝트·`project.yml`, `config/feature-flags.json`, `.ci/toolchains.json`, iOS 검사 스크립트·workflow. 판정할 수 없는 이력이면 실행 |
| 수동 실행 | 항상 실행 |
| 로컬 `make ios-check` | 항상 실행 |

`SmallnextCore` 패키지만 바뀐 main push는 시뮬레이터 테스트를 생략합니다. 서버 경로 계약을 포함한 패키지 로직은 `swift test`가 검사합니다.
앱 호스트 테스트는 번들 설정, 모의 전송을 주입한 Supabase Auth, 실제 simulator Keychain과 Crashlytics 초기화를 확인합니다.
실제 프로젝트·UID·토큰·DB 자격 증명을 CI에 넣지 않습니다. 패키지 로직 테스트를 앱 호스트 테스트에 추가하지 않습니다.
남는 위험: 앱 호스트 테스트는 패키지의 `FeatureFlags.isEnabled`를 호출하고, 호스트 앱 실행 중 `AppDatabase.openDefault()`와 `FeatureFlags` 조회가 실행됩니다.
패키지만 바뀐 main push에서는 이 경로의 실행 회귀가 다음 앱 껍데기 push나 수동 실행에서 드러납니다. 컴파일 회귀는 `build-for-testing`이 잡습니다.
판정 규칙은 `scripts/ci_scope.py`의 `needs_simulator`입니다.

시뮬레이터 테스트를 실행할 때는 부팅과 `build-for-testing`을 동시에 시작합니다.
빌드는 실행기 CPU의 generic simulator 대상으로 수행합니다.
Keychain 권한을 위해 simulator에만 ad-hoc 서명을 적용합니다. 개발자 계정·인증서·서명 private key는 사용하지 않습니다.
빌드와 부팅이 모두 성공한 뒤 같은 출력으로 `test-without-building`을 수행합니다.
빌드 실패와 부팅 실패는 모두 검사를 실패 처리합니다.
잠금 파일 검증을 유지하고 `-skipPackageUpdates`로 원격 패키지 갱신 조회를 생략합니다.
`-showBuildTimingSummary`와 각 단계의 초 단위 시간을 로그에 기록합니다.
테스트 결과와 시뮬레이터 사용자 데이터는 컴파일 캐시에 넣지 않습니다.

2026-10-15 조사에서 실행 `38565558831`의 iOS 단계는 418초였습니다.
테스트 99개의 실행은 약 3초였습니다. 컴파일 캐시 exact hit에도 빌드 준비와 시뮬레이터 대기가 남았습니다.
이 사례에서는 테스트 shard보다 부팅·빌드 중첩과 모듈 캐시 재사용을 먼저 적용합니다.
긴 UI 테스트가 추가되면 Apple의 `build-for-testing`·`test-without-building` 방식으로 빌드 출력 하나를 여러 테스트 실행기에 전달합니다.
shard를 추가하기 전에 artifact 전달 시간과 실행기 비용을 비교합니다.
참고: [Apple 명령행 테스트](https://developer.apple.com/library/archive/technotes/tn2339/_index.html), [빌드 시간 진단](https://developer.apple.com/documentation/xcode/improving-the-speed-of-incremental-builds).

2026-10-15에 같은 SHA와 같은 컴파일 캐시에서 부팅 위치만 바꿔 각 2회 측정했습니다.
시간은 iOS job 전체 시간입니다. 단계별 시간과 실행 링크는 이 문단을 추가한 PR에 기록했습니다.

| 부팅 위치 | job 시간(평균) | 관찰 |
| --- | --- | --- |
| 빌드와 동시에 시작(현재) | 444·614초(529초) | 평균이 가장 짧음 |
| 빌드 후 시작 | 746·571초(659초) | 부팅 완료 후 `test-without-building`의 첫 출력이 4–6분 지연 |
| 빌드 전 완료 대기 | 591·948초(770초) | 부팅 완료 후 `Resolve Package Graph` 출력이 2.5–5.5분 지연 |

같은 날 우선순위 변형도 2회 측정했습니다. 이 변형은 Makefile만 바꾼 다른 SHA에서 같은 컴파일 캐시를 사용했습니다.
빌드 중 시뮬레이터 프로세스를 background 우선순위로 낮추면 빌드는 65–79초에 끝났습니다.
그러나 `bootstatus`가 약 385초에 끝나 job 시간은 617·610초였습니다.

CPU 표본을 기록한 진단 실행 1회에서 실행기는 3 vCPU와 7GB 메모리를 보고했습니다. swap은 사용하지 않았습니다.
`bootstatus` 완료 후 약 5분 동안 시뮬레이터 시스템 프로세스가 CPU 상위를 차지했습니다.
부팅 부하가 낮은 실행에서는 패키지 해석이 12–30초였습니다. 빌드와 동시에 부팅한 실행에서는 104–237초였습니다.
부팅 위치를 바꾸면 같은 부하가 다음 xcodebuild로 옮겨갑니다. 현재 방식을 유지합니다.
부팅한 시뮬레이터 데이터 캐시는 시험하지 않았습니다.

각 실행의 Job summary에서 캐시 명중 여부를 확인합니다.
동일 커밋을 다시 실행해 캐시가 비어 있는 실행과 복원한 실행을 비교합니다.
비교 시 빌드 시간, 전체 실행 시간과 실제 테스트 개수를 함께 확인합니다.
캐시가 없으면 정상 빌드 경로를 수행합니다.

워크플로가 main에 등록된 후에는 수동 실행의 `use-cache`를 false로 설정할 수 있습니다.
이 경우 캐시 복원·저장을 끄고 Docker도 캐시 없이 빌드합니다.
빌드 캐시 키의 버전 접두어(`cargo-v1`, `xcode-v2` 등)는 저장 내용의 의미를 바꿀 때 올립니다.
캐시 경로 목록만 바꾸면 actions/cache가 기존 항목을 자동으로 재사용하지 않습니다.

Repository hygiene에서 actionlint 1.7.12와 ShellCheck로 워크플로를 검사합니다.
다운로드한 actionlint 파일은 고정 SHA-256으로 확인합니다.
인증 백업 암호화 테스트에 쓰는 age 1.2.1도 apt 대신 릴리스 파일을 받아 고정 SHA-256으로 확인합니다.
apt 저장소 응답이 멈추면 job 제한(5분)까지 기다려 머지 큐에서 빠진 적이 있어서(#450), 이 단계에는 3분 제한을 따로 둡니다.
GitHub Action도 전체 커밋 SHA에 고정했습니다.
PR의 이전 CI는 같은 PR의 새 커밋이 올라오면 취소합니다.
main push 실행은 후속 push로 취소하지 않습니다. 후속 문서 변경이 앞선 기능 검사를 가리지 않습니다.
PR은 같은 ref의 오래된 실행을 취소합니다. 머지 큐, main과 수동 실행은 실행 ID별 concurrency 그룹을 사용하고 취소하지 않습니다. 대기 중인 기능 검사도 후속 문서 push로 대체하지 않습니다.
실패한 iOS 보고서와 Android 빌드 보고서는 7일 동안 보관합니다. Android 기기 테스트가 실패하면 보고서, 에뮬레이터 로그, 부팅부터 모은 logcat을 30일 동안 보관합니다.

## 배포 자동화

현재 CI는 앱·API와 배포 템플릿을 검사합니다.
운영 배포와 스토어 업로드는 실행하지 않습니다.
미공개 API 컨테이너의 수동 artifact 생성은 [Draft CD](DRAFT_RELEASE.md)를 따릅니다.
API 배포를 켜기 전에 운영 도메인·VM·관리형 DB·비밀정보 제공 경로를 정합니다.
검사를 통과한 이미지의 digest를 고정하고, staging 검증과 이전 이미지 복구 절차를 준비합니다.
모바일 배포에는 정식 앱 식별자, 서명과 스토어 계정 설정이 필요합니다.
이 설정을 확정한 후 테스트 배포와 운영 배포 워크플로를 연결합니다.

## 공식 자료

- [GitHub 의존성 캐시](https://github.com/actions/cache)
- [Java Action의 Gradle 캐시](https://github.com/actions/setup-java)
- [Gradle 빌드 캐시](https://docs.gradle.org/9.8.0/userguide/build_cache.html)
- [Docker 로컬 캐시](https://docs.docker.com/build/cache/backends/local/)

## 공통 기준 복사본 검사

Repository hygiene는 먼저 `python3 -I .baseline/baseline.py check`(repo-baseline v2 관리 파일·`commands.json`·ops 프로필)와 `budget`을 실행한다. 그 뒤 `python3 scripts/check_repository.py`(파일·링크·action pin·피처 플래그·CodeQL action commit 일치·`docs/DESIGN.md`의 색·글꼴 크기·모서리·간격·모션 토큰과 두 앱 테마 값 일치, 아이콘 색 제외)와 전체 scripts 테스트를 실행한다. v1 해시 복사본 manifest(`.github/repo-baseline.json`)는 v2로 옮기며 지웠다. 자체 리뷰의 자료 선택과 사용자 요청 회고는 `docs/agents/review.md`를 따른다.
