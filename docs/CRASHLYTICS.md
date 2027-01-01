# Crashlytics

## 언제 보내나

두 앱의 규칙은 같습니다. 플래그는 `ios_crash_reporting`과 `android_crash_reporting`이고 기본값은 ON입니다.
이 플래그와 함께 핵심 흐름(`ios_core_flow`, `android_core_flow`)과 서버 AI(`user_server_ai`, `android_server_ai`)도 ON이고, Firebase 설정이 올바른 빌드에서만 동작합니다.
끄는 자리인 `AI와 내 정보`가 그 앱에만 있기 때문입니다. 그 밖에는 묻지 않고 Firebase도 시작하지 않습니다.

| 사용자의 선택 | 앱을 열 때 | 앱이 꺼지면 |
| --- | --- | --- |
| 아직 고르지 않음 | SDK를 시작하고 남은 기록이 있는지만 확인한다. 있으면 `오류 기록을 보낼까요?`를 묻는다 | 기록을 기기에만 둔다 |
| 보내기 | 남은 기록을 묻지 않고 보낸다 | 기록을 기기에 두고 다음에 열 때 보낸다 |
| 보내지 않기 | Firebase를 시작하지 않는다 | 기록하지 않는다. 고른 그 실행에서 꺼지면 기기에만 남고 보내지 않는다 |

- 앱이 꺼진 적이 없으면 묻지 않습니다. 필수가 아닌 동의를 미리 묻지 않기 위해서입니다.
- 고른 것은 `목표` 시트의 `AI와 내 정보`에서 바꿉니다. 켜도 그전에 남은 기록은 보내지 않고 지웁니다.
- SDK가 이미 보내기 시작한 기록은 끄더라도 취소하지 못합니다. 오프라인이면 나중에 연결됐을 때 전송될 수 있습니다.
- 사용자가 앱을 다시 열어야 기록이 도착합니다. 열자마자 꺼지는 문제는 물어볼 틈이 없어, 이미 `보내기`를 고른 기기에서만 올 수 있습니다.
- Android의 멈춤(ANR)은 SDK가 서버 설정을 한 번 받은 뒤부터 기록합니다. 처음 보내기 전의 멈춤은 남지 않습니다. iOS의 멈춤은 수집하지 않습니다.
- 선택은 iOS `UserDefaults`, Android는 백업에서 빠지는 동의 설정 파일의 `crash_report_consent`에 둡니다. 그래서 iOS는 백업을 새 기기에 복원하면 선택도 따라가고, Android는 새 기기에서 다시 고릅니다.

