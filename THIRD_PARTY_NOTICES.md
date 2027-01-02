# 외부 구성 요소와 권리 고지

자체 코드의 권리 방침은 [COPYRIGHT](COPYRIGHT.md)에 있습니다.
아래 구성 요소에는 해당 권리자의 라이선스가 적용됩니다. 이 목록은 그 조건을 변경하지 않습니다.

확인 기준: 2026-10-29의 소스와 잠금 파일. 출시 패키지의 전체 고지를 완료했다는 뜻은 아닙니다.

## 저장소에 포함된 도구

| 구성 요소 | 버전·위치 | 조건과 출처 |
| --- | --- | --- |
| Gradle Wrapper | 9.8.2, `apps/android/gradle/wrapper/gradle-wrapper.jar`, `gradlew`, `gradlew.bat` | Apache-2.0. JAR의 `META-INF/LICENSE`와 스크립트의 원래 고지를 유지합니다. [Gradle 라이선스](https://github.com/gradle/gradle/blob/v9.8.2/LICENSE) |
| mattpocock/skills wizard 라이브러리 | plugin 1.2.3, `scripts/prepare_beta_accounts.sh`의 STAGES 위 부분 | MIT. Copyright (c) 2026 Matt Pocock. 파일 머리말에 고지 전문을 유지합니다. [mattpocock/skills](https://github.com/mattpocock/skills) |

## iOS 의존성

| 구성 요소 | 잠금 버전 | 조건과 출처 |
| --- | --- | --- |
| GRDB.swift | 7.11.1, `b83108d10f42680d78f23fe4d4d80fc88dab3212` | MIT. Copyright 2015–2025 Gwendal Roué. [해당 커밋의 LICENSE](https://github.com/groue/GRDB.swift/blob/b83108d10f42680d78f23fe4d4d80fc88dab3212/LICENSE) |
| FirebaseCore / FirebaseCrashlytics | 12.19.2, `8c29ca981990a32e626c8617544fa65d22b1834f` | Apache-2.0. [해당 커밋의 LICENSE](https://github.com/firebase/firebase-ios-sdk/blob/8c29ca981990a32e626c8617544fa65d22b1834f/LICENSE) |
| Supabase Auth | 2.55.4, `fee4bd78997f8b4e919c1c9711e0cfb346fd7a55` | MIT. Copyright (c) 2021 Supabase. [해당 커밋의 LICENSE](https://github.com/supabase/supabase-swift/blob/fee4bd78997f8b4e919c1c9711e0cfb346fd7a55/LICENSE) |

Firebase와 Supabase의 전이 의존성은 `Package.resolved`에 고정합니다. 앱은 FirebaseCore, FirebaseCrashlytics와 Supabase의 Auth product를 연결합니다.
Analytics와 광고 제품은 연결하지 않습니다. 출시 시 실제 포함된 전이 의존성의 고지를 확인합니다.

## Rust API의 직접 의존성

Cargo.lock과 `cargo metadata --locked`의 패키지 메타데이터를 확인했습니다.
외부 소스는 이 저장소에 vendoring하지 않습니다.

| 구성 요소 | 잠금 버전 | 라이선스 | 출처 |
| --- | --- | --- | --- |
| axum | 0.8.9 | MIT | [tokio-rs/axum](https://github.com/tokio-rs/axum) |
| hmac | 0.13.0 | MIT OR Apache-2.0 | [RustCrypto/MACs](https://github.com/RustCrypto/MACs) |
| http-body | 1.1.0 | MIT | [hyperium/http-body](https://github.com/hyperium/http-body) |
| jsonwebtoken | 12.0.0 | MIT | [Keats/jsonwebtoken](https://github.com/Keats/jsonwebtoken) |
| reqwest | 0.13.5 | MIT OR Apache-2.0 | [seanmonstar/reqwest](https://github.com/seanmonstar/reqwest) |
| sentry | 0.49.6 | MIT | [getsentry/sentry-rust](https://github.com/getsentry/sentry-rust) |
| serde | 1.0.229 | MIT OR Apache-2.0 | [serde-rs/serde](https://github.com/serde-rs/serde) |
| serde_json | 1.0.154 | MIT OR Apache-2.0 | [serde-rs/json](https://github.com/serde-rs/json) |
| sha2 | 0.11.1 | MIT OR Apache-2.0 | [RustCrypto/hashes](https://github.com/RustCrypto/hashes) |
| sqlx | 0.9.1 | MIT OR Apache-2.0 | [launchbadge/sqlx](https://github.com/launchbadge/sqlx) |
| tokio | 1.54.1 | MIT | [tokio-rs/tokio](https://github.com/tokio-rs/tokio) |
| tracing / tracing-subscriber | 0.1.44 / 0.3.23 | MIT | [tokio-rs/tracing](https://github.com/tokio-rs/tracing) |
| unicode-normalization | 0.1.25 | MIT OR Apache-2.0 | [unicode-rs/unicode-normalization](https://github.com/unicode-rs/unicode-normalization) |
| utoipa | 6.0.0 | MIT OR Apache-2.0 | [juhaku/utoipa](https://github.com/juhaku/utoipa) |
| http-body-util / tower (개발용) | 0.1.5 / 0.5.3 | MIT | [hyperium/http-body](https://github.com/hyperium/http-body), [tower-rs/tower](https://github.com/tower-rs/tower) |

## Android의 직접 의존성과 빌드 도구

버전 기준 파일은 `apps/android/gradle/libs.versions.toml`입니다.
아래 링크는 원래 라이선스 확인 위치입니다. 전이 의존성 전체의 고지를 완료한 목록은 아닙니다.

| 구성 요소 | 버전 | 조건과 출처 |
| --- | --- | --- |
| AndroidX Activity / Lifecycle / Compose / Room / Test | Activity 1.12.4, Lifecycle 2.10.0, Compose BOM 2026.09.00, Room 2.8.5, Test JUnit 1.3.0 / Runner 1.7.0 | Apache-2.0. [AndroidX 고지](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt) |
| Retrofit / Gson converter | 3.0.0 | Apache-2.0. [Retrofit LICENSE](https://github.com/square/retrofit/blob/trunk/LICENSE.txt) |
| Firebase Crashlytics (BoM) / Crashlytics Gradle 플러그인 | BoM 35.1.0(Crashlytics 21.0.1) / 3.0.8 | Apache-2.0(두 Maven POM 기준). [firebase-android-sdk LICENSE](https://github.com/firebase/firebase-android-sdk/blob/main/LICENSE). 앱은 Crashlytics와 그 전이 의존성만 연결합니다. Analytics는 연결하지 않습니다. |
| OkHttp | 5.5.1 | Apache-2.0. [OkHttp LICENSE](https://github.com/square/okhttp/blob/parent-5.5.1/LICENSE.txt) |
| supabase-kt Auth (`auth-kt`) | 3.9.0 | MIT(Maven POM 기준). [supabase-kt LICENSE](https://github.com/supabase-community/supabase-kt/blob/master/LICENSE). Auth 모듈만 연결합니다. Postgrest·Realtime·Storage는 연결하지 않습니다. |
| Ktor client OkHttp 엔진 | 3.6.0 | Apache-2.0(Maven POM 기준). [Ktor LICENSE](https://github.com/ktorio/ktor/blob/main/LICENSE) |
| Kotlin | 2.4.21 | Apache-2.0. [Kotlin 라이선스](https://github.com/JetBrains/kotlin/blob/v2.4.21/license/LICENSE.txt) |
| KSP | 2.3.12 | Apache-2.0. [KSP LICENSE](https://github.com/google/ksp/blob/main/LICENSE) |
| Android Gradle Plugin | 9.4.1 | Apache-2.0. [Android 빌드 도구 고지](https://android.googlesource.com/platform/tools/base/+/refs/heads/mirror-goog-studio-main/NOTICE) |
| JUnit (테스트용) | 4.13.2 | EPL-1.0. [JUnit LICENSE](https://github.com/junit-team/junit4/blob/r4.13.2/LICENSE-junit.txt) |

## 이미지·음악·폰트

현재 추적된 저장소 파일에는 제3자 이미지·음악·폰트 원본이 없습니다. `docs/research/fixtures/oauth-decision-ios.jpg`는 자체 iOS 앱 화면을 캡처한 연구 기록입니다.
시스템 글꼴이나 SDK 사용 권한을 자체 코드의 권리로 주장하지 않습니다.
새 에셋을 추가할 때 원본 출처, 권리자, 라이선스, 원본 공개 허용 여부와 배포 고지를 함께 기록합니다.

## 앱 안의 고지

앱의 `목표` > `AI와 내 정보` > `오픈소스 라이선스`에서 고지 원문을 보입니다. `AI와 내 정보`는 서버 AI를 켠 앱에만 있으므로, 서버 AI를 끈 채 배포하려면 이 화면을 여는 자리를 따로 만듭니다.

- iOS: `apps/ios/Resources/ThirdPartyNotices.txt`. 연결한 제품이 실제로 쓰는 패키지를 각 `Package.swift`의 잠긴 커밋에서 확인했습니다(2027-01-02). `Package.resolved`에 있지만 앱에 들어가지 않는 패키지는 `scripts/test_third_party_notices.py`에 적습니다. 이 테스트가 새로 들어온 패키지를 알립니다.
- Android: `apps/android/app/src/main/res/raw/third_party_notices.txt`. `gradle/verification-metadata.xml`에서 앱이 실행할 때 쓰는 라이브러리를 골랐습니다. 출시 빌드의 `releaseRuntimeClasspath`와는 아직 대조하지 않았습니다. Google Play services는 AAR 안에 든 고지도 확인해야 합니다.

의존성을 더하거나 빼면 이 파일도 함께 고칩니다.

## 출시 전 확인

출시 빌드가 사용하는 전이 의존성, 엔진·SDK와 포함 에셋을 다시 확인합니다.
각 라이선스가 요구하는 저작권 고지, 라이선스 전문, NOTICE와 필요한 소스 제공을 실제 배포물에 포함합니다.
이 문서의 링크만으로 배포물의 고지 의무를 충족했다고 보고하지 않습니다.
