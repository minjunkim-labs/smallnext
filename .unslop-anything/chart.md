# Chart

Stack: SwiftUI (iOS 17.0+, SmallnextCore package, GRDB), Jetpack Compose Material 3 (Android, Room)
Platforms: iOS first, then Android. Phones only. Each app follows its own OS design language.
Visits: on

Design authority: docs/DESIGN.md ("형광펜 노트", Issue #8). Read it before every review. The current code still shows the pre-renewal look (green accent, bordered action card, card split motion), which DESIGN.md has already decided to replace. Review against DESIGN.md, not against the incumbent look.
Product context: docs/PRODUCT.md.

## Top tasks
1. Turn a goal into a first action: goal input -> goal confirmation (CoreFlowView / CoreFlowScreen, `goalInput`, `preparingGoal`).
2. Finish or shrink the current action: current action screen with the pinned 완료 / 더 작게 bar.

## Users and context
Individuals who have a goal but find it hard to decide how to start (confirmed by the owner, 2026-12-12). Usage situation has not been recorded.

## Brand
- Color: 먹색 #101828, 회백색 #F6F7F9, 형광 노랑 #FFD84D, from docs/DESIGN.md frontmatter. The current green (#2E4529-ish) is pre-renewal and is not the brand.
- Type: system Myungjo 700 for the action line and titles, system sans for everything else (docs/DESIGN.md).
- Keep: the highlighter is the only decoration, on the one main line per screen. No cards or borders on the action screen.
- Style: none

## Accepted
- glow-shadow (CoreFlowView.swift:713): false positive, radius 0 offset shadow; the card goes away in the renewal anyway. Decided in visit 2026-12-12-0036.

## Off limits
- Progress rules, local storage, and AI consent / withdrawal / deletion behavior: DESIGN.md "유지하는 것" says the renewal replaces only the screen layer.