보내는 항목을 바꾸면 [처리방침](../infra/production/site/privacy/index.html)과 [화면 문구](DESIGN.md#문구)를 함께 고칩니다.

## 테스터에게 배포하기 전

사람이 확인합니다. 하나라도 빠지면 오류가 나도 알 수 없거나 읽을 수 없습니다.

1. 이 변경을 담은 처리방침을 먼저 공개합니다. 앱보다 늦으면 안내와 실제 전송이 어긋납니다.
2. 출시 빌드에 핵심 흐름과 서버 AI 플래그가 기본 ON인지 보고, Firebase 공개 설정 네 항목을 넣습니다. 하나라도 빠지면 수집이 조용히 꺼집니다. 합성 크래시는 Debug에서만 되므로 이 누락을 잡지 못합니다. iOS는 [`check_ios_release.py`](DEVELOPMENT.md#app-store에-올릴-빌드)로, Android는 [`check_android_release.py`](DEVELOPMENT.md#android-릴리스-aab)로 누락을 확인합니다. 출시 빌드의 `AI와 내 정보`에 `오류 기록 보내기 켜기`가 보이는지 확인합니다.
3. iOS는 `SMALLNEXT_UPLOAD_CRASHLYTICS_SYMBOLS=YES`로 Archive해 dSYM을 올립니다. Android는 그 빌드의 `mapping.txt`를 보관합니다([설정과 빌드](#설정과-빌드)).
4. Firebase 콘솔의 알림 설정에서 새 치명적 문제와 ANR의 이메일 알림을 켭니다. 기본값은 꺼짐입니다.
5. 두 플랫폼에서 아래 합성 크래시를 보내 콘솔 수신과 이메일을 확인합니다. Android 수신 확인은 [#362](https://github.com/minjunkim-labs/smallnext/issues/362)에 기록합니다.
6. App Store Connect의 앱 개인정보와 Play Console의 데이터 보안 양식에 크래시 기록 수집을 적습니다.

되돌리려면 두 플래그를 `false`로 바꾼 빌드를 다시 배포합니다. 이미 설치한 앱은 새 빌드를 받을 때까지 그대로이고, 사용자는 앱에서 바로 끌 수 있습니다.

## 개발 검증

iOS의 범위와 완료 조건은 [#80](https://github.com/minjunkim-labs/smallnext/issues/80)에서 관리합니다.
검사 결과와 남은 콘솔 확인도 해당 Issue에 기록합니다.
Android는 [Android](#android) 절을 따릅니다.

## 실행과 전송

`ios_crash_reporting`의 기본값은 [등록 파일](../config/feature-flags.json)에서 확인합니다.
현재 기본값은 ON입니다. Debug에서는 실행 인자로 끄거나 켤 수 있습니다.
Release에서는 실행 인자로 플래그를 바꾸거나 합성 크래시를 발생시킬 수 없습니다.

OFF에서는 기본 FirebaseApp을 초기화하지 않습니다.
ON에서는 서버 AI와 별도로 기본 FirebaseApp과 Crashlytics를 시작합니다.
서버 AI의 `SmallnextUserAI` 인증 인스턴스는 유지합니다.
Google Analytics와 breadcrumb 수집은 연결하지 않습니다.
목표, 답변, AI 원문, 토큰, UID를 custom log, custom key, user ID로 보내지 않습니다.
Crashlytics는 SDK의 기기·앱·스택 정보를 수집합니다.

Debug·Release의 `FirebaseCrashlyticsCollectionEnabled`와 `FirebaseDataCollectionDefaultEnabled`는 false입니다.
자동 수집은 켜지 않습니다. 사용자가 보내기로 고른 실행에서만 `sendUnsentReports()`로 저장된 보고서를 보냅니다.
`setCrashlyticsCollectionEnabled(true)`는 사용자가 끈 다음 실행에도 남으므로 사용하지 않습니다.

Firebase 공개 클라이언트 설정은 [SERVER_AI](SERVER_AI.md#ios-연결)와 같은 네 항목을 사용합니다.
API 서버 주소는 필요하지 않습니다. 핵심 흐름과 서버 AI 플래그는 켜야 합니다.
설정이 누락되거나 형식이 잘못되면 Firebase를 초기화하거나 보고서를 보내지 않습니다.
유효한 형식의 앱 ID·키가 실제 프로젝트와 일치하는지는 콘솔에서 확인합니다.

## 빌드와 심볼

저장소 루트에서 실행합니다. `config.xcconfig`에는 로컬 공개 클라이언트 설정을 넣습니다.
공개 설정을 포함한 파일도 Git에 추가하지 않습니다.
이 예시는 DerivedData 내부의 기본 SPM 캐시를 사용합니다.

```sh
xcodebuild -project apps/ios/Smallnext.xcodeproj -scheme Smallnext \
  -configuration Debug -destination 'platform=iOS Simulator,id=<UDID>' \
  -derivedDataPath /tmp/smallnext-crashlytics -xcconfig config.xcconfig \
  -onlyUsePackageVersionsFromResolvedFile CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY=- \
  SMALLNEXT_UPLOAD_CRASHLYTICS_SYMBOLS=YES build
```

Debug·Release 모두 dSYM을 생성합니다.
업로드 빌드 설정의 기본값은 NO입니다. 일반 빌드와 CI에서는 업로드하지 않습니다.
명시적인 YES 빌드만 SDK의 `upload-symbols -ai ... -p ios`를 동기 실행합니다.
업로드 실패는 빌드를 실패시킵니다. Firebase app ID는 빌드한 Info.plist에서 읽습니다.
업로드 성공은 콘솔의 크래시 수신이나 프레임 심볼화를 증명하지 않습니다.

시뮬레이터의 실제 SDK 검증은 로컬 서명을 사용합니다. Apple 유료 멤버십은 필요하지 않습니다.
시뮬레이터 전용 `application-identifier`는 앱의 bundle ID를 사용합니다.
이 설정은 실기기와 스토어 빌드에 적용하지 않습니다.
서명 없는 CI 테스트에서는 Firebase를 시작하지 않습니다.
서명 없는 앱은 Firebase Installations의 Keychain 접근에서 `-34018`로 실패할 수 있습니다.
오류 근거는 [Apple의 Keychain entitlement 설명](https://developer.apple.com/forums/thread/114456)입니다.

## 시뮬레이터 합성 크래시

SDK를 연결한 Debug 앱을 설치한 뒤 실행합니다.
기존 앱 데이터는 삭제하지 않습니다. Xcode 디버거를 연결하지 않습니다.

1. `xcrun simctl launch <UDID> dev.smallnext.app -ios_crash_reporting NO`로 OFF 실행을 확인합니다.
2. 아래 명령으로 ON 앱을 실행합니다. 앱은 3초 뒤 고정 메시지로 크래시를 발생시킵니다.
3. 합성 크래시 인자 없이 아래 재실행 명령을 실행합니다. `오류 기록을 보낼까요?`에서 `보내기`를 고릅니다. 이미 골랐다면 묻지 않고 바로 보냅니다.
4. Firebase 콘솔의 iOS 앱에서 테스트 크래시와 앱 프레임 심볼화를 확인합니다.
5. 앱을 종료한 뒤 OFF 명령으로 재실행합니다.

```sh
# 합성 크래시. 실제 목표나 답변은 사용하지 않습니다.
xcrun simctl launch --terminate-running-process <UDID> dev.smallnext.app \
  -ios_core_flow YES -user_server_ai YES -ios_crash_reporting YES -crashlytics_test_crash YES -FIRDebugEnabled
# 재실행하여 보내기를 고릅니다. 크래시 인자를 제거합니다.
xcrun simctl launch <UDID> dev.smallnext.app \
  -ios_core_flow YES -user_server_ai YES -ios_crash_reporting YES -FIRDebugEnabled
# OFF 복귀
xcrun simctl launch --terminate-running-process <UDID> dev.smallnext.app \
  -ios_crash_reporting NO
```

콘솔 수신에는 수 분이 걸릴 수 있습니다.
SDK 전송 로그, 심볼 업로드, 콘솔 수신, 앱 프레임 심볼화는 각각 확인합니다.
콘솔을 확인할 수 없으면 #80을 열린 상태로 유지합니다.

공식 근거: [시작과 테스트 크래시](https://firebase.google.com/docs/crashlytics/ios/get-started),
[자동 수집과 수동 전송](https://firebase.google.com/docs/crashlytics/ios/customize-crash-reports).

## Android

범위는 [#361](https://github.com/minjunkim-labs/smallnext/issues/361), 콘솔 수신 확인은 [#362](https://github.com/minjunkim-labs/smallnext/issues/362)에서 관리합니다.

### 실행과 전송

`android_crash_reporting`의 기본값은 ON입니다. Debug 빌드에서만 실행 인텐트 extra로 끄거나 켭니다.
Release는 extra를 열지 않으므로 플래그를 바꾸거나 합성 크래시를 발생시킬 수 없습니다.
진행 흐름(`android_core_flow`)과 서버 AI(`android_server_ai`)도 켜야 동작합니다.

매니페스트에서 `FirebaseInitProvider`를 제거합니다. 앱 시작 때 Firebase가 자동으로 초기화되지 않습니다.
`firebase_crashlytics_collection_enabled`와 `firebase_data_collection_default_enabled`는 false입니다.
OFF에서는 FirebaseApp을 초기화하지 않습니다.
ON이고 사용자가 끄지 않았으면 `MainActivity`가 시작될 때 수동 `FirebaseOptions`로 기본 FirebaseApp과 Crashlytics를 시작합니다.
그 전, 곧 `Application` 시작 중의 크래시는 기록되지 않습니다.
한 번 시작한 Crashlytics는 프로세스가 끝날 때까지 남습니다. 같은 프로세스에서 extra 없이 화면을 다시 열어도 크래시를 기록하므로, 검증은 `am start -S`로 프로세스를 새로 시작합니다.
iOS와 같이 `setCrashlyticsCollectionEnabled(false)`를 유지하고, 사용자가 보내기로 고른 실행에서만 `sendUnsentReports()`로 저장된 보고서를 보냅니다.
`true`는 사용자가 끈 다음 실행에도 남으므로 사용하지 않습니다.
Analytics와 Firebase Auth는 연결하지 않습니다. 목표, 답변, AI 원문, 토큰, UID를 custom log, custom key, user ID로 보내지 않습니다.

### 설정과 빌드

google-services 플러그인과 `google-services.json`은 사용하지 않습니다.
공개 클라이언트 설정 네 항목은 Git 밖의 Gradle 속성으로 넣습니다.
`~/.gradle/gradle.properties`나 명령의 `-P`를 사용합니다. 저장소의 `apps/android/gradle.properties`에는 넣지 않습니다.

| Gradle 속성 | 값 |
| --- | --- |
| `SMALLNEXT_FIREBASE_APP_ID` | Firebase 콘솔의 Android 앱(`dev.smallnext.app`) ID. `1:<번호>:android:<16진수>` |
| `SMALLNEXT_FIREBASE_SENDER_ID` | 앱 ID의 `<번호>`와 같은 프로젝트 번호 |
| `SMALLNEXT_FIREBASE_PROJECT_ID` | 소문자로 시작하는 프로젝트 ID |
| `SMALLNEXT_FIREBASE_API_KEY` | `AIza`로 시작하는 39자 공개 키 |

설정이 누락되거나 형식이 잘못되면 Firebase를 초기화하거나 보고서를 보내지 않습니다.
설정이 없어도 Debug·Release·CI 빌드는 성공합니다.
Crashlytics SDK는 build ID가 없으면 시작할 때 앱을 종료합니다. 에뮬레이터에서 확인했습니다.
그래서 build ID를 넣는 Crashlytics Gradle 플러그인을 적용합니다. 매핑 업로드는 google-services 설정이 필요해 끕니다.
Release는 R8로 난독화하므로 Crashlytics의 Release 스택은 난독화된 이름으로 보입니다. 읽으려면 그 빌드의 `apps/android/app/build/outputs/mapping/release/mapping.txt`를 보관했다가 `retrace`로 풉니다. 같은 매핑이 AAB에도 들어 있습니다.

### 에뮬레이터 합성 크래시

`apps/android`에서 실행합니다. 설정을 넣은 Debug 앱을 설치합니다. 기존 앱 데이터는 삭제하지 않습니다.

```sh
./gradlew installDebug   # ~/.gradle/gradle.properties의 SMALLNEXT_FIREBASE_* 사용
adb shell setprop log.tag.FirebaseCrashlytics DEBUG
# 1. OFF 확인. Firebase·Crashlytics 로그가 없어야 합니다.
adb shell am start -S -n dev.smallnext.app/.MainActivity --ez android_crash_reporting false
# 2. 합성 크래시. 3초 뒤 고정 메시지로 종료합니다.
adb shell am start -S -n dev.smallnext.app/.MainActivity \
  --ez android_core_flow true --ez android_server_ai true --ez android_crash_reporting true --ez crashlytics_test_crash true
# 3. 크래시 extra 없이 재실행해 「오류 기록을 보낼까요?」에서 「보내기」를 고릅니다.
adb shell am start -S -n dev.smallnext.app/.MainActivity \
  --ez android_core_flow true --ez android_server_ai true --ez android_crash_reporting true
# 4. OFF 실행
adb shell am start -S -n dev.smallnext.app/.MainActivity --ez android_crash_reporting false
adb logcat -s FirebaseCrashlytics AndroidRuntime
```

3단계 로그에는 `Sending cached crash reports...`가 보입니다.
콘솔의 Android 앱에서 `Smallnext Crashlytics synthetic validation` 크래시를 확인합니다. 수신에는 수 분이 걸릴 수 있습니다.
SDK 전송 로그와 콘솔 수신은 각각 확인합니다. 콘솔을 확인할 수 없으면 #362를 열린 상태로 유지합니다.

공식 근거: [시작과 테스트 크래시](https://firebase.google.com/docs/crashlytics/android/get-started),
[자동 수집과 수동 전송](https://firebase.google.com/docs/crashlytics/android/customize-crash-reports).
