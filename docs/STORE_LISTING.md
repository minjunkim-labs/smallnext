# 스토어 등록 자료

App Store Connect, Play Console, 원스토어와 갤럭시 스토어에 넣을 글과 양식 답의 초안입니다. 제출은 사람이 합니다.
화면 문구는 [디자인 기준](DESIGN.md#문구), 보관 기간과 외부 서비스는 [처리방침](../infra/production/site/privacy/index.html)이 기준입니다. 앱이 보내는 항목이나 처리방침이 바뀌면 이 문서의 답도 다시 확인합니다.

## 정해지지 않은 값

| 자리 | 넣을 값 |
| --- | --- |
| 앱 이름 | 최종 이름. `Smallnext`는 [작업 이름](PRODUCT.md)입니다 |
| 지원·처리방침·계정 삭제 주소 | 배포한 도메인의 `/support/`, `/privacy/`, `/delete-account/` |
| 저작권 표시, 심사 연락처, Play 지원 이메일 | 운영자 이름, 이메일, `+82`로 시작하는 전화번호 |
| 대상 연령 | 처리방침 6번의 만 14세 미만 이용 여부와 같은 답 |

## 소개 글

App Store와 Play 모두 기본 언어는 한국어, 분류는 생산성, 가격은 무료이고 앱 내 구입과 광고는 없습니다.

| 항목 | 한도 | 글 |
| --- | --- | --- |
| App Store 이름 | 30자 | `Smallnext` |
| App Store 부제 | 30자 | `큰 목표를 지금 할 작은 행동으로` |
| App Store 프로모션 문구 | 170자 | `할 일은 큰데 어디서 시작할지 모르겠다면, 목표를 한 문장으로 적어 보세요. 지금 할 수 있는 행동 하나만 보여 드려요.` |
| App Store 키워드 | 100바이트 | `할일관리,목표관리,미루기,작은습관,집중력,시작하기,계획표,자기계발` |
| Play 앱 이름 | 30자 | `Smallnext: 목표를 작은 행동으로` |
| Play 간단한 설명 | 80자 | `큰 목표를 적으면 지금 할 작은 행동 하나를 알려 줘요. 버거우면 더 작게 나눠요.` |

자세한 설명(App Store와 Play 공통, 4,000자까지):

```text
이력서 정리, 시험 공부, 방 청소. 하고 싶은데 첫 손이 안 가는 일이 있죠.
Smallnext는 큰 목표에서 지금 할 수 있는 작은 행동 하나를 찾아 보여 줘요.

이렇게 써요
• 목표를 한 문장으로 적어요. 기한이나 막힌 점을 더하면 더 알맞은 행동을 받아요.
• 무엇이 되면 끝인지 함께 확인해요.
• 화면에 나온 행동 하나만 해요. 끝나면 완료를 누르고 다음 행동을 받아요.
• 버거우면 ‘더 작게’를 눌러요. 같은 일을 더 쉬운 행동으로 나눠요.
• 지금 할 수 없으면 ‘나중에’로 미뤄 둘 수 있어요.

끝낸 만큼 보여요
• 행동을 끝내면 병 속에 반딧불이가 모여요.
• 행동마다 결과나 메모를 남길 수 있어요.

내 정보는 이렇게 다뤄요
• 이름, 이메일, 전화번호 없이 익명 계정으로 써요.
• 목표와 기록은 기기에 저장해요.
• 행동을 제안받을 때는 목표와 거기에 더한 정보, 행동 기록을 Anthropic의 AI(Claude)로 보내요. 행동에 남긴 결과와 메모는 보내지 않아요. 보내기 전에 먼저 묻고, 동의는 언제든 철회할 수 있어요.
• 앱에서 목표와 기록, 익명 계정을 모두 지울 수 있어요.
• 광고가 없어요.

알아 두세요
• 행동 제안에는 인터넷 연결과 AI 전송 동의가 필요해요.
• 하루에 받을 수 있는 제안 횟수에 한도가 있어요.
• AI의 제안은 틀릴 수 있어요. 문제가 있으면 앱에서 바로 신고할 수 있어요.
```

## 배포 기기와 국가

첫 출시의 iOS 앱은 iPhone 전용입니다. 앱이 iPad를 지원하지 않으므로 iPad 화면은 올리지 않습니다. iPad에서는 iPhone 크기의 앱으로 열리고, 심사에서도 그렇게 볼 수 있습니다. 제출하기 전에 [iPad에서 여는 확인](IOS_DEVICE_VALIDATION.md#ipad에서-iphone-앱으로-열기)을 합니다.

배포 국가는 대한민국만입니다.

| 스토어 | 설정하는 곳 |
| --- | --- |
| App Store | App Store Connect의 앱 > `Pricing and Availability` > `App Availability` > `Specific Countries or Regions`에서 대한민국만 고르고, 새 국가를 자동으로 더하는 상자는 켜지 않습니다 |
| Play | Play Console의 `Test and release` > `Production` > `Countries / regions`에서 대한민국만 더합니다. 비공개 테스트의 국가는 기본으로 프로덕션을 따릅니다 |
| 원스토어 | 상품의 `배포정보`에서 대한민국만 고릅니다 |
| 갤럭시 스토어 | Seller Portal의 `Country/Region & Price`에서 대한민국만 고릅니다 |

App Store Connect에서 함께 정할 것입니다.

- Apple Silicon Mac과 Apple Vision Pro: 바꾸지 않으면 iPhone 앱이 두 기기에도 나옵니다. iPhone에만 낼 때는 `Pricing and Availability`의 `Apple Silicon Mac Availability`와 `Apple Vision Pro Availability`에서 각각 끕니다.
- EU 디지털서비스법의 판매자(trader) 여부: EU에 배포하지 않아도 답해야 합니다. `Business` > `Agreements`의 `Compliance`에서 사람이 답합니다.

## 이미지

실제 앱 화면만 씁니다. 다른 앱 이름, 순위, 가격, 할인 문구는 넣지 않습니다. 상태 표시줄은 알림 없이 배터리와 연결이 가득 찬 상태로 둡니다.

| 스토어 | 이미지 | 크기와 수 |
| --- | --- | --- |
| App Store | iPhone 화면(필수) | 1206×2622 또는 1179×2556, 1~10장 |
| App Store | 큰 iPhone 화면(권장) | 1320×2868, 1~10장 |
| Play | 휴대전화 화면 | 짧은 변 1080 이상, 긴 변은 짧은 변의 2.3배까지, 4~8장 |
| Play | 아이콘 | 512×512 PNG, 1024KB까지 |
| Play | 그래픽 이미지 | 1024×500, 투명 없음 |

원스토어와 갤럭시 스토어의 크기는 [다른 Android 스토어](#다른-android-스토어)에 있습니다.

App Store와 Play 그래픽 이미지, 화면 캡처는 투명 채널이 없는 PNG나 JPEG입니다.

찍을 순서와 상태입니다. 목표는 모두 `이력서 정리하기`로 맞춥니다.

1. 실행 화면: 현재 행동 하나와 하단의 `완료`·`더 작게`·`나중에`
2. 목표 입력: `무엇을 이루고 싶나요?`에 목표를 적은 상태
3. `더 작게`를 누른 뒤: 더 쉬운 행동과 `원래 …`
4. `하나 끝났어요.`와 반딧불이가 모인 병
5. 동의 시트: `목표를 AI에 보내도 될까요?`

캡처 방법은 [기능 지도](feature-map.md#앱-조작-도구)에 있습니다. 출시 빌드와 화면이 다르면 다시 찍습니다.

## App Store 앱 개인정보

추적은 하지 않습니다. 항목은 앱의 `PrivacyInfo.xcprivacy`에서 시작했습니다.
오류 기록에 관한 답은 App Store와 Play 모두 [#624](https://github.com/minjunkim-labs/smallnext/pull/624)의 동작이 들어간 빌드를 기준으로 합니다. 오류 기록을 보내지 않는 빌드라면 그 줄을 뺍니다.

| 데이터 | 이 앱에서 | 사용자와 연결 | 용도 |
| --- | --- | --- | --- |
| 사용자 ID | 익명 계정 식별자 | 예 | 앱 기능 |
| 기타 사용자 콘텐츠 | AI로 보내는 목표와 입력, 신고한 제안 글 | 예 | 앱 기능 |
| 제품 상호 작용 | 계정별 하루 제안 횟수 | 예 | 앱 기능, 분석 |
| 기타 진단 데이터 | 익명 요청 지표, 오류 기록에 담기는 기기 상태 | 아니요 | 앱 기능, 분석 |
| 충돌 데이터 | 사용자가 보내기로 고른 오류 기록 | 아니요 | 앱 기능 |
| 기타 데이터 유형 | 익명 계정의 세션에 남는 IP 주소와 User-Agent, 서비스 기록에 남을 수 있는 IP 주소, 가입 보안 확인(Turnstile)이 받는 접속 신호 | 예 | 앱 기능 |

Apple은 저장하는 IP 주소를 쓰임에 맞는 항목으로 신고하라고 안내합니다. IP 주소는 인증, 가입 횟수 제한, 자동 가입 방지, Cloudflare의 자동 접속 탐지 개선과 서버 운영에 쓰고 위치를 추정하거나 기기를 식별하는 데 쓰지 않으므로 `기타 데이터 유형`으로 답합니다. 표를 바꾸면 `PrivacyInfo.xcprivacy`도 같은 PR에서 고칩니다.

## Play 데이터 보안

- 데이터 수집: 예
- 전송 중 암호화: 예
- 삭제 요청: 예. 앱의 `목표·기록과 익명 계정 삭제`와 계정 삭제 요청 페이지
- 공유: 사람이 확정합니다. Play는 개발자를 대신해 지시대로만 처리하는 곳에 보내는 것을 공유로 보지 않습니다. Anthropic, Supabase, Google은 여기에 해당합니다. Cloudflare는 Turnstile이 받은 신호를 스스로 정한 목적(자동 접속 탐지 개선)에도 쓰므로 해당하지 않을 수 있습니다. 처리방침의 위탁 구분이 아니라 [Play의 정의](https://support.google.com/googleplay/android-developer/answer/10787469)로 판단하고, 공유로 답하면 데이터 유형도 함께 정합니다

| 데이터 유형 | 필수 여부 | 목적 |
| --- | --- | --- |
| 사용자 ID | 필수 | 앱 기능, 계정 관리 |
| 기타 사용자 제작 콘텐츠 | 필수 | 앱 기능 |
| 앱 상호작용 | 필수 | 앱 기능, 분석 |
| 비정상 종료 로그 | 선택 | 분석 |
| 진단 | 선택 | 분석 |
| 기기 또는 기타 ID | 선택 | 분석 |

어느 것도 일시적으로만 처리한다고 답하지 않습니다. 마지막 세 줄은 Crashlytics가 보내는 오류 기록, 기기 상태, 설치 식별자입니다.
IP 주소는 위치를 추정하는 데 쓰지 않으므로 위치로 신고하지 않습니다. Supabase는 인증과 가입 횟수 제한에, Cloudflare는 자동 가입 방지와 자동 접속 탐지 개선에 씁니다. Play 표에는 IP 주소와 User-Agent만을 위한 줄을 두지 않습니다. 제출할 때 콘솔의 안내로 다시 확인합니다.

## 다른 Android 스토어

Play와 같은 앱을 냅니다. 패키지 이름, `versionCode`, 서명 키를 세 스토어에서 같게 둡니다. 그래야 어느 스토어에서 받아도 같은 앱이고, 다른 스토어의 판으로 올라갈 수 있습니다. 원스토어와 갤럭시 스토어는 스토어마다 이름을 나누기를 권하지만, 이 앱은 결제처럼 스토어마다 다른 기능이 없습니다.

- 등록한 패키지 이름은 바꿀 수 없습니다.
- 심사가 먼저 끝난 스토어의 판이 다른 스토어에서 받은 앱을 덮어쓸 수 있습니다. 같은 `versionCode`는 같은 빌드로 내고 출시일을 맞춥니다. Android 14부터는 다른 스토어로 업데이트할 때 확인 창이 뜹니다.
- 서명 키와 업로드 키는 [Android 릴리스 AAB](DEVELOPMENT.md#android-릴리스-aab)의 순서대로 만들고 등록합니다. 스토어가 만드는 키를 고르면 다른 스토어의 앱과 서명이 달라집니다.
- 글과 이미지, 앱에 다른 스토어의 이름과 링크를 넣지 않습니다.
- 제출하기 전에 [처리방침](../infra/production/site/privacy/index.html)의 앱 배포 항목에 그 스토어를 더합니다. 지금 Android는 Google Play만 적혀 있습니다. 설치·충돌 정보를 처리하는 곳에도 그 스토어를 더합니다.
- 개인정보 답은 [Play 데이터 보안](#play-데이터-보안)에서 시작하되 그대로 옮기지 않습니다. 목표와 입력은 원스토어에서 `앱 활동`의 `기타 기록`, 갤럭시 스토어에서 `App activity`의 `Other actions`에 가깝습니다. 공유 여부는 각 스토어의 정의로 다시 답합니다.

### Android 개발자 인증

2027년부터 인증된 Android 기기에는 인증한 개발자가 등록한 앱만 설치됩니다. Play 밖의 스토어도 해당합니다. 사용자가 고급 설정을 켠 기기는 예외입니다. Play와 갤럭시 스토어는 2027년 1월부터, 그 밖의 스토어는 2027년 3월까지 적용합니다. 갤럭시 스토어는 2027-01-27 11:00(한국 시각)부터 인증하지 않은 앱의 등록과 업데이트를 막습니다.
Play Console에서 패키지 이름과 모든 서명 키를 등록합니다. 스토어가 다시 서명하면 그 키도 등록합니다.

### 원스토어

| 항목 | 한도 | 값 |
| --- | --- | --- |
| 제목 | 50자 | Play 앱 이름과 같음 |
| 한 줄 설명 | 100자 | Play 간단한 설명과 같음 |
| 상세 설명 | 1,300자 | 위의 자세한 설명과 같음 |
| 키워드 | 10개 | `할일관리`, `목표관리`, `미루기`, `작은습관`, `집중력`, `시작하기`, `계획표`, `자기계발` |
| 아이콘 | 512×512, 투명 없음 | Play와 같은 그림 |
| 그래픽 이미지 | 1024×578 | 글자 없는 병 그림. 병은 가운데에 두고 아래쪽은 비움 |
| 화면 | 2~8장, 장당 1MB 이내, 각 변 1300 이하 | 720×1280으로 다시 만듦 |

- 파일: AAB를 올리고 직접 만든 서명 키를 등록합니다. AAB로 시작하면 APK로 돌아갈 수 없습니다.
- 등급: Play에서 받은 IARC 인증 ID를 넣고 원스토어 등급을 더 고릅니다. Play 등급을 먼저 받습니다.
- 개인정보: 수집한다고 답하고 처리방침 주소를 넣습니다.
- 권한: 사용자에게 묻는 접근 권한은 없습니다. 인터넷과, 오류 기록 SDK가 더하는 네트워크 상태 확인을 씁니다. 제출할 AAB의 합쳐진 매니페스트로 다시 확인합니다.
- 판매자 정보: 앱 상세 화면에 판매자 이름, 이메일, 전화번호가 보일 수 있습니다. 사람이 정합니다.
- 심사: 영업일 5일까지 걸립니다. 검증 참고 사항에 [심사 메모](#심사-메모)를 한국어로 옮겨 넣습니다.

### 갤럭시 스토어

사람이 먼저 확인할 것: 판매자 안내는 Android 앱을 내려면 무료 앱이라도 기업 판매자 자격이 필요하다고 적습니다. 한국에서는 사업자등록과 통신판매업 신고 번호를 요구합니다. 개발자 사이트의 다른 안내는 개인 판매자의 이름과 계좌 확인을 설명해 서로 다릅니다. 셀러 포털에 물어 개인도 되는지 확인한 뒤 준비합니다. 기업 판매자라면 D-U-N-S 번호와 SmartBill 가입도 필요하고, 개인사업자는 기업 판매자 전환을 고객센터에 신청합니다.

된다면 더 필요한 것입니다.

- 화면 4~8장. 비율은 API 문서가 2:1, 셀러 포털이 2.3:1까지로 적어 2:1 안으로 맞춥니다
- 40바이트까지의 짧은 설명. 한글은 약 13자: `지금 할 작은 행동 하나`
- 16KB 페이지를 지원하고 API 36 이상을 대상으로 하는 빌드(2027-02-01부터 필수)
- 데이터 안전 답과 2027-01-06부터 묻는 정책 준수 설문
- 앱 상세 화면에 판매자 이름, 주소, 전화번호가 공개됩니다

## 연령 등급

App Store 설문은 `건강·웰니스 주제`만 `있음`으로, 나머지는 `없음`이나 `아니요`로 답합니다. 이 답의 등급은 기본 기준 9+, 한국 전체 이용가입니다. 헷갈리기 쉬운 항목의 근거입니다.

| 항목 | 답 | 근거 |
| --- | --- | --- |
| 무제한 웹 접근 | 아니요 | 자료 링크는 앱 밖의 브라우저에서 열립니다 |
| 사용자 제작 콘텐츠, 소셜 미디어, 메시지와 채팅 | 아니요 | 적은 내용이 다른 사용자에게 보이지 않습니다 |
| 건강·웰니스 주제 | 있음 | 사용자가 적은 목표에 따라 AI가 운동 같은 행동을 제안할 수 있습니다 |
| 의료·치료 정보 | 없음 | 진단, 약, 치료를 안내하는 기능이 없습니다 |
| 보호자 통제, 연령 확인 | 아니요 | 기능이 없습니다 |
| 광고 | 아니요 | 광고 SDK가 없습니다 |

Play의 콘텐츠 등급 설문도 같은 사실로 답합니다.

## 암호화 수출 규정

App Store에는 신고 대상 암호화를 쓰지 않는다고 답합니다. iOS 앱은 HTTPS와 Keychain, 요청 내용의 SHA-256 해시만 쓰고, `Release.plist`의 `ITSAppUsesNonExemptEncryption`이 `false`입니다.

## 심사 메모

App Store Connect의 심사 메모와 Play의 앱 액세스 안내에 넣습니다. 로그인은 필요 없음으로 답합니다.

```text
Smallnext turns one goal into one small next action. The app is in Korean.

No sign-in is needed. The app creates an anonymous account by itself the first time the user agrees to send a goal to the AI. A short security check (Cloudflare Turnstile) may appear once.

How to test
1. Type a goal, for example "이력서 정리하기" (organize my resume), and tap "첫 행동 받기".
2. A sheet asks for permission to send the goal to Anthropic's AI. Tap "동의하고 첫 행동 받기".
3. Check the completion condition and tap "이대로 시작".
4. One action appears. "완료" completes it, "더 작게" makes it easier, "나중에" puts it off.
A suggestion can take up to about 2 minutes 30 seconds.

AI content: open "설명·메모" and tap "제안 신고" at the bottom to report a suggestion.
Privacy and deletion: "목표" > "AI와 내 정보" has the privacy policy, consent withdrawal, and deletion of all goals, records and the anonymous account.
There are no ads, purchases or subscriptions.
```

## 근거

2026-12-29에 읽은 공식 안내입니다. 제출할 때 콘솔의 문항과 다시 대조합니다.

- App Store: [버전 정보](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/), [앱 정보](https://developer.apple.com/help/app-store-connect/reference/app-information/app-information/), [화면 크기](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/), [연령 등급](https://developer.apple.com/help/app-store-connect/reference/app-information/age-ratings-values-and-definitions/), [앱 개인정보](https://developer.apple.com/app-store/app-privacy-details/)
- 배포 국가와 기기(2027-01-02에 읽음): [App Store 국가](https://developer.apple.com/help/app-store-connect/manage-your-apps-availability/manage-availability-for-your-app-on-the-app-store/), [Apple Silicon Mac](https://developer.apple.com/help/app-store-connect/manage-your-apps-availability/manage-availability-of-iphone-and-ipad-apps-on-macs-with-apple-silicon/), [Apple Vision Pro](https://developer.apple.com/help/app-store-connect/manage-your-apps-availability/manage-availability-of-iphone-and-ipad-apps-on-apple-vision-pro/), [EU 판매자 여부](https://developer.apple.com/help/app-store-connect/manage-compliance-information/manage-european-union-digital-services-act-trader-requirements/), [Play 국가](https://support.google.com/googleplay/android-developer/answer/7550024?hl=en), [원스토어 배포정보](https://onestore-dev.gitbook.io/dev/docs/apps/product/android/displayed-info), [갤럭시 스토어 등록](https://developer.samsung.com/galaxy-store/launch.html)
- Play: [앱 만들기](https://support.google.com/googleplay/android-developer/answer/9859152?hl=en), [미리보기 이미지](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en), [데이터 보안](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en)
- 원스토어(2027-01-01에 읽음): [앱 정보](https://onestore-dev.gitbook.io/dev/docs/apps/product/android/app-info), [바이너리](https://onestore-dev.gitbook.io/dev/docs/apps/product/android/binary), [등급](https://onestore-dev.gitbook.io/dev/docs/apps/product/common-info/age-rating), [심사 요청](https://onestore-dev.gitbook.io/dev/docs/apps/request-for-review), [데이터 답](https://onestore-dev.gitbook.io/dev/docs/apps/product/common-info/main-info/data), [앱 등록](https://onestore-dev.gitbook.io/dev/docs/apps/register-app)
- 갤럭시 스토어(2027-01-01에 읽음): [판매자 준비](https://developer.samsung.com/galaxy-store/prepare.html), [배포 정책](https://developer.samsung.com/galaxy-store/distribution-guide.html), [셀러 포털 안내](https://seller.samsungapps.com/getSellerGuide.as), [API의 등록 항목](https://developer.samsung.com/galaxy-store/galaxy-store-developer-api/content-publish-api/reference.html), 공지 [개발자 인증](https://seller.samsungapps.com/notice/getNoticeDetail.as?csNoticeID=0000011990&localeLanguage=ko)·[16KB와 API 36](https://seller.samsungapps.com/notice/getNoticeDetail.as?csNoticeID=0000013598&localeLanguage=ko)·[정책 설문](https://seller.samsungapps.com/notice/getNoticeDetail.as?csNoticeID=0000013565&localeLanguage=ko)
- Android 개발자 인증(2027-01-01에 읽음): [배포 스토어 안내](https://developer.android.com/developer-verification/guides/distributor-resources)
- Firebase: [Play 데이터 공개](https://firebase.google.com/docs/android/play-data-disclosure)
