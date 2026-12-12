# Android 기기 테스트 간헐 실패의 테스트별 횟수와 원인

2026-12-13, [Issue #514](https://github.com/minjunkim-labs/smallnext/issues/514).
기간은 2026-11-14~12-12이다. 대상은 workflow `Project checks`의 job `android / device-tests`(`connectedDebugAndroidTest`)다.
코드는 고치지 않았고 CI도 다시 돌리지 않았다.

## 결론

- 실패한 시도 63건 중 59건은 테스트가 돌다가 실패했고, 4건은 테스트 전에 Maven 429로 의존성을 못 받았다.
- 테스트 이름을 아는 시도는 19건뿐이다. 이름을 남기는 코드(#450)가 2026-11-29 12:10 UTC에 들어왔기 때문이다.
- 이름을 아는 19건은 모두 5개 클래스의 테스트 몇 개로 모인다. 반복되는 것은 세 가지다.
  - `CoreFlowActivityTest#debugLaunchExtra…`: 6건, Compose 테스트 기반의 타이밍·스레드 문제로 보인다.
  - `ProgressFlowTest#testQuestionAnswerIsSavedAsBlocker…`: 4건, 테스트가 일시 상태를 읽는 경쟁이다.
  - `ServerSuggestionFlowTest#testHTTPNewInformation…`: 4건, 테스트가 재시도를 두 번 부르는 경쟁이다.
- 이름을 모르는 40건은 원인을 알 수 없다. 보고서 artifact가 보존 기간이 지나 지워졌다.
- 앱 코드의 결함으로 확정한 실패는 없다. 개발 중인 브랜치의 새 테스트 실패 4건은 앱 결함인지 테스트 결함인지 가리지 못했다.

## 방법과 한계

- 사전 집계: 세션 작업 폴더의 `ci-stats/failed_attempts.json`(실패한 시도별 job 로그에서 뽑은 이름·분류)을 그대로 썼다. 다시 세지 않았다.
- 로그: 2026-11-29 12:10 이후 시도의 로그에는 `[device-tests] 실패 <클래스>#<메서드>`와 예외 첫 줄이 있다.
- artifact: `android-device-failure-reports`가 남은 시도는 5개 run(6개 artifact)이다. 모두 12-06 이후다. 이 중 5건(artifact가 있는 run마다 `gh run download`로 받음)의 `TEST-*.xml`에서 예외 전체를 읽었다. 같은 run의 둘째 artifact(48697338507 시도 2)는 로그의 예외 줄로 확인했다. 나머지 52개 run은 `gh api …/artifacts`가 빈 목록을 돌려준다.
- 소스: 실패한 테스트는 HEAD(`27955c8`)의 `apps/android/app/src/androidTest/`에서 읽었다. 실패 당시 커밋과 줄 번호가 다를 수 있다.
- 4건의 `…429`는 `Received status code 429`가 job 로그에 있고 `There were failing tests`는 없는 시도다(45523238919, 45999193236 시도 3, 46110548837, 46234402003).

## 63건의 분류

| 분류 | 시도 | 설명 |
| --- | --- | --- |
| 테스트가 돌고 실패, 이름 있음 | 19 | 아래 표 |
| 테스트가 돌고 실패, 이름 없음 | 40 | 2026-11-16~11-29 12:12. 로그에는 `There were failing tests`뿐이다 |
| 테스트 시작 전 Maven 429 | 4 | `unified-test-platform-gradle-work-action`의 의존성(`junit-platform-launcher` 등)을 못 받았다. 테스트와 무관하다. #437·#512 계열이다 |

## 테스트별 횟수와 원인(이름을 아는 19건)

시도 수는 한 시도에서 여러 테스트가 실패하면 각 테스트에 한 번씩 센다.

| 테스트 | 시도 | 위치 | 원인 분류 | 확신 |
| --- | ---: | --- | --- | --- |
| `CoreFlowActivityTest#debugLaunchExtraRunsCorePathWithDebugProviderAndSurvivesRecreation` | 6 | mq 2, pr 4 | 타이밍·Compose 테스트 기반 경쟁 | 중간 |
| `ProgressFlowTest#testQuestionAnswerIsSavedAsBlockerAndSentWithNextRequest` | 4 | mq 2, pr 2 | 테스트 결함(일시 상태 경쟁) | 높음 |
| `ServerSuggestionFlowTest#testHTTPNewInformationPreservesOriginalQuestionsBlockerAndProgressOnBothAdapters` | 4 | main 2, mq 1, pr 1 | 테스트 결함(재시도 경쟁) | 높음 |
| `CoreFlowScreenTest` 한 실행에서 네 개 동시: `corePath…`, `systemBack…`, `keyboardOnResultField…`, `smallerKeepsComplete…` | 2 | pr 1, mq 1 | 에뮬레이터·창 상태로 추정 | 낮음 |
| `CoreFlowScreenTest#goalViewEdit…`, `#goalViewStop…`(같은 시도) | 1 | pr | 개발 중 브랜치. 판단 불가 | 없음 |
| `CoreFlowScreenTest#goalQuestionAnswerIsSavedBeforeLeaving…` | 1 | pr | 5초 대기 초과. 판단 불가 | 없음 |
| `CoreFlowScreenTest#largestFontKeepsSmallerStatesInBody` | 1 | pr | Compose `SlotTable` 예외로 앱 프로세스 크래시. 판단 불가 | 없음 |
| `ProgressFlowTest#testStaleNoticeCannotRequestAnotherSelectedGoalsNewInformation` | 1 | pr | `GOAL_INPUT_NOT_ACTIVE`. 개발 중 브랜치. 판단 불가 | 없음 |

`CoreFlowScreenTest` 합계는 5개 시도에서 12개 테스트 실패다. 이슈 본문의 "9"와 다르다. 이 표는 `failed_attempts.json`의 `tests` 필드를 다시 세었다.

### 1. `CoreFlowActivityTest#debugLaunchExtra…`(6건)

실패 예외가 한 가지가 아니다.

| run | 예외 |
| --- | --- |
| 46256125499(mq) | `ComposeTimeoutException … after 10000 ms` |
| 47427411982(pr) | 같은 10초 초과 |
| 46598464397(pr) | `performMeasureAndLayout called during measure layout` |
| 47593209817(pr) | `Must run runDetachLifecycle() once after runAttachLifecycle()…` 뒤 `Process crashed`, 4개만 돌고 끝남 |
| 48443911740(pr) | `Detected multithreaded access to SnapshotStateObserver: previousThreadId=55, currentThread={id=2, name=main}` |
| 48744472667(mq) | 위와 같은 `SnapshotStateObserver` 예외(`previousThreadId=54`) |

근거:
- 앞의 네 예외는 스택에 `dev.smallnext` 프레임이 없다(artifact 3건의 XML에서 확인: 47593209817, 48443911740, 48744472667). 모두 `androidx.compose.*`와 `android.view.*` 프레임이다.
- 이 테스트는 `createEmptyComposeRule()`로 `MainActivity`를 띄우고 `scenario.recreate()`를 부른다(`CoreFlowActivityTest.kt`). 대기는 `waitFor`의 10초 `waitUntil`이다.
- CI 에뮬레이터는 `-gpu swiftshader_indirect`, 320x640dp다(`android-checks.yml`, 테스트 주석).
- 이 테스트는 통과할 때도 6.5초로 전체에서 가장 오래 걸린다(48010622153의 XML 기준). 10초 대기와의 여유가 작다.

판단: 앱 코드가 아니라 Compose UI 테스트 기반과 느린 소프트웨어 렌더링 에뮬레이터가 맞물린 경쟁이다. 레이아웃을 테스트 스레드와 메인 스레드가 동시에 건드리는 예외가 두 번, 활동 재생성 중 분리 순서 예외가 한 번, 10초 대기 초과가 두 번이다. 이것은 스택과 구성에서 추론한 것이다. 같은 버전의 알려진 Compose 결함인지는 확인하지 않았다.

### 2. `ProgressFlowTest#testQuestionAnswerIsSavedAsBlockerAndSentWithNextRequest`(4건)

예외는 네 번 모두 `expected:<Waiting> but was:<null>`이다(48010622153, 48697338507 시도 1은 XML로, 46274814502·47341229959는 로그로 확인).
소요는 0.0~0.1초다.

근거:
- 실패 줄은 `assertEquals(SmallerStatus.Waiting, reopened.smaller())`다. 바로 위에서 `reopened.answerQuestion(...)`이 요청을 만들고 제안 job을 `Dispatchers.Default` 범위로 시작한다.
- 이 테스트의 `ScriptedProvider`는 `gated = false`라 즉시 응답한다(`FakeProviders.kt`). job이 `assertEquals`보다 먼저 끝나면 화면은 이미 결과 화면이고 `smaller`는 `null`이다.
- 같은 파일의 다른 테스트는 일시 상태를 보려고 `gated = true`를 쓴다(`CoreFlowScreenTest.corePath…`).

판단: 앱은 맞게 동작하고, 테스트가 응답 전의 일시 상태를 우연히 읽는다. 스레드 스케줄에 따라 가끔 틀린다.

### 3. `ServerSuggestionFlowTest#testHTTPNewInformation…`(4건)

예외는 `<종류>/<모드> expected:<4> but was:<5>`다. 라벨은 `NEXT_ACTION/connection` 3회(48697338507 시도 2, 48744472667, 그리고 1건), `NEXT_ACTION/rejected` 1회, `REPLACEMENT/connection` 1회가 나왔다. 합이 5인 이유: 한 시도(46275120690)는 `rejected`이고, 3회·1회·1회는 아래 시도에서 나온다.

| 시도 | 라벨 |
| --- | --- |
| 46275120690(main) | `NEXT_ACTION/rejected` |
| 47334360152(main) | `REPLACEMENT/connection` |
| 48697338507 시도 2(pr) | `NEXT_ACTION/connection` |
| 48744472667(mq) | `NEXT_ACTION/connection` |

(라벨은 시도마다 하나라서 4건이다.)

근거:
- 실패 줄은 `reopened.retrySuggestion()`을 연달아 두 번 부른 뒤 `assertEquals(label, before + 1, requests.size)`다.
- `retrySuggestion`은 첫 호출에서 요청을 하나 보낸다(`ProgressFlow.retrySuggestion`). 기다리는 중이면 둘째 호출은 무시된다는 가정이다.
- `connection`(소켓 예외)과 `rejected`는 응답이 즉시 실패로 끝난다. 둘째 호출이 오기 전에 첫 요청이 실패로 끝나면 화면은 실패 화면이 되고, `retrySuggestion`의 둘째 가지(`screen.problem != null`)가 요청을 하나 더 보낸다. 그래서 `requests.size`가 5가 된다.
- 실패한 라벨이 모두 즉시 실패하는 모드(`connection`, `rejected`)다. 즉시 성공하는 `action`·`need_info`·`insufficient_info`에서는 한 번도 나오지 않았다.

판단: 앱의 수동 재시도는 실패 화면에서 정상 동작이다. 테스트가 "두 번째는 기다리는 중이라 무시된다"는 가정에 기대는 경쟁이다.

### 4. `CoreFlowScreenTest` 네 개 동시 실패(2시도)

46258857785(시도 4, pr, 2026-11-29 12:13)와 47452281074(mq, 12-05 00:09)에서 같은 네 테스트가 함께 실패했다.
둘 다 `ComposeTimeoutException`(5초 또는 10초)이고 소요는 33~44초다. 정상 실행에서는 같은 테스트가 1.4~2.4초다(48010622153의 XML).
이 네 테스트 외 `CoreFlowScreenTest` 다른 테스트는 두 시도 모두 오래 걸린 테스트 목록에 없다.

관찰:
- 네 테스트는 모두 시스템 뒤로 가기 키, 시트·대화상자 창, 소프트 키보드(IME) 중 하나 이상에 기댄다. 창 초점이나 입력 상태가 필요하다.
- 다른 테스트가 같이 느려지지 않았으므로 에뮬레이터 전체가 멈춘 것은 아니다.

판단: 에뮬레이터 창·입력 상태가 이상했을 가능성이 있다. 그러나 두 실행의 logcat은 이미 지워져 확인하지 못했다. 같은 네 개가 두 번 같이 실패했다는 사실만 확실하다.

### 5. 판단 불가 4건

- 46261978305, 46262439417, 46264887941, 46240447606은 모두 `claude/project-thread-*` 브랜치다. 그 브랜치에서 새로 쓰는 테스트였다.
- `goalViewEditNeverWritesToAnotherGoal…`·`goalViewStopNeverStopsAnotherGoal…`는 HEAD에 없다. 병합되지 않은 브랜치의 테스트다. 이 둘은 예외가 `IllegalStateException: Cannot read CompositionLocal…`, `expected:<0> but was:<1>`이다.
- `largestFontKeepsSmallerStatesInBody`는 `ArrayIndexOutOfBoundsException … SlotTable.kt`로 앱 프로세스가 죽었다(`am_crash`).
- `testStaleNotice…`는 `ProgressFlowException: GOAL_INPUT_NOT_ACTIVE`다.
- 이 브랜치들은 이후 통과했다(`branch-later-pass`). 코드를 고쳐서인지 우연인지는 알 수 없다.

## 이름을 모르는 40건

- 2026-11-16~11-29 12:12의 실패다. 이 시기의 job 로그에는 실패한 테스트 이름이 없다.
- 보고서 artifact는 12-06 이전 run에서 모두 목록에서 사라졌다. 보존 기간이 지난 것으로 보인다(보존 설정은 확인하지 않았다).
- 테스트가 시작해 실패한 시간(로그의 `Running tests on devices`~`connectedDebugAndroidTest FAILED`)으로만 비교하면, 8~57초에 끝난 시도가 12건 있다(43814738197, 43866762485, 46030202881, 46115962984, 46116924410, 46119344194, 46120604814, 46121532085, 46122048864, 46122560226, 46241688477, 그리고 47593209817은 이름을 아는 시도다). 이름을 아는 시도 중 이렇게 짧은 것은 `Process crashed`로 끝난 47593209817(46초) 하나다. 그래서 짧은 시도는 프로세스가 일찍 죽었을 가능성이 있다고 가정할 수 있다. 확인한 것은 아니다.
- 11-28 04:48~11-29 11:42에 `claude/*` 브랜치와 병합 큐에서 실패가 몰려 있다(약 30건). 같은 시기에 `androidTest`를 바꾸는 PR이 많이 병합됐다(`git log` 기준 #423~#459). 어느 실패가 새 테스트의 결함이었는지는 알 수 없다.

## 알 수 없는 것

- 이름 없는 40건의 테스트와 원인.
- 개발 중 브랜치의 새 테스트 실패 4건이 앱 결함인지 테스트 결함인지.
- `CoreFlowScreenTest` 네 개 동시 실패의 에뮬레이터 쪽 원인(logcat 없음).
- `CoreFlowActivityTest`의 Compose 예외가 사용 중인 Compose BOM(2026.12.00)의 알려진 결함인지.
- 분모: 같은 기간 `android / device-tests`를 시작한 전체 시도 수는 이 노트에서 다시 세지 않았다. 테스트별 실패율은 낼 수 없다.

## 출처

- 실패 시도 목록·분류: 세션 작업 폴더 `ci-stats/failed_attempts.json`, `ci-stats/logs/<run>-<attempt>.log`(`gh run view --log` 결과).
- artifact: `android-device-failure-reports`(run 47593209817, 48010622153, 48443911740, 48697338507, 48744472667)의 `TEST-SmallnextCI(AVD) - 15.xml`.
- 소스: `apps/android/app/src/androidTest/java/dev/smallnext/app/{CoreFlowActivityTest.kt, progress/ProgressFlowTest.kt, progress/ServerSuggestionFlowTest.kt, progress/CoreFlowScreenTest.kt, progress/FakeProviders.kt}`, `apps/android/app/src/main/java/dev/smallnext/app/progress/ProgressFlow.kt`.
- workflow: `.github/workflows/android-checks.yml`, `scripts/gradle_retry.sh`.
