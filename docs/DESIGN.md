---
name: Smallnext
description: 큰 목표를 지금 할 수 있는 작은 다음 행동 하나로 보여 주는 플래너
colors:
  background: "#F6F7F9"
  background-dark: "#12141A"
  ink: "#101828"
  ink-dark: "#F2F1EC"
  ink-secondary: "#4B5365"
  ink-secondary-dark: "#A3A8B5"
  highlighter: "#FFD84D"
  highlighter-dark: "#FFD84D52"
  chip: "#E9EBF0"
  chip-dark: "#23262E"
  sheet: "#FFFFFF"
  sheet-dark: "#1B1E25"
  divider: "#D5D9E2"
  divider-dark: "#343944"
  input-border: "#767C8C"
  input-border-dark: "#7C8294"
  danger: "#B42318"
  danger-dark: "#F97066"
typography:
  action:
    fontFamily: "AppleMyungjo (iOS), Noto Serif CJK (Android)"
    fontSize: "28px"
    fontWeight: 700
  completion:
    fontFamily: "AppleMyungjo (iOS), Noto Serif CJK (Android)"
    fontSize: "26px"
    fontWeight: 700
  screen-title:
    fontFamily: "AppleMyungjo (iOS), Noto Serif CJK (Android)"
    fontSize: "23px"
    fontWeight: 700
  sheet-title:
    fontFamily: "AppleMyungjo (iOS), Noto Serif CJK (Android)"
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
components:
  button-primary:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.background}"
    rounded: "{rounded.button}"
    height: "48px"
  button-primary-dark:
    backgroundColor: "{colors.ink-dark}"
    textColor: "{colors.background-dark}"
    rounded: "{rounded.button}"
    height: "48px"
  button-outline:
    textColor: "{colors.ink}"
    rounded: "{rounded.button}"
    height: "48px"
  button-destructive:
    textColor: "{colors.danger}"
    height: "48px"
  chip:
    backgroundColor: "{colors.chip}"
    textColor: "{colors.ink}"
    rounded: "{rounded.chip}"
  sheet:
    backgroundColor: "{colors.sheet}"
    rounded: "{rounded.sheet}"
---

# Design System: Smallnext

