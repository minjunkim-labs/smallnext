import SwiftUI
import SmallnextCore

@MainActor
struct CoreFlowView: View {
    let flow: ProgressFlow
    let account: AnonymousAccount?

    @State private var goalInputDraft = GoalInput()
    @State private var goalContextExpanded = false
    @State private var criteriaText = ""
    /// `목표` 시트다. 목표 목록과 선택한 목표 보기를 하나로 합쳤다.
    @State private var showingGoals = false
    @State private var editingGoal = false
    /// `목표` 시트 안에서 `AI와 내 정보` 화면을 열었는지다.
    @State private var showingAIInfo = false
    /// `AI와 내 정보`에서 `오픈소스 라이선스` 화면을 열었는지다.
    @State private var showingLicenses = false
    @State private var goalStatement = ""
    @State private var showingDeletion = false
    @State private var deletionGoal: GoalDetails?
    @State private var goalInputProblem: String?
    /// 형식이 맞지 않는 선택 입력이다. 각 입력란 아래에 안내를 보이고, 그 입력을 고치면 그 안내만 지운다.
    @State private var invalidGoalFields: [GoalContextField] = []
    /// 다음 갱신에서 초점을 받을 첫 오류 입력란이다.
    @State private var goalFieldToFocus: GoalContextField?
    @FocusState private var focusedGoalField: GoalKeyPath?
    @FocusState private var criteriaFocused: Bool
    @AccessibilityFocusState private var readGoalField: GoalKeyPath?
    @State private var answerText = ""
    @State private var draftText = ""
    @State private var showingNotes = false
    @State private var headerHeight: CGFloat = 0
    @State private var viewportHeight: CGFloat = 0
    @State private var storageFailed = false
    /// 저장하지 않은 새 정보 초안이 입력란에 있는지다.
    @State private var editingSupplemental = false
    @State private var supplementalText = ""
    @State private var supplementalFeedback: String?
    @AccessibilityFocusState private var sheetTitleFocused: Bool
    @AccessibilityFocusState private var noticeFocused: Bool
    @AccessibilityFocusState private var questionFocused: Bool
    @AccessibilityFocusState private var supplementalInputFocused: Bool
    @AccessibilityFocusState private var supplementalSavedFocused: Bool
    @AccessibilityFocusState private var supplementalFeedbackFocused: Bool
    @FocusState private var supplementalKeyboardFocused: Bool
    /// 완료 연출이다. 값이 있는 동안 다음 화면 대신 `하나 끝났어요.`를 보인다. 진행 모델은 기다리지 않는다.
    @State private var completion: Completion?
    /// 완료 불티가 병에 닿았는지다. 닿은 뒤 병이 새 점을 보인다.
    @State private var completionArrived = false
    /// 완료 화면이 다음 화면으로 바뀌는 중인지다.
    @State private var leavingCompletion = false
    /// 완료 연출 중에 바뀐 화면의 안내다. 보이는 화면과 맞추고 완료 안내를 덮지 않도록 연출이 끝날 때 읽는다.
    @State private var heldAnnouncement: String?
    /// 더 작게 연출이다. 값이 있는 동안 명령을 잠시 누를 수 없다.
    @State private var scatter: Scatter?
    /// 불티가 출발하는 행동 글 자리와 도착하는 병 자리다(`effectSpace` 기준).
    @State private var textFrame: CGRect?
    @State private var jarFrame: CGRect?
    /// 행동마다 잰 행동 글과 그 아래 내용의 높이다. 화면이 바뀌는 동안 사라지는 행동도 다시 재므로 행동 ID로 나눈다.
    @State private var contentHeights: [Int64: CGFloat] = [:]
    /// 실행·대기 화면과 완료 연출의 병이 함께 쓰는 움직임 시계다.
    @State private var jarMotion = JarMotion()
    /// 이 목표의 대기 화면이 병을 이미 보였는지다. 그 병이 실행 화면으로 이어지므로 빈 병이 사라졌다가 다시 떠오르지 않게 한다.
    /// 행동을 기다리는 화면이 병을 이미 보인 목표다. 그 목표의 실행 화면에서는 병이 다시 떠오르지 않는다(Android `waitedGoal`과 같음).
    @State private var waitedGoal: Int64?
    /// 되돌린 원래 행동이다. 이 행동이 현재 행동인 동안 작은 행동이 보류로 간 것을 알린다.
    @State private var undoneActionID: Int64?
    @AppStorage(SmallerHint.key) private var smallerHintSeen = false
    @AppStorage(AIConsent.key) private var aiConsent = false
    @State private var consent = ConsentPrompt()
    /// 모든 기록과 계정을 지우는 중이다. 결과를 볼 때까지 `목표` 시트를 닫지 않는다.
    @State private var deletingAll = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    private static let effectSpace = "fireflyEffects"

