# 모션 줄이기와 접근성 기준에서 파티클이 지킬 것

- 조사 티켓: [Issue #527](https://github.com/minjunkim-labs/smallnext/issues/527), 지도 [Issue #525](https://github.com/minjunkim-labs/smallnext/issues/525)
- 확인일: **2026-12-13**. 아래 출처는 모두 이날 직접 읽었습니다.
- 범위: iOS·Android의 모션 설정, WCAG, 전정 장애 권고, Apple HIG·Material 3, 스크린리더 안내, 햅틱, 기존 앱 코드.
- 상태: 조사 기록입니다. 시안·`DESIGN.md`를 바꾸지 않았고 구현하지 않았습니다.
- 증거의 구분: **사실**은 아래 출처에 쓰인 내용입니다. **해석**은 출처에서 이 앱으로 옮긴 추론입니다. 실기기에서 확인하지 않았습니다.

## 출처

| ID | 출처 |
| --- | --- |
| A1 | [Apple HIG: Motion](https://developer.apple.com/design/human-interface-guidelines/motion) |
| A2 | [Apple HIG: Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility) |
| A3 | [Apple HIG: Playing haptics](https://developer.apple.com/design/human-interface-guidelines/playing-haptics) |
| A4 | Apple 개발자 문서: [`accessibilityReduceMotion`](https://developer.apple.com/documentation/swiftui/environmentvalues/accessibilityreducemotion), [`UIAccessibility.isReduceMotionEnabled`](https://developer.apple.com/documentation/uikit/uiaccessibility/isreducemotionenabled), [`prefersCrossFadeTransitions`](https://developer.apple.com/documentation/uikit/uiaccessibility/prefersCrossFadeTransitions), [`isReduceTransparencyEnabled`](https://developer.apple.com/documentation/uikit/uiaccessibility/isreducetransparencyenabled) |
| A5 | Apple 개발자 문서: [`AccessibilityNotification.Announcement`](https://developer.apple.com/documentation/accessibility/accessibilitynotification/announcement), [`UIAccessibility.Notification.announcement`](https://developer.apple.com/documentation/uikit/uiaccessibility/notification/announcement), [`announcementDidFinishNotification`](https://developer.apple.com/documentation/uikit/uiaccessibility/announcementdidfinishnotification), [`isVoiceOverRunning`](https://developer.apple.com/documentation/uikit/uiaccessibility/isvoiceoverrunning) |
| A6 | Apple 개발자 문서: [`UIFeedbackGenerator`](https://developer.apple.com/documentation/uikit/uifeedbackgenerator), [`sensoryFeedback`](https://developer.apple.com/documentation/swiftui/sensoryfeedback) |
| G1 | Android 레퍼런스: [`ValueAnimator.areAnimatorsEnabled()`](https://developer.android.com/reference/android/animation/ValueAnimator#areAnimatorsEnabled()) |
| G2 | Android 레퍼런스: [`Settings.Global.ANIMATOR_DURATION_SCALE`](https://developer.android.com/reference/android/provider/Settings.Global#ANIMATOR_DURATION_SCALE) |
| G3 | androidx 소스: [`MotionDurationScale.kt`](https://github.com/androidx/androidx/blob/androidx-main/compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/MotionDurationScale.kt), [`WindowRecomposer.android.kt`](https://github.com/androidx/androidx/blob/androidx-main/compose/ui/ui/src/androidMain/kotlin/androidx/compose/ui/platform/WindowRecomposer.android.kt) |
| G4 | Android 레퍼런스: [`View.announceForAccessibility`](https://developer.android.com/reference/android/view/View#announceForAccessibility(java.lang.CharSequence)), [`AccessibilityManager.isTouchExplorationEnabled`](https://developer.android.com/reference/android/view/accessibility/AccessibilityManager#isTouchExplorationEnabled()) |
| G5 | [Compose 접근성 시맨틱](https://developer.android.com/develop/ui/compose/accessibility/semantics)의 `liveRegion` 설명 |
| G6 | Android 레퍼런스: [`View.performHapticFeedback`](https://developer.android.com/reference/android/view/View#performHapticFeedback(int)), [`HapticFeedbackConstants`](https://developer.android.com/reference/android/view/HapticFeedbackConstants), [`Settings.System.HAPTIC_FEEDBACK_ENABLED`](https://developer.android.com/reference/android/provider/Settings.System#HAPTIC_FEEDBACK_ENABLED), Compose [`HapticFeedbackType`](https://developer.android.com/reference/kotlin/androidx/compose/ui/hapticfeedback/HapticFeedbackType) |
| G7 | [Android Accessibility Help: 텍스트·화면 설정](https://support.google.com/accessibility/android/answer/11183305) (Remove animations) |
| M1 | [Material 3: Transitions](https://m3.material.io/styles/motion/transitions/applying-transitions) (Follows accessibility settings) |
| W1 | [WCAG 2.2 SC 2.3.1 해설](https://www.w3.org/WAI/WCAG22/Understanding/three-flashes-or-below-threshold.html)과 [WCAG 2.2 본문](https://www.w3.org/TR/WCAG22/)의 "general flash and red flash thresholds" 정의 |
| W2 | [WCAG 2.2 SC 2.3.3 해설](https://www.w3.org/WAI/WCAG22/Understanding/animation-from-interactions.html) |
| W3 | [WCAG 2.2 SC 2.2.2 해설](https://www.w3.org/WAI/WCAG22/Understanding/pause-stop-hide.html) |
| W4 | [WCAG2ICT 2.2](https://www.w3.org/TR/wcag2ict-22/) (WCAG를 웹이 아닌 소프트웨어에 적용하는 W3C 안내) |
| C1 | 이 저장소 코드: `apps/ios/Sources/CoreFlowView.swift`, `apps/android/app/src/main/java/dev/smallnext/app/progress/CoreFlowScreen.kt`, `docs/DESIGN.md` 모션 표 |

## 플랫폼이 알려 주는 것

### iOS

- `Reduce Motion`이 켜지면 SwiftUI `accessibilityReduceMotion`이 `true`입니다. Apple은 "큰 애니메이션, 특히 3차원을 흉내 내는 것을 피하라"고 씁니다. (A4)
- UIKit은 `UIAccessibility.isReduceMotionEnabled`로 같은 설정을 줍니다. `prefersCrossFadeTransitions`는 Reduce Motion과 `Prefer Cross-Fade Transitions`가 둘 다 켜졌는지 알려 줍니다. `isReduceTransparencyEnabled`는 별도 설정입니다. (A4)
- Reduce Motion에서 HIG가 권하는 방법은 다음과 같습니다. 자동·반복 애니메이션과 확대·축소·주변부 움직임을 줄입니다. 스프링의 튕김을 줄입니다. 제스처를 그대로 따라가게 합니다. z축 깊이 변화 애니메이션을 피합니다. x·y·z축 전환을 페이드로 바꿉니다. 블러로 들어가고 나오는 애니메이션을 피합니다. (A2)
- HIG는 빠르게 움직이거나 깜박이는 애니메이션이 지나치면 어지러움과 간질 발작까지 일으킬 수 있다고 씁니다. (A2)
- HIG는 동영상의 깜박이는 빛을 줄이는 `Dim Flashing Lights` 설정을 따르라고도 씁니다. 이 설정은 동영상 재생에 관한 말입니다. 앱이 직접 그리는 효과에 적용된다는 말은 없습니다. (A2)

### Android

- 사용자는 `설정 > 접근성 > 색상 및 모션 > 애니메이션 삭제(Remove animations)`를 켤 수 있습니다. (G7) Google 도움말은 이 설정이 정확히 무엇을 바꾸는지 쓰지 않습니다.
- `Settings.Global.ANIMATOR_DURATION_SCALE`은 Animator 기반 애니메이션의 시작 지연과 길이를 곱하는 배율입니다. 기본값은 1.0이고 0이면 애니메이션이 곧바로 끝납니다. (G2)
- `ValueAnimator.areAnimatorsEnabled()`는 시스템 전체의 Animator 사용 여부입니다. 개발자 옵션에서 배율을 0으로 두거나 절전 모드가 켜지면 `false`입니다. 문서는 "애니메이션이 꺼졌을 때 다른 경험을 보여 주려면 이 값을 쓸 수 있다"고 씁니다. (G1)
- Compose는 `WindowRecomposer`에서 `ANIMATOR_DURATION_SCALE`을 읽고 `ContentObserver`로 바뀜을 따라갑니다. 이 값은 `MotionDurationScale`로 코루틴 컨텍스트에 들어갑니다. 배율이 0이면 모션이 다음 프레임 콜백에서 끝나고, 아니면 길이에 곱해집니다. (G3)
- `AccessibilityManager.isTouchExplorationEnabled()` 문서는 "접근성 상태에 따라 UI나 앱 동작을 바꾸지 말라"고 씁니다. 같은 코드 경로를 쓰고 접근성 서비스에 동작(action)을 노출하라는 뜻입니다. (G4)

## 규칙 목록: 파티클 인터랙션이 지킬 것

각 규칙 끝의 괄호는 출처입니다. "해석"은 출처의 문장을 이 앱에 옮긴 것입니다.

### 모션 줄이기

1. **iOS는 `accessibilityReduceMotion`, Android는 애니메이션 배율을 따른다.** 두 설정 중 하나가 모션을 줄이는 쪽이면 파티클을 그리지 않는다. (A4, G1, G2)
2. **파티클은 기본값이 아닌 선택 효과다.** 파티클 없이도 모든 정보와 동작이 같아야 한다. 모션을 중요한 정보의 유일한 전달 수단으로 쓰지 않는다. (A1, W2: 필수가 아닌 모션은 끌 수 있어야 한다)
3. **모션 줄이기에서 큰 이동·확대·회전·튕김·깊이·블러를 쓰지 않는다.** 대신 페이드나 즉시 교체를 쓴다. 가볍게 흩어지는 입자도 "주변부 움직임·큰 움직임"으로 보고 제거한다. (A2, M1, A4: 해석)
4. **모션 줄이기에서 장식 효과(시차, 모양 변형, 반복 애니메이션)를 끈다.** (M1, A2)
5. **Android는 애니메이션 배율 0도 모션 줄이기로 본다.** 배율 0이면 Compose의 `animateTo`·`tween`은 한 프레임에 끝난다. 그러나 `withFrameNanos` 같은 직접 만든 프레임 루프나 AGSL·Canvas 입자 루프가 이 배율을 따르는지는 확인하지 못했다. 파티클 코드는 배율을 명시적으로 읽고 0이면 시작하지 않는다. (G1, G3, 해석)
6. **설정이 세션 중에 바뀌어도 따른다.** iOS는 환경값이 바뀐다. Android는 `ContentObserver`나 `remember` 없이 효과를 시작하는 시점마다 읽는다. 지금 Android 코드는 `remember { animationsRemoved() }`로 한 번 읽는다(C1). 이 방식은 세션 중 변경을 놓친다. (G3, A4, 해석)
7. **모션 줄이기에서도 의미는 남긴다.** 상태 문구, 색·모양 변화, 햅틱은 그대로 두거나 더한다. 움직임만 뺀다. (A1, A2, M1, 해석)

### 깜박임과 시각 안전

8. **밝기 깜박임은 1초에 3번 이하로 한다.** 또는 일반 깜박임·적색 깜박임 한계 아래로 둔다. 일반 깜박임은 상대 휘도 10% 이상의 오르내림 한 쌍이고 어두운 쪽이 0.80 미만일 때를 말한다. 적색 깜박임은 포화된 빨강이 관여하는 오르내림이다. (W1)
9. **번쩍이는 면적을 작게 한다.** 동시에 깜박이는 면적이 시야 10도 안의 25%(약 0.006 스테라디안) 이하면 한계 아래다. 기준 화면 1024×768에서 341×256 픽셀에 해당한다. 휴대폰은 화면이 시야를 더 크게 채울 수 있어 이 픽셀 값을 그대로 쓰지 않는다. 입자 한 번에 화면 큰 부분이 하얗게 번쩍이게 하지 않는다. (W1)
10. **효과가 반복되거나 겹쳐도 1초 3번 규칙을 지킨다.** 연속으로 완료를 눌러 효과가 겹치면 합친 횟수로 센다. 짧은 반복 클립도 반복해서 분석하라고 W1이 쓴다. (W1, 해석)
11. **WCAG 2.3.1은 네이티브 앱에도 그대로 적용된다.** W3C의 WCAG2ICT는 이 기준을 "웹 페이지"를 "소프트웨어"로 바꿔 그대로 쓰라고 한다. (W4)

### 자동 시작·길이·취소

12. **사용자의 조작이 시작한 효과는 짧게 끝낸다.** 완료·더 작게 효과가 다음 조작을 막지 않게 한다. 사용자가 기다리지 않고 바로 다음 행동을 할 수 있어야 한다. (A1: "애니메이션이 끝나길 기다리게 하지 말라", "자주 쓰는 조작에는 모션을 피하라")
13. **스스로 시작해 5초를 넘기고 다른 내용과 함께 보이는 움직임에는 멈춤·숨김 수단을 둔다.** AI 대기 같은 자동 시작 효과가 여기에 걸릴 수 있다. 진행 표시로 꼭 필요한 움직임은 예외지만, 이 앱의 대기 효과가 예외인지는 판단하지 않았다. (W3, W4 Note 4)
14. **끝나지 않는 장식 반복(숨쉬기, 떠다니는 입자)을 두지 않는다.** 두면 규칙 13을 지켜야 한다. (W3, 해석)
15. **큰 움직임으로 위치를 옮길 때 의미가 없으면 페이드로 바꾼다.** 이 항목은 visionOS 절의 권고지만 같은 이유(전정 불편)로 읽는다. (A1: 해석)
16. **약 0.2Hz로 지속적으로 흔들리는 효과를 피한다.** 이 항목도 visionOS 절의 권고다. 폰에 같은 감도가 있다는 증거는 못 찾았다. (A1: 해석, 미확인)

### 스크린리더

17. **완료·결과 문구는 효과와 별개로 접근성 API로 한 번만 알린다.** 효과 때문에 문구를 읽는 시점이 밀리거나 겹치지 않게 한다. (A5, G5, G4)
18. **파티클 조각은 접근성 트리에서 숨긴다.** 포커스를 받지 않고 읽히지 않는다. 현재 분할 조각이 그렇게 한다(C1). (W: 4.1.2, 해석)
19. **iOS는 `AccessibilityNotification.Announcement`를 쓰고 필요하면 우선순위를 준다.** 높은 우선순위는 다른 음성을 끊고 시작하면 끊기지 않는다. 기본은 중요도가 낮은 알림이 끊길 수 있는 쪽을 쓴다. 알림은 화면이 바뀌지 않거나 잠깐만 바뀌는 일에 쓴다. (A5)
20. **Android는 `liveRegion = Polite`를 쓰고 `announceForAccessibility`를 쓰지 않는다.** 이 메서드는 API 36에서 deprecated이고 서비스가 무시할 수 있다. 단순한 버튼 조작의 확인 알림을 만들지 말라고도 쓴다. `Assertive`는 시간이 급한 때만 쓴다. (G4, G5)
21. **VoiceOver·TalkBack 사용 여부로 효과를 다르게 만들지 않는다.** 두 설정은 모션 줄이기와 별개다. 스크린리더만 켠 사용자도 파티클을 볼 수 있다. 다만 효과와 안내가 서로를 가리지 않아야 한다. (G4, A5: `isVoiceOverRunning` 문서는 화면 요소가 오래 남게 하는 맞춤을 예로 든다, 해석)
22. **새 행동으로 바뀐 뒤 포커스와 읽기 위치는 효과와 무관하게 새 내용에 둔다.** 효과가 끝난 뒤가 아니라 상태가 바뀐 때 정한다. (기존 `mobile-motion.md`의 WCAG 2.4.3 해설, 해석)

### 햅틱

23. **햅틱은 선택 사항이다.** 사용자가 끄거나 줄일 수 있어야 하고 없어도 앱을 쓸 수 있어야 한다. 짧고 이산적인 사건에만 쓴다. (A3)
24. **햅틱은 의미 하나에 패턴 하나로 쓴다.** 성공·경고·오류 햅틱은 문서에 쓰인 뜻대로만 쓴다. 완료에 성공 햅틱을 쓰면 실패에는 같은 패턴을 쓰지 않는다. (A3)
25. **햅틱 세기와 날카로움을 함께 나타나는 움직임에 맞춘다.** 자주 쓰면 지친다. 효과가 없는 모션 줄이기에서도 햅틱을 두려면 이 규칙으로 판단한다. (A3, A1)
26. **Android는 `View.performHapticFeedback` 또는 Compose `HapticFeedback`을 쓴다.** `HapticFeedbackConstants.CONFIRM`은 성공, `REJECT`는 실패에 쓴다. 이 호출은 사용자의 터치 피드백 설정을 따른다. API 33부터는 권한 있는 앱만 설정을 무시할 수 있어서 우회하지 않는다. 앱이 `HAPTIC_FEEDBACK_ENABLED`를 읽어 판단할 필요가 없다. (G6)
27. **iOS는 `UINotificationFeedbackGenerator`·`sensoryFeedback` 같은 시스템 API를 쓴다.** 직접 만든 Core Haptics 패턴은 기기 지원을 `capabilitiesForHardware`로 확인한다. 시스템 햅틱 설정을 어떻게 따르는지는 확인하지 못했다. (A3, A6)
28. **햅틱을 단독 신호로 쓰지 않는다.** 소리와 햅틱은 보조 피드백이다. 글자와 상태가 먼저다. (A1, A2)

## 파티클 없이 같은 뜻을 전하는 대체 표현

의미가 같다는 말은 이렇게 정합니다. 모션 줄이기에서 효과가 사라져도 사용자가 "무엇이 일어났는지"를 문구와 정적 표시만으로 구별해야 합니다.

| 순간 | 전달할 뜻 | 파티클 없는 대체 (모두 움직임 없음 또는 0.18초 페이드 이하) |
| --- | --- | --- |
| 완료 | 이 행동이 끝났다. 다음 행동으로 넘어간다. | 1) 완료 문구 `하나 끝났어요.`를 같은 자리에 정지된 표시로 둔다. 2) 행동 글에 형광펜 선이 한 번에 그어진 상태(또는 지운 상태)를 즉시 보인다. 3) 성공 햅틱 한 번. 4) 약 1초 뒤 페이드로 다음 행동. 5) VoiceOver·TalkBack 완료 안내 한 번. 현재 `DESIGN.md` 모션 표의 모션 감소 열과 같은 방향이다. (C1, A1, A3, M1) |
| 더 작게 | 같은 일을 더 작은 행동으로 바꿨다. 완료가 아니다. | 1) 새 행동 글로 즉시 교체하거나 0.18초 페이드. 2) `더 쉬운 행동으로 나눴어요. ‘…’의 일부예요.` 같은 안내를 접근성 안내와 화면에 둔다. 3) 이전 행동을 한 줄로 작게 남기는 정적 표시는 별도 선택(출처 없음). 완료와 다른 햅틱(약한 선택·임팩트)이나 햅틱 없음. 성공 햅틱을 쓰지 않는다. (C1, A3, 기존 `mobile-motion.md`) |
| AI 대기 | 처리 중이다. 아직 결과가 없다. | 1) 시스템 진행 표시(iOS `ProgressView`, Android 시스템 진행 표시)와 `생각하는 중`류 문구를 정지된 글로 둔다. 2) 레이아웃을 고정해 결과가 오면 위치가 밀리지 않게 한다(M1: 스켈레톤으로 안정된 레이아웃). 3) 5초를 넘기는 반복 움직임을 두지 않는다. 두면 멈춤 수단이 필요하다. 4) 대기 시작과 결과를 접근성 안내로 한 번씩만 알린다. 성공 효과를 대기 중에 내지 않는다. (W3, M1, A5, G5) |

세 순간 모두 파티클은 모션 줄이기가 꺼졌을 때만 더하는 층으로 둡니다. 파티클이 빠져도 위 표의 정적 표현이 그대로 남는 구조가 안전합니다. (해석)

## 현재 앱 코드가 이미 하는 것

사실은 이 저장소를 `grep`·읽기로 확인한 결과입니다. 실행하지 않았습니다. (C1)

- iOS `CoreFlowView`는 `@Environment(\.accessibilityReduceMotion)`을 읽습니다. 모션 줄이기에서 분할 장식(`SplitGhostView`)을 그리지 않고 스크롤 애니메이션을 끕니다.
- iOS 화면 교체는 모션 줄이기와 상관없이 `.opacity` 전환 0.18초입니다. HIG의 "페이드로 바꾸기"에 맞고 `DESIGN.md`도 "같음(페이드만)"입니다.
- iOS는 `AccessibilityNotification.Announcement(...)`로 완료·분할 문구를 한 번에 이어서 알립니다. 우선순위는 지정하지 않습니다.
- Android `CoreFlowScreen`은 `ValueAnimator.areAnimatorsEnabled()`로 `animationsRemoved()`를 정하고, 켜져 있으면 분할 장식을 그리지 않습니다. 이 값은 `remember`로 한 번 읽습니다. 화면 교체는 `fadeIn/fadeOut` 0.18초입니다.
- Android 안내는 1dp 크기의 숨은 노드에 `LiveRegionMode.Polite`와 `contentDescription`을 둡니다. 같은 문구를 다시 알리려고 `​`를 붙입니다. `announceForAccessibility`는 쓰지 않습니다.
- 분할 장식은 두 플랫폼 모두 접근성 트리에서 숨깁니다(`accessibilityHidden`, `hideFromAccessibility`).
- 두 앱 모두 햅틱 코드는 없습니다(`haptic`·`vibrat`·`sensoryFeedback`·`UIFeedbackGenerator` 검색에 결과 없음). `DESIGN.md`의 "햅틱 한 번"은 아직 구현되지 않았습니다.
- 두 앱 모두 `Prefer Cross-Fade Transitions`·`Reduce Transparency`를 읽지 않습니다. iOS 분할 장식 외 큰 이동 모션이 없어 지금은 문제가 되지 않습니다.
- 이 코드에서 새로 필요한 변경은 규칙 6(Android가 세션 중 설정 변경을 따르는지), 햅틱 도입, 파티클의 설정 연동입니다. 구현은 이 조사의 범위 밖입니다.

## 확인하지 못한 것

1. **실기기 동작.** iOS Reduce Motion·Prefer Cross-Fade·Reduce Transparency, Android 애니메이션 삭제를 켠 실기기에서 파티클이 실제로 꺼지는지 확인하지 않았습니다. `docs/IOS_DEVICE_VALIDATION.md`의 절차가 있습니다.
2. **Android 애니메이션 삭제가 바꾸는 값.** Google 도움말은 세부를 쓰지 않습니다. `ANIMATOR_DURATION_SCALE`만 0이 되는지, 전환·창 애니메이션 배율도 바뀌는지 출처로 확인하지 못했습니다.
3. **직접 만든 프레임 루프.** 파티클을 `withFrameNanos`·Canvas·AGSL·`CADisplayLink`로 그릴 때 시스템 배율과 연동되는지 확인하지 못했습니다. 연동되지 않는다는 것은 추론입니다(G3의 `MotionDurationScale`은 코루틴 컨텍스트 요소입니다).
4. **iOS 햅틱과 시스템 햅틱 설정.** `UIFeedbackGenerator`·`sensoryFeedback` 문서에서 `설정 > 사운드 및 햅틱`의 `시스템 햅틱` 설정을 따른다는 문장을 찾지 못했습니다. Core Haptics 직접 재생이 이 설정을 따르는지도 확인하지 못했습니다.
5. **Android 햅틱 설정의 범위.** `performHapticFeedback`이 `isHapticFeedbackEnabled()`를 따른다는 것은 문서에 있습니다. 이 값이 사용자의 `터치 피드백` 설정과 어떻게 이어지는지는 확인하지 못했습니다.
6. **VoiceOver·TalkBack의 실제 겹침.** 완료 안내와 햅틱·소리·효과가 실제로 겹치거나 끊기는지, 안내를 기다렸다가 다음 행동을 읽는 데 걸리는 시간은 측정하지 않았습니다. iOS `announcementDidFinishNotification`으로 끝을 알 수 있다는 것만 확인했습니다. Android에는 비슷한 완료 콜백을 확인하지 못했습니다.
7. **iOS 공지의 우선순위 값.** `AccessibilitySpeechAnnouncementPriority`의 정확한 이름과 값을 문서에서 읽지 못했습니다(개발자 문서 데이터 일부가 404). 규칙 19의 우선순위 서술은 `Announcement` 문서의 설명에 근거합니다.
8. **WCAG 2.3.3은 AAA입니다.** WCAG2ICT는 AAA 기준을 다루지 않습니다(W4). 이 기준을 앱에 요구할지는 정책 결정입니다. 이 조사는 Apple·Material 지침과 W2의 취지로 "모션을 끌 수 있게" 하는 쪽을 규칙으로 올렸습니다.
9. **이 앱의 AI 대기 효과가 WCAG 2.2.2 예외인지.** 진행 표시로 필수인지 여부는 판단하지 않았습니다. 5초를 넘는 움직임은 멈춤 수단을 갖거나 아예 없애는 쪽이 안전합니다.
10. **0.2Hz 진동과 큰 이동 규칙.** HIG의 visionOS 절 권고를 휴대폰에 옮긴 해석입니다. 휴대폰에 같은 감도가 있다는 증거는 읽지 못했습니다.
11. **파티클의 성능·배터리와 절전 모드.** 이 조사 범위가 아닙니다. 지도의 "성능 기준 기기" 항목이 다룹니다. Android 절전 모드가 `areAnimatorsEnabled()`를 `false`로 만든다는 것(G1)은 파티클이 절전 모드에서도 꺼진다는 뜻이지만 실기기에서 확인하지 않았습니다.
12. **Material 3 Expressive 모션.** M1은 "legacy easing and duration system"을 쓰는 전환 문서입니다. M3 Expressive의 모션 접근성 지침은 별도로 찾지 못했습니다.
