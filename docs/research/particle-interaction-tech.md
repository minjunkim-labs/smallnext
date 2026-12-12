# iOS·Android 파티클 인터랙션 구현 방식 조사

- 조사 티켓: [Issue #526](https://github.com/minjunkim-labs/smallnext/issues/526), 지도: [Issue #525](https://github.com/minjunkim-labs/smallnext/issues/525)
- 확인일: **2026-12-13**. 아래 공식 문서는 모두 이 날짜에 확인했습니다.
- 범위: 구현 방식 비교만 합니다. 구현하지 않고 시안도 만들지 않습니다.
- 증거 구분: **공식**은 Apple·Android 개발자 문서와 라이선스 파일입니다. **제3자**는 블로그·이슈의 측정으로 공식 근거가 아닙니다. **미확인**은 이번 조사에서 확인하지 못한 내용입니다.

## 결론

- iOS는 SwiftUI `Canvas`와 `TimelineView(.animation)`로 직접 그리는 방식을 권합니다. 새 의존성이 없고 최소 판(iOS 17)에서 쓸 수 있습니다.
- Android는 Compose `Canvas`와 `withFrameNanos`로 직접 그리는 방식을 권합니다. 새 의존성이 없고 최소 판(minSdk 26)에서 쓸 수 있습니다.
- AGSL `RuntimeShader`는 API 33 이상이라 minSdk 26에서 기본 방식이 될 수 없습니다. 있으면 좋은 효과(발광 등)에만 씁니다.
- 두 앱을 같은 모양으로 만드는 방법은 같은 시뮬레이션 식을 두 언어로 옮기는 것입니다. 라이브러리를 맞추는 방법은 아닙니다.
- 햅틱은 같은 느낌이 아니라 같은 뜻을 목표로 합니다. 기기마다 하드웨어가 달라 같은 느낌을 보장할 수 없습니다.
- 입자 수 한계와 배터리·발열은 공식 수치가 없습니다. 기준 기기로 직접 재야 합니다.

## 현재 앱의 기준

| 항목 | 값 | 출처 |
| --- | --- | --- |
| iOS 최소 판 | 17.0 | `apps/ios/Smallnext.xcodeproj/project.pbxproj`의 `IPHONEOS_DEPLOYMENT_TARGET`, `apps/ios/project.yml`, `Package.swift`의 `.iOS(.v17)` |
| iOS UI | SwiftUI, Swift 6.0 | `apps/ios/project.yml` |
| Android minSdk | 26 (targetSdk 36) | `apps/android/app/build.gradle.kts` |
| Android UI | Jetpack Compose (BOM 2026.12.00), Kotlin 2.4.21, AGP 9.5.3 | `apps/android/gradle/libs.versions.toml` |
| 모션 감소 구현 | iOS `accessibilityReduceMotion`, Android `ValueAnimator.areAnimatorsEnabled()` | `CoreFlowView.swift`, `CoreFlowScreen.kt` |
| 햅틱 구현 | 없음. `docs/DESIGN.md` 모션 표만 완료 때 "햅틱 한 번"을 요구합니다 | 코드 검색 결과 |
| `VIBRATE` 권한 | 없음 | `AndroidManifest.xml` 검색 결과 |

## 파티클 그리기 방식 비교

### iOS

| 방식 | 최소 판 | 입자 수·성능 | 접근성 | 의존성 | 판단 |
| --- | --- | --- | --- | --- | --- |
| SwiftUI `Canvas` + `TimelineView` | iOS 15 (공식) | 공식 수치 없음. 제3자 글은 iPhone 14 Pro와 15 Pro에서 단순 도형 500~800개가 60fps라고 하나 측정 방법이 없습니다 | `Canvas`는 개별 요소의 접근성과 상호작용을 지원하지 않습니다(공식). 장식 층을 읽기에서 빼기 쉽습니다 | 없음 | 권장 |
| SpriteKit `SpriteView` + `SKEmitterNode` | iOS 14 (공식) | 공식 수치 없음. 입자는 emitter가 소유해 앱이 접근할 수 없습니다(공식) | `SpriteView`는 SpriteKit 장면을 그리는 뷰입니다. 장식 층 처리는 `accessibilityHidden`을 쓰면 됩니다 | 없음(시스템 프레임워크) | 차선. 장면 수명 주기를 따로 관리해야 합니다 |
| Metal `MTKView` | iOS 9 (공식) | 공식 수치 없음. 제3자 측정은 Mac(M1)이라 iPhone에 쓸 수 없습니다 | SwiftUI에서 쓰려면 `UIViewRepresentable`로 감싸야 합니다(이 항목은 일반 지식이고 이번에 문서로 확인하지 않았습니다) | 없음 | 상향 수단. 기준 기기에서 `Canvas`가 모자랄 때만 |
| `CAEmitterLayer` | iOS 5 (공식) | 공식 수치 없음 | UIKit 레이어라 SwiftUI에 `UIViewRepresentable`로 붙여야 합니다(일반 지식, 미확인) | 없음 | 비권장. 실행 중 입자를 한 점에서 계속 내는 데 맞고, 완료 폭발의 정확한 연출을 맞추기 어렵습니다(판단) |
| Vortex(오픈소스) | README 기준 iOS 15 | 제작자의 설명이 "high-performance"이고 수치는 없습니다 | 확인하지 않았습니다 | MIT | 비권장. 자체 `Canvas` 구현으로 충분합니다 |

공식 문서가 직접 말하는 `Canvas`의 성격은 이렇습니다.

- 개별 요소의 상호작용·접근성이 없습니다.
- 동적인 복잡한 그림에서 성능이 더 좋을 수 있습니다.
- `TimelineView`는 일정에 맞춰 다시 그립니다. `cadence`로 불필요한 세부를 줄일 수 있습니다.

### Android

| 방식 | 최소 판 | 입자 수·성능 | 접근성 | 의존성 | 판단 |
| --- | --- | --- | --- | --- | --- |
| Compose `Canvas` + `withFrameNanos` | minSdk 26에서 사용 가능(Compose 자체가 이 범위를 지원하는 것은 앱이 이미 빌드되는 사실로 확인) | Android 공식 수치 없음. 제3자: Compose **Desktop**에서 사각형 1만 개까지 60fps(Android 아님). 상태 객체를 입자마다 두면 느려진다는 Compose 팀 코멘트가 있습니다 | `Canvas`의 의미 트리 처리는 이번에 문서로 확인하지 않았습니다. 장식 층은 `clearAndSetSemantics {}`로 비우는 것이 일반적입니다(미확인) | 없음 | 권장 |
| AGSL `RuntimeShader` | **API 33** (공식) | 공식 수치 없음. 단일 프래그먼트 셰이더로 합쳐 GPU에서 돕니다(공식) | 위와 같음 | 없음 | 기본 방식 불가. API 26~32 기기가 쓸 수 없고 Compose 문서가 "API 검사와 대체를 넣으라"고 합니다(공식) |
| OpenGL ES / Vulkan | 미확인 | 미확인 | 별도 Surface가 필요하다고 알려져 있으나 확인하지 않았습니다 | 없음 | 비권장(판단). 이번에 조사하지 않았습니다 |
| Konfetti(`konfetti-compose`) | README 기준 min API 21 | 수치 없음 | 확인하지 않았습니다 | ISC | 비권장. 색종이 한 종류에 맞춰져 있어 iOS와 모양을 맞추기 어렵습니다 |
| Lottie(`lottie-compose` 등) | 확인하지 않았습니다 | 확인하지 않았습니다 | 확인하지 않았습니다 | Apache-2.0 | 후보 아님. 정해진 연출 한 벌을 두 플랫폼에서 같게 재생하는 장점은 있으나, 입력에 따라 변하는 입자는 어렵습니다(판단). 이번에 조사하지 않았습니다 |

Android에서 제3자가 권하는 최적화(미검증, 후보로만 기록):

- 입자 상태를 `FloatArray` 하나로 두고 프레임마다 값을 바꿔 쓴다.
- 입자마다 `MutableState`를 두지 않고 프레임 번호 하나로 다시 그린다.
- 그리기 단계에서만 상태를 읽어 재구성(recomposition)을 피한다.
- 긴 목록의 `drawCircle` 대신 `nativeCanvas.drawPoints`를 쓴다.

## 입자 수와 프레임률

- **공식 수치는 없습니다.** Apple과 Android 문서에 "몇 개까지 60fps"는 없습니다.
- 제3자 수치는 서로 어긋나고 조건이 불명확합니다.
  - iPhone 8에서 원 1,024개가 CPU 50%라는 질문(2021, iOS 15 초기, 답 없음).
  - iPhone 14 Pro에서 500~800개 60fps, 1,200개 이상이면 구형에서 끊김(블로그, 측정 방법 없음).
  - 색종이 약 30개, 100개 이상은 SpriteKit 권장(블로그).
  - 일부 글은 `TimelineView(.animation)`이 iOS 17부터 안정적이라 하나, Apple 문서는 iOS 15부터 제공한다고만 적습니다. 이 주장은 확인하지 못했습니다.
- **120fps 수치는 없습니다.** 프레임 예산이 8.3ms로 절반이 된다는 계산만 가능합니다.
- 완료·더 작게·AI 대기 연출이 수십~수백 개 입자라면 두 방식 모두 여유가 있을 가능성이 높으나(판단), 기준 기기 실측 전에는 단정하지 않습니다.
- 지도의 미결정 항목("성능을 판단할 기준 기기와 측정 방법")은 이 조사로 풀리지 않습니다. 공식 기준이 없어서 소유자가 기준 기기를 정하고 직접 재야 합니다.

## 배터리·발열

- 공식 정량 자료는 찾지 못했습니다.
- 확인한 신호 API:
  - iOS: `ProcessInfo.isLowPowerModeEnabled`(iOS 9, 공식). 켜져 있으면 앱이 활동을 줄이라고 안내합니다.
  - iOS: `ProcessInfo.thermalState`는 문서 데이터를 가져오지 못해 확인하지 못했습니다.
  - Android: `PowerManager.getCurrentThermalStatus()`와 `addThermalStatusListener`(공식 문서에 존재, API 29 이상으로 알고 있으나 이번에 수치를 확인하지 못했습니다).
- 설계 원칙(판단): 입자가 없을 때 프레임 구동을 멈춥니다. `TimelineView`를 계층에서 빼거나 `withFrameNanos` 루프를 취소합니다. 저전력·발열 신호에서는 입자 수를 줄입니다.

## 화면 읽기·모션 감소와 공존

| 항목 | iOS | Android |
| --- | --- | --- |
| 모션 감소 신호 | SwiftUI `accessibilityReduceMotion`(iOS 13, 공식). 켜지면 큰 애니메이션, 특히 3차원 느낌을 피하라고 합니다. UIKit은 `UIAccessibility.isReduceMotionEnabled` | 전용 설정이 없습니다. 앱이 이미 `ValueAnimator.areAnimatorsEnabled()`(공식)를 씁니다. "애니메이션 제거"가 켜진 경우를 뜻합니다 |
| 직접 그린 프레임 루프 | `TimelineView`는 신호를 자동으로 따르지 않습니다. 앱이 `reduceMotion`을 읽어 분기해야 합니다(판단) | `withFrameNanos` 루프도 애니메이터 배율을 자동으로 따르지 않을 가능성이 높습니다(판단, 미확인). 앱이 신호를 읽어 분기해야 합니다 |
| 장식 층 읽기 제외 | `accessibilityHidden(_:)`(iOS 14, 공식) | `clearAndSetSemantics {}` 또는 동등한 처리(미확인) |
| 의미 전달 | 문구 `하나 끝났어요.`가 의미를 전하고 파티클은 장식으로 둡니다. `DESIGN.md`의 모션 표와 같은 원칙입니다 | 같음 |

- 접근성 도구 층(VoiceOver·TalkBack)과 파티클 층은 분리합니다. 파티클 층은 읽기에서 빼고 터치를 받지 않게 합니다.
- 모션 감소에서는 파티클 없이 같은 뜻을 전합니다. 이 바닥선은 두 방식 모두 앱 코드의 분기로 지킵니다.
- TalkBack·VoiceOver에서 실제로 포커스가 방해받는지는 이번에 기기로 확인하지 못했습니다.

## 두 플랫폼의 시각 일치 비용

- 방식이 다른 라이브러리를 맞추면 모양이 갈립니다. SpriteKit과 Compose `Canvas`는 렌더 경로가 다릅니다.
- 권하는 방법: 입자를 시간의 순수 함수로 정의합니다.
  - 입력: 시드, 시작 시각, 설정(개수, 속도 범위, 수명, 중력, 색).
  - 출력: 시각 `t`의 위치·크기·투명도.
  - 두 앱이 같은 식과 같은 난수 생성기(예: SplitMix64)를 구현하면 같은 시드에서 같은 장면이 나옵니다.
- 이 방식의 이점: 상태를 입자마다 갱신하지 않아 변경이 적고, 프레임이 떨어져도 모양이 어긋나지 않으며, 시드 고정 화면 비교로 두 앱의 일치를 검사할 수 있습니다.
- 한계: 텍스트 렌더링·안티앨리어싱·색 공간 차이로 픽셀 단위로 같지는 않습니다. "같은 경험"의 수준은 소유자가 시안으로 판단해야 합니다.
- 구현 비용 추정(판단): 시뮬레이션 식 한 벌 + 플랫폼별 그리기 어댑터 두 개입니다. 새 라이브러리는 필요 없습니다.

## 새 의존성과 라이선스

권장안에는 새 의존성이 없습니다. 후보 라이브러리의 라이선스는 GitHub API로 2026-12-13에 확인했습니다.

| 라이브러리 | 라이선스 | 비고 |
| --- | --- | --- |
| Vortex (twostraws/Vortex) | MIT | 마지막 push 2026-11-25 |
| Konfetti (DanielMartinus/Konfetti) | ISC | 마지막 push 2026-11-24 |
| lottie-ios, lottie-android (airbnb) | Apache-2.0 | lottie-android 마지막 push 2026-02-15 |

- 의존성을 추가하면 `THIRD_PARTY_NOTICES.md`에 올려야 합니다(저장소 길잡이의 권리·외부 자산 규칙).
- 다른 제품의 코드·자산·고유 연출을 복제하지 않는다는 지도의 규칙도 적용됩니다.

## 햅틱

### iOS

| API | 최소 판 | 특징 |
| --- | --- | --- |
| SwiftUI `sensoryFeedback(_:trigger:)` | iOS 17 (공식) | 값이 바뀔 때 피드백을 재생합니다. `.success`는 "작업·행동 완료"를 뜻하며 iOS와 watchOS에서만 재생합니다. `.impact(weight:intensity:)` 등은 플랫폼에 따라 무게·세기 차이를 구분하지 않을 수 있습니다 |
| `UIImpactFeedbackGenerator` 등 | iOS 10 (공식) | 충돌 같은 물리 충격을 흉내 냅니다 |
| Core Haptics | iOS 13 (공식) | 순간(transient)과 지속(continuous) 이벤트를 조합해 사용자 정의 패턴을 만듭니다. iPad·iPod touch·Vision Pro 등 일부 기기는 햅틱을 지원하지 않아 `CHHapticEngine.capabilitiesForHardware()`로 확인해야 합니다. 엔진 중단·재시작을 앱이 다뤄야 합니다 |

앱의 최소 판이 iOS 17이므로 `sensoryFeedback`을 바로 쓸 수 있습니다.

### Android

| API | 최소 판 | 특징 |
| --- | --- | --- |
| `View.performHapticFeedback` + `HapticFeedbackConstants` (Compose `LocalHapticFeedback`) | 상수마다 다릅니다 | 권한이 필요 없고 사용자의 터치 피드백 설정을 따릅니다. 대체 처리가 필요 없습니다(공식). Compose의 `HapticFeedbackType.Confirm`·`Reject`는 compose-ui 1.8.0부터입니다(공식). `HapticFeedbackConstants.CONFIRM`·`REJECT`는 값만 확인했고 도입 API는 이번에 확인하지 못했습니다(API 30으로 알고 있음) |
| 미리 정의된 `VibrationEffect` | Android 10 이상(공식 표) | 기기에 최적화 구현이 없으면 플랫폼 기본으로 대체됩니다 |
| `VibrationEffect.Composition`(primitives) | Android 11 이상(공식 표) | 자동 대체가 없습니다. 하나라도 미지원이면 전체가 재생되지 않으므로 `areAllPrimitivesSupported`로 확인해야 합니다. 원시 요소별 확인은 Android 12(API 31)부터 정확하고, Android 11은 모두 TRUE를 돌려줍니다(공식) |
| 파형(`createWaveform`) | 모든 minSdk 26 기기 | 진폭 제어가 없는 기기는 0이 아닌 진폭을 100%로 올립니다. `hasAmplitudeControl()`로 확인하라고 합니다(공식). `VIBRATE` 권한이 필요합니다(공식) |
| Android 16(26Q4) 신규 effect composition·envelope | Android 16 이상 | 자동 대체가 있습니다. 단 최소 판 26을 넘으므로 일부 기기에서만 씁니다 |

### 얼마나 비슷하게 느껴지는가

- 같은 뜻은 맞출 수 있습니다. 완료는 iOS `.success`와 Android `CONFIRM`처럼 의미가 같은 상수를 짝짓습니다.
- 같은 느낌은 보장할 수 없습니다. iOS는 Taptic Engine 한 종류이고 Core Haptics로 세기·날카로움을 연속으로 조절합니다. Android는 기기마다 액추에이터와 진폭 제어 지원이 다르고, 공식 문서도 기기별 지원 확인과 대체 처리를 요구합니다.
- 권장(판단): 의미 상수(`sensoryFeedback`, `HapticFeedbackConstants`)로 시작합니다. 세부 패턴이 필요하면 iOS는 Core Haptics, Android는 `VibrationEffect` primitives를 지원 확인 뒤에 씁니다. 지도에는 "순간별 햅틱 패턴의 세부 값은 네이티브 시안에서 정한다"가 이미 있습니다. 이 조사는 그 결정을 바꾸지 않습니다.
- 햅틱이 없는 기기(iPad, 진동 모터 없는 기기)는 시각·문구만으로 같은 뜻이 전해져야 합니다.
- 모션 감소와 햅틱의 관계는 `DESIGN.md`가 이미 정합니다. 완료 햅틱은 모션 감소에서도 그대로 둡니다.

## 확인하지 못한 것

- 입자 수 한계(60·120fps)의 공식 수치. 제3자 수치만 있고 조건이 불명확합니다.
- Android 실기기에서 Compose `Canvas` 입자 성능. 인용한 Compose 측정은 Desktop입니다.
- 배터리·발열의 정량 값. Android 열 상태 API의 최소 판(API 29)과 iOS `thermalState` 문서는 이번에 직접 확인하지 못했습니다.
- Compose `Canvas`의 TalkBack 의미 트리 동작, 직접 만든 프레임 루프가 애니메이터 배율을 따르는지 여부.
- OpenGL ES·Vulkan, Lottie의 입자 표현력과 접근성, `CAEmitterLayer`·Metal을 SwiftUI에서 쓸 때의 접근성 세부.
- `HapticFeedbackConstants.CONFIRM`·`REJECT`의 도입 API 수준과, 기기별 햅틱 지원 비율.
- 실제 기기에서 VoiceOver·TalkBack과 파티클을 함께 켠 동작.

## 출처

- Apple 문서(2026-12-13 확인): [Canvas](https://developer.apple.com/documentation/swiftui/canvas), [TimelineView](https://developer.apple.com/documentation/swiftui/timelineview), [sensoryFeedback](https://developer.apple.com/documentation/swiftui/view/sensoryfeedback(_:trigger:)), [SensoryFeedback](https://developer.apple.com/documentation/swiftui/sensoryfeedback), [SpriteView](https://developer.apple.com/documentation/spritekit/spriteview), [SKEmitterNode](https://developer.apple.com/documentation/spritekit/skemitternode), [CAEmitterLayer](https://developer.apple.com/documentation/quartzcore/caemitterlayer), [MTKView](https://developer.apple.com/documentation/metalkit/mtkview), [Core Haptics](https://developer.apple.com/documentation/corehaptics), [Preparing your app to play haptics](https://developer.apple.com/documentation/corehaptics/preparing-your-app-to-play-haptics), [UIImpactFeedbackGenerator](https://developer.apple.com/documentation/uikit/uiimpactfeedbackgenerator), [accessibilityReduceMotion](https://developer.apple.com/documentation/swiftui/environmentvalues/accessibilityreducemotion), [accessibilityHidden](https://developer.apple.com/documentation/swiftui/view/accessibilityhidden(_:)), [isLowPowerModeEnabled](https://developer.apple.com/documentation/foundation/processinfo/islowpowermodeenabled)
- Android 문서(2026-12-13 확인): [AGSL](https://developer.android.com/develop/ui/views/graphics/agsl), [Compose 브러시와 RuntimeShader](https://developer.android.com/develop/ui/compose/graphics/draw/brush), [Haptics APIs](https://developer.android.com/develop/ui/views/haptics/haptics-apis), [맞춤 햅틱 효과](https://developer.android.com/develop/ui/views/haptics/custom-haptic-effects), [HapticFeedbackConstants](https://developer.android.com/reference/android/view/HapticFeedbackConstants), [HapticFeedbackType](https://developer.android.com/reference/kotlin/androidx/compose/ui/hapticfeedback/HapticFeedbackType), [ValueAnimator](https://developer.android.com/reference/android/animation/ValueAnimator), [PowerManager](https://developer.android.com/reference/android/os/PowerManager)
- 라이선스·README: [Vortex](https://github.com/twostraws/Vortex), [Konfetti](https://github.com/DanielMartinus/Konfetti), [lottie-ios](https://github.com/airbnb/lottie-ios), [lottie-android](https://github.com/airbnb/lottie-android)
- 제3자(공식 근거 아님): [Soarias Canvas 파티클 글](https://soarias.com/swiftui/how-to-implement-particle-effect/), [Codalas 색종이 글](https://www.codalas.com/en/2602/swiftui-confetti-physics-animation), [Stack Overflow Canvas 성능 질문](https://stackoverflow.com/questions/68964585/ios-15-swiftui-canvas-timelineview-terrible-performance), [Compose Desktop 렌더링 측정](https://dev.to/gz_k/jetpack-compose-desktop-rendering-performances-4992), [compose-multiplatform 이슈 #2005](https://github.com/JetBrains/compose-multiplatform/issues/2005)