    private var trimmedGoal: String {
        goalInputDraft.statement.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var headerLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: FireflySpacing.compact))
            // 버튼 높이가 48pt라서 틀 위쪽이 아니라 글자 기준선에 맞춘다.
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
    }

    /// 나란히 두는 두 칸이다. 접근성 글자 크기에서는 위아래로 쌓는다.
    private func pair<Content: View>(_ alignment: VerticalAlignment = .top, spacing: CGFloat = FireflySpacing.command,
                                     @ViewBuilder content: () -> Content) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: FireflySpacing.compact))
            : AnyLayout(HStackLayout(alignment: alignment, spacing: spacing))
        return layout { content() }
    }

    var body: some View {
        VStack(spacing: 0) {
            scrollingScreen
            // 완료 연출 동안에는 다음 화면이 오기 전이라도 막대를 그 자리에 둔다(누를 수 없음).
            if completion != nil {
                if barShown { actionBar(nil) }
            } else if case .currentAction(_, let smaller) = flow.screen, barShown {
                actionBar(smaller)
            }
        }
        // 완료 불티는 글자를 덮지 않게 바탕과 글 사이에 그린다. 불티 층은 터치를 받지 않고 스크린리더가 건너뛴다.
        .background {
            if let completion, !completion.reduced {
                EmberLayer(key: completion.id) { context, seconds in
                    context.drawCompletion(completion, jar: jarFrame, seconds: seconds)
                }
                // 완료는 애니메이션 안에서 시작한다. 불티는 페이드 없이 바로 나온다.
                .transition(.identity)
            }
        }
        // 막대와 상태 표시줄 뒤까지 바탕 하나가 이어진다.
        .background { nightBackground.ignoresSafeArea() }
        // 더 작게 불티는 화면 위에 겹친다.
        .overlay {
            if let scatter {
                EmberLayer(key: scatter.id) { context, seconds in context.drawScatter(scatter, seconds: seconds) }
            }
        }
        .coordinateSpace(.named(Self.effectSpace))
        // 완료: 불티가 병에 닿는 순간 새 점, 연출이 끝나면 다음 화면. 모션 줄이기면 바로 새 점, 약 1초 뒤 다음 화면. 햅틱은 시작할 때 냈다.
        .task(id: completion?.id) {
            guard let running = completion else { return }
            if !running.reduced {
                try? await Task.sleep(for: .seconds(FireflyMotion.complete * FireflyMotion.completeArrive))
            }
            guard completion?.id == running.id else { return }
            completionArrived = true
            try? await Task.sleep(for: .seconds(running.reduced
                ? FireflyMotion.reducedCompletion
                : FireflyMotion.complete * (1 - FireflyMotion.completeArrive)))
            guard completion?.id == running.id else { return }
            endCompletion()
            // 연출 중에 바뀐 화면(다음 행동·보류·오류)은 지금 보이고, 그 안내도 지금 읽는다.
            if case .currentAction = flow.screen { Haptics.light() }
            if let heldAnnouncement { AccessibilityNotification.Announcement(heldAnnouncement).post() }
            heldAnnouncement = nil
        }
        .task(id: leavingCompletion) {
            guard leavingCompletion else { return }
            try? await Task.sleep(for: .seconds(Motion.nextCard))
            leavingCompletion = false
        }
        .task(id: scatter?.id) {
            guard let running = scatter else { return }
            try? await Task.sleep(for: .seconds(FireflyMotion.smaller))
            if scatter?.id == running.id { scatter = nil }
        }
        // 다시 열면 문구 수정은 처음 상태다.
        .sheet(isPresented: $showingGoals, onDismiss: {
            editingGoal = false
            showingAIInfo = false
            showingLicenses = false
        }) {
            goalSheet.fireflySheet().interactiveDismissDisabled(deletingAll)
        }
        .sheet(isPresented: $consent.isPresented, onDismiss: { closeConsent() }) {
            AIConsentSheet(agreeTitle: consent.agreeTitle, agree: {
                aiConsent = true
                consent.agree()
            }, later: { consent.isPresented = false })
            .fireflySheet()
        }
        .sheet(isPresented: $showingNotes) {
            if case .currentAction(let card, _) = flow.screen {
                notesSheet(card).fireflySheet().presentationDetents([.medium, .large])
            }
        }
        .onAppear {
            restoreSupplementalDraft()
            restoreDraft()
            goalInputDraft = flow.goalInput
            restoreSuggestionDraft()
        }
        .onChange(of: flow.goalDetails?.id) { _, _ in
            restoreSupplementalDraft()
            goalInputDraft = flow.goalInput
            restoreSuggestionDraft()
            goalContextExpanded = false
            // 이전 목표의 문구 수정이 다른 목표에 남지 않는다.
            editingGoal = false
            // 다른 목표로 옮기거나 목표를 중단·삭제하면 이전 목표의 연출을 끝낸다.
            endCompletion()
            heldAnnouncement = nil
            scatter = nil
            restoreDraft()
        }
        .onChange(of: flow.screen) { oldScreen, newScreen in
            if case .currentAction(let oldCard, let oldSmaller) = oldScreen,
               case .currentAction(let newCard, let newSmaller) = newScreen,
               oldCard.id == newCard.id {
                // 초안 자동 저장은 같은 질문의 답과 펼친 설명을 지우거나 상태를 다시 알리지 않는다.
                if oldSmaller == newSmaller { return }
            } else {
                restoreDraft()
                // 시트의 메모는 보던 행동의 것이다. 행동이 바뀌면 닫는다.
                showingNotes = false
            }
            if newScreen == .goalInput { goalInputDraft = flow.goalInput }
            // 진행 화면(현재 행동·다음 행동 대기·보류)을 떠나면(예: 같은 목표 중단) 연출을 끝내고 새 화면을 바로 알린다.
            switch newScreen {
            case .currentAction, .awaitingNextAction, .onHold: break
            default:
                endCompletion()
                heldAnnouncement = nil
            }
            // 답 입력은 지금 보이는 질문에만 쓴다.
            restoreSuggestionDraft()
            // 되돌린 원래 행동을 벗어나면 보류 안내를 지운다.
            if case .currentAction(let card, _) = newScreen, card.id == undoneActionID {} else { undoneActionID = nil }
            // `complete()`가 같은 갱신에서 연출을 이미 시작했다.
            var completed = false
            if case .currentAction(let card, _) = oldScreen { completed = completion?.actionID == card.id }
            if !completed { startEffects(from: oldScreen, to: newScreen) }
            announceChange(from: oldScreen, to: newScreen, completed: completed)
        }
    }

    /// 하단 막대 위의 스크롤하는 부분이다.
    private var scrollingScreen: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: FireflySpacing.section) {
                    // 선택한 목표가 있으면 그 문구를 한 줄로 보인다. 길면 문구가 줄고 완료 수는 그대로다. 전체 문구는 `목표` 시트에서 본다.
                    headerLayout {
                        Button { showingGoals = true } label: {
                            HStack(alignment: .firstTextBaseline, spacing: 4) {
                                koreanText(flow.goalDetails?.statement ?? "목표")
                                    .font(.subheadline.weight(.semibold))
                                    .lineLimit(1)
                                    .truncationMode(.tail)
                                // 시트가 열린다는 뜻의 장식이다.
                                FireflyIcon(name: "chevron.down", size: 14).font(.caption2.weight(.semibold))
                            }
                        }
                        .buttonStyle(.fireflyLeading)
                        .accessibilityLabel("목표")
                        .accessibilityValue(flow.goalDetails?.statement ?? "")
                        .layoutPriority(1)
                        if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                        if let completedCount {
                            // 목표 완료로 읽히지 않게 스크린리더에는 행동 수로 읽힌다.
                            koreanText("\(completedCount)개 완료")
                                .fireflyFont(.secondary)
                                .foregroundStyle(FireflyColor.inkSecondary)
                                .lineLimit(1)
                                .accessibilityLabel("완료한 행동 \(completedCount)개")
                                .layoutPriority(2)
                        }
                    }
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }

                    // 상태별 뷰를 위쪽에 맞춰 교체한다. 이동 없이 투명도 전환만 쓴다.
                    ZStack(alignment: .topLeading) {
                        screenContent
                            .modifier(SuggestionTimingMarker(sample: flow.timingSample))
                            .id(screenIdentity)
                            .transition(screenTransition)
                    }
                    .animation(.easeInOut(duration: Motion.nextCard), value: screenIdentity)

                    // 새 정보 저장 실패는 입력란 아래에서 따로 알린다.
                    if storageFailed && !commandsPinned && supplementalFeedback == nil {
                        storageFailureText
                    }
                    if let goalInputProblem {
                        koreanText(goalInputProblem).fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(FireflySpacing.screenX)
                .frame(maxWidth: FireflySpacing.contentMaxWidth, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { viewportHeight = $0 }
            // 분 칸의 숫자 키보드에는 Return이 없다. 아래로 끌어 키보드를 닫는다.
            .scrollDismissesKeyboard(.interactively)
            // 질문이 오거나 다시 열 때 막대가 사라지므로, 카드 아래의 질문을 보이게 한다.
            .onChange(of: smallerQuestionShown, initial: true) { _, shown in
                guard shown else { return }
                // 질문 뷰가 배치된 다음에 스크롤해야 위치를 찾는다.
                DispatchQueue.main.async {
                    withAnimation(reduceMotion ? nil : .easeInOut(duration: Motion.nextCard)) {
                        proxy.scrollTo(Self.smallerQuestionID, anchor: .bottom)
                    }
                }
            }
        }
        // 바탕이 이어지므로 스크롤한 내용은 상태 표시줄과 하단 막대 뒤에서 가리지 않고 잘라 낸다. 막대가 없으면 화면 아래 끝까지 보인다.
        .mask { Rectangle().ignoresSafeArea(edges: barShown ? [] : .bottom) }
    }

    private var screenIdentity: String {
        if let completion { return "completion-\(completion.id)" }
        return switch flow.screen {
        case .goalInput: "goalInput"
        case .stoppedGoal: "stoppedGoal"
        case .insufficientInfo(let notice, _): "insufficientInfo-\(notice.requestID)"
        case .actionQuestion: "actionQuestion-\(flow.suggestionInput?.requestID ?? 0)"
        case .preparingGoal: "preparingGoal"
        case .awaitingFirstAction(_, let problem): "awaitingFirstAction-\(String(describing: problem))"
        case .currentAction(let card, _): "currentAction-\(card.id)"
        case .awaitingNextAction(let problem): "awaitingNextAction-\(String(describing: problem))"
        case .onHold(_, let status): "onHold-\(String(describing: status))"
        }
    }

    /// 화면 교체 페이드다. 다음 행동은 글 줄 수가 달라 완료 화면의 문구나 병과 겹칠 수 있으므로, 완료 화면이 먼저 사라진 뒤 나온다.
    private var screenTransition: AnyTransition {
        let half = Motion.nextCard / 2
        let leave = AnyTransition.opacity.animation(.easeIn(duration: half))
        if completion != nil { return .asymmetric(insertion: .opacity, removal: leave) }
        if leavingCompletion { return .asymmetric(insertion: .opacity.animation(.easeOut(duration: half).delay(half)), removal: leave) }
        return .opacity
    }

    @ViewBuilder
    private var screenContent: some View {
        if let completion {
            completionStage(completion)
        } else {
            flowScreenContent
        }
    }

    @ViewBuilder
    private var flowScreenContent: some View {
        switch flow.screen {
        case .stoppedGoal(let card):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                koreanText("중단한 목표").fireflyFont(.screenTitle).accessibilityAddTraits(.isHeader)
                koreanText("진행 상태와 입력·기록을 보관했어요.")
                    .fixedSize(horizontal: false, vertical: true)
                if let card {
                    koreanText("마지막 행동").fireflyFont(.fieldLabel).accessibilityAddTraits(.isHeader)
                    koreanText(card.task).fixedSize(horizontal: false, vertical: true)
                    resultSection("이 행동에 남긴 결과", results: card.results)
                    if !card.draft.isEmpty {
                        koreanText("입력 초안").fireflyFont(.fieldLabel).accessibilityAddTraits(.isHeader)
                        koreanText(card.draft).fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        case .preparingGoal(let question, let criteria, let problem):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                if let question, problem == nil {
                    // 질문이 곧 제목이고 입력란의 이름이다.
                    screenTitle(question)
                    TextField("목표 확인 질문 답", text: suggestionBinding($answerText), prompt: fireflyPrompt("예: 이번 주 안에 내야 해요"), axis: .vertical)
                        .accessibilityLabel("목표 확인 질문 답")
                        .fireflyExample("예: 이번 주 안에 내야 해요", isEmpty: answerText.isEmpty)
                        .fireflyField()
                    suggestionButton("답 보내기") { try flow.answerGoalQuestion(answerText) }
                        .disabled(answerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    reportButton(.question, question)
                } else if let criteria, problem == nil {
                    criteriaReview
                    // 고친 글이 아니라 AI가 제안한 완료 조건을 보낸다.
                    reportButton(.completionCriteria, criteria)
                } else {
                    suggestionStatus(problem, stage: .goal)
                }
            }
        case .goalInput:
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                screenTitle("무엇을 이루고 싶나요?")
                goalField("목표 한 문장", prompt: GoalExample.prompt, field: \.statement,
                          minLines: goalContextExpanded ? 1 : 3, showsTitle: false)
                goalExamples
                goalContextToggle
                if goalContextExpanded { goalContextFields }
                suggestionButton("첫 행동 받기", agree: "동의하고 첫 행동 받기") { try flow.prepareGoal() }
                .disabled(trimmedGoal.isEmpty)
            }
            .onChange(of: goalFieldToFocus) { _, field in
                guard let field else { return }
                goalFieldToFocus = nil
                // 접어 둔 선택 입력이 펼쳐져 배치된 다음에 초점을 옮긴다.
                DispatchQueue.main.async {
                    focusedGoalField = field.keyPath
                    readGoalField = field.keyPath
                }
            }
        case .insufficientInfo(let notice, let isPrevious):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                screenTitle("조금만 더 알려 주세요")
                    .accessibilityFocused($noticeFocused)
                koreanText(notice.reason)
                    .fixedSize(horizontal: false, vertical: true)
                if isPrevious, flow.supplementalContext?.hasChangesSinceNotice != true {
                    secondaryText("이전 입력에 대한 안내예요")
                }
                if let goalID = flow.goalDetails?.id { supplementalEditor(goalID: goalID) }
                commandButton("돌아가기", prominent: false) {
                    if notice.requestKind == .smaller {
                        try flow.dismissInformationNotice()
                        editingSupplemental = false
                    } else { showingGoals = true }
                }
                .accessibilityHint(notice.requestKind == .smaller ? "현재 행동으로 돌아가요. 저장한 행동과 안내를 유지해요." : "목표로 돌아가요. 저장한 목표와 안내를 유지해요.")
                reportButton(.notice, notice.reason)
            }
            .accessibilityElement(children: .contain)
            .onAppear {
                restoreSupplementalDraft()
                if editingSupplemental {
                    supplementalKeyboardFocused = true
                    supplementalInputFocused = true
                } else { noticeFocused = true }
            }
        case .actionQuestion(let question):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                questionAnswer(question, prompt: "예: 이번 주 안에 내야 해요", asTitle: true)
                commandButton("돌아가기", prominent: false) { showingGoals = true }
                    .accessibilityHint("목표로 돌아가요. 작성 중인 답은 보존해요.")
                reportButton(.question, question)
            }
        case .awaitingFirstAction(_, let problem):
            actionStatus(problem, stage: .firstAction)
        case .currentAction(let card, let smaller):
            actionScreen(card, smaller: smaller)
        case .awaitingNextAction(let problem):
            actionStatus(problem, stage: .nextAction)
        case .onHold(let deferred, let status):
            onHold(deferred, status: status)
        }
    }

    /// 새 정보 입력란과 버튼 하나다. 저장하기 전에는 `저장`, 저장한 뒤에는 `이 정보로 다시 제안`이다. 다시 고치면 `저장`으로 돌아간다.
    /// 저장과 보내기는 따로 누르고, 저장하지 않은 초안은 보내지 않는다.
    @ViewBuilder
    private func supplementalEditor(goalID: Int64) -> some View {
        TextField("추가로 알려줄 내용", text: Binding(get: { supplementalText }, set: { text in
            // 초점만 옮겨도 같은 글자로 불릴 수 있다. 고쳤을 때만 초안으로 저장한다.
            guard flow.goalDetails?.id == goalID, text != supplementalText else { return }
            supplementalText = text
            editingSupplemental = true
            supplementalFeedback = nil
            consent.clearNotice()
            do {
                try flow.updateSupplementalDraft(text, for: goalID)
                storageFailed = false
            } catch { reportSupplementalFailure(error) }
        }), prompt: fireflyPrompt("예: 경력은 3년이에요"), axis: .vertical)
        .lineLimit(3...)
        .accessibilityLabel("추가로 알려줄 내용")
        .accessibilityHint("작성 중인 초안은 이 목표에만 저장하며 AI에 보내지 않아요.")
        .accessibilityFocused($supplementalInputFocused)
        .focused($supplementalKeyboardFocused)
        .fireflyExample("예: 경력은 3년이에요", isEmpty: supplementalText.isEmpty)
        .fireflyField()
        if let supplementalFeedback {
            koreanText(supplementalFeedback)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityFocused($supplementalFeedbackFocused)
        }
        switch SupplementalStep(flow: flow, text: supplementalText, editing: editingSupplemental) {
        case .save(let enabled):
            Button("저장") { saveSupplemental(goalID: goalID) }
                .buttonStyle(.fireflyPrimary)
                .disabled(!enabled)
        case .send:
            pair(.firstTextBaseline, spacing: FireflySpacing.compact) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    FireflyIcon(name: "checkmark", color: FireflyColor.firefly)
                    koreanText("저장됨").fireflyFont(.metaValue)
                }
                secondaryText("아직 AI에 안 보냈어요")
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Self.supplementalSavedMessage)
            .accessibilityFocused($supplementalSavedFocused)
            suggestionButton("이 정보로 다시 제안",
                             hint: "확인해 저장한 새 정보로 원래 요청을 한 번 이어가요. 작성 중인 초안은 보내지 않아요.") {
                try flow.retrySuggestion()
            }
        }
    }

    private static let supplementalSavedMessage = "저장됨. 아직 AI에 안 보냈어요"

    private func saveSupplemental(goalID: Int64) {
        guard run({ try flow.confirmSupplementalContext(supplementalText, for: goalID) }) else { return }
        editingSupplemental = false
        supplementalKeyboardFocused = false
        // 이미 보낸 내용과 같거나 지운 것이면 보낼 것이 없어 저장만 알린다.
        guard flow.canRequestWithNewInformation else {
            supplementalInputFocused = true
            AccessibilityNotification.Announcement("저장됨").post()
            return
        }
        supplementalSavedFocused = true
        AccessibilityNotification.Announcement(Self.supplementalSavedMessage).post()
    }

    private func restoreSupplementalDraft() {
        supplementalText = flow.supplementalContext?.draftText ?? flow.supplementalContext?.confirmedText ?? ""
        editingSupplemental = flow.supplementalContext?.draftText != nil
        supplementalFeedback = nil
    }

    private func reportSupplementalFailure(_ error: Error) {
        let message: String
        if case ProgressFlowError.supplementalContextTooLarge = error {
            message = "내용이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
        } else {
            message = "저장하지 못했어요. 현재 편집 내용을 유지했어요. 다시 시도해 주세요."
        }
        supplementalFeedback = message
        storageFailed = true
        supplementalFeedbackFocused = true
        AccessibilityNotification.Announcement(message).post()
    }

    /// 링크 칸은 URL 키보드(Return은 한 줄에 하나를 위한 줄바꿈), 분 칸은 숫자 키보드를 쓴다. 나머지는 글자 키보드다.
    /// 분은 `Int`로 읽어 ASCII 숫자만 받으므로, 지역 설정의 현지 숫자를 내지 않는 ASCII 숫자 키보드를 쓴다.
    /// 형식이 맞지 않으면 안내를 입력란 바로 아래에 보이고, VoiceOver는 그 안내를 입력란의 이름 뒤에 읽는다.
    private func goalField(_ title: String, prompt: String, field: GoalKeyPath, keyboard: UIKeyboardType = .default,
                           minLines: Int = 1, showsTitle: Bool = true) -> some View {
        let problem = invalidGoalFields.first { $0.keyPath == field }?.problem
        let label = problem.map { "\(title). \($0)" } ?? title
        return VStack(alignment: .leading, spacing: 6) {
            if showsTitle { koreanText(title).fireflyFont(.fieldLabel).fixedSize(horizontal: false, vertical: true) }
            TextField(title, text: Binding(
                get: { goalInputDraft[keyPath: field] },
                set: { updateGoalInput($0, field: field) }
            ), prompt: fireflyPrompt(prompt), axis: .vertical)
                .lineLimit(minLines...)
                .font(.body)
                .keyboardType(keyboard)
                // 링크는 대문자로 바꾸거나 자동 고침하지 않는다.
                .textContentType(keyboard == .URL ? .URL : nil)
                .textInputAutocapitalization(keyboard == .URL ? .never : nil)
                .autocorrectionDisabled(keyboard == .URL)
                .accessibilityLabel(label)
                .focused($focusedGoalField, equals: field)
                .accessibilityFocused($readGoalField, equals: field)
                .fireflyExample(prompt, isEmpty: goalInputDraft[keyPath: field].isEmpty)
                .fireflyField()
            if let problem {
                koreanText(problem)
                    .font(.subheadline)
                    .foregroundStyle(FireflyColor.danger)
                    .fixedSize(horizontal: false, vertical: true)
                    // 입력란의 이름과 함께 읽히므로 두 번 읽지 않게 한다.
                    .accessibilityHidden(true)
            }
        }
    }

    /// 입력란에 적은 글과 예시 칩이 채운 글을 같은 길로 저장한다.
    private func updateGoalInput(_ text: String, field: GoalKeyPath) {
        guard flow.screen == .goalInput else { return }
        consent.clearNotice()
        // 초점만 옮겨도 같은 글자로 불릴 수 있다. 고쳤을 때만 이 입력란의 안내를 지운다.
        if goalInputDraft[keyPath: field] != text { invalidGoalFields.removeAll { $0.keyPath == field } }
        goalInputDraft[keyPath: field] = text
        goalInputProblem = nil
        do {
            try flow.updateGoalInput(goalInputDraft)
            storageFailed = false
        } catch { reportAutosaveFailure() }
    }

    /// 목표 입력란이 비어 있을 때만 보이는 예시 칩이다. 누르면 그 글로 입력란을 채운다.
    @ViewBuilder
    private var goalExamples: some View {
        let examples = GoalExample.chips(for: goalInputDraft)
        if !examples.isEmpty {
            WrapLayout {
                ForEach(examples, id: \.self) { example in
                    Button(example) {
                        updateGoalInput(example, field: \.statement)
                        // 누른 칩이 사라지므로 채운 입력란으로 초점을 옮긴다.
                        DispatchQueue.main.async { readGoalField = \.statement }
                    }
                    .buttonStyle(.fireflyChip)
                }
            }
        }
    }

    /// 선택 입력을 펼치고 접는 줄이다. 펼치면 같은 줄이 구역 제목이 된다.
    private var goalContextToggle: some View {
        Button { goalContextExpanded.toggle() } label: {
            HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
                if goalContextExpanded {
                    // 한 줄에 들어가지 않는 큰 글꼴에서는 제목을 가르지 않고 `선택`을 아래에 둔다.
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) { goalContextTitle }
                        VStack(alignment: .leading, spacing: 0) { goalContextTitle }
                    }
                    Spacer(minLength: 0)
                    FireflyIcon(name: "chevron.up")
                } else {
                    FireflyIcon(name: "plus", color: FireflyColor.firefly)
                    koreanText("정보 더하기")
                }
            }
        }
        .buttonStyle(.fireflyQuiet)
        .accessibilityLabel("정보 더하기")
        .accessibilityValue(goalContextExpanded ? "선택, 펼쳐짐" : "선택, 접힘")
    }

    @ViewBuilder
    private var goalContextTitle: some View {
        koreanText("정보 더하기")
        secondaryText("선택")
    }

    private var goalContextFields: some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            pair {
                goalField("기한", prompt: "예: 금요일", field: \.deadline)
                goalField("쓸 수 있는 시간(분)", prompt: "예: 30", field: \.availableMinutes, keyboard: .asciiCapableNumberPad)
            }
            goalField("현재 상태", prompt: "예: 2년 전 파일이 있어요", field: \.currentState)
            goalField("막힌 점", prompt: "예: 뭐부터 할지 모르겠어요", field: \.blocker)
            koreanText("자료").font(.headline).accessibilityAddTraits(.isHeader)
            goalField("링크 (한 줄에 하나)", prompt: "예: https://example.com", field: \.materialLinks, keyboard: .URL)
            goalField("필요한 부분", prompt: "예: 지원 자격과 제출 서류 안내", field: \.materialExcerpt, minLines: 2)
            HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
                FireflyIcon(name: "link")
                secondaryText("링크 속 내용은 읽지 않아요")
            }
            .fireflyFont(.secondary)
        }
    }

    /// 완료 조건을 확인하고 고치는 부분이다. 현재 상태는 적은 사람에게만 보인다.
    @ViewBuilder
    private var criteriaReview: some View {
        screenTitle(Self.criteriaTitle)
        HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
            TextField("목표 완료 조건", text: suggestionBinding($criteriaText), prompt: fireflyPrompt("예: 새 이력서가 PDF로 저장돼 있어요"), axis: .vertical)
                .focused($criteriaFocused)
                .accessibilityLabel("목표 완료 조건")
                .fireflyExample("예: 새 이력서가 PDF로 저장돼 있어요", isEmpty: criteriaText.isEmpty)
            // 고칠 수 있다는 표시다. 눌러도 입력란으로 간다.
            FireflyIcon(name: "pencil").onTapGesture { criteriaFocused = true }
        }
        .fireflyField()
        if let currentState = flow.goalDetails?.context.currentState {
            VStack(alignment: .leading, spacing: 4) {
                koreanText("현재 상태").fireflyFont(.fieldLabel)
                koreanText(currentState).fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
        }
        suggestionButton("이대로 시작") { try flow.confirmGoal(completionCriteria: criteriaText) }
            .disabled(criteriaText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    /// `목표` 시트다. 목표 목록과 선택한 목표 보기를 하나로 합쳤다.
    /// 위에서부터 선택한 목표(문구와 수정, 완료 수, 완료 조건, `중단`, `삭제`), `나중에 할 행동`과 `다시 시작`, `다른 목표`, `AI와 내 정보`로 가는 줄이다(`새 목표`는 위 막대).
    /// 목록은 글로만 보인다(카드·테두리 없음). 삭제는 확인 알림을 거친다.
    private var goalSheet: some View {
        VStack(spacing: 0) {
            sheetHeader
            if showingLicenses { subscreen { OpenSourceNoticesSection() } } else if showingAIInfo { aiInfoScreen } else { goalList }
        }
        // 화면이 바뀌면 VoiceOver가 새 제목부터 읽는다.
        .onChange(of: sheetTitle) { _, _ in
            DispatchQueue.main.async { sheetTitleFocused = true }
        }
        .alert("목표를 삭제할까요?", isPresented: $showingDeletion, presenting: deletionGoal) { goal in
            Button("삭제", role: .destructive) {
                if run({ try flow.deleteGoal(goal.id, confirmed: true) }) {
                    showingGoals = false
                }
            }
            Button("취소", role: .cancel) { }
        } message: { goal in
            Text("‘\(goal.statement)’의 행동·결과·입력·완료 기록을 지워요. 삭제 후에는 복구할 수 없어요.")
        }
    }

    private var goalList: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                if flow.goals.isEmpty {
                    koreanText("저장한 목표가 없어요.")
                }
                if let goal = flow.goalDetails { selectedGoal(goal) }
                otherGoals
                if storageFailed { koreanText("저장하지 못했어요. 다시 시도해 주세요.") }
                if FeatureFlags.userServerAI {
                    Rectangle().fill(FireflyColor.line).frame(height: 1).accessibilityHidden(true)
                    Button { showingAIInfo = true } label: {
                        chevronRow("AI와 내 정보", detail: Self.aiInfoDetail)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("AI와 내 정보")
                    .accessibilityHint(Self.aiInfoDetail)
                } else {
                    PrivacyPolicyLink()
                }
            }
            .padding(FireflySpacing.screenX)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var sheetTitle: String {
        showingLicenses ? "오픈소스 라이선스" : showingAIInfo ? "AI와 내 정보" : "목표"
    }

    private static let aiInfoDetail = "동의 철회, 기록·계정 삭제, 처리방침"

    /// 시트의 머리줄 한 줄이다. 시스템 도구 막대 버튼은 36pt라서 48pt 버튼 줄을 직접 둔다(DESIGN 간격).
    /// 목표 화면은 `닫기`·제목·`새 목표`, 하위 화면은 뒤로·제목이다. 지우는 동안에는 모두 누를 수 없다.
    private var sheetHeader: some View {
        HStack(spacing: FireflySpacing.compact) {
            Group {
                if showingAIInfo {
                    Button { goBack() } label: { Image(systemName: "chevron.left") }
                        .buttonStyle(.fireflyLeading)
                        .accessibilityLabel("뒤로")
                } else {
                    Button("닫기") { showingGoals = false }
                        .buttonStyle(.fireflyLeading)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            koreanText(sheetTitle)
                .font(.headline)
                .multilineTextAlignment(.center)
                .layoutPriority(1)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("sheet-title")
                .accessibilityFocused($sheetTitleFocused)
            Group {
                if showingAIInfo {
                    Color.clear.frame(height: 0)
                } else {
                    Button("새 목표") {
                        if run({ try flow.startNewGoal() }) { showingGoals = false }
                    }
                    .buttonStyle(.fireflyTrailing)
                }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .disabled(deletingAll)
        // 시스템 제목 막대처럼 머리줄은 아주 큰 글꼴을 끝까지 따르지 않는다. 세 칸이 한 줄에 남는다.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .padding(.horizontal, FireflySpacing.screenX)
        .padding(.top, FireflySpacing.compact)
    }

    private var aiInfoScreen: some View {
        subscreen {
            AIInfoSection(consented: aiConsent, withdraw: { aiConsent = false },
                          openLicenses: { showingLicenses = true },
                          deleteLocalData: { try deleteAllGoals() },
                          deleteAccount: account.flatMap { account in
                              account.exists ? { try await account.delete() } : nil
                          },
                          hasLocalData: !flow.goals.isEmpty || flow.goalInput != GoalInput(),
                          deleting: $deletingAll)
        }
    }

    /// `목표` 시트 안의 하위 화면이다. 지우는 동안에는 뒤로 가기(버튼, 왼쪽 가장자리 쓸기, VoiceOver 뒤로)와 닫기를 막는다.
    private func subscreen(@ViewBuilder content: () -> some View) -> some View {
        ScrollView {
            content()
                .padding(FireflySpacing.screenX)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .simultaneousGesture(DragGesture(minimumDistance: 20).onEnded { value in
            if value.startLocation.x < FireflySpacing.screenX, value.translation.width > 60,
               abs(value.translation.height) < value.translation.width { goBack() }
        })
        .accessibilityAction(.escape) { goBack() }
    }

    private func goBack() {
        guard !deletingAll else { return }
        if showingLicenses { showingLicenses = false } else { showingAIInfo = false }
    }

    /// 선택하지 않은 목표들이다. 누르면 그 목표로 바꾸고 시트를 닫는다.
    @ViewBuilder
    private var otherGoals: some View {
        let others = flow.goals.filter { $0.id != flow.goalDetails?.id }
        if !others.isEmpty {
            VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                koreanText("다른 목표").fireflyFont(.fieldLabel).accessibilityAddTraits(.isHeader)
                ForEach(others) { goal in
                    Button {
                        if run({ try flow.selectGoal(goal.id) }) { showingGoals = false }
                    } label: {
                        chevronRow(goal.statement, detail: completedText(goal), dimmed: goal.isStopped)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(goal.statement), \(completedLabel(goal))")
                }
            }
            .padding(.top, FireflySpacing.command)
        }
    }

    private func completedText(_ goal: GoalSummary) -> String {
        goal.isStopped ? "중단 · \(goal.completedActionCount)개 완료" : "\(goal.completedActionCount)개 완료"
    }

    /// 목표 완료로 읽히지 않게 스크린리더에는 행동 수로 읽힌다.
    private func completedLabel(_ goal: GoalSummary) -> String {
        goal.isStopped ? "중단, 완료한 행동 \(goal.completedActionCount)개" : "완료한 행동 \(goal.completedActionCount)개"
    }

    /// 누르면 다른 곳으로 가는 줄이다. 이름, 둘째 줄, 오른쪽 화살표가 있다.
    private func chevronRow(_ title: String, detail: String, dimmed: Bool = false) -> some View {
        HStack(spacing: FireflySpacing.command) {
            VStack(alignment: .leading, spacing: 2) {
                koreanText(title).font(.headline)
                    .foregroundStyle(dimmed ? FireflyColor.inkSecondary : FireflyColor.ink)
                    .fixedSize(horizontal: false, vertical: true)
                secondaryText(detail)
            }
            Spacer(minLength: 0)
            FireflyIcon(name: "chevron.right")
        }
        .padding(.vertical, FireflySpacing.compact)
        .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .leading)
        .contentShape(Rectangle())
    }

    private func deleteAllGoals() throws {
        try flow.deleteAllGoals(confirmed: true)
        smallerHintSeen = false
        // 이미 목표 입력 화면이면 화면이 바뀌지 않는다. 지운 입력이 다음 명령에서 다시 저장되지 않게 여기서 비운다.
        goalInputDraft = flow.goalInput
        goalInputProblem = nil
        invalidGoalFields = []
        storageFailed = false
        consent.clearNotice()
    }

    /// `목표` 시트의 선택한 목표 부분이다. 최종 목표 문구는 여기서만 줄이지 않고 모두 보인다.
    @ViewBuilder
    private func selectedGoal(_ goal: GoalDetails) -> some View {
        let summary = flow.goals.first { $0.id == goal.id }
        VStack(alignment: .leading, spacing: FireflySpacing.compact) {
            if editingGoal { statementEditor } else { statementRow(goal) }
            if let summary {
                HStack(spacing: FireflySpacing.compact) {
                    // 반딧불이 점은 장식이라 다섯까지만 그린다. 수는 옆 글이 전한다.
                    if summary.completedActionCount > 0 {
                        HStack(spacing: 0) {
                            ForEach(0..<min(summary.completedActionCount, 5), id: \.self) { _ in FireflyDot() }
                        }
                    }
                    koreanText(completedText(summary)).fireflyFont(.metaValue)
                        .accessibilityLabel(completedLabel(summary))
                }
            }
            if let criteria = goal.completionCriteria { metaRow("flag", "끝나면", criteria) }
        }
        pair {
            if summary?.isStopped != true {
                Button("중단") {
                    if run({ try flow.stopGoal() }) { showingGoals = false }
                }
                .buttonStyle(.fireflyOutline)
                .accessibilityLabel("목표 중단")
            }
            Button("삭제", role: .destructive) {
                deletionGoal = goal
                showingDeletion = true
            }
            .buttonStyle(.fireflyDestructive)
            .accessibilityLabel("목표 삭제")
        }
        if !goal.deferredActions.isEmpty, canResumeFromGoal {
            VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                koreanText("나중에 할 행동").fireflyFont(.fieldLabel).accessibilityAddTraits(.isHeader)
                ForEach(goal.deferredActions) { action in
                    deferredRow(action) { showingGoals = false }
                }
            }
            .padding(.top, FireflySpacing.command)
        }
    }

    private func statementRow(_ goal: GoalDetails) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
            koreanText(goal.statement)
                .fireflyFont(.sheetTitle)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
            Button {
                goalStatement = goal.statement
                editingGoal = true
            } label: { Image(systemName: "pencil") }
            .buttonStyle(.fireflyQuietTrailing)
            .accessibilityLabel("문구 수정")
        }
    }

    @ViewBuilder
    private var statementEditor: some View {
        koreanText("목표 문구").fireflyFont(.fieldLabel).accessibilityAddTraits(.isHeader)
        TextField("목표 문구", text: $goalStatement, prompt: fireflyPrompt(GoalExample.prompt), axis: .vertical)
            .accessibilityLabel("목표 문구")
            .fireflyExample(GoalExample.prompt, isEmpty: goalStatement.isEmpty)
            .fireflyField()
        commandButton("문구 저장", prominent: false) {
            try flow.editGoalStatement(goalStatement)
            editingGoal = false
        }
        .disabled(goalStatement.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    /// `다시 시작`은 현재 행동이나 보류 중 화면에서만 한다. 중단한 목표·질문·안내 화면에서는 목록을 숨긴다.
    private var canResumeFromGoal: Bool {
        switch flow.screen {
        case .currentAction, .onHold: true
        default: false
        }
    }

    /// `나중에 할 행동` 한 줄이다. 오른쪽 `다시 시작`을 누르면 하던 행동은 나중에 할 행동으로 간다. `resumed`는 다시 시작한 뒤에 한다.
    private func deferredRow(_ action: ActionCard, resumed: @escaping @MainActor () -> Void = {}) -> some View {
        pair(.center) {
            VStack(alignment: .leading, spacing: 2) {
                koreanText(action.task)
                    .font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                secondaryText(action.doneWhen)
                    .accessibilityLabel("끝나면 \(action.doneWhen)")
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button("다시 시작") {
                run {
                    try flow.resume(action.id)
                    resumed()
                }
            }
            .buttonStyle(.fireflyText)
            .fixedSize()
            .accessibilityLabel("다시 시작: \(action.task)")
        }
    }

    /// 대체 행동을 기다리거나 받지 못한 상태와 `나중에 할 행동` 목록을 보여준다. 각 행동은 `다시 시작`할 수 있다.
    private func onHold(_ deferred: [ActionCard], status: HoldStatus) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            switch status {
            case .waiting:
                suggestionStatus(nil, stage: .nextAction)
            case .problem(let problem):
                suggestionStatus(problem, stage: .nextAction)
            case .noAction:
                screenTitle(Self.onHoldTitle)
            }
            // 다른 행동이 없는 화면은 제목이 목록을 설명한다. 대기·오류 화면에는 소제목을 둔다.
            if status != .noAction {
                koreanText("나중에 할 행동")
                    .fireflyFont(.fieldLabel)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.top, FireflySpacing.compact)
            }
            ForEach(deferred) { deferredRow($0) }
            if status == .noAction {
                suggestionButton("다른 행동 찾기", prominent: false) { try flow.retrySuggestion() }
            }
        }
    }

    private static let onHoldTitle = "미뤄 둔 행동만 남았어요"

    /// 실행 화면이다. 위에서 아래로 병 자리, 행동 글, `약 N분`·`끝나면`, 나눈 행동이면 `원래 <행동>`, `되돌리기`와 `설명·메모`가 온다.
    /// 대상 설명·자료·결과·결과 메모는 `설명·메모` 시트에 있다. 병은 행동 글과 겹치지 않게 남는 공간에 맞춰 줄고, 모자라면 숨는다.
    private func actionScreen(_ card: ActionCard, smaller: SmallerStatus?) -> some View {
        JarAboveLayout(available: jarAvailable) {
            FireflyJar(completed: completedCount ?? 0, motion: $jarMotion, rise: waitedGoal != flow.goalDetails?.id)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { reportJar($0) }
            if EmptyJarHint.shows(completed: completedCount ?? 0, largeText: dynamicTypeSize.isAccessibilitySize) {
                emptyJarHint(visible: jarFrame != nil)
            }
            VStack(alignment: .leading, spacing: FireflySpacing.command) {
                let quiet = card.origin != nil
                BalancedText(text: card.task)
                    .fireflyFont(quiet ? .actionQuiet : .action)
                    // 행동 글의 빛 번짐은 약하게 둔다. 원래 행동이 함께 보일 때는 두지 않는다.
                    .shadow(color: FireflyColor.firefly.opacity(quiet ? 0 : 0.28), radius: 9)
                    // 불티가 출발하는 자리는 고른 글의 폭이 아니라 본문 폭 전체다(Android와 같음).
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { textFrame = $0 }
                VStack(alignment: .leading, spacing: 6) {
                    metaRow("clock", "약", "\(card.estimatedMinutes)분")
                    metaRow("flag", "끝나면", card.doneWhen, font: .body)
                    if let origin = card.origin {
                        // 남은 범위는 원래 행동 앞의 작은 빛으로 남는다. 되돌리거나 완료할 때까지 켜져 있다.
                        HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
                            // 빛은 글자가 아니라 기준선이 없어, 자리만 잡은 아이콘 위에 겹친다.
                            FireflyIcon(name: "circle").hidden().overlay { FireflyDot() }
                            secondaryText("원래 \(origin.task)")
                        }
                        .fireflyFont(.secondary)
                    }
                }
                if undoneActionID == card.id {
                    secondaryText("나눴던 작은 행동은 나중에 할 행동에 남겼어요. 목표에서 다시 시작할 수 있어요.")
                }
                pair(spacing: FireflySpacing.section) {
                    // '되돌리기'는 되돌릴 분할 원본이 있을 때만 보인다.
                    if let origin = card.origin {
                        iconButton("되돌리기", icon: "arrow.uturn.backward") {
                            if run({ try flow.undoSplit() }) { undoneActionID = origin.id }
                        }
                    }
                    iconButton("설명·메모", icon: "doc.text") { showingNotes = true }
                }
                if !pinsCommands(smaller) {
                    VStack(alignment: .leading, spacing: FireflySpacing.command) {
                        if smallerHintShown { smallerHint }
                        commandButton("완료", command: barCommand { try complete() })
                        smallerSection(smaller)
                        commandButton("나중에", prominent: false, command: barCommand { try flow.deferAction() })
                        if case .question(let question) = smaller { reportButton(.question, question) }
                    }
                    .padding(.top, FireflySpacing.command)
                    // 더 작게 연출이 도는 동안 본문 명령도 막대처럼 잠시 누를 수 없다.
                    .fireflyPaused(effectRunning)
                }
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeights[card.id] = $0 }
        }
    }

    /// 병과 그 아래 글이 함께 쓰는 높이다. 머리줄과 여백을 뺀 첫 화면이다.
    private var jarAvailable: CGFloat {
        viewportHeight - FireflySpacing.screenX * 2 - FireflySpacing.section - headerHeight
    }

    /// 빈 병이 무엇인지 알려 주는 한 줄이다. 낮은 화면이나 긴 글 때문에 병이 숨었으면 자리만 계산하고 보이지 않는다.
    private func emptyJarHint(visible: Bool) -> some View {
        // 배치가 높이 0을 제안하면(병이 숨었거나 이 줄까지 넣을 자리가 없을 때) 글 대신 빈 뷰가 놓인다.
        ViewThatFits(in: .vertical) {
            koreanText(EmptyJarHint.text)
                .font(.footnote)
                .foregroundStyle(FireflyColor.inkSecondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity)
            Color.clear.frame(height: 0)
        }
            .opacity(visible ? 1 : 0)
            .allowsHitTesting(false)
            .accessibilityHidden(!visible)
    }

    /// AI가 보낸 글의 `제안 신고`다. 글이 바뀌면 고르던 이유도 처음으로 돌아간다.
    private func reportButton(_ kind: ReportableSuggestion.Kind, _ text: String) -> some View {
        let suggestion = ReportableSuggestion(kind: kind, text: text)
        return SuggestionReportButton(suggestion: suggestion).id(suggestion)
    }

    /// 화면 제목이다. 마침표를 붙이지 않는다.
    private func screenTitle(_ text: String) -> some View {
        koreanText(text)
            .fireflyFont(.screenTitle)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
    }

    /// 아이콘, 보조 글자 이름, 굵은 값이 한 줄이다. 이름과 값은 한 글로 이어져 읽히고 함께 줄을 바꾼다.
    private func metaRow(_ icon: String, _ name: String, _ value: String, font: Font = .subheadline) -> some View {
        let label = KoreanWords.text(name + " ").foregroundStyle(FireflyColor.inkSecondary)
        let text = KoreanWords.text(value).fontWeight(.semibold)
        return HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
            FireflyIcon(name: icon)
            (label + text).font(font)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityLabel("\(name) \(value)")
        }
        // 글자 크기가 달라도 아이콘 크기는 줄마다 같다.
        .fireflyFont(.secondary)
    }

    /// 행동 글 아래의 조용한 버튼이다. 완료 조건보다 눈에 띄지 않게 다른 글자 버튼보다 작고 가는 글자를 쓴다.
    private func iconButton(_ title: String, icon: String, action: @escaping @MainActor () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: FireflySpacing.compact) {
                FireflyIcon(name: icon)
                koreanText(title)
            }
            .font(.subheadline.weight(.medium))
        }
        .buttonStyle(.fireflyQuiet)
        .accessibilityLabel(title)
    }

    /// 처음 받은 행동에서 `더 작게`를 누를 수 있을 때만 한 번 보이는 힌트다.
    private var smallerHintShown: Bool {
        guard completion == nil, case .currentAction(let card, nil) = flow.screen else { return false }
        return SmallerHint.shows(seen: smallerHintSeen, isSplit: card.origin != nil,
                                 completed: flow.goals.reduce(0) { $0 + $1.completedActionCount },
                                 deferred: flow.goalDetails?.deferredActions.count ?? 0)
    }

    private var smallerHint: some View {
        HStack(spacing: FireflySpacing.compact) {
            // 따옴표 안에서 줄을 바꾸지 않는다.
            koreanText("버거우면 ‘더\u{00A0}작게’를 눌러요", spoken: "버거우면 ‘더 작게’를 눌러요")
                .fireflyFont(.metaValue)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button { smallerHintSeen = true } label: { FireflyIcon(name: "xmark") }
                .buttonStyle(.fireflyQuiet)
                .accessibilityLabel("힌트 닫기")
        }
        .padding(.leading, FireflySpacing.command)
        .background(FireflyColor.chip, in: RoundedRectangle(cornerRadius: FireflyRadius.chip))
    }

    private func secondaryText(_ text: String) -> some View {
        koreanText(text)
            .fireflyFont(.secondary)
            .foregroundStyle(FireflyColor.inkSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// `설명·메모` 시트다. 대상 이름(없으면 `설명·메모`)이 제목이고 설명, 자료 링크, 앞서 남긴 결과, 결과 메모 입력과 `남기기`, `제안 신고`가 있다.
    /// 입력 초안은 시트 밖 화면 상태라 시트를 닫아도 남고 자동 저장된다.
    private func notesSheet(_ card: ActionCard) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                HStack(alignment: .firstTextBaseline) {
                    koreanText(card.targetName ?? "설명·메모")
                        .fireflyFont(.sheetTitle)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button("닫기") { showingNotes = false }
                        .buttonStyle(.fireflyTrailing)
                }
                if let description = card.targetDescription {
                    koreanText(description).fixedSize(horizontal: false, vertical: true)
                }
                ForEach(card.materialLinks, id: \.self) { materialLink($0) }
                resultSection("앞서 남긴 결과", results: card.previousResults)
                resultSection("이 행동에 남긴 결과", results: card.results)
                koreanText("결과나 메모")
                    .fireflyFont(.fieldLabel)
                    .accessibilityAddTraits(.isHeader)
                TextField("결과나 메모", text: Binding(
                    get: { draftText },
                    set: { saveDraft($0, for: card.id) }
                ), prompt: fireflyPrompt("예: 옛 파일을 찾았어요"), axis: .vertical)
                    .lineLimit(3...8)
                    .accessibilityLabel("결과나 메모")
                    .fireflyExample("예: 옛 파일을 찾았어요", isEmpty: draftText.isEmpty)
                    .fireflyField()
                commandButton("남기기", prominent: false) {
                    try flow.recordResult(draftText, for: card.id)
                    draftText = ""
                }
                .disabled(draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                if storageFailed { storageFailureText }
                if storageFailed && draftText != card.draft {
                    commandButton("입력 다시 저장", prominent: false) { }
                }
                reportButton(.action, "\(card.task)\n\(card.doneWhen)")
            }
            .padding(FireflySpacing.screenX)
        }
    }

    /// 자료 링크 칩이다. 주소 대신 사이트 이름만 보이고, 누르면 전체 주소를 연다.
    private func materialLink(_ link: URL) -> some View {
        let host = link.host ?? link.absoluteString
        return Link(destination: link) {
            HStack(spacing: FireflySpacing.compact) {
                FireflyIcon(name: "link", color: FireflyColor.firefly)
                koreanText(host).font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .fireflyChip()
        }
        .accessibilityLabel("링크: \(host)")
    }

    /// 하단 고정 막대다. `완료`(약 1.6배 넓게), `더 작게`, `나중에`가 한 줄에 있다.
    /// 더 작게를 기다리거나 실패하면 막대 위 줄에 상태와 `취소`가 나온다. 한 줄 높이를 미리 잡아 버튼이 움직이지 않고 `취소`가 `더 작게` 자리에 오지 않는다(#64). 한 번 보이는 힌트도 이 줄에 나온다.
    /// 막대 위 손잡이를 끌어올리면 `설명·메모` 시트가 열린다. 같은 시트는 보이는 `설명·메모` 버튼으로도 연다.
    /// 낮은 화면(가로)에서는 행동 글이 보일 자리를 남기려고 버튼 한 줄만 둔다. 손잡이와 힌트는 없고, 상태 줄은 기다리거나 실패한 동안에만 버튼 위에 나온다.
    private func actionBar(_ smaller: SmallerStatus?) -> some View {
        let short = verticalSizeClass == .compact
        return VStack(alignment: .leading, spacing: FireflySpacing.compact) {
            if !short { notesHandle.disabled(effectRunning) }
            // 누른 버튼 가까이에 실패를 보여준다.
            if storageFailed { storageFailureText }
            if consent.declined { declinedText }
            if short {
                smallerLine(smaller)
            } else {
                // 상태와 `취소`, 힌트가 함께 쓰는 한 줄이다.
                // `Group`은 내용이 비면 높이를 잡지 않는다. 비어 있을 때도 자리를 지키도록 `ZStack`에 둔다.
                ZStack(alignment: .leading) {
                    if smallerHintShown { smallerHint } else { smallerLine(smaller) }
                }
                .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .leading)
            }
            WeightedRowLayout {
                barButton("완료", kind: .primary) { try complete() }
                barButton("더 작게", kind: .outline, asksAI: true) { try flow.makeSmaller() }
                    .disabled(smaller == .waiting)
                barButton("나중에", kind: .outline) { try flow.deferAction() }
            }
            .fireflyPaused(effectRunning)
        }
        .padding(.horizontal, FireflySpacing.screenX)
        // 손잡이가 없으면 스크롤하는 본문이 버튼에 붙지 않게 위를 띄운다.
        .padding(.top, short ? FireflySpacing.compact : 0)
        .padding(.bottom, FireflySpacing.command)
        .frame(maxWidth: FireflySpacing.contentMaxWidth)
        .frame(maxWidth: .infinity)
    }

    /// `완료`·`더 작게`·`나중에`다. 하나라도 쓰면 `더 작게` 힌트는 다시 보이지 않는다. 목표를 바꾸거나 새로 시작하는 것은 쓴 것이 아니다.
    /// 동의를 거절해 실행하지 않은 `더 작게`도 쓴 것이 아니다.
    private func barCommand(_ command: @escaping @MainActor () throws -> Void) -> @MainActor () throws -> Void {
        {
            smallerHintSeen = true
            try command()
        }
    }

    private func barButton(_ title: String, kind: FireflyButtonStyle.Kind, asksAI: Bool = false,
                           command: @escaping @MainActor () throws -> Void) -> some View {
        Button(title) {
            if asksAI { return askAI(command: barCommand(command)) }
            run(barCommand(command))
        }
        .buttonStyle(FireflyButtonStyle(kind: kind, height: FireflySpacing.barButton, horizontalPadding: FireflySpacing.compact, fillsHeight: true))
    }

    /// 더 작게를 기다리는 동안의 진행 표시·문구·`취소`, 또는 실패 이유다. 상태가 없으면 비어 있다.
    @ViewBuilder
    private func smallerLine(_ smaller: SmallerStatus?) -> some View {
        switch smaller {
        case .waiting:
            HStack(spacing: FireflySpacing.command) {
                HStack(spacing: FireflySpacing.command) {
                    smallProgress
                    koreanText("더 작은 행동을 찾고 있어요").fireflyFont(.secondary)
                }
                .accessibilityElement(children: .combine)
                Spacer()
                Button("취소") { run { try flow.cancelSuggestion() } }
                    .buttonStyle(.fireflyQuiet)
            }
        case .problem(let problem):
            koreanText(detail(for: problem)).fireflyFont(.secondary).fixedSize(horizontal: false, vertical: true)
        case .question, nil:
            EmptyView()
        }
    }

    /// 끌어올리면 `설명·메모` 시트를 여는 손잡이다. 장식이라 읽지 않는다. 같은 동작은 보이는 `설명·메모` 버튼이 한다.
    private var notesHandle: some View {
        Capsule()
            .fill(FireflyColor.line)
            .frame(width: 36, height: 4)
            // 보이는 손잡이는 아래쪽에 두어 막대와 떨어져 보이지 않게 한다. 끌 수 있는 자리는 위로 48pt다.
            .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .bottom)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 8).onEnded { value in
                if value.translation.height < -24 { showingNotes = true }
            })
            .accessibilityHidden(true)
    }

    /// 선택한 목표의 완료한 행동 누적 수다. 새 저장 필드 없이 목표 목록의 값을 쓴다.
    private var completedCount: Int? {
        guard let id = flow.goalDetails?.id else { return nil }
        return flow.goals.first { $0.id == id }?.completedActionCount
    }

    /// 밤 바탕이다. 하단 막대가 고정되면 위 약 38% 지점의 night-glow에서 가장자리 night-deep으로 퍼진다.
    /// 병이 있는 대기 화면도 같은 바탕이다. `취소`가 화면 아래쪽에 있어 선 대비를 지킨다.
    /// 질문 입력란이나 윤곽 버튼이 본문과 함께 스크롤될 때는 선 대비를 지키려고 평평한 night를 쓴다(DESIGN Colors).
    @ViewBuilder
    private var nightBackground: some View {
        if barShown || waitsWithJar {
            GeometryReader { proxy in
                RadialGradient(colors: [FireflyColor.nightGlow, FireflyColor.nightDeep],
                               center: UnitPoint(x: 0.5, y: 0.38), startRadius: 0,
                               endRadius: max(proxy.size.width, proxy.size.height) * 0.75)
            }
        } else {
            FireflyColor.night
        }
    }

    /// 행동 글 길이와 관계없이 '완료'·'더 작게'·'나중에'를 화면 아래에 둔다(#61).
    /// 답 입력은 높아서, 접근성 글자 크기는 막대가 화면을 가려서 본문에 둔다. 낮은 화면(가로)에서는 막대를 버튼 한 줄로 줄여 고정한다.
    private func pinsCommands(_ smaller: SmallerStatus?) -> Bool {
        if dynamicTypeSize.isAccessibilitySize { return false }
        if case .question = smaller { return false }
        return true
    }

    private static let criteriaTitle = "이렇게 되면 끝일까요?"
    private static let smallerQuestionID = "smallerQuestion"

    private var smallerQuestionShown: Bool {
        if case .currentAction(_, .question) = flow.screen { return true }
        return false
    }

    private var commandsPinned: Bool {
        if case .currentAction(_, let smaller) = flow.screen { return pinsCommands(smaller) }
        return false
    }

    /// 하단 막대가 보이는지다. 완료 연출 중에는 다음 화면을 기다리는 동안에도 보인다.
    private var barShown: Bool { completion != nil ? pinsCommands(nil) : commandsPinned }

    /// 병을 보이며 행동을 기다리는 화면인지다. 큰 글꼴과 가로 화면에서는 병이 숨고 `취소`가 위로 올라오므로 빼 둔다.
    private var waitsWithJar: Bool {
        if dynamicTypeSize.isAccessibilitySize || verticalSizeClass == .compact { return false }
        return switch flow.screen {
        case .awaitingFirstAction(_, .none), .awaitingNextAction(.none): true
        default: false
        }
    }

    private static let declinedMessage = "보내지 않았어요. 적은 내용은 그대로 있어요."

    private var declinedText: some View {
        koreanText(Self.declinedMessage).font(.body).fixedSize(horizontal: false, vertical: true)
    }

    private var storageFailureText: some View {
        koreanText("저장하지 못했어요. 다시 시도해 주세요.")
            .font(.body)
            .foregroundStyle(FireflyColor.ink)
    }

    /// 더 작게를 기다리면 '취소'를, 질문이면 답 입력을 보여준다.
    /// 문제가 있으면 짧은 이유와 다시 시도인 '더 작게'를 보여준다.
    @ViewBuilder
    private func smallerSection(_ smaller: SmallerStatus?) -> some View {
        switch smaller {
        case nil:
            smallerButton
        case .waiting:
            HStack(spacing: FireflySpacing.command) {
                smallProgress
                koreanText("더 작은 행동을 찾고 있어요")
                    .font(.body)
            }
            .accessibilityElement(children: .combine)
            commandButton("취소", prominent: false) {
                try flow.cancelSuggestion()
            }
        case .question(let question):
            questionAnswer(question, label: "가장 먼저 막히는 지점", prompt: "예: 파일을 어디에 뒀는지 모르겠어요")
                .id(Self.smallerQuestionID)
        case .problem(let problem):
            koreanText(detail(for: problem))
                .font(.body)
            smallerButton
        }
    }

    private var smallerButton: some View {
        suggestionButton("더 작게", prominent: false, command: barCommand { try flow.makeSmaller() })
    }

    /// `asTitle`이면 질문이 화면 제목이다. 질문이 이름을 대신하므로 입력란 위에 이름을 보이지 않는다. VoiceOver는 입력란의 이름으로 `label`을 읽고, 없으면 질문을 읽는다.
    private func questionAnswer(_ question: String, label: String? = nil, prompt: String, asTitle: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.command) {
            koreanText(question)
                .fireflyFont(asTitle ? .screenTitle : .question)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityFocused($questionFocused)
            TextField(label ?? question, text: suggestionBinding($answerText), prompt: fireflyPrompt(prompt), axis: .vertical)
                .font(.body)
                .accessibilityLabel(label ?? question)
                .fireflyExample(prompt, isEmpty: answerText.isEmpty)
                .fireflyField()
            suggestionButton("답하기") { try flow.answerQuestion(answerText) }
                .disabled(answerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .accessibilityElement(children: .contain)
        .onAppear { questionFocused = true }
    }

    /// 첫 행동이나 다음 행동을 기다리거나 받지 못한 화면이다. 기다리는 동안에는 병을 그대로 둔다.
    @ViewBuilder
    private func actionStatus(_ problem: SuggestionProblem?, stage: SuggestionStage) -> some View {
        if let problem {
            suggestionStatus(problem, stage: stage)
        } else {
            actionWait(stage)
        }
    }

    /// 행동을 기다리는 화면이다. 실행 화면과 같은 뼈대라 병이 사라졌다가 다시 나타나지 않는다. 헤매는 반딧불이는 병 위에 뜨고, 병이 숨으면 글 위에 놓인다.
    private func actionWait(_ stage: SuggestionStage) -> some View {
        JarAboveLayout(available: jarAvailable, extra: .wanderer) {
            // 새 목표의 빈 병은 첫 행동을 기다릴 때 떠오른다. 그 뒤 실행 화면과 다음 대기에서는 다시 떠오르지 않는다.
            FireflyJar(completed: completedCount ?? 0, motion: $jarMotion, rise: stage == .firstAction)
            WaitingFirefly()
            VStack(alignment: .leading, spacing: 0) {
                waitingHeading(stage)
                commandButton("취소", prominent: false) { try flow.cancelSuggestion() }
                    .padding(.top, 48)
            }
        }
        .onAppear { waitedGoal = flow.goalDetails?.id }
    }

    /// 기다리는 화면의 제목과 걸리는 시간 한 줄이다. 시스템 진행 표시는 반딧불이가 움직이지 않는 모션 줄이기에서만 보인다.
    private func waitingHeading(_ stage: SuggestionStage) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.command) {
            screenTitle(stage.waitingTitle)
            HStack(spacing: FireflySpacing.compact) {
                // 진행 표시만으로 상태를 알리지 않는다. 제목과 같은 문장을 진행 표시의 이름으로도 붙인다.
                if reduceMotion { smallProgress.accessibilityLabel(stage.waitingTitle) }
                secondaryText("30초쯤 걸릴 수 있어요")
            }
        }
    }

    /// 글 한 줄 옆에 두는 작은 진행 표시다.
    private var smallProgress: some View {
        ProgressView().controlSize(.small).tint(FireflyColor.firefly)
    }

    /// 병 없이 왼쪽에 맞춘 상태다. 기다리면 제목과 걸리는 시간, 헤매는 반딧불이, `취소`가 보인다.
    /// 문제가 있으면 원인이 제목이다. 버튼이 이미 말하는 다음 행동은 본문으로 되풀이하지 않는다.
    private func suggestionStatus(_ problem: SuggestionProblem?, stage: SuggestionStage) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            if problem == .failure(.connectionLost) {
                Image(systemName: "wifi.slash")
                    .font(.system(size: 40))
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .accessibilityHidden(true)
            }
            if let problem {
                screenTitle(statusTitle(problem, stage: stage))
                if let hint = hint(for: problem) {
                    koreanText(hint).font(.body).fixedSize(horizontal: false, vertical: true)
                }
                suggestionButton(retryLabel(problem, stage: stage)) { try flow.retrySuggestion() }
            } else {
                waitingHeading(stage)
                WaitingFirefly()
                commandButton("취소", prominent: false) { try flow.cancelSuggestion() }
            }
        }
    }

    private func statusTitle(_ problem: SuggestionProblem?, stage: SuggestionStage) -> String {
        guard let problem else { return stage.waitingTitle }
        return stage == .goal ? goalReason(for: problem) : reason(for: problem)
    }

    /// 상태를 읽는 문장이다. 보이는 제목과 같고, 본문이 있으면 뒤에 붙인다.
    private func statusAnnouncement(_ problem: SuggestionProblem?, stage: SuggestionStage = .nextAction) -> String {
        let title = statusTitle(problem, stage: stage)
        guard let problem, let hint = hint(for: problem) else { return title }
        return "\(title). \(hint)"
    }

    /// `더 작게` 줄처럼 한 줄로 보이는 짧은 오류 문장이다. 사용 한도만 다시 채워지는 때를 함께 알린다.
    private func detail(for problem: SuggestionProblem) -> String {
        isBudgetLimit(problem) ? statusAnnouncement(problem) : reason(for: problem)
    }

    /// 제목과 `다시 시도`만으로 알 수 없는 것이다. 사용 한도는 다시 채워지는 때를, 사용 불가는 기록이 남아 있음을 알린다.
    /// `unavailable`은 설정 없음 말고도 서버가 바쁜 때 같은 일시적인 원인을 함께 묶어 `다시 시도`를 남긴다.
    private func hint(for problem: SuggestionProblem) -> String? {
        if needsConsent(problem) { return "적어 둔 목표와 행동은 그대로 있어요. ‘다시 시도’를 누르면 동의할지 물어볼게요." }
        return switch problem {
        case .failure(.budgetLimit): "한도가 다시 채워지면 이어서 받을 수 있어요."
        case .failure(.unavailable): "적어 둔 목표와 행동은 그대로 있어요. 잠시 뒤 다시 시도해 주세요."
        default: nil
        }
    }

    /// 사용 한도는 바로 다시 해도 풀리지 않는다. 이때만 `다시 시도` 대신 다시 채워지는 때와 요청 버튼을 보인다.
    private func isBudgetLimit(_ problem: SuggestionProblem) -> Bool {
        if case .failure(.budgetLimit) = problem { return true }
        return false
    }

    private func retryLabel(_ problem: SuggestionProblem, stage: SuggestionStage) -> String {
        guard isBudgetLimit(problem) else { return "다시 시도" }
        return stage == .goal ? "목표 정리하기" : "행동 받기"
    }

    @ViewBuilder
    private func resultSection(_ title: String, results: [ActionResult]) -> some View {
        if !results.isEmpty {
            VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                koreanText(title)
                    .fireflyFont(.fieldLabel)
                    .accessibilityAddTraits(.isHeader)
                ForEach(results) { result in
                    HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
                        FireflyIcon(name: "checkmark", color: FireflyColor.firefly)
                        koreanText(result.body)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
    }

    private func restoreSuggestionDraft() {
        answerText = flow.suggestionInput?.text ?? ""
        if case .preparingGoal(_, let criteria, _) = flow.screen {
            criteriaText = flow.suggestionInput?.text ?? criteria ?? ""
        } else { criteriaText = "" }
    }

    private func suggestionBinding(_ local: Binding<String>) -> Binding<String> {
        let requestID = flow.suggestionInput?.requestID
        return Binding(get: { local.wrappedValue }, set: { text in
            guard let requestID, flow.suggestionInput?.requestID == requestID else { return }
            // 초점만 옮겨도 같은 글자로 불릴 수 있다. 고쳤을 때만 길이 안내를 지운다.
            if local.wrappedValue != text { goalInputProblem = nil }
            local.wrappedValue = text
            consent.clearNotice()
            do {
                try flow.updateSuggestionInput(text, for: requestID)
                storageFailed = false
            } catch { reportAutosaveFailure() }
        })
    }

    private func restoreDraft() {
        if case .currentAction(let card, _) = flow.screen { draftText = card.draft }
        else { draftText = "" }
    }

    private func saveDraft(_ text: String, for actionID: Int64) {
        // 사라지는 카드의 늦은 입력이 새 카드의 입력란에 섞이지 않게 한다.
        guard case .currentAction(let card, _) = flow.screen, card.id == actionID else { return }
        draftText = text
        consent.clearNotice()
        do {
            try flow.updateDraft(text, for: actionID)
            storageFailed = false
        } catch { reportAutosaveFailure() }
    }

    /// 자동 저장 실패는 첫 번째만 알려 입력마다 같은 안내가 반복되지 않게 한다.
    private func reportAutosaveFailure() {
        if !storageFailed {
            AccessibilityNotification.Announcement("저장하지 못했어요. 다시 시도해 주세요.").post()
        }
        storageFailed = true
    }

    @discardableResult
    private func run(_ command: @MainActor () throws -> Void) -> Bool {
        storageFailed = false
        consent.clearNotice()
        goalInputProblem = nil
        invalidGoalFields = []
        supplementalFeedback = nil
        let drafts = Drafts(goalInput: goalInputDraft, answer: answerText, completionCriteria: criteriaText, actionNote: draftText,
                            supplementalText: editingSupplemental ? supplementalText : nil)
        do {
            try flow.run(saving: drafts) {
                try withAnimation(.easeInOut(duration: Motion.nextCard)) {
                    try command()
                }
            }
            return true
        } catch ProgressFlowError.answerExceedsRequestLimit {
            let message = "답이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.completionCriteriaTooLong {
            let message = "완료 조건이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.supplementalRequestTooLarge {
            let message = "보낼 내용이 너무 길어요. 추가한 내용을 줄여 주세요. 적은 내용은 그대로 있어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.invalidGoalContext(let invalid) {
            // 화면에서는 시간이 링크보다 위에 있다. 초점과 안내는 보이는 순서를 따른다.
            let fields = [GoalContextField.availableMinutes, .materialLinks].filter { invalid.contains($0) }
            invalidGoalFields = fields
            goalContextExpanded = true
            goalFieldToFocus = fields.first
            AccessibilityNotification.Announcement(fields.map(\.problem).joined(separator: " ")).post()
        } catch ProgressFlowError.goalBlockerTooLong {
            let message = "막힌 점이 너무 길어요. 한글 약 680자까지 줄여 주세요. 적은 내용은 그대로 있어요."
            goalInputProblem = message
            // 줄일 입력란이 접혀 있을 수 있다.
            goalContextExpanded = true
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.goalInputTooLong {
            let message = "적은 내용이 너무 길어요. 긴 자료부터 줄여 주세요. 모두 합쳐 한글 약 7,500자까지예요. 적은 내용은 그대로 있어요."
            goalInputProblem = message
            goalContextExpanded = true
            AccessibilityNotification.Announcement(message).post()
        } catch where editingSupplemental {
            reportSupplementalFailure(error)
        } catch {
            storageFailed = true
            AccessibilityNotification.Announcement(
                "저장하지 못했어요. 다시 시도해 주세요."
            ).post()
        }
        return false
    }

    private func commandButton(
        _ title: String, prominent: Bool = true, command: @escaping @MainActor () throws -> Void
    ) -> some View {
        Button { run(command) } label: { koreanText(title) }
            .buttonStyle(FireflyButtonStyle(kind: prominent ? .primary : .outline))
    }

    /// AI에 보내는 명령의 버튼이다. 보내지 않고 돌아왔으면 버튼 아래에 알린다.
    @ViewBuilder
    private func suggestionButton(
        _ title: String, prominent: Bool = true, agree: String = "동의하고 계속", hint: String = "",
        command: @escaping @MainActor () throws -> Void
    ) -> some View {
        Button { askAI(agree: agree, command: command) } label: { koreanText(title) }
            .buttonStyle(FireflyButtonStyle(kind: prominent ? .primary : .outline))
            .accessibilityHint(hint)
        if consent.declined { declinedText }
    }

    /// AI에 보내는 명령은 동의가 있을 때만 바로 실행한다. 없으면 실행하지 않고 동의 시트를 연다.
    private func askAI(agree: String = "동의하고 계속", command: @escaping @MainActor () throws -> Void) {
        if FeatureFlags.userServerAI && !aiConsent {
            consent.ask(agreeTitle: agree, command: command)
        } else {
            run(command)
        }
    }

    /// 동의했으면 누른 명령을 시트가 닫힌 뒤 한 번 실행한다. 명령이 열 수 있는 확인 시트(Turnstile)와 겹치지 않고 안내가 묻히지 않는다.
    private func closeConsent() {
        if let command = consent.close() {
            run(command)
        } else {
            AccessibilityNotification.Announcement(Self.declinedMessage).post()
        }
    }

    /// 동의가 없어 막힌 요청인지다. 저장 형식은 바꾸지 않고 화면 문구만 고른다. 동의한 직후 시트가 닫히는 동안에는 문구를 바꾸지 않는다.
    private func needsConsent(_ problem: SuggestionProblem) -> Bool {
        guard FeatureFlags.userServerAI, !aiConsent || consent.agreed, case .failure(.unavailable) = problem else { return false }
        return true
    }

    /// 원인 문장이다. 화면 제목으로도 쓰므로 마침표를 붙이지 않는다.
    private func reason(for problem: SuggestionProblem) -> String {
        if needsConsent(problem) { return "AI에 보내는 데 동의하면 행동을 받을 수 있어요" }
        return switch problem {
        case .unsuitable:
            "알맞은 행동을 찾지 못했어요"
        case .interrupted:
            "행동을 찾다가 멈췄어요"
        case .cancelled:
            "행동 찾기를 취소했어요"
        case .failure(let failure):
            switch failure {
            case .connectionLost:
                "인터넷 연결이 끊겼어요"
            case .rejected:
                "알맞은 행동을 찾지 못했어요"
            case .undecidable:
                "알맞은 행동을 찾지 못했어요"
            case .failed:
                "알맞은 행동을 찾지 못했어요"
            case .timedOut:
                "시간이 너무 오래 걸렸어요"
            case .budgetLimit:
                "사용 한도를 다 썼어요"
            case .unavailable:
                "지금은 행동을 받을 수 없어요"
            }
        }
    }

    /// 목표 정리 단계의 원인 문장이다. 이 단계의 요청과 결과는 목표 정리라고 말한다. 사용 한도·사용 불가는 기능 전체의 상태라 `reason(for:)`와 같다.
    private func goalReason(for problem: SuggestionProblem) -> String {
        switch problem {
        case .unsuitable: "목표를 정리하지 못했어요"
        case .interrupted: "목표를 정리하다 멈췄어요"
        case .cancelled: "목표 정리를 취소했어요"
        case .failure(.connectionLost): "인터넷 연결이 끊겼어요"
        case .failure(.rejected): "목표를 정리하지 못했어요"
        case .failure(.undecidable): "목표를 정리하지 못했어요"
        case .failure(.failed): "목표를 정리하지 못했어요"
        case .failure(.timedOut): "시간이 너무 오래 걸렸어요"
        case .failure(.budgetLimit), .failure(.unavailable): reason(for: problem)
        }
    }

    private var effectRunning: Bool { completion != nil || scatter != nil }

    /// 완료 화면을 끝낸다. 도는 연출이 없으면 아무것도 바꾸지 않는다.
    private func endCompletion() {
        guard completion != nil else { return }
        leavingCompletion = true
        completion = nil
    }

    private func reportJar(_ frame: CGRect) {
        // 큰 글꼴 등으로 숨긴 병(크기 0)은 자리가 없다. 불티는 글 가운데에서 사라진다.
        jarFrame = frame.width > 0 && frame.height > 0 ? frame : nil
    }

    /// 현재 행동을 완료하고 완료 연출을 시작한다. 모션 줄이기는 연출을 시작할 때 읽는다.
    /// 화면 값이 바뀐 뒤에 시작하면 다음 행동 대기 화면이 한 번 그려져 완료 화면과 겹치므로 같은 갱신에서 시작한다.
    private func complete() throws {
        guard case .currentAction(let card, let smaller) = flow.screen else { return }
        let completedBefore = completedCount ?? 0
        try flow.complete()
        guard completedCount == completedBefore + 1 else { return }
        completionArrived = false
        // 완료를 누른 직후 햅틱을 낸다. `하나 끝났어요.`는 불티가 옅어진 뒤 나온다. 병에 닿는 순간은 병의 새 점만 켠다.
        Haptics.complete()
        // 질문이 본문에 있었으면 연출과 함께 막대가 다시 나와 남는 공간이 달라진다. 이때는 높이를 남기지 않는다.
        let barReturns = pinsCommands(nil) && !pinsCommands(smaller)
        // 병이 숨은 동안(큰 글꼴)에는 연출 중에도 병을 숨기고, 모션 줄이기처럼 불티 없이 문구와 햅틱만 남긴다(DESIGN 큰 글꼴).
        completion = Completion(actionID: card.id, text: textFrame, completedBefore: completedBefore,
                                reduced: reduceMotion || jarFrame == nil, jar: jarFrame != nil,
                                contentHeight: barReturns ? 0 : contentHeights[card.id] ?? 0)
    }

    /// 더 작게의 연출과 다음 행동 도착 햅틱을 시작한다. 모션 줄이기는 연출을 시작할 때 읽는다.
    private func startEffects(from oldScreen: ProgressScreen, to newScreen: ProgressScreen) {
        guard case .currentAction(let newCard, _) = newScreen else { return }
        if case .currentAction(let oldCard, _) = oldScreen, newCard.origin?.id == oldCard.id {
            if !reduceMotion { scatter = Scatter(text: textFrame) }
            Haptics.light()
        }
        // 기다리던 다음 행동이 도착했다. 완료 연출 중이면 연출이 끝날 때 울린다.
        if completion == nil, case .awaitingNextAction = oldScreen { Haptics.light() }
    }

    /// 완료 직후의 화면이다. 행동 글 자리에 `하나 끝났어요.`가 나온다. 병은 불티가 닿기 전까지 누르기 전의 수를, 닿은 뒤에는 하나 더한 수를 보인다.
    @ViewBuilder
    private func completionStage(_ completion: Completion) -> some View {
        if !completion.jar {
            CompletionText(reduced: completion.reduced)
        } else {
            completionStageWithJar(completion)
        }
    }

    private func completionStageWithJar(_ completion: Completion) -> some View {
        JarAboveLayout(available: jarAvailable) {
            FireflyJar(completed: completion.completedBefore + (completionArrived ? 1 : 0), motion: $jarMotion, rise: false,
                       sparkle: completionArrived && completion.completedBefore >= FireflyMotion.jarCap)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { reportJar($0) }
            // 빈 병 아래 한 줄은 보이지 않지만 자리는 남긴다. 병과 글이 누르기 전 자리에 있다.
            if EmptyJarHint.shows(completed: completion.completedBefore, largeText: dynamicTypeSize.isAccessibilitySize) {
                emptyJarHint(visible: false)
            }
            CompletionText(reduced: completion.reduced)
                .frame(minHeight: completion.contentHeight, alignment: .top)
        }
    }

    /// `completed`는 이 변화로 완료 연출을 시작했는지다. 완료 안내는 따로 먼저 읽는다.
    private func announceChange(from oldScreen: ProgressScreen, to newScreen: ProgressScreen, completed: Bool) {
        var messages: [String] = []
        var oldCard: ActionCard?
        if case .currentAction(let card, _) = oldScreen { oldCard = card }
        if !completed, oldCard != nil, case .awaitingNextAction = newScreen {
            messages.append("행동을 완료했어요.")
        }
        switch newScreen {
        case .stoppedGoal:
            messages.append("목표를 중단했어요. 기록은 보관했어요.")
        case .currentAction(let card, let smaller) where card.id == oldCard?.id:
            switch smaller {
            case .waiting: messages.append("더 작은 행동을 찾고 있어요")
            case .question(let question): messages.append(question)
            case .problem(let problem): messages.append(detail(for: problem))
            case nil: break
            }
        case .currentAction(let card, _):
            if let oldCard, card.origin?.id == oldCard.id {
                messages.append("더 작은 행동으로 나눴어요. ‘\(oldCard.task)’의 일부예요.")
            } else if oldCard?.origin?.id == card.id {
                messages.append("나누기 전 행동으로 되돌렸어요. 작은 행동은 나중에 할 행동에 남겼어요.")
            } else if case .onHold(let deferred, _) = oldScreen, deferred.contains(where: { $0.id == card.id }) {
                messages.append("나중에 할 행동을 다시 시작했어요.")
            } else if let oldCard, flow.goalDetails?.deferredActions.contains(where: { $0.id == oldCard.id }) == true {
                messages.append("나중에 할 행동을 다시 시작했어요. 하던 행동은 나중에 할 행동으로 옮겼어요.")
            }
            messages.append("지금 할 행동: \(card.task)")
        // 대기 화면은 제목과 같은 문장을 읽는다.
        case .awaitingFirstAction(_, let problem):
            messages.append(statusAnnouncement(problem, stage: .firstAction))
        case .awaitingNextAction(let problem):
            messages.append(statusAnnouncement(problem))
        case .onHold(let deferred, let status):
            if let oldCard, !completed {
                messages.append(deferred.contains(where: { $0.id == oldCard.id }) ? "나중에 할 행동으로 옮겼어요." : "행동을 완료했어요.")
            }
            switch status {
            case .waiting: messages.append(statusAnnouncement(nil))
            case .problem(let problem): messages.append(statusAnnouncement(problem))
            case .noAction: messages.append(Self.onHoldTitle)
            }
        case .preparingGoal(let question, let criteria, let problem):
            // 보이는 제목을 읽는다.
            if problem == nil, let title = question ?? (criteria == nil ? nil : Self.criteriaTitle) {
                messages.append(title)
            } else {
                messages.append(statusAnnouncement(problem, stage: .goal))
            }
        case .insufficientInfo:
            break // 제목으로 접근성 초점을 옮긴 뒤 본문과 돌아가기를 순서대로 읽는다.
        case .actionQuestion:
            break // 질문으로 초점을 옮긴다.
        case .goalInput:
            break
        }
        let message = messages.isEmpty ? nil : messages.joined(separator: " ")
        if completed {
            if isWaitingForSuggestion(newScreen) {
                AccessibilityNotification.Announcement(["행동을 완료했어요.", message].compactMap { $0 }.joined(separator: " ")).post()
            } else {
                // 대기 화면을 거치지 않고 결과(다음 행동·보류·오류)가 바로 왔다. 완료를 먼저 알리고 결과는 연출이 끝날 때 읽는다.
                AccessibilityNotification.Announcement("행동을 완료했어요.").post()
                heldAnnouncement = message
            }
        } else if completion != nil {
            // 연출 중에 바뀐 화면은 연출이 끝날 때 읽는다.
            heldAnnouncement = message
        } else if let message {
            AccessibilityNotification.Announcement(message).post()
        }
    }

    private func isWaitingForSuggestion(_ screen: ProgressScreen) -> Bool {
        switch screen {
        case .awaitingNextAction(.none), .onHold(_, .waiting): true
        default: false
        }
    }
}

/// 목표 입력의 예시다. 칩은 입력란이 비어 있을 때만 보이고 입력란의 예시와 겹치지 않는다.
enum GoalExample {
    static let prompt = "예: 이력서 정리하기"

    static func chips(for input: GoalInput) -> [String] {
        input.statement.isEmpty ? ["방 청소하기", "시험 공부하기", "보고서 쓰기"] : []
    }
}

/// AI에 요청하는 단계다. 기다리는 제목과 오류 문구를 고른다.
enum SuggestionStage {
    case goal, firstAction, nextAction

    var waitingTitle: String {
        switch self {
        case .goal: "목표를 정리하고 있어요"
        case .firstAction: "첫 행동을 찾고 있어요"
        case .nextAction: "다음 행동을 찾고 있어요"
        }
    }
}

/// 빈 병 아래 한 줄이다. 완료한 행동이 없을 때만 보이고 접근성 글자 크기에서는 두지 않는다.
enum EmptyJarHint {
    static let text = "끝낸 행동이 반딧불이로 모여요"

    static func shows(completed: Int, largeText: Bool) -> Bool { completed == 0 && !largeText }
}

/// `더 작게`를 알리는 한 번뿐인 힌트다. 닫거나 막대의 명령을 쓰면 다시 보이지 않고, 기록을 모두 지우면 처음으로 돌아간다.
enum SmallerHint {
    static let key = "smaller_hint_seen"

    /// 이미 행동을 끝냈거나 미뤘거나 나눈 사람에게는 처음 받은 행동이 아니라서 보이지 않는다.
    static func shows(seen: Bool, isSplit: Bool, completed: Int, deferred: Int) -> Bool {
        !seen && !isSplit && completed == 0 && deferred == 0
    }
}

/// 정보 부족 화면에 보일 버튼 하나다. 저장하지 않은 초안이 있으면 보내는 버튼을 보이지 않는다.
enum SupplementalStep: Equatable {
    case save(enabled: Bool)
    /// 저장했고 아직 보내지 않았다.
    case send

    @MainActor
    init(flow: ProgressFlow, text: String, editing: Bool) {
        if !editing, flow.canRequestWithNewInformation {
            self = .send
            return
        }
        // 저장한 것이 없는데 빈 내용을 저장하지 않는다. 저장한 내용을 비우는 것은 저장할 수 있다.
        let blank = text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let saved = flow.supplementalContext?.confirmedText ?? ""
        self = .save(enabled: editing && !(blank && saved.isEmpty))
    }
}

private typealias GoalKeyPath = WritableKeyPath<GoalInput, String>

private extension GoalContextField {
    var keyPath: GoalKeyPath {
        switch self {
        case .materialLinks: \.materialLinks
        case .availableMinutes: \.availableMinutes
        }
    }

    var problem: String {
        switch self {
        case .materialLinks: "자료 링크는 http:// 또는 https://로 입력해 주세요."
        case .availableMinutes: "시간은 1 이상의 정수로 입력해 주세요."
        }
    }
}