앱 화면의 색·글꼴·구성·문구·모션·아이콘의 기준입니다. 구현자와 리뷰어가 화면을 바꿀 때 이 문서를 먼저 읽습니다.
확정 결정과 그 근거는 [Issue #8의 재결정 댓글](https://github.com/minjunkim-labs/smallnext/issues/8#issuecomment-7570982514)에 있습니다. 문구와 값의 기준은 이 문서이고, 댓글에는 결정과 그 근거를 적습니다. 이 문서는 그 결정을 구현에 쓰는 값으로 옮긴 것입니다.
화면 그림은 [리뉴얼 시안](prototypes/ui-renewal/README.md)에 있습니다. 시안은 HTML 목업이며 실제 기기 검증이나 사용성 결과가 아닙니다.

맨 위 frontmatter의 토큰이 기준값입니다. 본문은 그 값을 어디에 왜 쓰는지 설명합니다. 크기 단위 `px`는 iOS pt, Android dp(글자는 sp)로 읽습니다. `-dark`가 붙은 토큰은 어두운 모드 값입니다.

## Overview

**Creative North Star: "형광펜 노트"**

종이 노트에 오늘 할 한 줄만 적고 형광펜으로 표시하는 감각입니다.

- 실행 화면은 행동 하나가 주인입니다. 카드·테두리·대상 이름·입력창을 기본 화면에 두지 않습니다.
- 대상 이름을 기본 화면에서 빼는 것은 Issue #8의 사용성 확인에서 '대상을 이해하지 못했다'고 판정된 수정(대상 이름·설명 항상 표시)을 되돌리는 일입니다. 대상 설명은 `설명·메모` 시트로 옮기되, 구현 뒤 사용자가 행동의 대상을 이해하는지 다시 확인하고 못 하면 이 결정을 다시 엽니다.
- 형광펜은 이 앱의 유일한 장식입니다. 화면의 주인 한 줄에만 긋습니다. 실행 화면에서는 행동 글이고, 행동이 없는 화면(목표 입력, 대기, 보류 등)에서는 제목 한 줄입니다. 오류 화면의 제목에는 긋지 않습니다. 진행 중 막대도 형광펜 색을 쓰되 의미는 문구로 전달하고 막대만으로 상태를 알리지 않습니다.
- 나머지는 조용히 둡니다. 색은 먹색과 회백색, 형광 노랑 하나입니다.

**Key Characteristics:**
- 화면마다 형광펜 한 줄
- 먹색·회백색·형광 노랑 세 가지 색
- 명조 제목과 고딕 본문
- 카드와 테두리 없는 평평한 화면, 하단 시트로 깊이 표현

## Colors

먹색과 회백색 위에 형광 노랑 하나만 얹는 팔레트입니다.

### Primary
- **형광펜** (`{colors.highlighter}`, 어두운 모드는 같은 노랑을 투명도 32%로): 행동 글 뒤 표시. 진행 중 막대에도 씁니다.

### Neutral
- **배경** (`{colors.background}` / `{colors.background-dark}`): 화면 바탕.
- **본문** (`{colors.ink}` / `{colors.ink-dark}`): 글, 주 버튼 바탕(어두운 모드는 반대로).
- **보조 글자** (`{colors.ink-secondary}` / `{colors.ink-secondary-dark}`): 설명, 힌트.
- **칩** (`{colors.chip}` / `{colors.chip-dark}`): 예시 칩 바탕.
- **시트** (`{colors.sheet}` / `{colors.sheet-dark}`): 하단 시트 바탕.
- **구분선** (`{colors.divider}` / `{colors.divider-dark}`): 목록 구분선, 시트 손잡이(장식).
- **입력 테두리** (`{colors.input-border}` / `{colors.input-border-dark}`): 입력창·윤곽 버튼의 테두리.
- **삭제** (`{colors.danger}` / `{colors.danger-dark}`): 삭제·철회 버튼 글자.

WCAG 대비 계산값: 밝은 모드 본문 16.6:1, 보조 7.2:1, 삭제 6.1:1, 형광펜 위 본문 12.8:1. 어두운 모드 본문 16.3:1, 보조 7.7:1, 삭제 6.6:1, 형광펜 위 본문 6.8:1(`#FFD84D`를 배경 위에 알파 0.32로 합성한 `#5E532A` 기준).
입력 테두리 대비: 밝은 모드 배경 위 3.9:1, 시트 위 4.2:1. 어두운 모드 배경 위 4.8:1, 시트 위 4.4:1. 입력창·버튼의 경계처럼 기능을 알리는 글자 아닌 요소는 3:1 이상(WCAG 1.4.11)이어야 하므로 칩·구분선 색을 테두리에 쓰지 않습니다.

### Named Rules

**The One Highlighter Rule.** 형광펜은 화면의 주인 한 줄에만 긋습니다. 오류 화면의 제목에는 긋지 않습니다.

**The Contrast Floor Rule.** 색 값을 바꾸면 대비를 다시 계산하고 글자는 4.5:1, 글자 아닌 요소는 3:1 미만으로 내리지 않습니다. 형광펜은 장식이라 의미를 색만으로 전달하지 않습니다.

## Typography

**Display Font:** 시스템 명조(Android Noto Serif CJK, iOS 애플명조) 700
**Body Font:** 시스템 고딕

**Character:** 행동 글과 제목만 명조로 써서 노트에 적은 한 줄처럼 보이게 하고, 나머지는 고딕으로 조용히 둡니다.

### Hierarchy
- **행동 글** (`{typography.action}`): 실행 화면의 행동 한 줄.
- **완료 전환 문구** (`{typography.completion}`): `하나 끝났어요.`
- **화면 제목** (`{typography.screen-title}`): 행동이 없는 화면의 제목.
- **시트 제목** (`{typography.sheet-title}`): 하단 시트의 제목.
- **본문** (고딕, 15~17): 설명, 입력, 버튼.
- **보조** (고딕, 13~14): 힌트, 메타.

### Named Rules

**The No Bundle Rule.** 글꼴 파일을 번들하지 않습니다. 한글 명조가 기기에서 고딕으로 대체되어 모양이 무너지면 번들을 별도 PR로 제안합니다. 번들하면 [THIRD_PARTY_NOTICES](../THIRD_PARTY_NOTICES.md)도 갱신합니다.

- iOS 애플명조가 기기에 기본으로 있는지도 실제 기기에서 확인합니다.
- 명조 700은 기기에 굵은 명조가 없으면 합성 굵기가 될 수 있습니다. 실제 기기 확인 항목에 굵기를 넣습니다. 사용자의 글꼴 크기 설정을 따릅니다.

## Layout

### 실행 화면 구성

위에서 아래로: 머리줄(왼쪽 `목표`, 오른쪽 `N개 완료`), 행동 글(형광펜), `약 N분`과 `끝나면: <완료 조건>`, 하단 고정 막대(`완료`, `더 작게`, `나중에`).

- 머리줄은 최종 목표 문구를 보이지 않습니다. `목표`를 누르면 목표 시트가 열립니다.
- `N개 완료`는 선택한 목표에서 완료한 행동의 누적 수입니다. 칸이나 막대 없이 문구만 씁니다. 목표 완료로 읽히지 않도록 스크린리더 라벨은 `완료한 행동 N개`로 둡니다.
- 대상 설명, 자료 링크, 앞서 남긴 결과, 결과 메모는 `설명·메모` 시트에 둡니다. 시트는 끌어올려서도, 보이는 버튼으로도 열 수 있어야 합니다. 제스처만으로 열리게 하지 않습니다.
- `더 작게`를 누르면 글이 더 작은 행동으로 바뀌고 `‘<원래 행동>’의 일부예요. 같은 작업의 남은 범위는 그대로 두었어요.`(현재 문구 유지)와 `되돌리기`가 글 아래에 나옵니다. 남은 범위를 완료로 표시하지 않습니다.

### 간격

좌우 여백 `{spacing.screen-x}`. 버튼 높이 48 이상(iOS 예외는 아래). 터치 영역은 Android `{spacing.touch-min}` 이상입니다. iOS는 기존 구현이 44pt 이상이고, 리뉴얼한 화면의 버튼과 터치 영역은 48pt 이상으로 키웁니다. 키우지 못한 곳은 44pt 아래로 내리지 않고 PR에 적습니다.
고정 하단 막대의 큰 글꼴·가로 화면 규칙은 기존 구현을 유지합니다.

## Elevation & Depth

화면은 평평합니다. 실행 화면에 카드·테두리를 두지 않습니다. 깊이는 하단 시트(`{colors.sheet}` 바탕, 위쪽 모서리 `{rounded.sheet}`)로만 나타냅니다. 이 문서는 그림자 값을 정하지 않았습니다.

## Shapes

주 버튼 모서리 `{rounded.button}`, 시트 모서리 `{rounded.sheet}`, 칩 모서리 `{rounded.chip}`. 형광펜 표시와 모서리 외의 형태 규칙은 [리뉴얼 시안](prototypes/ui-renewal/README.md)을 따릅니다.

## Components

### Buttons
- **주 버튼:** 본문색 바탕에 배경색 글자(어두운 모드는 반대로), 모서리 `{rounded.button}`, 높이 48 이상.
- **윤곽 버튼:** 테두리는 입력 테두리 색(칩·구분선 색을 쓰지 않습니다).
- **삭제·철회:** 삭제 색 글자.
- 문장 안 `되돌리기` 같은 링크도 터치 영역을 48 이상(iOS 예외는 Layout의 간격)으로 구현합니다.

### Chips
- **예시 칩:** 칩 색 바탕, 모서리 `{rounded.chip}`.

### Inputs / Fields
- **테두리:** 입력 테두리 색. 대비는 Colors 절의 값을 지킵니다.

### Sheets
- **목표 시트:** `목표`에서 엽니다. 목표 목록과 목표 보기를 시트 하나로 합칩니다.
- **설명·메모 시트:** 끌어올리기와 보이는 버튼 둘 다로 엽니다. 손잡이는 구분선 색(장식)입니다.

### 형광펜 한 줄 (Signature)
행동 글 뒤에 형광펜 색으로 긋는 표시입니다. 동작은 아래 모션 표를 따릅니다.

### 모션

| 동작 | 모션 | 모션 감소 |
| --- | --- | --- |
| 화면 교체 | 0.18초 페이드 | 같음(페이드만) |
| 완료 | 형광펜이 방금 한 줄을 지나며 지움(약 0.5초), `하나 끝났어요.` 표시, 햅틱 한 번, 약 1초 뒤 다음 행동 | 지우는 선을 움직이지 않고 바로 표시. `하나 끝났어요.` 문구, 햅틱, 약 1초 지연은 그대로 둔다 |
| 더 작게 | 글이 짧아지며 바뀌고 형광펜이 다시 그어짐(약 0.3초). 완료 때 지우는 0.5초와 다른 값 | 새 글과 형광펜을 바로 표시 |

시간과 이동 폭은 비교값입니다. 실제 기기에서 읽기를 방해하면 줄이거나 없앱니다.

## Do's and Don'ts

### Do:
- **Do** 화면마다 주인 한 줄에만 형광펜을 긋습니다.
- **Do** 색을 바꾸면 대비를 다시 계산합니다(글자 4.5:1, 글자 아닌 요소 3:1).
- **Do** 진행·상태의 의미는 문구로 전달합니다.
- **Do** 시트는 제스처와 보이는 버튼 둘 다로 엽니다.

### Don't:
- **Don't** 실행 화면에 카드·테두리·대상 이름·입력창을 두지 않습니다.
- **Don't** 형광펜 말고 다른 장식을 더하지 않습니다.
- **Don't** 오류 화면의 제목에 형광펜을 긋지 않습니다.
- **Don't** 칩·구분선 색을 테두리에 쓰지 않습니다.
- **Don't** 카드를 가르는 기존 분할 모션을 쓰지 않습니다.
- **Don't** 앱 이름 글자를 아이콘과 시작 화면에 넣지 않습니다.

## 문구

같은 뜻에는 같은 말을 씁니다. Android `strings.xml`과 iOS 문구는 같은 값을 씁니다.

| 지금 | 새 문구 |
| --- | --- |
| 목표 목록, 목표 보기 | `목표` (시트 하나) |
| 목표 정리 | `첫 행동 받기` (이 버튼은 완료 조건을 확인하는 화면으로 이어지므로, 구현 뒤 뜻이 맞는지 사용자에게 다시 확인한다) |
| 다음 행동 대기(대기 화면 제목) | `다음 행동을 찾고 있어요.` 제안 실패·연결 문제(problem)가 있을 때는 이 제목을 쓰지 않고 오류 문구를 제목으로 둔다 |
| 완료 직후 전환 | `하나 끝났어요.` (완료를 누른 직후 약 1초만. 대기 제목이나 재실행 뒤 화면에는 쓰지 않는다) |
| 보류 중(화면 제목), 보류한 행동(목록 소제목) | 둘 다 `나중에 할 행동`. 다른 행동이 없는 보류 화면은 제목 하나로 합치고, 대기·오류 화면과 목표 시트의 보류 목록에는 소제목을 남긴다 |
| 재개 | `다시 시작` |
| 목표 중단(제목과 버튼 겸용) | 버튼 `중단`(스크린리더 라벨은 `목표 중단` 유지), 화면 제목 `중단한 목표`, 목록 상태 라벨 `중단` |
| 완료한 행동 %d개 / 완료 조건: %s | `N개 완료` / `끝나면: <완료 조건>` |
| 약 N분 · 예상 | `약 N분` |
| 대상: <이름> | 설명·메모 시트의 제목 |

시안 속 문구 중 이 표에 없는 것(예: `첫 행동을 찾고 있어요`, `남길 결과`, 동의 버튼)은 예시입니다. 구현 때 현재 문구와 대조해 이 표에 추가하고, 표 문구와 겹치는 문구(`다음 행동을 준비하고 있어요.`, 시트 제목과 소제목 `목표`)도 그때 정합니다.
표에 없는 화면 문구(`undo_notice`, `resume_moves_current`, TalkBack·VoiceOver 안내의 보류·재개·목표 보기 포함)도 같은 규칙을 씁니다: 보류는 `나중에`, 재개는 `다시 시작`, 목표 보기는 `목표`. 안내 문구의 뜻은 바꾸지 않고 말만 맞추며, 완료·보류·오류 상태를 서로 다른 말로 구분합니다(보류를 완료처럼 들리게 하지 않습니다). 문구 바꾸는 PR은 그 문구를 찾는 테스트와, 현재 버튼 이름을 적은 문서(`feature-map.md`, `DEVELOPMENT.md`, `IOS_DEVICE_VALIDATION.md`, `SERVER_AI.md`)와 공개 개인정보 처리방침(`infra/production/site/privacy/index.html`, 운영 경로라 배포도 따름)도 함께 고칩니다.
표의 문구는 화면에 보이는 말만 바꿉니다. 코드와 문서의 도메인 용어(보류, 재개, 목표 중단 등)는 [GLOSSARY](../GLOSSARY.md)를 따르며 바꾸지 않습니다. 오류는 사과하지 않고 원인과 다음 행동을 함께 씁니다.

## 브랜드 자산

- 앱 아이콘: 먹색 `#101828` 바탕에 노란 꺾쇠(`#FFD84D`)와 흐린 꺾쇠(흰색 28%)가 앞으로 나아가는 글자 없는 기호. 시안은 [icons.html](prototypes/ui-renewal/icons.html)의 2번입니다.
- Android 적응형 아이콘은 글리프를 가운데 약 62% 안에 둡니다. 흐린 꺾쇠 끝이 이 영역을 넘으므로 아이콘을 만드는 PR에서 72/108 잘림과 원형 마스크로 다시 확인합니다. Android 13 단색 아이콘 레이어도 만듭니다.
- 시작 화면: 먹색 배경에 아이콘 기호만 둡니다. 밝은·어두운 모드 모두 같습니다.
- 앱 이름 글자는 아이콘과 시작 화면에 넣지 않습니다. 공식 출시 이름과 상표 검토가 끝나지 않았습니다([README](../README.md#제품-방향)).

## 유지하는 것

접근성 구현(TalkBack·VoiceOver 안내 문구 규칙, 큰 글꼴 대응, 모션 감소, 터치 영역은 위 기준 이상), 진행 규칙, 로컬 저장, AI 동의·철회·삭제 동작은 바꾸지 않습니다. 화면 층만 교체합니다.
미완성 화면은 기존 피처 플래그(`android_core_flow`, `ios_core_flow`) 뒤에 둡니다. `ios_core_flow`는 `remove_by`가 2026-12-31이라 날짜가 지나면 저장소 검사가 실패합니다. 리뉴얼을 플래그 뒤에서 하려면 첫 구현 PR에서 두 플래그의 날짜를 늘립니다.
