# 개발 환경과 실행

환경 재현성 기준: 2026-10-23 KST.

## 구성

| 대상 | 구성 |
| --- | --- |
| iOS | SwiftUI, GRDB 7.11.1, URLSession |
| Android | Compose, Room 2.8.5, Retrofit 3.0.0, OkHttp 5.5.1, supabase-kt Auth 3.9.0, Ktor OkHttp 엔진 3.6.0 |
| API | Rust 1.100.1, Axum, Tokio, Serde, SQLx, utoipa, tracing |
| 개발 DB | PostgreSQL 18, Docker Compose |
| 운영 템플릿 | Caddy, API 컨테이너, 외부 관리형 PostgreSQL |

첫 기능 검증 플랫폼은 iOS입니다.
Android는 기본 실행과 저장 검증을 함께 수행합니다.
두 앱에 같은 핵심 흐름이 있습니다. 기본값은 iOS가 ON, Android가 OFF입니다. 개발 AI 연결은 기본 OFF입니다.
사용자용 서버 AI와 Supabase 익명 인증의 설정·검증은 [SERVER_AI](SERVER_AI.md)를 따릅니다.
iOS·Android Crashlytics의 로컬 실행과 iOS 심볼 업로드는 [CRASHLYTICS](CRASHLYTICS.md)를 따릅니다.
Supabase DB·인증의 로컬 연결은 확인했습니다. 실제 앱·서버 전체 경로·API 평가·동기화·배포는 별도 작업입니다.

## 필요한 도구

- iOS: Xcode 27.1 (27A9275), simulator SDK 27.1, iOS runtime 27.2.
- Android: Temurin JDK (설치 선택값 17.0.20+101, 실제 runtime 17.0.20.1+1), Android SDK 37, Build Tools 36.0.0, 에뮬레이터.
- API: rustup, Rust 1.100.1, Docker Compose v2, Python 3, make.

Rust 기준은 `rust-toolchain.toml`입니다. 다른 도구의 기준은 `.ci/toolchains.json`입니다.
`make api-setup`은 고정 Rust와 rustfmt·clippy를 설치합니다.
검사 명령은 다른 Rust·JDK·Xcode 버전을 차단합니다.
개발 PC와 CI는 같은 Make 명령을 사용합니다.
개인 PC의 기존 DB, 캐시와 환경 파일은 CI에 전달하지 않습니다.

iOS 지원 하한은 우선 17.0, Android 지원 하한은 API 26입니다.
이 값은 초기 빌드 기준입니다. 출시 지원 범위는 별도로 확인합니다.
기본 앱 식별자는 `dev.smallnext.app`입니다.
서명 팀, 스토어 등록, 실제 기기 설치는 설정하지 않았습니다.

## 개발 DB와 API

저장소 루트에서 실행합니다.

```sh
cp .env.example .env
make dev-db
make api
```

DB는 `127.0.0.1:55432`, API는 `127.0.0.1:8080`을 사용합니다.
예제 비밀번호는 로컬 개발 전용입니다.
이미 같은 포트를 사용하면 `.env`에서 포트와 URL을 함께 변경합니다.

| 경로 | 의미 |
| --- | --- |
| `GET /health` | API 프로세스 응답 확인 |
| `GET /ready` | PostgreSQL 연결 확인; 실패하면 503 |
| `GET /openapi.json` | 실행 중인 API의 명세 |

서버를 시작할 때 PostgreSQL 마이그레이션을 적용합니다.
공유 환경에서는 배포 전 마이그레이션 절차를 별도로 검토합니다.
개발 DB를 멈출 때는 `make dev-db-stop`을 사용합니다.
이 명령은 저장 볼륨을 삭제하지 않습니다.

## 개발 전용 AI

