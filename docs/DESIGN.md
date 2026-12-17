---
name: Smallnext
description: 큰 목표를 지금 할 수 있는 작은 다음 행동 하나로 보여 주는 플래너
colors:
  night: "#0B130F"
  night-glow: "#14241A"
  night-deep: "#060A08"
  ink: "#EEF1E2"
  ink-secondary: "#A9B3A0"
  firefly: "#D9F26B"
  firefly-core: "#FAFFD2"
  on-firefly: "#0B130F"
  line: "#5D6B5C"
  jar-line: "#DCF0C880"
  chip: "#1E2A22"
  sheet: "#131D17"
  danger: "#FFAA9C"
  icon-ground: "#101828"
  icon-firefly: "#FFD84D"
typography:
  action:
    fontFamily: "system sans bold (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
    fontSize: "28px"
    fontWeight: 700
  action-quiet:
    fontFamily: "system sans bold (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
    fontSize: "24px"
    fontWeight: 700
  completion:
    fontFamily: "system sans bold (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
    fontSize: "26px"
    fontWeight: 700
  screen-title:
    fontFamily: "system sans bold (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
    fontSize: "23px"
    fontWeight: 700
  sheet-title:
    fontFamily: "system sans bold (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
    fontSize: "21px"
    fontWeight: 700
  body:
    fontFamily: "system sans (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
  label:
    fontFamily: "system sans (SF Pro / Apple SD Gothic Neo, Roboto / Noto Sans CJK)"
rounded:
  chip: "8px"
  button: "14px"
  sheet: "22px"
spacing:
  screen-x: "24px"
  touch-min: "48px"
motion:
  screen-fade: "0.18s"
  complete: "1.3s"
  complete-arrive: "0.82"
  text-fade: "0.18s"
  smaller: "0.7s"
  empty-jar-fade: "0.6s"
  wait-speed: "1.0"
  roam-amount: "1.0"
  flicker-speed: "1.0"
  glow-radius: "22px"
  sample-step: "3px"
  max-particles: 420
  jar-cap: 24
components:
  button-primary:
    backgroundColor: "{colors.firefly}"
    textColor: "{colors.on-firefly}"
    rounded: "{rounded.button}"
    height: "52px"
  button-outline:
    textColor: "{colors.ink}"
    borderColor: "{colors.line}"
    rounded: "{rounded.button}"
    height: "52px"
  button-destructive:
    textColor: "{colors.danger}"
    borderColor: "{colors.line}"
    height: "52px"
  chip:
    backgroundColor: "{colors.chip}"
    textColor: "{colors.ink}"
    rounded: "{rounded.chip}"
  sheet:
    backgroundColor: "{colors.sheet}"
    rounded: "{rounded.sheet}"
---

# Design System: Smallnext