[개발 모델 결정](https://github.com/minjunkim-labs/smallnext/issues/17#issuecomment-5993865166)과
[개발 중 구독 연결 결정](https://github.com/minjunkim-labs/smallnext/issues/17#issuecomment-5994138248)을 따릅니다.
공식 Codex CLI가 기존 ChatGPT OAuth 로그인을 사용합니다. 새 API 키를 만들지 않습니다.
인증정보는 Codex가 관리합니다. 실행기는 토큰을 읽거나 추출하지 않습니다.
Codex CLI 0.160.0과 Python 3로 검증합니다. Python 3는 모의 CLI 회귀 테스트에만 사용합니다.
개발 연결은 skill 목록의 문맥 한도를 1토큰으로 제한합니다.
CLI가 모든 skill 설명을 제거했다는 정확한 안내만 허용합니다. 다른 오류 항목은 답을 차단합니다.
CLI 변경 후에는 연결과 도구 차단을 다시 확인합니다.
CLI의 개발용 provider 설정도 HTTP·스트림 재시도를 0회로 지정합니다.
이 설정은 공식 CLI의 ChatGPT 인증을 사용합니다. 제공사 주소와 인증 토큰을 별도로 지정하지 않습니다.
설정 근거는 [Codex 구성 참조](https://developers.openai.com/ja-JP/docs/config-file/config-reference)와 [공식 provider 구현](https://github.com/openai/codex/blob/main/codex-rs/model-provider-info/src/lib.rs)입니다.

저장소 루트에서 실행합니다.

```sh
codex login status
# 기본 OFF: 모델을 호출하지 않습니다.
cargo run --locked --manifest-path services/api/Cargo.toml --bin development-ai \
  < services/api/examples/development-ai-input.json
# 이 실행만 ON: 생성 1회와 별도 의미 검사 1회를 수행합니다.
cargo run --locked --manifest-path services/api/Cargo.toml --bin development-ai -- \
  --enable-local-ai < services/api/examples/development-ai-input.json
```

로그인이 없으면 `codex login`에서 ChatGPT 로그인을 선택합니다.
키와 목표 자료를 채팅, PR, 운영 로그에 붙여 넣지 않습니다.
예제 입력은 합성한 책상 정리 목표입니다. 특정 목표 분야로 기능을 제한하지 않습니다.

`disposition: accepted`와 `applied: true`인 답만 현재 행동으로 적용합니다.
거부, 불확실, 오류, 시간 초과에서는 기존 행동을 유지합니다. 자동 재생성은 없습니다.
결과 JSON은 개발 검토 자료입니다. 실행기의 종료 코드만으로 수용 여부를 판단하지 않습니다.
요청 모델은 결과에 표시합니다. CLI가 실제 모델 ID를 반환하지 않으므로 실제 모델 확인을 주장하지 않습니다.

입력 구조는 예제와 Rust의 `AiInput`이 기준입니다.
`previous_proposals`는 실행하지 않은 제안 이력입니다. 마지막 제안을 기존 행동으로 사용합니다.
완료한 행동의 ID와 남은 작업은 코드가 원본과 비교합니다. 모델은 완료 상태를 변경할 수 없습니다.
의미 검사기는 원본 입력과 후보를 새 호출에서 함께 검사합니다.
다섯 기준을 모두 수용한 답만 적용합니다. 이 판정도 출시 품질의 증거는 아닙니다.
개발 프롬프트와 입력 구조는 이전 수동 비교 자료와 다릅니다. 출시 전에 별도로 검증합니다.

`ActionState`는 실행 중 중복 요청을 막습니다. 입력 변경·사용자 취소 시 `cancel()`을 호출합니다.
취소 후 도착한 답과 다른 상태의 답은 적용하지 않습니다.
취소·시간 초과는 로컬 CLI 프로세스를 종료합니다. 원격 처리와 구독 사용량의 취소는 보장하지 않습니다.
개발 한도는 원본·생성 입력 32 KiB, 검사 입력 192 KiB, CLI 출력 128 KiB, 두 단계 합계 120초입니다.
검사 입력 한도는 원본과 생성 결과를 함께 전달할 공간을 포함합니다.
이는 임시 보호 한도입니다. 출시 비용·지연·출력 토큰 한도가 아닙니다.
임시 폴더에는 고정 프롬프트와 스키마만 기록합니다. 완료·실패 시 폴더를 제거합니다.

기본 실행은 모델을 호출하지 않습니다.
ON은 `--enable-local-ai` 또는 아래 Mac 개발 서버의 `DEVELOPMENT_SUBSCRIPTION_AI=1`로만 허용합니다.
운영 AI와 실기기 검증은 [#47](https://github.com/minjunkim-labs/smallnext/issues/47)과 [#61](https://github.com/minjunkim-labs/smallnext/issues/61)에서 관리합니다.
운영 API 연결과 자격증명은 개발 완료 후 별도로 준비합니다.

### Mac 개발 서버와 iOS HTTP 공급자

[#50의 확정 경로](https://github.com/minjunkim-labs/smallnext/issues/50#issuecomment-6006788499)를 사용합니다.
서버는 Mac에서 직접 실행합니다. Postgres만 Docker에서 실행합니다.
Codex 로그인 파일을 복사하지 않습니다. 개발자 본인만 이 경로를 사용합니다.

1. `.env.example`을 로컬 `.env`로 복사합니다. 기존 `.env`가 있으면 필요한 항목만 추가합니다.
2. `.env`에서 `DEVELOPMENT_SUBSCRIPTION_AI=1`로 설정합니다. 기본값은 OFF입니다.
3. `codex login status`로 기존 ChatGPT 로그인을 확인합니다.
4. `make dev-db`와 `make api`를 실행합니다. 기본 바인딩은 `127.0.0.1:8080`입니다.
5. Debug 앱을 아래 실행 인자로 실행합니다.

```sh
xcrun simctl launch booted dev.smallnext.app \
  -user_server_ai NO -development_ai_url http://127.0.0.1:8080
```

`POST /development/suggestions`는 ON일 때만 등록됩니다. OFF면 404입니다.
요청은 `{"state_key":"목표ID:리비전","input":AiInput}`입니다. 요청 본문 전체가 32 KiB 이하이어야 합니다.
`state_key`가 같은 활성 요청은 409로 거부합니다. 입력이 다른 목표도 같은 키를 쓰면 동시에 실행하지 않습니다.
수용 응답은 `{"disposition":"accepted","proposal":Proposal}`입니다.
다른 판정의 `proposal`은 null입니다. 자동 재시도와 자동 재생성은 없습니다.
브라우저 Origin 요청과 JSON이 아닌 요청을 거부합니다. HTTP 리다이렉트를 따라가지 않습니다.
앱 취소 또는 연결 종료는 응답 작업과 로컬 CLI를 종료합니다.
두 CLI 호출의 합계 시간 제한은 120초입니다. 앱 HTTP 제한은 130초입니다.
서버 로그에는 요청·응답 본문을 기록하지 않습니다.

실기기는 `.env`의 `API_BIND_ADDRESS`를 명시적 LAN 주소로 바꿉니다.
`DEVELOPMENT_AI_TOKEN`이 없으면 LAN 개발 서버 시작을 거부합니다.
로컬 토큰은 `openssl rand -hex 32`로 생성합니다. `.env`와 로컬 Xcode scheme의 실행 인자에만 보관합니다.
Debug 앱의 Arguments에 `-user_server_ai NO`, `-development_ai_url http://Mac의LAN주소:8080`과 `-development_ai_token 로컬토큰`을 넣습니다.
앱은 `Authorization: Bearer`로 토큰을 전달합니다. localhost에도 토큰을 설정하면 인증을 요구합니다.
LAN 평문 HTTP는 신뢰하는 개발 네트워크에서 본인 검증에만 사용합니다.
Release는 HTTP 공급자와 설정 코드를 제외합니다. 평문 HTTP 허용 설정도 Debug에만 넣습니다.

공급자는 목표·확정 완료 조건·선택 발췌·링크 식별자·알려진 막힘·완료 행동·보류 행동을 전송합니다.
링크 본문은 읽지 않습니다. 막힘 원인은 모든 요청에 필요한 맥락으로 전달합니다.
막힘 원인이 2 KiB를 넘으면 전송하지 않고 거부 사유를 표시합니다. 본문 전체에도 32 KiB 한도를 적용합니다.
목표 입력에서 막힘 원인을 작성합니다. 확인 질문의 새 답으로 막힘 원인을 교체합니다. 목표 삭제로 앱 내 막힘 원인을 제거합니다.
미완료 분할 원본은 이후 다음 행동 요청과 재실행 뒤에도 `remaining_work`에 유지합니다.
더 작게 요청은 분할 원본과 현재 행동을 `previous_proposals`로 전달합니다.
`need_info`는 확인 질문으로, `minimum`은 최소 행동으로 매핑합니다. 이미 답한 질문은 진행 흐름에서 거부합니다.
`insufficient_info`는 첫·축소·다음·대체 행동에서 정상 안내로 표시하고 목표별 metadata에 마지막 요청 기준과 함께 보존합니다. 재실행·목표 재선택·돌아가기는 AI를 호출하지 않습니다. 축소 안내의 돌아가기는 기존 현재 행동을, 나머지는 `목표` 시트를 엽니다. 실제 `need_info`의 답은 원래 요청과 연결해 저장하고 같은 종류로 한 번 요청하며, 이미 답한 질문·답은 이후 행동 요청의 맥락으로 보냅니다. 목표 준비 답과 구분하며 축소 질문의 답만 기존처럼 막힘 원인으로 확정합니다. 보충 입력의 작성·확인 저장은 [#275](https://github.com/minjunkim-labs/smallnext/issues/275), 저장한 새 내용의 첫 행동 재요청은 [#276](https://github.com/minjunkim-labs/smallnext/issues/276)에서 연결했습니다. 현재 행동이 없는 확정 목표에서 입력이 마지막 정상 안내와 다를 때만 ‘이 정보로 다시 제안’을 제공하며, 기존 available에 확인 저장값만 사용자 제공·외부 검증 미확인으로 전송합니다. 초안·동일 입력·공백·저장/복구는 호출하지 않습니다. 전체 입력/본문 32KiB와 막힘 2,048바이트를 넘으면 호출하지 않고 입력을 보존합니다. 확인값은 이 재제안, 확인 질문(`need_info`)에 답하는 요청, 그 수동 재시도(통신 실패 뒤 다시 시도)에만 담고 완료·더 작게·바꾸기 같은 일반 요청에는 담지 않습니다. 안내에는 담아 보낸 정규화 확인값을 저장해 ‘새 정보’ 여부를 그 값과 지금 확인값의 같음으로 정하므로, 값을 바꿨다 되돌리거나 목표 문구만 고치면 다시 제안하지 않습니다. 수동 재시도에서 확인값이 커져 본문 상한을 넘으면 그 재제안 요청을 거두고 안내로 돌아가 입력란에서 줄이게 합니다. 질문의 답처럼 돌아갈 안내가 없는 요청은 확인값이 상한을 넘으면 확인값 없이 보냅니다. 더 작게·다음·대체의 보충 재요청도 [#277](https://github.com/minjunkim-labs/smallnext/issues/277)에서 연결했습니다. 네 요청 종류의 공유 합성·저장/전송·화면/접근성 검증 근거와 재사용 범위는 [#278 검증 기록](research/insufficient-info-validation.md)에 있습니다.
`goal_summary`는 사용자 확인 전 완료 조건 초안입니다. `no_action`은 대체 요청에만 허용합니다.
선택한 가용 시간이 없으면 개발 요청의 임시 한도로 15분을 사용합니다. 사용자 가용 시간을 확인한 값은 아닙니다.
연결 끊김·시간 초과·거절·판정 불가·예산 한도는 공급자 오류로 매핑합니다.

개발 엔드포인트는 `contracts/openapi.json`에 추가하지 않습니다.
이 계약은 제품 API의 공개 계약입니다. 로컬 CLI 경로는 운영·Release에 제공하지 않으므로 Rust `AiInput`·`Proposal`과 공급자 테스트를 개발 계약의 기준으로 사용합니다.

## iOS

개발용 요청·화면 시간의 모의 검증은 [계측 절차](SUGGESTION_TIMING.md)를 따른다.

`apps/ios/Smallnext.xcodeproj`를 Xcode에서 엽니다.
`Smallnext` scheme과 iPhone 시뮬레이터를 선택한 뒤 실행합니다.
Debug는 `Config/Local.Debug.xcconfig`만 읽습니다. Release는 `Config/Local.Release.xcconfig`만 읽습니다.
`Config/Local.xcconfig.example`을 필요한 환경의 파일로 복사합니다. 실제 파일은 Git에서 제외합니다.
운영 Supabase 설정은 Release에만 둡니다. 개발·CI는 로컬 PostgreSQL과 모의 인증을 사용합니다.
공통 `Local.xcconfig`는 더 이상 읽지 않습니다.
서명 팀 없이 시뮬레이터에서 실행할 수 있습니다.
GRDB 버전과 Git 커밋은 `Package.resolved`에 고정했습니다.

시뮬레이터와 인증 SDK가 필요 없는 로직은 로컬 패키지 `apps/ios/Packages/SmallnextCore`에 있습니다.
앱 target은 화면, Supabase Auth·Crashlytics 연동, 앱 시작 코드만 가집니다. 로직 테스트는 시뮬레이터 없이 실행합니다.

```sh
swift test --package-path apps/ios/Packages/SmallnextCore
```

패키지의 `Package.resolved`와 Xcode 프로젝트의 `Package.resolved`는 같은 GRDB 커밋을 고정합니다. GRDB를 올릴 때 둘을 함께 갱신합니다.
번들 리소스, Info.plist, Supabase Auth·Keychain·Crashlytics를 쓰는 테스트는 `apps/ios/Tests`의 앱 호스트 테스트에 둡니다.

사용자 iPhone에서 핵심 흐름을 확인할 때는 [실기기 검증 절차](IOS_DEVICE_VALIDATION.md)를 따릅니다.
설치, 저장 복구, 접근성과 모션 값의 결과는 [#61](https://github.com/minjunkim-labs/smallnext/issues/61)에 기록합니다.

CLI 검사에서는 설치한 시뮬레이터 이름을 지정합니다.

```sh
make ios-check IOS_SIMULATOR='iPhone 18 Pro'
node --test apps/ios/scripts/test-turnstile-page.cjs
```

커밋한 Xcode 프로젝트를 바로 사용할 수 있습니다.
검사는 `.ci/toolchains.json`의 `ios_runtime`(현재 27.2) runtime에 있는 iPhone만 선택합니다.
`IOS_SIMULATOR`를 생략하면 해당 runtime의 기기를 자동 선택합니다.
다른 runtime의 부팅한 기기는 대신 사용하지 않습니다.
시뮬레이터 빌드는 Keychain 권한을 적용하기 위해 ad-hoc 서명을 사용합니다. 개발자 계정과 서명 private key는 사용하지 않습니다.
고정 Xcode가 `/Applications/Xcode_27.1.app`에 있으면 검사에서 자동 선택합니다.
다른 경로이면 `DEVELOPER_DIR`을 해당 Xcode의 `Contents/Developer` 경로로 지정합니다.
전역 `xcode-select` 설정은 변경하지 않습니다.
CI는 [GitHub의 `xcode-27` 실행 환경](https://github.blog/changelog/2026-07-16-xcode-27-runner-image-now-in-public-preview/)을 사용합니다. 이 실행 환경은 현재 public preview입니다.
구조를 다시 생성할 때만 XcodeGen 2.46.0을 사용합니다.

```sh
xcodegen generate --spec apps/ios/project.yml
```

`project.yml`의 구조를 변경하면 생성한 프로젝트도 함께 갱신합니다.
앱 화면은 사용자 안내만 표시합니다.
DB는 Application Support에 저장하며 시작 시 마이그레이션을 적용합니다.

핵심 흐름(`ios_core_flow`)과 서버 AI(`user_server_ai`)는 기본 ON입니다. 앱은 번들에 넣은 [등록 파일](../config/feature-flags.json)을 읽습니다.
Debug 빌드에서만 실행 인자로 플래그를 바꿀 수 있습니다. Release 빌드는 실행 인자를 읽지 않습니다.
인자 없이 실행한 Debug 앱은 서버 설정이 없으면 제안이 `사용 불가`입니다. 서버 없이 화면을 볼 때는 서버 AI를 끕니다.

```sh
xcrun simctl launch booted dev.smallnext.app -user_server_ai NO
```

서버 AI를 끈 Debug 빌드는 개발 서버 주소가 없으면 고정 제안 공급자를 사용합니다. 주소가 있으면 위 HTTP 공급자를 사용합니다.
운영 설정이 빠졌거나 서버 AI가 OFF인 Release 빌드는 `사용 불가`를 반환합니다.
사용자용 서버 AI의 별도 플래그와 HTTPS·Supabase 설정은 [SERVER_AI](SERVER_AI.md)를 따릅니다.

실행 화면에서 `설명·메모`를 누르거나 하단 막대 위 손잡이를 끌어올리면 시트가 열립니다.
시트에서 대상 설명과 자료, 앞선 결과를 보고 행동 결과를 남깁니다. 입력한 초안은 자동으로 저장됩니다.
버튼 위치와 동작은 [기능 지도의 화면과 결과](feature-map.md#화면과-결과)를 참고하세요.

### App Store에 올릴 빌드

Apple Developer Program에 가입한 팀과 App Store Connect의 앱이 있어야 합니다. 팀에 등록한 기기가 없으면 자동 서명이 막힐 수 있으므로 iPhone을 먼저 등록합니다. Archive와 업로드는 사람이 합니다.
`Config/Local.Release.xcconfig`에 [운영 설정](SERVER_AI.md#ios-연결)을 넣고, [테스터에게 배포하기 전](CRASHLYTICS.md#테스터에게-배포하기-전)의 순서를 먼저 봅니다.
`<팀 ID>`는 Apple Developer의 Membership에 있습니다. `<빌드 번호>`는 같은 버전으로 전에 올린 번호보다 커야 합니다.
이 명령은 팀에 App ID와 인증서를 만들고 dSYM을 Firebase에 올립니다. 팀 ID와 Firebase 앱 ID를 먼저 확인합니다. 무료 개인 팀의 ID를 넣으면 `dev.smallnext.app`이 그 팀에 등록돼 유료 팀에서 쓰지 못할 수 있습니다.

```sh
ARCHIVE="$HOME/Library/Developer/Xcode/Archives/Smallnext-<빌드 번호>.xcarchive"
xcodebuild -project apps/ios/Smallnext.xcodeproj -scheme Smallnext \
  -configuration Release -destination 'generic/platform=iOS' -archivePath "$ARCHIVE" \
  -onlyUsePackageVersionsFromResolvedFile -allowProvisioningUpdates \
  DEVELOPMENT_TEAM=<팀 ID> CURRENT_PROJECT_VERSION=<빌드 번호> \
  SMALLNEXT_UPLOAD_CRASHLYTICS_SYMBOLS=YES archive &&
python3 scripts/check_ios_release.py "$ARCHIVE"
```

설정이 빠지거나 형식이 틀리면 앱은 오류 없이 서버 AI나 오류 기록을 끕니다. Firebase 앱 ID가 없거나 형식이 틀리면 위 명령의 Archive가 멈추지만 나머지는 빌드가 성공하므로 `check_ios_release.py`로 확인합니다.
이 검사는 bundle ID, 기기용 Release 빌드인지, 켜져야 하는 플래그, 공개 설정의 형식을 봅니다. 값은 출력하지 않습니다. 주소가 실제로 열리는지와 키가 맞는 프로젝트의 것인지는 보지 않습니다.
`PASS`가 나오면 `open "$ARCHIVE"`로 Xcode Organizer를 열어 `Distribute App`으로 올립니다. `FAIL`이 나오면 설정을 고쳐 다시 Archive합니다.
Archive에는 오류 위치를 읽는 데 필요한 dSYM이 들어 있으므로 올린 빌드의 Archive는 지우지 않습니다.

## Android

`apps/android/`를 Android Studio에서 엽니다.
Gradle Wrapper, 버전 목록, Room 내보내기 스키마를 커밋했습니다.
SDK 경로는 로컬 설정 또는 `ANDROID_HOME`으로 지정합니다.

```sh
export JAVA_HOME=/path/to/pinned-temurin-jdk
export ANDROID_HOME=/path/to/android-sdk
make android-sdk
make android-check
make android-device-check
```

마지막 명령에는 부팅한 에뮬레이터나 연결한 기기가 필요합니다.
먼저 Android command-line tools를 `$ANDROID_HOME/cmdline-tools/latest`에 설치하고 SDK 라이선스를 승인합니다.
`make android-sdk`는 고정 compile SDK와 Build Tools를 설치합니다.
compile SDK는 API 37.1입니다. SDK Manager 패키지 이름은 `platforms;android-37.1`이고, Gradle에서는 `compileSdk { version = release(37) { minorApiLevel = 1 } }`로 지정합니다.
CI 기기 테스트는 `.ci/toolchains.json`의 Android 35 google_apis x86_64 이미지를 사용합니다.
`make android-avd`는 같은 이미지(ABI만 호스트 CPU에 맞춤)와 CI와 같은 기본 기기(320×640)로 `SmallnextCI` AVD를 만듭니다.
화면 계측 테스트는 `"$ANDROID_HOME/emulator/emulator" -avd SmallnextCI`를 띄운 뒤 `make android-device-check`로 실행합니다. CI의 작은 화면에서만 가려지는 버튼·글자를 로컬에서 재현합니다.
API 37 AVD에서는 지금의 Espresso가 `InputManager.getInstance`를 찾지 못해 Compose 화면 테스트가 모두 실패합니다.
로컬 기기의 OS·CPU가 다르면 같은 명령으로 수행한 추가 플랫폼 검사로 기록합니다.
Gradle은 받은 아티팩트의 sha256을 `apps/android/gradle/verification-metadata.xml`과 비교하고, 다르거나 목록에 없으면 빌드를 멈춥니다(#365). 저장소나 Gradle 의존성 캐시에서 받은 파일이 바뀐 채 들어오는 일을 막으려는 것이고(Gradle 빌드 캐시의 작업 출력은 확인하지 않습니다), PGP 서명은 소유자 결정으로 확인하지 않습니다.
의존성·플러그인·Gradle 버전을 바꾸면 이 파일도 같이 고칩니다. Dependabot PR이 이 파일을 고치지 않았으면 그 브랜치를 받아 아래 명령을 실행하고 push합니다. 에뮬레이터를 띄운 뒤 `make android-verification-update`를 실행하고 `git diff`로 바뀐 항목을 확인합니다. 바꾸려던 의존성 말고 다른 항목의 값이 바뀌었다면 이유를 찾기 전에는 커밋하지 않습니다.
이 명령은 빈 Gradle 홈에서 받습니다. 홈에 이미 받은 파일이 있으면 Gradle이 그 항목을 기록하지 않아서, 캐시 없이 도는 CI(CodeQL)가 실패합니다. 기존 파일에 항목을 더하기만 하므로 오래된 항목을 정리하려면 파일을 지우고 다시 만듭니다.
새 체크섬은 지금 받은 파일을 그대로 믿고 적은 값입니다. 처음 받는 파일이 이미 변조됐다면 막지 못합니다. 그래서 새 버전의 값은 저장소 밖(예: Maven Central의 같은 파일)과 대조할 수 있으면 대조합니다.
`aapt2`처럼 OS마다 다른 파일이 있어서, 현재 파일에는 CI와 같은 Linux 값(`aapt2-…-linux.jar`)만 있습니다. macOS나 Windows에서 로컬 빌드가 `aapt2` 항목 때문에 멈추면 그 OS에서 같은 명령을 실행해 추가된 항목만 커밋합니다. 이 값은 그 컴퓨터가 받은 파일의 값입니다.
Room 테스트는 별도 테스트 DB 파일을 생성하고 삭제합니다.
앱의 실제 DB 파일을 삭제하지 않습니다.
에뮬레이터에서 호스트 API에 접근할 주소는 `http://10.0.2.2:8080/`입니다.
평문 HTTP는 Debug 빌드에서만 허용합니다.
현재 앱 화면에서 API 요청을 실행하지는 않습니다.

Android 플래그(`android_`)는 빌드 때 asset으로 넣은 같은 [등록 파일](../config/feature-flags.json)에서 `FeatureFlags`가 읽습니다. iOS 플래그는 읽지 않습니다.
Debug 빌드에서만 실행 인텐트 extra로 로컬 확인용 ON을 지정할 수 있습니다. Release 빌드는 extra를 열지 않습니다.
`android_core_flow`를 켜면 목표 입력 → 완료 조건 확인 → 현재 행동 → 완료 → 다음 행동 경로가 보입니다. OFF는 기존 시작 화면 그대로입니다.
목표 입력에서 선택 입력(기한·현재 상태·막힌 점·자료 링크·발췌·쓸 수 있는 시간)을 펼쳐 적을 수 있습니다. 목표가 모호하면 확인 질문 하나를 받습니다. 입력과 답은 제출 전에도 자동 저장됩니다.
실행 화면의 `설명·메모` 시트에서 행동 결과를 남깁니다. 시트는 보이는 `설명·메모` 버튼이나 하단 막대 위 손잡이를 끌어올려 엽니다. 입력 초안은 자동 저장됩니다. 대상·설명과 자료·같은 대상의 앞선 결과도 시트에서 봅니다.
'더 작게'는 같은 작업의 더 쉬운 행동을 받습니다. 이미 나눈 행동을 다시 나누면 막힘 확인 질문 하나에 답합니다. 행동 글 아래의 '되돌리기'는 나누기 전 행동으로 돌아가고 작은 행동을 `나중에 할 행동`에 남깁니다.
하단 막대의 '나중에'는 현재 행동을 `나중에 할 행동`으로 옮기고 다른 행동을 받습니다. 받을 행동이 없으면 제목 '미뤄 둔 행동만 남았어요' 아래에 그 목록이 보입니다. 다른 목표로 옮겨 가지 않습니다. 나중에 할 행동은 그 화면이나 `목표` 시트에서 '다시 시작'합니다.
머리줄의 '목표'는 `목표` 시트 하나를 엽니다. 위에 선택한 목표의 문구·완료 조건·`나중에 할 행동`, 아래에 '다른 목표'가 있습니다. 여기서 다른 목표를 고르거나 '새 목표'를 시작합니다. 목표를 바꿔도 각 목표의 진행·초안과 작성 중인 새 목표 입력은 남고, 이전 목표의 대기 제안은 중단됩니다. 같은 시트에서 문구만 고치거나 '중단'(TalkBack은 '목표 중단')으로 목표를 중단하고(기록 보관, 더 진행 불가), '삭제'(TalkBack은 '목표 삭제')로 확인 대화상자를 거쳐 목표 하나를 삭제합니다. 시스템 뒤로 가기는 대화상자와 시트만 닫습니다.
정보 부족 안내 화면의 입력란에 보충 내용을 적습니다. 입력은 이 목표의 초안으로 자동 저장하고 AI에 보내지 않습니다. '저장'을 눌러야 확인값이 됩니다. 확인값이 안내를 받은 입력과 달라질 때만 '저장' 자리에 '이 정보로 다시 제안'이 나타나며, 누르면 확인해 저장한 내용만 담아 원래 요청 종류를 한 번 이어갑니다. 초안·공백·같은 내용·다른 목표의 안내는 보내지 않습니다. 보충 내용은 UTF-8 32KiB까지이고, 더한 전체 요청 본문이 상한을 넘으면 보내지 않고 저장한 내용·초안·안내를 보존합니다. 문구와 규칙은 iOS와 같습니다. 다른 점은 자동 저장 실패를 알릴 때 초점을 입력란에 두는 것과, 요청이 이미 시작된 뒤 상태가 바뀌면 보내기 전에 막지 않고 취소한다는 것입니다. 확인값을 바꾸면 대기 요청과 답하지 않은 질문은 이전 입력에 대한 것이라 중단합니다. `android_core_flow` OFF에서는 이 화면이 없습니다.
제안은 Debug 고정 공급자(`src/debug`)가 만듭니다. Release에는 이 공급자가 없고 제안은 `사용 불가`입니다.
`android_server_ai`를 켜고 로컬 설정이 유효하면 사용자 서버 `POST /v1/suggestions` 공급자(`ServerSuggestionProvider`)를 씁니다. 토큰은 Supabase 익명 계정의 access token입니다.
설정이 없거나 잘못되면 익명 계정을 만들지 않고 제안은 `사용 불가`입니다.
CAPTCHA 설정(`SMALLNEXT_AUTH_CAPTCHA_URL`, `SMALLNEXT_TURNSTILE_SITE_KEY`)은 iOS와 같은 검사를 거칩니다. 둘 다 없으면 CAPTCHA 없이 가입하고, 하나만 있거나 형식이 틀리면 `사용 불가`입니다.
CAPTCHA를 켜면 신규 익명 가입 직전에만 전체 화면 '익명 로그인 확인'이 `/auth/captcha/` 페이지를 WebView로 엽니다. 세션 갱신은 이 화면을 열지 않습니다.
WebView는 그 페이지 밖으로 이동하지 않습니다. JavaScript 다리 `smallnextTurnstile`(androidx.webkit `WebMessageListener`)는 그 원점의 frame에만 들어가고, main frame·정확한 페이지·nonce가 맞는 토큰 메시지 하나만 받습니다.
'취소'·뒤로 가기·페이지 실패·120초 초과는 가입 요청을 보내지 않고 기존 `사용 불가` 문구로 끝납니다. 이 다리를 지원하지 않는 WebView도 같습니다. 토큰·페이지 query·UID는 로그에 남기지 않습니다.
회전 등 설정 변경은 실패가 아닙니다. 같은 요청을 다시 열고 120초 제한은 이어집니다. 화면을 닫으면 WebView의 쿠키·웹 저장소·캐시를 지웁니다.
`android_server_ai`가 OFF이면 Debug는 고정 공급자, Release는 `사용 불가`입니다. iOS `user_server_ai` 값과는 무관합니다.
`android_server_ai`가 ON이고 AI 전송 동의가 없으면 AI에 보내는 버튼을 누를 때 동의 시트가 나옵니다. 동의하면 누른 일을 한 번 이어서 하고, 닫으면 아무것도 보내지 않습니다. 동의를 저장하지 못하면 시트에 실패 문구를 보이고 보내지 않습니다. 화면이 다시 만들어지면(회전 등) 시트는 닫히고 보내지 않습니다. 동의는 앱 전용 설정(`smallnext_consent`)에 저장하고 자동 백업과 기기 간 이전에서 제외합니다. 서버 공급자는 요청마다 동의를 다시 확인해 없으면 `사용 불가`로 끝내고 아무것도 보내지 않습니다.
`목표` 시트의 'AI와 내 정보'에 있는 'AI 전송 동의 철회'는 이후 전송만 막습니다. 기록은 지우지 않고 목표도 계속 보입니다. 기기에 목표나 작성 중인 새 목표 입력이 있으면 같은 화면의 '이 기기의 목표와 기록 삭제'로 동의 여부와 관계없이 확인 대화상자를 거쳐 모두 지웁니다. 이 기기에 익명 세션이 있으면 같은 버튼이 '목표·기록과 익명 계정 삭제'가 되어 기기 기록을 먼저 지운 뒤 `DELETE /v1/account`를 보냅니다(204만 성공, 401은 거절, 리다이렉트를 따르지 않고 시간 제한 40초). 서버 삭제가 성공한 뒤에만 기기의 세션을 지우고, 실패하면 버튼이 남습니다. 이미 지워진 계정의 만료된 세션은 예외입니다([자세한 조건](SERVER_AI.md#비용과-보관)). 204를 잃은 뒤 401을 받으면 Auth가 `user_not_found`로 확인할 때만 삭제된 것으로 봅니다. 세션 저장소를 읽지 못하면 세션이 있다고 보고 삭제를 성공으로 표시하지 않습니다. 세션이 없으면 계정을 만들지 않습니다. 삭제와 철회의 진행 상태·결과 문구·계정 삭제 표시는 화면이 아니라 Activity의 `ConsentViewModel`이 갖습니다. 서버 응답을 기다리는 동안 화면이 다시 만들어져도(회전 등) '삭제하는 중'과 결과 문구가 이어지고, 그동안 동의·삭제·철회 버튼은 눌리지 않고 `목표` 시트도 닫히지 않아 요청이 겹치지 않습니다. 결과 문구와 계정 삭제 표시는 프로세스가 죽은 뒤에도 되살리고, 진행 중이던 삭제는 이어지지 않습니다. 처리방침 링크는 사용자 정보 없는 https 주소일 때만 보이고 기기 브라우저로 엽니다. `android_server_ai`가 OFF이면 동의 시트·철회 버튼·처리방침 링크는 없습니다.
익명 세션은 Android Keystore 키로 암호화한 `files/auth/session`에 둡니다. 자동 백업과 기기 간 이전에서 제외합니다. 키나 파일을 읽지 못하면 새 계정을 만들지 않고 `사용 불가`입니다. Auth가 계정이나 세션이 없다고 답할 때만 세션을 버리고 새로 가입합니다([자세한 조건](SERVER_AI.md#비용과-보관)).
로컬 설정은 Git 밖 `~/.gradle/gradle.properties`(또는 `-P`)에 둡니다. 이름과 형식은 [사용자 서버 AI](SERVER_AI.md)의 iOS 설정 표와 같습니다. 설정이 없어도 Debug·Release·CI 빌드는 성공합니다.

```properties
SMALLNEXT_API_BASE_URL=
SMALLNEXT_SUPABASE_URL=
SMALLNEXT_SUPABASE_PUBLISHABLE_KEY=
SMALLNEXT_PRIVACY_POLICY_URL=
# 선택. 둘 다 넣거나 둘 다 비웁니다.
SMALLNEXT_AUTH_CAPTCHA_URL=
SMALLNEXT_TURNSTILE_SITE_KEY=
```

### Android 릴리스 AAB

`release` 빌드 타입은 Git 밖 Gradle 속성 넷이 모두 있을 때만 서명합니다. 넷 다 없으면 지금처럼 서명 없이 빌드합니다. 일부만 있으면 빌드가 멈춥니다.
스토어의 앱 등록과 서명 키 생성은 사람이 합니다. 키스토어 파일과 비밀번호는 저장소 밖에 두고 커밋하지 않습니다.

키는 둘을 만듭니다. 서명 키는 사용자에게 가는 앱에 서명하고, 모든 스토어에서 같은 키를 씁니다. 그래야 어느 스토어에서 받은 앱이든 서로 이어서 업데이트할 수 있습니다. 업로드 키는 스토어에 올리는 AAB에 서명하고, 잃어버리면 새로 바꿀 수 있습니다.

```sh
keytool -genkeypair -v -keystore "$HOME/smallnext-release.jks" -alias smallnext -keyalg RSA -keysize 4096 -validity 10000
keytool -genkeypair -v -keystore "$HOME/smallnext-upload.jks" -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

비밀번호는 명령이 묻는 자리에 직접 적고 명령줄에 넣지 않습니다. 이름과 조직은 인증서에 남아 누구나 볼 수 있습니다. 서명 키 파일과 비밀번호는 서로 다른 안전한 곳에 백업합니다. 잃어버리면 Play 밖의 스토어에서는 같은 앱으로 업데이트할 수 없습니다.

1. 아래 파일에 업로드 키의 네 값을 적고 AAB를 만들어 Play에 올립니다.
2. 공개 테스트나 프로덕션에 처음 내기 전에 Play 앱 서명 화면의 `키 변경`에서 서명 키를 등록합니다. Play는 기본으로 Google이 만든 키를 쓰고, 낸 뒤에는 바꿀 수 없습니다([Play 안내](https://support.google.com/googleplay/android-developer/answer/9842756)).
3. 다른 스토어도 AAB는 스토어가 서명합니다. 올리는 파일은 1번의 AAB 그대로이고, 처음 올릴 때 스토어가 만드는 키를 고르지 않고 서명 키를 등록합니다. 원스토어는 AAB로 시작하면 APK로 돌아갈 수 없습니다([원스토어 안내](https://onestore-dev.gitbook.io/dev/docs/apps/product/android/app-signing)).

```properties
# ~/.gradle/gradle.properties
SMALLNEXT_RELEASE_STORE_FILE=/절대/경로/smallnext-upload.jks
SMALLNEXT_RELEASE_STORE_PASSWORD=
SMALLNEXT_RELEASE_KEY_ALIAS=upload
SMALLNEXT_RELEASE_KEY_PASSWORD=
```

`KEY_PASSWORD`는 `STORE_PASSWORD`와 같습니다. 비밀번호가 그대로 남으므로 `chmod 600 ~/.gradle/gradle.properties`로 본인만 읽게 합니다.
스토어가 서명 키로 서명한 파일을 요구하면 네 값을 함께 바꿔 다시 빌드합니다. 올리기 전에 `keytool -printcert -jarfile <AAB>`로 어느 키인지 봅니다.

```sh
(cd apps/android && ./gradlew bundleRelease) &&
python3 scripts/check_android_release.py apps/android/app/build/outputs/bundle/release/app-release.aab
```

설정이 빠지거나 형식이 틀리면 앱은 오류 없이 서버 AI나 오류 기록을 끕니다. 빌드는 성공하므로 `check_android_release.py`로 확인합니다.
이 검사는 켜져야 하는 플래그, 서명이 있는지, 64비트 라이브러리의 LOAD 정렬(16KB 페이지), 공개 설정의 형식과 그 값이 앱에 들어갔는지를 봅니다. 설정은 `~/.gradle/gradle.properties`에서 읽고, 다른 파일이면 `--settings`로 줍니다. 설정은 `이름=값` 한 줄로 적고, 고치면 다시 빌드합니다. 값은 출력하지 않습니다. 주소가 실제로 열리는지와 서명 키가 맞는지는 보지 않습니다.
`PASS`가 나오면 스토어에 올립니다. 새 판을 만들 때마다 `versionCode`를 올리고, 한 판은 모든 스토어에 같은 `versionCode`로 올립니다.
서버 AI·Crashlytics 설정(`SMALLNEXT_*`)도 같은 파일에서 읽습니다. 출시 빌드의 플래그 기본값은 등록 파일을 따릅니다.
`release`는 R8로 코드와 리소스를 줄이고 이름을 바꿉니다. Gson이 필드 이름을 JSON 키로 쓰는 클래스에는 `@Keep`이나 `@SerializedName`을 붙입니다. 붙이지 않으면 저장한 입력을 다음 판이 읽지 못하거나 서버 요청의 키가 바뀝니다. CI는 Debug만 빌드하므로 이 문제를 잡지 못합니다.

```sh
adb shell am start -n dev.smallnext.app/.MainActivity --ez android_core_flow true
adb shell am start -n dev.smallnext.app/.MainActivity --ez android_core_flow true --ez android_server_ai true
```

## 검사와 계약

```sh
make check
make api-test-db
make ios-check IOS_SIMULATOR='iPhone 18 Pro'
make android-check
```

`make api-test-db`는 실행한 개발 DB를 사용합니다.
CI에서는 격리한 PostgreSQL에 `TEST_DATABASE_URL`을 직접 지정합니다.
로컬·CI PostgreSQL은 같은 multi-platform 이미지 digest에 고정했습니다.
새 DB에서 같은 명령을 수행할 때 `TEST_DATABASE_URL`을 지정하면 `.env` 없이 실행할 수 있습니다.
일반 API 테스트는 DB 없이 실행할 수 있습니다.

OpenAPI 원본은 Rust 코드입니다.

```sh
make api-spec
make api-spec-check
```

세 프로젝트의 빌드는 각각 수행합니다.
공통 계약 변경은 세 프로젝트의 CI를 실행합니다.
문서만 변경하면 기존 저장소 검사를 실행합니다.
CI 마지막의 `Project checks`는 선택한 검사들의 결과를 모읍니다.
캐시 조건과 병렬 실행 구조는 [CI 구성](CI.md)에서 확인합니다.
Room이 생성한 스키마 JSON의 마지막 줄 형식은 생성기 출력을 유지합니다.

## 운영 템플릿

준비 wizard·이미지 묶음 배포·AI OFF 확인·월 삭제 일정·되돌리기는 [운영 runbook](PRODUCTION.md)을 따릅니다.
아래 로컬 검사는 실제 서버·공인 TLS·실제 Supabase 인증·유료 API를 검증하지 않습니다.

아래 명령은 구성만 검사합니다. 운영 서비스를 시작하지 않습니다.

```sh
API_DOMAIN=api.example.invalid \
DATABASE_URL=postgres://example:example@database.invalid/smallnext \
docker compose -f infra/production/compose.yaml config --quiet
```

API 이미지 빌드:

```sh
make api-image-build IMAGE_BUILD_ARGS=--no-cache
make api-image-check
```

운영 DB는 Compose에 포함하지 않습니다.
실제 배포에는 도메인, 관리형 DB, TLS 연결 조건, 비밀정보 제공 경로,
DB 백업·복구, 인증 구현, 이전 앱과의 API 호환 검증이 필요합니다.
현재 템플릿은 운영 배포 완료의 증거가 아닙니다.
이미지의 Rust·Debian 기본 이미지는 digest로 고정합니다.
Debian의 `apt-get` 패키지와 Android emulator·system image revision은 외부 저장소에서 갱신될 수 있습니다.
따라서 현재 구성은 검사의 재현성을 높이며 바이트 단위의 동일한 산출물을 보증하지 않습니다.
완전한 고정이 필요하면 승인된 SDK·패키지 스냅샷을 별도로 보관해야 합니다.

## 공식 자료

- [GRDB](https://github.com/groue/GRDB.swift)
- [Android 오프라인 우선 구조](https://developer.android.com/topic/architecture/data-layer/offline-first)
- [Room](https://developer.android.com/jetpack/androidx/releases/room)
- [AGP 9.4 호환 조건](https://developer.android.com/build/releases/agp-9-4-0-release-notes)
- [AGP 9 내장 Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin): `org.jetbrains.kotlin.android` 플러그인을 적용하지 않습니다.
- [Axum](https://docs.rs/axum/latest/axum/)
- [SQLx](https://github.com/transact-rs/sqlx)
- [utoipa](https://github.com/juhaku/utoipa)