앱 화면의 색·글꼴·구성·문구·모션·햅틱·아이콘의 기준입니다. 구현자와 리뷰어가 화면을 바꿀 때 이 문서를 먼저 읽습니다.
이 판은 [디자인 개편 지도 #525](https://github.com/minjunkim-labs/smallnext/issues/525)의 결정을 옮긴 것입니다. 결정과 근거는 그 지도의 "Decisions so far"에 링크된 해결 댓글에 있습니다. 값과 문구의 기준은 이 문서입니다.
화면 구조는 [형광펜 노트 시안](prototypes/ui-renewal/README.md)에서 가져왔습니다. 그 시안의 색·형광펜·모션은 더 쓰지 않습니다. 반딧불이 병의 모양과 움직임은 시안 브랜치 두 곳에 있습니다: 웹 시안 [`prototype/528-visual-worlds`](https://github.com/minjunkim-labs/smallnext/tree/prototype/528-visual-worlds)(`docs/prototypes/particle-worlds/index.html`의 `#firefly`, `#light-night`)와 네이티브 시안 [`prototype/530-native-firefly`](https://github.com/minjunkim-labs/smallnext/tree/prototype/530-native-firefly)(c03bb2c). 두 시안은 버릴 코드이며 실제 기기 검증 결과가 아닙니다.

맨 위 frontmatter의 토큰이 기준값입니다. 본문은 그 값을 어디에 왜 쓰는지 설명합니다. 크기 단위 `px`는 iOS pt, Android dp(글자는 sp)로 읽습니다.

## Overview

**Creative North Star: "반딧불이 병"**

어두운 밤, 끝낸 행동 하나하나가 반딧불이가 되어 병 안에 남는 감각입니다.

- 실행 화면은 여전히 행동 하나가 주인입니다. 병은 그 위에서 끝낸 만큼만 보여 주는 조용한 배경입니다.
- 앱은 목표까지 행동이 몇 개 남았는지 모릅니다. 그래서 병은 진행률이나 남은 양을 약속하지 않습니다. 병은 가득 차지 않고, 밝기도 완료 수와 관계없이 같습니다.
- 빛(반딧불이와 불티)은 완료·더 작게·AI 대기 세 순간에만 크게 움직입니다. 나머지는 조용히 둡니다.
- 파티클은 덧붙이는 층입니다. 모션 줄이기에서는 파티클 없이 같은 뜻을 전합니다.

**Key Characteristics:**
- 늘 밤 한 장면(기기의 밝은·어두운 모드 설정과 관계없음)
- 먹빛 밤 바탕, 연한 글자, 라임색 반딧불이 빛 하나
- 행동 글이 불티로 흩어져 병으로 들어가는 완료
- 카드와 테두리 없는 평평한 화면, 하단 시트로 깊이 표현

## 남기는 것과 바뀌는 것

| 구분 | 내용 |
| --- | --- |
| 남기는 구조 | 행동 하나가 주인인 실행 화면, 머리줄의 `목표`와 `N개 완료`, `약 N분`·`끝나면: <완료 조건>`, 하단 고정 막대(`완료`, `더 작게`, `나중에`), `목표` 시트 하나, `설명·메모` 시트, 문구 표, 터치 영역·큰 글꼴·스크린리더 규칙 |
| 바뀌는 시각 언어 | 형광펜 노트(회백색 종이, 형광펜 한 줄) → 반딧불이 병(늘 밤, 빛 번짐). 형광펜 표시와 "형광펜이 유일한 장식" 규칙은 없앤다. 밝은 모드 토큰을 없앤다 |
| 바뀌는 모션 | 형광펜 지우기·다시 긋기 → 글자가 불티로 흩어져 병으로 들어가는 완료, 흩어진 뒤 작은 빛이 남는 더 작게, 반딧불이 한 마리가 헤매는 AI 대기, 빈 병이 떠오르는 새 목표 |
| 새로 넣는 것 | 실행 화면의 반딧불이 병, 완료·더 작게·다음 행동 도착의 햅틱 |
| 바뀌는 자산 | 앱 아이콘: 노란 꺾쇠 → 메이슨 병과 반딧불이 한 점 |

## Colors

밤 바탕 위에 반딧불이 빛 하나만 얹는 팔레트입니다. 기기의 밝은·어두운 모드 설정과 관계없이 이 한 벌만 씁니다([#534](https://github.com/minjunkim-labs/smallnext/issues/534#issuecomment-7687862859)). 실행 화면과 `목표`·`설명·메모` 시트를 포함한 앱 화면 전체가 대상입니다. 앱 안 테마 선택 설정은 두지 않습니다.

### Primary
- **반딧불이** (`{colors.firefly}`): 반딧불이와 불티의 빛, 주 버튼 바탕, 포커스 테두리. 주 버튼 글자는 `{colors.on-firefly}`입니다.
- **반딧불이 심** (`{colors.firefly-core}`): 반딧불이 한가운데 점. 빛 번짐은 `{colors.firefly}`를 반지름 `{motion.glow-radius}`로 흐리게 그립니다.

### Neutral
- **밤** (`{colors.night}`): 화면 바탕의 기준값. 실제 바탕은 `{colors.night-glow}`(화면 위 약 38% 지점)에서 `{colors.night-deep}`(가장자리)로 퍼지는 원형 그러데이션입니다.
- **본문** (`{colors.ink}`): 글.
- **보조 글자** (`{colors.ink-secondary}`): `N개 완료`, `약 N분`, `끝나면:`, 설명, 힌트.
- **선** (`{colors.line}`): 윤곽 버튼·입력창·삭제 버튼의 테두리, 시트 손잡이.
- **병 선** (`{colors.jar-line}`, `#DCF0C8`의 투명도 50%): 병 윤곽.
- **칩** (`{colors.chip}`): 예시 칩 바탕.
- **시트** (`{colors.sheet}`): 하단 시트 바탕.
- **삭제** (`{colors.danger}`): 삭제·철회 버튼 글자. 테두리는 선 색을 씁니다.

WCAG 대비 계산값(`{colors.night}` 기준): 본문 16.4:1, 보조 8.7:1, 선 3.3:1, 병 선 4.6:1, 삭제 10.3:1, 주 버튼 글자 15.1:1. 시트 위: 본문 15.1:1, 보조 7.9:1, 선 3.1:1, 삭제 9.4:1.
가장 밝은 그러데이션 지점(`{colors.night-glow}`) 위: 본문 14.1:1, 보조 7.4:1, 병 선 4.4:1, 선 2.9:1. 선 색은 이 지점에서 3:1보다 낮으므로 윤곽 버튼과 입력창은 화면 아래쪽(하단 막대)과 시트 위에만 둡니다.

### Named Rules

**The One Light Rule.** 빛을 내는 색은 반딧불이 하나입니다. 다른 강조색을 더하지 않습니다. 앱 아이콘의 노랑(`{colors.icon-firefly}`)은 아이콘에만 씁니다.

**The Contrast Floor Rule.** 색 값을 바꾸면 대비를 다시 계산하고 글자는 4.5:1, 글자 아닌 요소는 3:1 미만으로 내리지 않습니다. 빛과 병은 장식이라 의미를 색이나 빛만으로 전달하지 않습니다.

**The Always Night Rule.** 밝은 모드 토큰을 두지 않습니다. iOS는 앱 전체에 어두운 색 구성표를, Android는 어두운 테마 하나를 고정합니다. 시스템 상태 막대 글자도 밝은 색으로 고정합니다.

## Typography

**Display Font:** 시스템 고딕 700(iOS SF Pro·Apple SD Gothic Neo, Android Roboto·Noto Sans CJK)
**Body Font:** 시스템 고딕

**Character:** 두 앱 모두 시스템 고딕만 씁니다. 행동 글과 제목은 굵게 써서 위계를 만들고, 행동 글의 느낌은 글꼴 대신 빛 번짐이 맡습니다.

### Named Rules

**The No Bundle Rule.** 글꼴 파일을 번들하지 않습니다. 명조는 쓰지 않습니다. iOS에는 한글 명조(AppleMyungjo)가 없어 두 앱의 모양이 달라지므로, 소유자가 2026-12-15에 두 앱 모두 고딕으로 정했습니다([#531](https://github.com/minjunkim-labs/smallnext/issues/531)). 나중에 명조를 다시 쓰려면 번들을 별도 PR로 제안하고 [THIRD_PARTY_NOTICES](../THIRD_PARTY_NOTICES.md)도 갱신합니다.

### Hierarchy
- **행동 글** (`{typography.action}`): 실행 화면의 행동 한 줄. 빛 번짐(글로)을 약하게 둡니다.
- **조용한 행동 글** (`{typography.action-quiet}`): `더 작게` 뒤 남은 범위 안내가 함께 보일 때의 행동 글. 글로 없음.
- **완료 전환 문구** (`{typography.completion}`): `하나 끝났어요.`
- **화면 제목** (`{typography.screen-title}`): 행동이 없는 화면의 제목.
- **시트 제목** (`{typography.sheet-title}`): 하단 시트의 제목.
- **본문** (고딕, 15~17): 설명, 입력, 버튼.
- **보조** (고딕, 13~14): 힌트, 메타.

사용자의 글꼴 크기 설정을 따릅니다. 행동 글은 단어 단위로 줄을 바꿉니다(`keep-all`).

## Layout

### 실행 화면 구성

위에서 아래로: 머리줄(왼쪽 `목표`, 오른쪽 `N개 완료`), 병 자리, 행동 글, `약 N분`과 `끝나면: <완료 조건>`, 하단 고정 막대(`완료`, `더 작게`, `나중에`).

- 머리줄은 최종 목표 문구를 보이지 않습니다. 최종 목표 문구는 `목표` 시트에서만 봅니다. `목표`를 누르면 목표 시트가 열립니다.
- `N개 완료`는 선택한 목표에서 완료한 행동의 누적 수입니다. 칸이나 막대 없이 문구만 씁니다. 목표 완료로 읽히지 않도록 스크린리더 라벨은 `완료한 행동 N개`로 둡니다. 정확한 수는 이 문구가 전하고, 병은 전하지 않습니다.
- 대상 설명, 자료 링크, 앞서 남긴 결과, 결과 메모는 `설명·메모` 시트에 둡니다. 시트는 끌어올려서도, 보이는 버튼으로도 열 수 있어야 합니다. 제스처만으로 열리게 하지 않습니다.
- `더 작게`를 누르면 글이 더 작은 행동으로 바뀌고 `‘<원래 행동>’의 일부예요. 같은 작업의 남은 범위는 그대로 두었어요.`(현재 문구 유지)와 `되돌리기`가 글 아래에 나옵니다. 남은 범위를 완료로 표시하지 않습니다.

### 반딧불이 병

[#529](https://github.com/minjunkim-labs/smallnext/issues/529#issuecomment-7673372438)의 결정입니다.

- 병은 실행 화면에만 둡니다. 머리줄과 행동 글 사이의 남는 공간 가운데 아래쪽에 놓습니다. 시안 기준 크기는 너비 `min(150, 공간 너비 × 0.45)`, 높이 `min(190, 공간 높이 × 0.92)`입니다. `목표` 시트의 목표 목록은 글로만 보입니다.
- 병은 선택한 목표의 완료 기록을 반딧불이로 담습니다. 완료할 때마다 한 마리씩 늘고, 보이는 수의 상한은 `{motion.jar-cap}`입니다. 상한은 중간급 실제 기기의 프레임 측정으로 다시 정할 수 있습니다.
- 반딧불이는 병 몸통 전체에 고르게 자리를 잡고(저불일치 수열), 각자 제자리 근처만 맴돕니다. 아래부터 쌓지 않습니다.
- 병 전체의 밝기는 완료 수와 관계없이 같습니다. 눈금, 칸, "몇 개 중 몇 개", "가득 참" 상태를 두지 않습니다.
- 상한 뒤에 완료하면 같은 연출로 한 마리가 병에 들어가고, 보이는 수는 그대로이며 병 안의 무리가 한 번 함께 반짝입니다. 나가는 반딧불이는 없습니다.
- 완료 기록이 0개면 빈 병만 보입니다. 미리 넣은 반딧불이, 안내 문구, 자리 표시를 두지 않습니다.
- 화면에 들어올 때 잠깐 반짝이는 연출은 둘 수 있습니다.
- 병은 누를 수 없는 장식입니다. 터치를 받지 않고 스크린리더는 병을 건너뜁니다.

### 큰 글꼴

사용자의 글꼴 크기 설정을 따릅니다. 글이 커져도 머리줄, 행동 글, 하단 막대가 병보다 먼저입니다([#531](https://github.com/minjunkim-labs/smallnext/issues/531)에서 소유자가 2026-12-15에 정함).

- 병은 머리줄과 행동 글 사이에 남는 공간에 맞춰 줄어듭니다. 병이 머리줄이나 행동 글과 겹치지 않습니다.
- 남는 공간이 최소 크기(시작값: 병 높이 72)보다 작으면 병을 숨깁니다. 완료 수는 `N개 완료` 문구가 전하므로 정보는 줄지 않습니다.
- 병이 숨은 동안 완료 연출은 모션 줄이기와 같이 `하나 끝났어요.` 문구와 햅틱만 남깁니다. 불티를 그리지 않고, 연출 중에도 병을 다시 보이지 않습니다.
- 글꼴 크기가 다시 작아져 공간이 생기면 병이 다시 보입니다. 다시 나타날 때 연출은 없습니다.
- iOS 가장 큰 접근성 글꼴(AX3)과 Android 글꼴 배율 2.0에서 겹침이 없는지 화면 테스트나 캡처로 확인합니다.

### 간격

좌우 여백 `{spacing.screen-x}`. 하단 막대 버튼 높이 52, 그 밖의 버튼 48 이상(iOS 예외는 아래). 터치 영역은 Android `{spacing.touch-min}` 이상입니다. iOS는 기존 구현이 44pt 이상이고, 리뉴얼한 화면의 버튼과 터치 영역은 48pt 이상으로 키웁니다. 키우지 못한 곳은 44pt 아래로 내리지 않고 PR에 적습니다.
고정 하단 막대의 큰 글꼴·가로 화면 규칙은 기존 구현을 유지합니다.

## Elevation & Depth

화면은 평평합니다. 실행 화면에 카드·테두리를 두지 않습니다. 깊이는 밤 바탕의 그러데이션과 하단 시트(`{colors.sheet}` 바탕, 위쪽 모서리 `{rounded.sheet}`)로만 나타냅니다. `목표` 시트는 위로 가벼운 그림자를 둘 수 있습니다. 이 문서는 그림자 값을 정하지 않았습니다.

## Shapes

주 버튼 모서리 `{rounded.button}`, 시트 모서리 `{rounded.sheet}`, 칩 모서리 `{rounded.chip}`. 병은 넓은 어깨와 목, 둥근 바닥을 가진 선 하나로 그립니다(두께 1.5, `{colors.jar-line}`).

## Components

### Buttons
- **주 버튼(`완료` 등):** 반딧불이 색 바탕에 `{colors.on-firefly}` 글자, 모서리 `{rounded.button}`. 하단 막대에서는 다른 버튼보다 넓게(약 1.6배) 둡니다.
- **윤곽 버튼(`더 작게`, `나중에` 등):** 투명 바탕, 선 색 테두리 1, 본문색 글자. 칩 색을 테두리에 쓰지 않습니다.
- **삭제·철회:** 삭제 색 글자, 선 색 테두리.
- **포커스:** 반딧불이 색 2 두께 윤곽.
- 문장 안 `되돌리기` 같은 링크도 터치 영역을 48 이상(iOS 예외는 Layout의 간격)으로 구현합니다.
- 연출이 도는 동안 하단 막대 버튼은 잠시 누를 수 없게 하고 투명도 0.4로 보입니다. 연출은 짧게 끝나고 다음 조작을 오래 막지 않습니다.

### Chips
- **예시 칩:** 칩 색 바탕, 모서리 `{rounded.chip}`.

### Inputs / Fields
- **테두리:** 선 색. 시트 위나 화면 아래쪽에 둡니다(Colors의 대비 참고).

### Sheets
- **목표 시트:** `목표`에서 엽니다. 목표 목록과 목표 보기를 시트 하나로 합칩니다. 최종 목표 문구는 여기서만 보입니다. 끝낸 행동 목록의 각 줄 앞에 작은 반딧불이 점(장식)을 둘 수 있습니다.
- **설명·메모 시트:** 끌어올리기와 보이는 버튼 둘 다로 엽니다. 손잡이는 선 색(장식)입니다.

## 모션

파티클은 시드와 시간의 순수 함수로 정의하고, 같은 식과 난수 생성기를 두 앱에 옮깁니다. iOS는 SwiftUI `Canvas`+`TimelineView`, Android는 Compose `Canvas`+`withFrameNanos`로 직접 그리며 새 의존성을 넣지 않습니다([#526](https://github.com/minjunkim-labs/smallnext/issues/526#issuecomment-7655602401)). 파티클 층은 터치를 받지 않고 접근성 트리에서 숨깁니다.
값은 [#530의 '기본'](https://github.com/minjunkim-labs/smallnext/issues/530#issuecomment-7736664145)입니다. 글자를 불티로 바꿀 때 `{motion.sample-step}` 간격으로 글자 픽셀을 뽑고, 한 화면의 불티는 `{motion.max-particles}`개를 넘기지 않습니다.

| 순간 | 모션 | 모션 줄이기 |
| --- | --- | --- |
| 화면 교체 | `{motion.screen-fade}` 페이드 | 같음(페이드만) |
| 완료 | 행동 글이 불티로 흩어졌다가 한 마리로 모여 병으로 들어갑니다. 전체 `{motion.complete}`, 병에 닿는 순간은 그 `{motion.complete-arrive}` 지점(약 1.07초)이고 병의 새 점이 켜집니다. 완료 햅틱과 `하나 끝났어요.`(`{motion.text-fade}` 페이드)는 완료를 누른 직후 바로 나옵니다. 연출이 끝나면 다음 행동이 `{motion.text-fade}` 페이드로 나옵니다. 연출 중에 같은 목표의 보류 결과(제안 실패, 다른 행동 없음)가 와도 연출과 문구를 끊지 않고, 보류 화면과 그 안내는 연출이 끝난 뒤 나옵니다 | 불티 없이 `하나 끝났어요.` 문구, 병에 새 점이 바로 또는 페이드로 나타남, 햅틱, 약 1초 뒤 다음 행동 |
| 더 작게 | 글이 흩어지고(`{motion.smaller}`) 더 작은 행동이 페이드로 나옵니다. 남은 범위는 글 옆의 작은 빛으로 남아 `되돌리기`나 완료 전까지 켜져 있습니다 | 새 글로 바로 바꾸거나 `{motion.text-fade}` 페이드. 남은 범위 안내 문구는 그대로 |
| AI 대기 | 반딧불이 한 마리가 화면을 헤맵니다(속도 `{motion.wait-speed}`, 폭 `{motion.roam-amount}`) | 시스템 진행 표시와 정지된 문구. 결과가 와도 레이아웃이 밀리지 않게 고정 |
| 새 목표의 빈 병 | 빈 병만 `{motion.empty-jar-fade}` 동안 어둠에서 떠오릅니다. 입자·햅틱·병 안내 없음([#547](https://github.com/minjunkim-labs/smallnext/issues/547#issuecomment-7673869498)) | 바로 보임 |
| 병 안 반딧불이 | 제자리 근처를 맴돌며 깜빡입니다(속도 `{motion.flicker-speed}`) | 움직이지 않는 점. 반짝임 없음 |

- 모션 줄이기는 iOS `accessibilityReduceMotion`, Android `ValueAnimator.areAnimatorsEnabled()`(애니메이션 배율 0)를 따릅니다. Android는 효과를 시작할 때마다 다시 읽고 세션 중 변경을 놓치지 않습니다.
- 밝기 깜빡임은 1초에 3번 미만으로 두고, 겹친 효과도 합쳐서 셉니다. 한 번에 번쩍이는 면적을 작게 둡니다.
- AI 대기처럼 5초를 넘길 수 있는 반복 움직임에는 멈춤·숨김 수단을 두거나, 5초가 지나면 움직임을 멈춥니다(WCAG 2.2.2). Android는 헤매는 반딧불이가 5초 뒤 그 자리에 멈춘 점이 됩니다([#485](https://github.com/minjunkim-labs/smallnext/issues/485)). 진행 표시와 대기 문구는 그대로 남습니다.
- iOS도 헤매는 반딧불이가 5초 뒤 그 자리에 멈춘 점이 됩니다. 진행 표시와 대기 문구는 그대로 남습니다.
- 값은 시안에서 고른 시작값입니다. 중간급 실제 기기에서 끊기거나 읽기를 방해하면 줄입니다.

## 햅틱

햅틱은 같은 순간(완료를 누른 직후, 더 작게, 다음 행동 도착)에만 씁니다. AI 대기와 새 목표의 빈 병에는 쓰지 않습니다.

| 순간 | 시안 후보 |
| --- | --- |
| 완료(누른 직후) | iOS `success` 또는 `doubleTap` 느낌, Android `CONFIRM` 계열 |
| 더 작게 | 가벼운 한 번(`light`). 완료와 다른 패턴이거나 없음 |
| 다음 행동 도착 | 가벼운 한 번(`light`) |

- Android 구현은 진동 권한 없이 View 햅틱을 씁니다: 완료는 `CONFIRM`(Android 10 이하는 `VIRTUAL_KEY`), 더 작게와 다음 행동 도착은 `CLOCK_TICK`. 기기의 터치 진동 설정을 따릅니다. 실제 기기 확인 전의 시작값입니다.
- iOS 구현은 시스템 피드백 생성기를 씁니다: 완료(누른 직후)는 `UINotificationFeedbackGenerator`의 `success`, 더 작게와 다음 행동 도착은 `UIImpactFeedbackGenerator`의 `light`. 시스템 햅틱 설정을 따릅니다. 실제 기기 확인 전의 시작값입니다.
- 최종 패턴은 구현 단계에서 실제 기기로 고릅니다([#530](https://github.com/minjunkim-labs/smallnext/issues/530#issuecomment-7736852404)). 두 앱은 뜻을 맞추고, 느낌까지 같지는 않습니다.
- 의미 하나에 패턴 하나를 씁니다. 성공 패턴을 실패에 쓰지 않습니다. 시스템 API를 쓰고 사용자 설정을 우회하지 않습니다.
- 햅틱만으로 상태를 알리지 않습니다. 글자와 상태가 먼저입니다. 모션 줄이기에서도 햅틱은 그대로 둡니다.

## 접근성

- 파티클 없이도 정보와 동작이 같습니다. 완료는 `하나 끝났어요.`와 `N개 완료`, 더 작게는 남은 범위 안내 문구, AI 대기는 진행 표시와 문구가 뜻을 전합니다.
- 완료·결과 안내는 효과와 별개로 한 번만 알립니다. iOS는 `AccessibilityNotification.Announcement`, Android는 `liveRegion = Polite`를 씁니다(`announceForAccessibility`는 쓰지 않습니다).
- 행동 글은 제목으로 읽힙니다. 병, 반딧불이, 불티, 빛은 장식이라 읽지 않습니다.
- VoiceOver·TalkBack에서 효과·햅틱·안내가 겹치는 실제 동작은 구현 단계에서 실제 기기로 확인합니다.

## Do's and Don'ts

### Do:
- **Do** 밤 장면 한 벌만 씁니다.
- **Do** 색을 바꾸면 대비를 다시 계산합니다(글자 4.5:1, 글자 아닌 요소 3:1).
- **Do** 진행·상태의 의미는 문구로 전달합니다. 병과 빛은 덧붙이는 층입니다.
- **Do** 모션 줄이기에서 파티클을 끄고 정지한 점과 문구로 같은 뜻을 전합니다.
- **Do** 시트는 제스처와 보이는 버튼 둘 다로 엽니다.

### Don't:
- **Don't** 실행 화면에 카드·테두리·대상 이름·입력창·최종 목표 문구를 두지 않습니다.
- **Don't** 병으로 진행률이나 남은 양을 보이지 않습니다(밝기 변화, 눈금, 가득 참 금지).
- **Don't** 반딧불이 빛 말고 다른 강조색이나 장식을 더하지 않습니다. 파티클은 완료·더 작게·AI 대기에만 씁니다.
- **Don't** 병을 누를 수 있게 하지 않습니다.
- **Don't** 칩 색을 테두리에 쓰지 않습니다.
- **Don't** 카드를 가르는 기존 분할 모션과 형광펜 표시를 쓰지 않습니다.
- **Don't** 다른 제품의 코드·자산·고유한 연출을 복제하지 않습니다.
- **Don't** 앱 이름 글자를 아이콘과 시작 화면에 넣지 않습니다.

## 문구

같은 뜻에는 같은 말을 씁니다. Android `strings.xml`과 iOS 문구는 같은 값을 씁니다.

| 지금 | 새 문구 |
| --- | --- |
| 목표 목록, 목표 보기 | `목표` (시트 하나) |
| 목표 정리 | `첫 행동 받기` (이 버튼은 완료 조건을 확인하는 화면으로 이어지므로, 구현 뒤 뜻이 맞는지 사용자에게 다시 확인한다) |
| 다음 행동 대기(대기 화면 제목) | `다음 행동을 찾고 있어요.` 제안 실패·연결 문제(problem)가 있을 때는 이 제목을 쓰지 않고 오류 문구를 제목으로 둔다 |
| 제안 오류(제목과 본문) | 제목은 원인 한 문장(화면 제목 크기), 다음 행동은 그 아래 본문이다. 본문: 연결 문제 `인터넷 연결을 확인한 뒤 다시 시도해 주세요.`, 사용 불가 `적어 둔 목표와 행동은 그대로 있어요. 잠시 뒤 다시 시도해 주세요.`, 그 밖의 오류 `다시 시도해 주세요.` 스크린리더 안내는 제목과 본문을 이어 읽는다 |
| 지금은 행동 제안을 사용할 수 없어요.(사용 불가 원인) | `지금은 행동 제안을 받을 수 없어요.` 설정 없음과 서버가 바쁜 때 같은 일시적인 원인을 함께 묶으므로 `다시 시도`를 남긴다 |
| 제안 사용 한도(오류 제목·안내, iOS) | `행동 제안 사용 한도에 도달했어요. 한도가 다시 채워지면 이어서 받을 수 있어요.` 바로 다시 해도 풀리지 않으므로 `다시 시도해 주세요.`를 붙이지 않고, 버튼은 `다시 시도` 대신 `행동 제안 받기`다. 다른 오류는 아래 「제안 오류(제목과 본문)」를 따르고 `다시 시도`를 그대로 쓴다 |
| 제안 사용 한도(오류 제목·안내, Android) | `행동 제안 사용 한도에 도달했어요. 한도가 다시 채워지면 이어서 받을 수 있어요.` 바로 다시 해도 풀리지 않을 수 있으므로 `다시 시도해 주세요.`를 붙이지 않고, 버튼은 `다시 시도` 대신 `행동 제안 받기`다. 다른 오류는 아래 「제안 오류(제목과 본문)」를 따르고 `다시 시도`를 그대로 쓴다 |
| 완료 직후 전환 | `하나 끝났어요.` (완료를 누른 직후 약 1초만. 대기 제목이나 재실행 뒤 화면에는 쓰지 않는다) |
| 보류 중(화면 제목), 보류한 행동(목록 소제목) | 둘 다 `나중에 할 행동`. 다른 행동이 없는 보류 화면은 제목 하나로 합치고, 대기·오류 화면과 목표 시트의 보류 목록에는 소제목을 남긴다 |
| 재개 | `다시 시작` |
| 목표 중단(제목과 버튼 겸용) | 버튼 `중단`(스크린리더 라벨은 `목표 중단` 유지), 화면 제목 `중단한 목표`, 목록 상태 라벨 `중단` |
| 완료한 행동 %d개 / 완료 조건: %s | `N개 완료` / `끝나면: <완료 조건>` |
| 약 N분 · 예상 | `약 N분` |
| 대상: <이름> | 설명·메모 시트의 제목 |
| 행동을 보류했어요. / 보류한 행동을 재개했어요. / 재개하면 하던 행동은 보류로 옮겨요.(스크린리더 안내와 시트 문구) | `나중에 할 행동으로 옮겼어요.` / `나중에 할 행동을 다시 시작했어요.` / `다시 시작하면 하던 행동은 나중에 할 행동으로 옮겨요.` 보류를 완료처럼 읽히게 하지 않는다 |
| 완료 조건: <조건>(나중에 할 행동 목록) | `끝나면: <조건>` |
| 되돌리기 안내(undo_notice) / 같은 때의 스크린리더 안내 | `나눴던 작은 행동은 나중에 할 행동에 남겼어요. 목표에서 다시 시작할 수 있어요.` / `나누기 전 행동으로 되돌렸어요. 작은 행동은 나중에 할 행동에 남겼어요.` |
| 하던 행동을 옮기며 재개했을 때의 스크린리더 안내 | `나중에 할 행동을 다시 시작했어요. 하던 행동은 나중에 할 행동으로 옮겼어요.` |
| 보류 중. 지금 할 수 있는 다른 행동이 없어요.(스크린리더 안내) | `나중에 할 행동. 지금 할 수 있는 다른 행동이 없어요.` |
| 목표 목록으로 돌아갑니다.(돌아가기 스크린리더 힌트) | `목표로 돌아갑니다.` 뒤 문장은 그대로 둔다 |
| 목표 목록에서 언제든 동의를 철회할 수 있습니다.(동의 화면) | `‘목표’에서 언제든 동의를 철회할 수 있습니다.` |
| (새 화면) 신규 익명 가입의 CAPTCHA 화면 제목 | `익명 로그인 확인`. iOS `TurnstileSheet`와 같다. 닫기 버튼은 `취소`, 닫거나 실패하면 새 문구 없이 사용 불가 오류 문구를 쓴다 |
| 설명과 자료(펼침 버튼), 더 보기(보조 메뉴) | `설명·메모`(시트를 여는 버튼). 보조 메뉴는 없애고 `나중에`는 하단 막대로, `되돌리기`는 행동 글 아래로 옮긴다 |

시안 속 문구 중 이 표에 없는 것(예: `첫 행동을 찾고 있어요`, `남길 결과`, 동의 버튼)은 예시입니다. 구현 때 현재 문구와 대조해 이 표에 추가하고, 표 문구와 겹치는 문구(`다음 행동을 준비하고 있어요.`, 시트 제목과 소제목 `목표`)도 그때 정합니다.
표에 없는 화면 문구(`undo_notice`, `resume_moves_current`, TalkBack·VoiceOver 안내의 보류·재개·목표 보기 포함)도 같은 규칙을 씁니다: 보류는 `나중에`, 재개는 `다시 시작`, 목표 보기는 `목표`. 안내 문구의 뜻은 바꾸지 않고 말만 맞추며, 완료·보류·오류 상태를 서로 다른 말로 구분합니다(보류를 완료처럼 들리게 하지 않습니다). 문구 바꾸는 PR은 그 문구를 찾는 테스트와, 현재 버튼 이름을 적은 문서(`feature-map.md`, `DEVELOPMENT.md`, `IOS_DEVICE_VALIDATION.md`, `SERVER_AI.md`)와 공개 개인정보 처리방침(`infra/production/site/privacy/index.html`, 운영 경로라 배포도 따름)도 함께 고칩니다.
표의 문구는 화면에 보이는 말만 바꿉니다. 코드와 문서의 도메인 용어(보류, 재개, 목표 중단 등)는 [GLOSSARY](../GLOSSARY.md)를 따르며 바꾸지 않습니다. 오류는 사과하지 않고 원인과 다음 행동을 함께 씁니다.

## 브랜드 자산

- 앱 아이콘: 먹색 `{colors.icon-ground}` 바탕에 메이슨 병 실루엣(넓은 몸통과 두꺼운 뚜껑)과 노란 `{colors.icon-firefly}` 반딧불이 한 점. 글자는 넣지 않습니다([#535](https://github.com/minjunkim-labs/smallnext/issues/535#issuecomment-7673876728), [#548](https://github.com/minjunkim-labs/smallnext/issues/548#issuecomment-7688098231)). 원본은 [아이콘 시안](https://github.com/minjunkim-labs/smallnext/blob/claude/548-firefly-icon-ced1ea/docs/prototypes/firefly-icon/index.html)의 1번입니다.
- Android 적응형 아이콘은 글리프를 안전 영역 안에 두고 72/108 잘림과 원형 마스크로 확인합니다. Android 13 단색 아이콘 레이어도 만듭니다. iOS 마스크는 시안에서 CSS 모서리로 흉내 냈으므로 실제 기기에서 한 번 확인합니다.
- 시작 화면: 먹색 배경에 아이콘 기호만 둡니다. 연출은 넣지 않습니다. 기기 설정과 관계없이 같습니다.
- 앱 이름 글자는 아이콘과 시작 화면에 넣지 않습니다. 공식 출시 이름과 상표 검토가 끝나지 않았습니다([README](../README.md#제품-방향)).

## 유지하는 것

접근성 구현(TalkBack·VoiceOver 안내 문구 규칙, 큰 글꼴 대응, 모션 감소, 터치 영역은 위 기준 이상), 진행 규칙, 로컬 저장, AI 동의·철회·삭제 동작은 바꾸지 않습니다. 화면 층만 교체합니다.
미완성 화면은 기존 피처 플래그(`android_core_flow`, `ios_core_flow`) 뒤에 둡니다.
소리는 이 문서의 범위 밖입니다. 나중에 넣는다면 햅틱과 같은 순간에만 내고 AI 대기에는 넣지 않으며, 무음 스위치와 시스템 설정을 따릅니다.
