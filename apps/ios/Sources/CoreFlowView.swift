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
    @State private var goalStatement = ""
    @State private var showingDeletion = false
    @State private var deletionGoal: GoalDetails?
    @State private var goalInputProblem: String?
    /// 형식이 맞지 않는 선택 입력이다. 각 입력란 아래에 안내를 보이고, 그 입력을 고치면 그 안내만 지운다.
    @State private var invalidGoalFields: [GoalContextField] = []
    /// 다음 갱신에서 초점을 받을 첫 오류 입력란이다.
    @State private var goalFieldToFocus: GoalContextField?
    @FocusState private var focusedGoalField: GoalKeyPath?
    @AccessibilityFocusState private var readGoalField: GoalKeyPath?
    @State private var answerText = ""
    @State private var draftText = ""
    @State private var showingNotes = false
    @State private var headerHeight: CGFloat = 0
    @State private var viewportHeight: CGFloat = 0
    @State private var storageFailed = false
    @State private var editingSupplemental = false
    @State private var supplementalText = ""
    @State private var supplementalFeedback: String?
    @AccessibilityFocusState private var noticeFocused: Bool
    @AccessibilityFocusState private var questionFocused: Bool
    @AccessibilityFocusState private var supplementalInputFocused: Bool
    @AccessibilityFocusState private var supplementalFeedbackFocused: Bool
    @FocusState private var supplementalKeyboardFocused: Bool
    /// 완료 연출이다. 값이 있는 동안 다음 화면 대신 `하나 끝났어요.`를 보인다. 진행 모델은 기다리지 않는다.
    @State private var completion: Completion?
    /// 완료 불티가 병에 닿았는지다. 닿은 뒤 병이 새 점을 보인다.
    @State private var completionArrived = false
    /// 완료 연출 중에 바뀐 화면의 안내다. 보이는 화면과 맞추고 완료 안내를 덮지 않도록 연출이 끝날 때 읽는다.
    @State private var heldAnnouncement: String?
    /// 더 작게 연출이다. 값이 있는 동안 명령을 잠시 누를 수 없다.
    @State private var scatter: Scatter?
    /// 화면에 반영한 완료 수다. 완료 수가 하나 늘며 행동이 사라지면 완료로 본다.
    @State private var shownCompleted = 0
    /// 불티가 출발하는 행동 글 자리와 도착하는 병 자리다(`effectSpace` 기준).
    @State private var textFrame: CGRect?
    @State private var jarFrame: CGRect?
    /// 실행 화면과 완료 연출의 병이 함께 쓰는 움직임 시계다.
    @State private var jarMotion = JarMotion()
    /// 되돌린 원래 행동이다. 이 행동이 현재 행동인 동안 작은 행동이 보류로 간 것을 알린다.
    @State private var undoneActionID: Int64?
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

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: FireflySpacing.section) {
                    // 머리줄은 최종 목표 문구를 보이지 않는다. 목표 문구는 `목표` 시트에서만 본다.
                    headerLayout {
                        Button("목표") { showingGoals = true }
                            .buttonStyle(.fireflyQuiet)
                        if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                        if let completedCount {
                            // 목표 완료로 읽히지 않게 스크린리더에는 행동 수로 읽힌다.
                            Text("\(completedCount)개 완료")
                                .fireflyFont(.secondary)
                                .foregroundStyle(FireflyColor.inkSecondary)
                                .accessibilityLabel("완료한 행동 \(completedCount)개")
                        }
                    }
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }

                    // 상태별 뷰를 위쪽에 맞춰 교체한다. 이동 없이 투명도 전환만 쓴다.
                    ZStack(alignment: .topLeading) {
                        screenContent
                            .modifier(SuggestionTimingMarker(sample: flow.timingSample))
                            .id(screenIdentity)
                            .transition(.opacity)
                    }
                    .animation(.easeInOut(duration: Motion.nextCard), value: screenIdentity)

                    if storageFailed && !commandsPinned {
                        storageFailureText
                    }
                    if let goalInputProblem {
                        Text(goalInputProblem).fixedSize(horizontal: false, vertical: true)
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
        .background { nightBackground.ignoresSafeArea() }
        // 스크롤한 내용이 상태 표시줄 글자와 겹치지 않게 가린다.
        .safeAreaInset(edge: .top, spacing: 0) {
            Color.clear.frame(height: 0).background(commandsPinned ? FireflyColor.nightDeep : FireflyColor.night)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if completion != nil, pinsCommands(nil) {
                // 완료 연출 동안에는 다음 화면이 오기 전이라도 막대를 그 자리에 둔다(누를 수 없음).
                actionBar(nil)
            } else if case .currentAction(_, let smaller) = flow.screen, pinsCommands(smaller) {
                actionBar(smaller)
            }
        }
        // 불티 층은 화면 위에 겹치지만 터치를 받지 않고 스크린리더가 건너뛴다.
        .overlay {
            if let completion, !completion.reduced {
                EmberLayer(key: completion.id) { context, seconds in
                    context.drawCompletion(completion, jar: jarFrame, seconds: seconds)
                }
            } else if let scatter {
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
            completion = nil
            // 연출 중에 바뀐 화면(다음 행동·보류·오류)은 지금 보이고, 그 안내도 지금 읽는다.
            if case .currentAction = flow.screen { Haptics.light() }
            if let heldAnnouncement { AccessibilityNotification.Announcement(heldAnnouncement).post() }
            heldAnnouncement = nil
        }
        .task(id: scatter?.id) {
            guard let running = scatter else { return }
            try? await Task.sleep(for: .seconds(FireflyMotion.smaller))
            if scatter?.id == running.id { scatter = nil }
        }
        // 다시 열면 문구 수정은 처음 상태다.
        .sheet(isPresented: $showingGoals, onDismiss: { editingGoal = false }) {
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
            shownCompleted = completedCount ?? 0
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
            completion = nil
            heldAnnouncement = nil
            scatter = nil
            shownCompleted = completedCount ?? 0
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
                completion = nil
                heldAnnouncement = nil
            }
            // 답 입력은 지금 보이는 질문에만 쓴다.
            restoreSuggestionDraft()
            // 되돌린 원래 행동을 벗어나면 보류 안내를 지운다.
            if case .currentAction(let card, _) = newScreen, card.id == undoneActionID {} else { undoneActionID = nil }
            let completed = startEffects(from: oldScreen, to: newScreen)
            announceChange(from: oldScreen, to: newScreen, completed: completed)
        }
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
                Text("중단한 목표").fireflyFont(.screenTitle).accessibilityAddTraits(.isHeader)
                Text("진행 상태와 입력·기록을 보관했어요.")
                    .fixedSize(horizontal: false, vertical: true)
                if let card {
                    Text("마지막 행동").font(.headline).accessibilityAddTraits(.isHeader)
                    Text(card.task).fixedSize(horizontal: false, vertical: true)
                    resultSection("이 행동에 남긴 결과", results: card.results)
                    if !card.draft.isEmpty {
                        Text("입력 초안").font(.headline).accessibilityAddTraits(.isHeader)
                        Text(card.draft).fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        case .preparingGoal(let question, let criteria, let problem):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                Text("목표 확인")
                    .fireflyFont(.screenTitle).accessibilityAddTraits(.isHeader)
                Text(flow.goalDetails?.statement ?? "").fixedSize(horizontal: false, vertical: true)
                if let question, problem == nil {
                    Text(question).font(.headline).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                    TextField("알고 있는 답", text: suggestionBinding($answerText), prompt: fireflyPrompt("알고 있는 답"), axis: .vertical)
                        .fireflyField().accessibilityLabel("목표 확인 질문 답")
                    suggestionButton("답 보내기") { try flow.answerGoalQuestion(answerText) }
                        .disabled(answerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                } else if criteria != nil, problem == nil {
                    Text("완료 조건").font(.headline).accessibilityAddTraits(.isHeader)
                    TextField("이 목표가 끝난 기준", text: suggestionBinding($criteriaText), prompt: fireflyPrompt("이 목표가 끝난 기준"), axis: .vertical)
                        .fireflyField().accessibilityLabel("목표 완료 조건")
                    Text("현재 상태").font(.headline).accessibilityAddTraits(.isHeader)
                    Text(flow.goalDetails?.context.currentState ?? "아직 알려주지 않았어요.")
                        .fixedSize(horizontal: false, vertical: true)
                    Text("완료 조건과 현재 상태를 확인해 주세요. 완료 조건은 직접 고칠 수 있어요.")
                        .fixedSize(horizontal: false, vertical: true)
                    suggestionButton("확인하고 시작") { try flow.confirmGoal(completionCriteria: criteriaText) }
                        .disabled(criteriaText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                } else {
                    suggestionStatus("목표를 정리하고 있어요.", problem: problem)
                }
            }
        case .goalInput:
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                Text("목표를 한 문장으로 적어 주세요.")
                    .fireflyFont(.screenTitle)
                    .accessibilityAddTraits(.isHeader)
                goalField("목표 한 문장", field: \.statement)
                DisclosureGroup("아는 맥락 보태기 (선택)", isExpanded: $goalContextExpanded) {
                    VStack(alignment: .leading, spacing: FireflySpacing.content) {
                        goalField("기한 (선택)", field: \.deadline)
                        goalField("현재 상태 (선택)", field: \.currentState)
                        goalField("막힌 점 (선택)", field: \.blocker)
                        goalField("자료 링크 (선택, 한 줄에 하나)", field: \.materialLinks, keyboard: .URL)
                        goalField("고른 발췌·요약 (선택)", field: \.materialExcerpt)
                        goalField("지금 쓸 수 있는 시간 (선택, 분)", field: \.availableMinutes, keyboard: .asciiCapableNumberPad)
                        Text("자료는 링크와 직접 고른 발췌·요약만 보내요. 링크의 내용은 자동으로 읽지 않아요.")
                            .font(.footnote).fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.top, FireflySpacing.command)
                }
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
                Text("지금은 새 행동을 제안하기 어려워요.")
                    .fireflyFont(.screenTitle)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityFocused($noticeFocused)
                Text(verbatim: notice.reason)
                    .fixedSize(horizontal: false, vertical: true)
                if flow.supplementalContext?.hasChangesSinceNotice == true {
                    Text("이 안내 이후 새 정보를 저장했어요. 아직 다시 제안받지 않았어요.")
                        .fixedSize(horizontal: false, vertical: true)
                } else if isPrevious {
                    Text("이전 입력에 대한 안내예요.")
                        .fixedSize(horizontal: false, vertical: true)
                }
                if editingSupplemental, let goalID = flow.goalDetails?.id {
                    supplementalEditor(goalID: goalID)
                } else {
                    Button("새 정보 추가") {
                        supplementalText = flow.supplementalContext?.draftText ?? flow.supplementalContext?.confirmedText ?? ""
                        supplementalFeedback = nil
                        editingSupplemental = true
                    }
                    .buttonStyle(.fireflyText)
                    .accessibilityHint("이 목표에 추가할 내용을 작성해요. 저장만으로 AI에 보내지 않아요.")
                }
                if flow.canRequestWithNewInformation {
                    suggestionButton("새 정보로 다시 제안",
                                     hint: "확인해 저장한 새 정보로 원래 요청을 한 번 이어가요. 작성 중인 초안은 보내지 않아요.") {
                        try flow.retrySuggestion()
                        supplementalFeedback = nil
                    }
                    Text("확인해 저장한 내용만 보내요. 편집 중인 초안은 보내지 않아요.")
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let supplementalFeedback {
                    Text(supplementalFeedback)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityFocused($supplementalFeedbackFocused)
                }
                commandButton("돌아가기", prominent: false) {
                    if notice.requestKind == .smaller {
                        try flow.dismissInformationNotice()
                        editingSupplemental = false
                    } else { showingGoals = true }
                }
                .accessibilityHint(notice.requestKind == .smaller ? "현재 행동으로 돌아가요. 저장한 행동과 안내를 유지해요." : "목표로 돌아가요. 저장한 목표와 안내를 유지해요.")
            }
            .accessibilityElement(children: .contain)
            .onAppear { if !editingSupplemental { noticeFocused = true } }
        case .actionQuestion(let question):
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                questionAnswer(question, prompt: "알고 있는 답")
                commandButton("돌아가기", prominent: false) { showingGoals = true }
                    .accessibilityHint("목표로 돌아가요. 작성 중인 답은 보존해요.")
            }
        case .awaitingFirstAction(_, let problem):
            waitingStatus(problem)
        case .currentAction(let card, let smaller):
            actionScreen(card, smaller: smaller)
                .id(card.id)
                .transition(.opacity)
        case .awaitingNextAction(let problem):
            waitingStatus(problem)
        case .onHold(let deferred, let status):
            onHold(deferred, status: status)
        }
    }

    private func supplementalEditor(goalID: Int64) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.command) {
            Text("추가로 알려줄 내용").font(.headline).accessibilityAddTraits(.isHeader)
            TextField("추가로 알려줄 내용", text: Binding(get: { supplementalText }, set: { text in
                guard editingSupplemental, flow.goalDetails?.id == goalID else { return }
                supplementalText = text
                supplementalFeedback = nil
                consent.clearNotice()
                do {
                    try flow.updateSupplementalDraft(text, for: goalID)
                    storageFailed = false
                } catch { reportSupplementalFailure(error) }
            }), prompt: fireflyPrompt("추가로 알려줄 내용"), axis: .vertical)
            .fireflyField()
            .accessibilityLabel("추가로 알려줄 내용")
            .accessibilityHint("작성 중인 초안은 이 목표에만 저장하며 AI에 보내지 않아요.")
            .accessibilityFocused($supplementalInputFocused)
            .focused($supplementalKeyboardFocused)
            Text("작성 중인 초안과 확인해 저장한 내용은 구분해 보관해요. 저장만으로 AI에 보내지 않아요.")
                .fixedSize(horizontal: false, vertical: true)
            Button("확인하고 저장") {
                if run({ try flow.confirmSupplementalContext(supplementalText, for: goalID) }) {
                    editingSupplemental = false
                    supplementalFeedback = "새 정보를 저장했어요."
                    supplementalFeedbackFocused = true
                    AccessibilityNotification.Announcement("새 정보를 저장했어요.").post()
                }
            }
            .buttonStyle(.fireflyPrimary)
        }
        .onAppear {
            supplementalKeyboardFocused = true
            supplementalInputFocused = true
        }
    }

    private func restoreSupplementalDraft() {
        supplementalText = flow.supplementalContext?.draftText ?? flow.supplementalContext?.confirmedText ?? ""
        editingSupplemental = flow.supplementalContext?.draftText != nil
        supplementalFeedback = nil
    }

    private func reportSupplementalFailure(_ error: Error) {
        let message: String
        if case ProgressFlowError.supplementalContextTooLarge = error {
            message = "내용이 너무 길어서 저장하지 못했어요. 조금 줄여 주세요. 작성 중인 내용은 화면에 그대로 있어요."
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
    private func goalField(_ title: String, field: GoalKeyPath, keyboard: UIKeyboardType = .default) -> some View {
        let problem = invalidGoalFields.first { $0.keyPath == field }?.problem
        let label = problem.map { "\(title). \($0)" } ?? title
        return VStack(alignment: .leading, spacing: FireflySpacing.compact) {
            Text(title).font(.subheadline).fixedSize(horizontal: false, vertical: true)
            TextField(title, text: Binding(
                get: { goalInputDraft[keyPath: field] },
                set: { text in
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
            ), prompt: fireflyPrompt(title), axis: .vertical)
                .font(.body)
                .keyboardType(keyboard)
                // 링크는 대문자로 바꾸거나 자동 고침하지 않는다.
                .textContentType(keyboard == .URL ? .URL : nil)
                .textInputAutocapitalization(keyboard == .URL ? .never : nil)
                .autocorrectionDisabled(keyboard == .URL)
                .fireflyField()
                .accessibilityLabel(label)
                .focused($focusedGoalField, equals: field)
                .accessibilityFocused($readGoalField, equals: field)
            if let problem {
                Text(problem)
                    .font(.footnote)
                    .foregroundStyle(FireflyColor.danger)
                    .fixedSize(horizontal: false, vertical: true)
                    // 입력란의 이름과 함께 읽히므로 두 번 읽지 않게 한다.
                    .accessibilityHidden(true)
            }
        }
    }

    /// `목표` 시트다. 목표 목록과 선택한 목표 보기를 하나로 합쳤다.
    /// 위에서부터 목표 고르기(`새 목표`는 위 막대), 선택한 목표의 문구 보기·수정, 완료 조건, `나중에 할 행동`과 `다시 시작`, `중단`, 삭제, `AI와 내 정보`(처리방침, AI 전송 동의 철회, 기록과 계정 삭제)다.
    /// 목록은 글로만 보인다(카드·테두리 없음). 삭제는 확인 알림을 거친다.
    private var goalSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: FireflySpacing.content) {
                    if flow.goals.isEmpty {
                        Text("저장한 목표가 없어요.")
                    }
                    ForEach(flow.goals) { goal in
                        Button {
                            if run({ try flow.selectGoal(goal.id) }) { showingGoals = false }
                        } label: {
                            VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                                Text(goal.statement).font(.headline)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text(goal.isStopped ? "중단" : "진행 중")
                                    .font(.subheadline).foregroundStyle(FireflyColor.inkSecondary)
                                Text("완료한 행동 \(goal.completedActionCount)개")
                                    .font(.subheadline).foregroundStyle(FireflyColor.inkSecondary)
                                if goal.id == flow.goalDetails?.id {
                                    Label("선택한 목표", systemImage: "checkmark")
                                        .font(.subheadline)
                                        .foregroundStyle(FireflyColor.firefly)
                                }
                            }
                            .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                    if let goal = flow.goalDetails {
                        Rectangle().fill(FireflyColor.line).frame(height: 1).accessibilityHidden(true)
                        selectedGoal(goal)
                    }
                    if storageFailed { Text("저장하지 못했어요. 다시 시도해 주세요.") }
                    if FeatureFlags.userServerAI {
                        Rectangle().fill(FireflyColor.line).frame(height: 1).accessibilityHidden(true)
                        AIInfoSection(consented: aiConsent, withdraw: { aiConsent = false },
                                      deleteLocalData: { try deleteAllGoals() },
                                      deleteAccount: account.flatMap { account in
                                          account.exists ? { try await account.delete() } : nil
                                      },
                                      hasLocalData: !flow.goals.isEmpty || flow.goalInput != GoalInput(),
                                      deleting: $deletingAll)
                    } else {
                        PrivacyPolicyLink()
                    }
                }
                .padding(FireflySpacing.screenX)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle("목표")
            .navigationBarTitleDisplayMode(.inline)
            // 시스템 도구 막대 버튼은 36pt라서 48pt 글자 버튼 줄을 제목 아래에 고정한다(DESIGN 간격).
            .safeAreaInset(edge: .top, spacing: 0) {
                HStack {
                    Button("닫기") { showingGoals = false }
                        .buttonStyle(.fireflyQuiet)
                    Spacer()
                    Button("새 목표") {
                        if run({ try flow.startNewGoal() }) { showingGoals = false }
                    }
                    .buttonStyle(.fireflyText)
                }
                .disabled(deletingAll)
                .padding(.horizontal, FireflySpacing.screenX)
                .background(FireflyColor.sheet)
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
    }

    private func deleteAllGoals() throws {
        try flow.deleteAllGoals(confirmed: true)
        // 이미 목표 입력 화면이면 화면이 바뀌지 않는다. 지운 입력이 다음 명령에서 다시 저장되지 않게 여기서 비운다.
        goalInputDraft = flow.goalInput
        goalInputProblem = nil
        storageFailed = false
        consent.clearNotice()
    }

    /// `목표` 시트의 선택한 목표 부분이다. 최종 목표 문구는 여기서만 보인다.
    @ViewBuilder
    private func selectedGoal(_ goal: GoalDetails) -> some View {
        Text("목표 문구").font(.headline).accessibilityAddTraits(.isHeader)
        if editingGoal {
            TextField("목표 문구", text: $goalStatement, prompt: fireflyPrompt("목표 문구"), axis: .vertical)
                .fireflyField().accessibilityLabel("목표 문구")
            Text("문구만 고쳐요. 완료 조건과 진행 상태는 유지해요.")
                .fixedSize(horizontal: false, vertical: true)
            commandButton("문구 저장", prominent: false) {
                try flow.editGoalStatement(goalStatement)
                editingGoal = false
            }
            .disabled(goalStatement.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        } else {
            Text(goal.statement).fixedSize(horizontal: false, vertical: true)
            Button("문구 수정") {
                goalStatement = goal.statement
                editingGoal = true
            }
            .buttonStyle(.fireflyText)
        }
        Text("완료 조건").font(.headline).accessibilityAddTraits(.isHeader)
        Text(goal.completionCriteria ?? "아직 확인하지 않았어요.")
            .fixedSize(horizontal: false, vertical: true)
        if !goal.deferredActions.isEmpty, canResumeFromGoal {
            heldActions(goal.deferredActions)
        }
        if !flow.goals.contains(where: { $0.id == goal.id && $0.isStopped }) {
            Button("중단") {
                if run({ try flow.stopGoal() }) { showingGoals = false }
            }
            .buttonStyle(.fireflyOutline)
            .accessibilityLabel("목표 중단")
        }
        Button("목표 삭제", role: .destructive) {
            deletionGoal = goal
            showingDeletion = true
        }
        .buttonStyle(.fireflyDestructive)
    }

    /// `다시 시작`은 현재 행동이나 보류 중 화면에서만 한다. 중단한 목표·질문·안내 화면에서는 목록을 숨긴다.
    private var canResumeFromGoal: Bool {
        switch flow.screen {
        case .currentAction, .onHold: true
        default: false
        }
    }

    /// `목표` 시트의 `나중에 할 행동` 목록이다. 현재 행동이 있으면 `다시 시작`할 때 그 행동이 나중에 할 행동으로 간다.
    private func heldActions(_ deferred: [ActionCard]) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.command) {
            Text("나중에 할 행동").font(.headline).accessibilityAddTraits(.isHeader)
            if case .currentAction = flow.screen {
                Text("다시 시작하면 하던 행동은 나중에 할 행동으로 옮겨요.")
                    .font(.subheadline)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            ForEach(deferred) { action in
                VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                    Text(action.task).fixedSize(horizontal: false, vertical: true)
                    Text("끝나면: \(action.doneWhen)")
                        .font(.subheadline)
                        .foregroundStyle(FireflyColor.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    commandButton("다시 시작", prominent: false) {
                        try flow.resume(action.id)
                        showingGoals = false
                    }
                    .accessibilityLabel("다시 시작: \(action.task)")
                }
            }
        }
    }

    /// 대체 행동을 기다리거나 받지 못한 상태와 `나중에 할 행동` 목록을 보여준다. 각 행동은 `다시 시작`할 수 있다.
    private func onHold(_ deferred: [ActionCard], status: HoldStatus) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            switch status {
            case .waiting:
                waitingStatus(nil)
            case .problem(let problem):
                waitingStatus(problem)
            case .noAction:
                Text("나중에 할 행동")
                    .fireflyFont(.screenTitle)
                    .accessibilityAddTraits(.isHeader)
                Text("지금 할 수 있는 다른 행동이 없어요. 나중에 할 행동을 다시 시작하거나 다른 행동을 다시 찾아요.")
                    .font(.body)
                    .fixedSize(horizontal: false, vertical: true)
                suggestionButton("다른 행동 다시 찾기", prominent: false) {
                    try flow.retrySuggestion()
                }
            }
            // 다른 행동이 없으면 제목 `나중에 할 행동` 하나로 합친다. 대기·오류 화면에는 소제목으로 남긴다.
            if status != .noAction {
                Text("나중에 할 행동")
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.top, FireflySpacing.compact)
            }
            // 화면은 평평하다. 카드 대신 항목 사이에만 선을 둔다(Android와 같음).
            ForEach(deferred) { action in
                if action.id != deferred.first?.id {
                    Rectangle().fill(FireflyColor.line).frame(height: 1).accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: FireflySpacing.command) {
                    Text(action.task)
                        .font(.body.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                    Text("끝나면: \(action.doneWhen)")
                        .font(.subheadline)
                        .foregroundStyle(FireflyColor.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    commandButton("다시 시작", prominent: false) {
                        try flow.resume(action.id)
                    }
                    .accessibilityLabel("다시 시작: \(action.task)")
                }
            }
        }
    }

    /// 실행 화면이다. 위에서 아래로 병 자리, 행동 글, `약 N분`·`끝나면:`, 더 작게 안내와 `되돌리기`, `설명·메모`가 온다.
    /// 대상 설명·자료·결과·결과 메모는 `설명·메모` 시트에 있다. 병은 행동 글과 겹치지 않게 남는 공간에 맞춰 줄고, 모자라면 숨는다.
    private func actionScreen(_ card: ActionCard, smaller: SmallerStatus?) -> some View {
        JarAboveLayout(available: viewportHeight - FireflySpacing.screenX * 2 - FireflySpacing.section - headerHeight) {
            FireflyJar(completed: completedCount ?? 0, motion: $jarMotion)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { reportJar($0) }
            VStack(alignment: .leading, spacing: FireflySpacing.command) {
                let quiet = card.origin != nil
                Text(card.task)
                    .fireflyFont(quiet ? .actionQuiet : .action)
                    // 행동 글의 빛 번짐은 약하게 둔다. 남은 범위 안내가 함께 보일 때는 두지 않는다.
                    .shadow(color: FireflyColor.firefly.opacity(quiet ? 0 : 0.28), radius: 9)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { textFrame = $0 }
                VStack(alignment: .leading, spacing: 4) {
                    secondaryText("약 \(card.estimatedMinutes)분")
                    secondaryText("끝나면: \(card.doneWhen)")
                }
                if undoneActionID == card.id {
                    secondaryText("나눴던 작은 행동은 나중에 할 행동에 남겼어요. 목표에서 다시 시작할 수 있어요.")
                }
                // '되돌리기'는 되돌릴 분할 원본이 있을 때만 보인다.
                if let origin = card.origin {
                    // 남은 범위는 안내 문장 옆의 작은 빛으로 남는다. 되돌리거나 완료할 때까지 켜져 있다.
                    HStack(spacing: 10) {
                        RemainingLight()
                        secondaryText("‘\(origin.task)’의 일부예요. 같은 작업의 남은 범위는 그대로 두었어요.")
                    }
                    Button("되돌리기") {
                        if run({ try flow.undoSplit() }) { undoneActionID = origin.id }
                    }
                    .buttonStyle(.fireflyQuiet)
                }
                Button("설명·메모") { showingNotes = true }
                    .buttonStyle(.fireflyQuiet)
                if !pinsCommands(smaller) {
                    VStack(alignment: .leading, spacing: FireflySpacing.command) {
                        commandButton("완료") { try flow.complete() }
                        smallerSection(smaller)
                        commandButton("나중에", prominent: false) { try flow.deferAction() }
                    }
                    .padding(.top, FireflySpacing.command)
                    // 더 작게 연출이 도는 동안 본문 명령도 막대처럼 잠시 누를 수 없다.
                    .disabled(effectRunning)
                    .opacity(effectRunning ? 0.4 : 1)
                }
            }
        }
    }

    private func secondaryText(_ text: String) -> some View {
        Text(text)
            .fireflyFont(.secondary)
            .foregroundStyle(FireflyColor.inkSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// `설명·메모` 시트다. 대상 이름(없으면 `설명·메모`)이 제목이고 설명, 자료 링크, 앞서 남긴 결과, 결과 메모 입력과 `결과 남기기`가 있다.
    /// 입력 초안은 시트 밖 화면 상태라 시트를 닫아도 남고 자동 저장된다.
    private func notesSheet(_ card: ActionCard) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                HStack(alignment: .firstTextBaseline) {
                    Text(card.targetName ?? "설명·메모")
                        .fireflyFont(.sheetTitle)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button("닫기") { showingNotes = false }
                        .buttonStyle(.fireflyText)
                }
                if let description = card.targetDescription {
                    Text(description).fixedSize(horizontal: false, vertical: true)
                }
                ForEach(card.materialLinks, id: \.self) { link in
                    Link(destination: link) {
                        Text(link.absoluteString)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                }
                resultSection("앞서 남긴 결과", results: card.previousResults)
                resultSection("이 행동에 남긴 결과", results: card.results)
                Text("행동 결과")
                    .fireflyFont(.secondary)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .accessibilityAddTraits(.isHeader)
                TextField("문장이나 메모를 적어 주세요.", text: Binding(
                    get: { draftText },
                    set: { saveDraft($0, for: card.id) }
                ), prompt: fireflyPrompt("문장이나 메모를 적어 주세요."), axis: .vertical)
                    .lineLimit(3...8)
                    .fireflyField()
                    .accessibilityLabel("행동 결과 입력")
                secondaryText("작성 중인 내용은 자동 저장돼요.")
                commandButton("결과 남기기", prominent: false) {
                    try flow.recordResult(draftText, for: card.id)
                    draftText = ""
                }
                .disabled(draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                if storageFailed { storageFailureText }
                if storageFailed && draftText != card.draft {
                    commandButton("입력 다시 저장", prominent: false) { }
                }
            }
            .padding(FireflySpacing.screenX)
        }
    }

    /// 하단 고정 막대다. `완료`(약 1.6배 넓게), `더 작게`, `나중에`가 한 줄에 있다.
    /// 더 작게를 기다리거나 실패하면 막대 위 줄에 상태와 `취소`가 나온다. 그 줄의 높이를 미리 잡아 버튼이 움직이지 않고 `취소`가 `더 작게` 자리에 오지 않는다(#64).
    /// 막대 위 손잡이를 끌어올리면 `설명·메모` 시트가 열린다. 같은 시트는 보이는 `설명·메모` 버튼으로도 연다.
    private func actionBar(_ smaller: SmallerStatus?) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.compact) {
            notesHandle.disabled(effectRunning)
            // 누른 버튼 가까이에 실패를 보여준다.
            if storageFailed { storageFailureText }
            if consent.declined { declinedText }
            ZStack(alignment: .topLeading) {
                smallerLine(.waiting).hidden()
                smallerLine(smaller)
            }
            WeightedRowLayout {
                barButton("완료", kind: .primary) { try flow.complete() }
                barButton("더 작게", kind: .outline, asksAI: true) { try flow.makeSmaller() }
                    .disabled(smaller == .waiting)
                barButton("나중에", kind: .outline) { try flow.deferAction() }
            }
            // 완료·더 작게 연출이 도는 동안 잠시 누를 수 없고 투명도 0.4로 보인다(DESIGN).
            .disabled(effectRunning)
            .opacity(effectRunning ? 0.4 : 1)
        }
        .padding(.horizontal, FireflySpacing.screenX)
        .padding(.bottom, FireflySpacing.command)
        .frame(maxWidth: FireflySpacing.contentMaxWidth)
        .frame(maxWidth: .infinity)
        .background(FireflyColor.nightDeep)
    }

    private func barButton(_ title: String, kind: FireflyButtonStyle.Kind, asksAI: Bool = false,
                           command: @escaping @MainActor () throws -> Void) -> some View {
        Button(title) {
            if asksAI { return askAI(command: command) }
            run(command)
        }
        .buttonStyle(FireflyButtonStyle(kind: kind, height: FireflySpacing.barButton, horizontalPadding: FireflySpacing.compact))
    }

    /// 더 작게를 기다리는 동안의 진행 표시·문구·`취소`, 또는 실패 이유다. 상태가 없으면 비어 있다.
    @ViewBuilder
    private func smallerLine(_ smaller: SmallerStatus?) -> some View {
        switch smaller {
        case .waiting:
            HStack(spacing: FireflySpacing.command) {
                HStack(spacing: FireflySpacing.command) {
                    ProgressView()
                    Text("더 쉬운 행동을 준비하고 있어요.").fireflyFont(.secondary)
                }
                .accessibilityElement(children: .combine)
                Spacer()
                Button("취소") { run { try flow.cancelSuggestion() } }
                    .buttonStyle(.fireflyQuiet)
            }
        case .problem(let problem):
            Text(detail(for: problem)).fireflyFont(.secondary).fixedSize(horizontal: false, vertical: true)
        case .question, nil:
            EmptyView()
        }
    }

    /// 끌어올리면 `설명·메모` 시트를 여는 손잡이다. 장식이라 읽지 않는다. 같은 동작은 보이는 `설명·메모` 버튼이 한다.
    private var notesHandle: some View {
        Capsule()
            .fill(FireflyColor.line)
            .frame(width: 36, height: 4)
            .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin)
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
    /// 질문 입력란이나 윤곽 버튼이 본문과 함께 스크롤될 때는 선 대비를 지키려고 평평한 night를 쓴다(DESIGN Colors).
    @ViewBuilder
    private var nightBackground: some View {
        if commandsPinned {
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
    /// 답 입력은 높아서, 접근성 글자 크기와 가로 화면은 막대가 화면을 가려서 본문에 둔다.
    private func pinsCommands(_ smaller: SmallerStatus?) -> Bool {
        if dynamicTypeSize.isAccessibilitySize || verticalSizeClass == .compact { return false }
        if case .question = smaller { return false }
        return true
    }

    private static let smallerQuestionID = "smallerQuestion"

    private var smallerQuestionShown: Bool {
        if case .currentAction(_, .question) = flow.screen { return true }
        return false
    }

    private var commandsPinned: Bool {
        if case .currentAction(_, let smaller) = flow.screen { return pinsCommands(smaller) }
        return false
    }

    private static let declinedMessage = "보내지 않았어요. 적은 내용은 그대로 있어요."

    private var declinedText: some View {
        Text(Self.declinedMessage).font(.body).fixedSize(horizontal: false, vertical: true)
    }

    private var storageFailureText: some View {
        Text("저장하지 못했어요. 다시 시도해 주세요.")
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
                ProgressView()
                Text("더 쉬운 행동을 준비하고 있어요.")
                    .font(.body)
            }
            .accessibilityElement(children: .combine)
            commandButton("취소", prominent: false) {
                try flow.cancelSuggestion()
            }
        case .question(let question):
            questionAnswer(question, prompt: "가장 먼저 막히는 지점")
                .id(Self.smallerQuestionID)
        case .problem(let problem):
            Text(detail(for: problem))
                .font(.body)
            smallerButton
        }
    }

    private var smallerButton: some View {
        suggestionButton("더 작게", prominent: false) {
            try flow.makeSmaller()
        }
    }

    private func questionAnswer(_ question: String, prompt: String) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.command) {
            Text(verbatim: question)
                .font(.body.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityFocused($questionFocused)
            TextField(prompt, text: suggestionBinding($answerText), prompt: fireflyPrompt(prompt), axis: .vertical)
                .font(.body)
                .fireflyField()
                .accessibilityLabel(question)
            suggestionButton("답하기") { try flow.answerQuestion(answerText) }
                .disabled(answerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .accessibilityElement(children: .contain)
        .onAppear { questionFocused = true }
    }

    /// 목표 정리 단계의 상태다. 기다리는 중이면 '취소'를, 문제가 있으면 목표 정리를 말하는 짧은 이유와 '다시 시도'를 보여준다.
    @ViewBuilder
    private func suggestionStatus(_ waitingMessage: String, problem: SuggestionProblem?) -> some View {
        if let problem {
            Text(goalReason(for: problem))
                .font(.body)
            secondaryText(hint(for: problem))
            suggestionButton(isBudgetLimit(problem) ? "목표 정리 요청" : "다시 시도") {
                try flow.retrySuggestion()
            }
        } else {
            ProgressView()
                .accessibilityLabel(waitingMessage)
            Text(waitingMessage)
                .font(.body)
            commandButton("취소", prominent: false) {
                try flow.cancelSuggestion()
            }
        }
    }

    /// 행동을 기다리는 화면의 제목과 상태다. 기다리면 제목 `다음 행동을 찾고 있어요.`와 헤매는 반딧불이, 같은 문장을 이름으로 단 진행 표시, `취소`가 보인다.
    /// 제안 실패·연결 문제가 있으면 대기 제목 대신 원인을 짧은 제목으로 두고, 다음 행동은 그 아래 본문으로 둔다. 그 아래에 `다시 시도`가 온다.
    private func waitingStatus(_ problem: SuggestionProblem?) -> some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            Text(problem.map(reason(for:)) ?? waitingTitle(nil))
                .fireflyFont(.screenTitle)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let problem {
                Text(hint(for: problem)).font(.body).fixedSize(horizontal: false, vertical: true)
                suggestionButton(retryLabel(problem)) { try flow.retrySuggestion() }
            } else {
                WaitingFirefly()
                // 진행 표시만으로 상태를 알리지 않는다. 제목과 같은 문장을 진행 표시의 이름으로도 붙인다.
                ProgressView().accessibilityLabel(waitingTitle(nil))
                commandButton("취소", prominent: false) { try flow.cancelSuggestion() }
            }
        }
    }

    /// 대기 화면의 안내 문장이다. 오류는 사과하지 않고 원인 뒤에 다음 행동을 붙인다. 화면에서는 원인이 제목, 다음 행동이 본문이다.
    private func waitingTitle(_ problem: SuggestionProblem?) -> String {
        problem.map { problemAnnouncement($0, reason: reason(for: $0)) } ?? "다음 행동을 찾고 있어요."
    }

    /// 오류 낭독 문장이다. 원인 뒤에 다음 행동을 붙인다.
    private func problemAnnouncement(_ problem: SuggestionProblem, reason: String) -> String {
        "\(reason) \(hint(for: problem))"
    }

    /// `더 작게` 줄처럼 한 줄로 보이는 짧은 오류 문장이다. 사용 한도만 다시 채워지는 때를 함께 알린다.
    private func detail(for problem: SuggestionProblem) -> String {
        isBudgetLimit(problem) ? waitingTitle(problem) : reason(for: problem)
    }

    /// 오류 다음에 할 일이다. 사용 한도는 바로 다시 해도 풀리지 않아 다시 채워지는 때를, 직접 취소는 다시 하라고 시키지 않는 문장을 쓴다.
    /// `unavailable`은 설정 없음 말고도 서버가 바쁜 때 같은 일시적인 원인을 함께 묶어 `다시 시도`를 남긴다.
    private func hint(for problem: SuggestionProblem) -> String {
        if needsConsent(problem) { return "적어 둔 목표와 행동은 그대로 있어요. ‘다시 시도’를 누르면 동의할지 물어볼게요." }
        return switch problem {
        case .failure(.budgetLimit): "한도가 다시 채워지면 이어서 받을 수 있어요."
        case .cancelled: "원할 때 다시 시도할 수 있어요."
        case .failure(.connectionLost): "인터넷 연결을 확인한 뒤 다시 시도해 주세요."
        case .failure(.unavailable): "적어 둔 목표와 행동은 그대로 있어요. 잠시 뒤 다시 시도해 주세요."
        default: "다시 시도해 주세요."
        }
    }

    /// 사용 한도는 바로 다시 해도 풀리지 않는다. 이때만 `다시 시도` 대신 다시 채워지는 때와 요청 버튼을 보인다.
    private func isBudgetLimit(_ problem: SuggestionProblem) -> Bool {
        if case .failure(.budgetLimit) = problem { return true }
        return false
    }

    private func retryLabel(_ problem: SuggestionProblem) -> String {
        isBudgetLimit(problem) ? "행동 제안 받기" : "다시 시도"
    }

    @ViewBuilder
    private func resultSection(_ title: String, results: [ActionResult]) -> some View {
        if !results.isEmpty {
            VStack(alignment: .leading, spacing: FireflySpacing.compact) {
                Text(title)
                    .font(.subheadline)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .accessibilityAddTraits(.isHeader)
                ForEach(results) { result in
                    Text(result.body)
                        .fixedSize(horizontal: false, vertical: true)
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
            let message = "답을 보내기에는 내용이 너무 길어요. 답을 줄여 주세요. 작성 중인 내용은 유지했어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.supplementalRequestTooLarge {
            let message = "보낼 전체 내용이 너무 길어요. 새 정보 추가에서 내용을 줄여 주세요. 저장한 내용과 작성 중인 초안은 유지했어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.invalidGoalContext(let fields) {
            invalidGoalFields = fields
            goalContextExpanded = true
            goalFieldToFocus = fields.first
            AccessibilityNotification.Announcement(fields.map(\.problem).joined(separator: " ")).post()
        } catch ProgressFlowError.goalBlockerTooLong {
            let message = "막힌 점이 너무 길어요. 한글 약 680자까지 보낼 수 있으니 줄여 주세요. 작성 중인 내용은 유지했어요."
            goalInputProblem = message
            AccessibilityNotification.Announcement(message).post()
        } catch ProgressFlowError.goalInputTooLong {
            let message = "적은 내용이 모두 합쳐 너무 길어요. 목표를 한 문장으로 적으면 한글 약 7,500자까지 보낼 수 있어요. 고른 발췌·요약처럼 긴 내용부터 줄여 주세요. 작성 중인 내용은 유지했어요."
            goalInputProblem = message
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
        Button(title) { run(command) }
            .buttonStyle(FireflyButtonStyle(kind: prominent ? .primary : .outline))
    }

    /// AI에 보내는 명령의 버튼이다. 보내지 않고 돌아왔으면 버튼 아래에 알린다.
    @ViewBuilder
    private func suggestionButton(
        _ title: String, prominent: Bool = true, agree: String = "동의하고 계속", hint: String = "",
        command: @escaping @MainActor () throws -> Void
    ) -> some View {
        Button(title) { askAI(agree: agree, command: command) }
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

    private func reason(for problem: SuggestionProblem) -> String {
        if needsConsent(problem) { return "AI에 보내는 데 동의하면 행동을 받을 수 있어요." }
        return switch problem {
        case .unsuitable:
            "알맞은 행동을 찾지 못했어요."
        case .interrupted:
            "행동 제안이 중단됐어요."
        case .cancelled:
            "행동 제안을 취소했어요."
        case .failure(let failure):
            switch failure {
            case .connectionLost:
                "연결이 끊겨 행동을 받지 못했어요."
            case .rejected:
                "지금은 행동을 제안하지 못했어요."
            case .undecidable:
                "다음 행동을 정하지 못했어요."
            case .failed:
                "행동을 준비하지 못했어요."
            case .timedOut:
                "행동 제안 시간이 초과됐어요."
            case .budgetLimit:
                "행동 제안 사용 한도에 도달했어요."
            case .unavailable:
                "지금은 행동 제안을 받을 수 없어요."
            }
        }
    }

    /// 목표 정리 단계의 원인 문장이다. 이 단계의 요청과 결과는 목표 정리라고 말한다. 사용 한도·사용 불가는 기능 전체의 상태라 `reason(for:)`와 같다.
    private func goalReason(for problem: SuggestionProblem) -> String {
        switch problem {
        case .unsuitable: "목표를 알맞게 정리하지 못했어요."
        case .interrupted: "목표 정리가 중단됐어요."
        case .cancelled: "목표 정리를 취소했어요."
        case .failure(.connectionLost): "연결이 끊겨 목표를 정리하지 못했어요."
        case .failure(.rejected): "지금은 목표를 정리하지 못했어요."
        case .failure(.undecidable): "목표를 어떻게 정리할지 정하지 못했어요."
        case .failure(.failed): "목표를 정리하지 못했어요."
        case .failure(.timedOut): "목표 정리 시간이 초과됐어요."
        case .failure(.budgetLimit), .failure(.unavailable): reason(for: problem)
        }
    }

    private var effectRunning: Bool { completion != nil || scatter != nil }

    private func reportJar(_ frame: CGRect) {
        // 큰 글꼴 등으로 숨긴 병(크기 0)은 자리가 없다. 불티는 글 가운데에서 사라진다.
        jarFrame = frame.width > 0 && frame.height > 0 ? frame : nil
    }

    /// 완료와 더 작게의 연출, 다음 행동 도착 햅틱을 시작한다. 모션 줄이기는 연출을 시작할 때 읽는다. 완료 연출을 시작했으면 참이다.
    @discardableResult
    private func startEffects(from oldScreen: ProgressScreen, to newScreen: ProgressScreen) -> Bool {
        let completedNow = completedCount ?? 0
        defer { shownCompleted = completedNow }
        var oldCard: ActionCard?
        if case .currentAction(let card, _) = oldScreen { oldCard = card }
        var newCard: ActionCard?
        if case .currentAction(let card, _) = newScreen { newCard = card }
        // 보이던 행동이 사라지며 완료 수가 하나 늘었으면 그 행동을 완료한 것이다.
        if let oldCard, newCard?.id != oldCard.id, completedNow == shownCompleted + 1 {
            completionArrived = false
            // 완료를 누른 직후 햅틱과 `하나 끝났어요.`를 바로 낸다. 병에 닿는 순간은 병의 새 점만 켠다.
            Haptics.complete()
            // 병이 숨은 동안(큰 글꼴)에는 연출 중에도 병을 숨기고, 모션 줄이기처럼 불티 없이 문구와 햅틱만 남긴다(DESIGN 큰 글꼴).
            completion = Completion(text: textFrame, completedBefore: shownCompleted, reduced: reduceMotion || jarFrame == nil, jar: jarFrame != nil)
            return true
        }
        if let oldCard, let newCard, newCard.origin?.id == oldCard.id {
            if !reduceMotion { scatter = Scatter(text: textFrame) }
            Haptics.light()
        }
        // 기다리던 다음 행동이 도착했다. 완료 연출 중이면 연출이 끝날 때 울린다.
        if newCard != nil, completion == nil, case .awaitingNextAction = oldScreen { Haptics.light() }
        return false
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
        JarAboveLayout(available: viewportHeight - FireflySpacing.screenX * 2 - FireflySpacing.section - headerHeight) {
            FireflyJar(completed: completion.completedBefore + (completionArrived ? 1 : 0), motion: $jarMotion, rise: false,
                       sparkle: completionArrived && completion.completedBefore >= FireflyMotion.jarCap)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.effectSpace)) } action: { reportJar($0) }
            CompletionText(reduced: completion.reduced)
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
            case .waiting: messages.append("더 쉬운 행동을 준비하고 있어요.")
            case .question(let question): messages.append(question)
            case .problem(let problem): messages.append(detail(for: problem))
            case nil: break
            }
        case .currentAction(let card, _):
            if let oldCard, card.origin?.id == oldCard.id {
                messages.append("더 쉬운 행동으로 나눴어요. ‘\(oldCard.task)’의 일부예요.")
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
            messages.append(waitingTitle(problem))
        case .awaitingNextAction(let problem):
            messages.append(waitingTitle(problem))
        case .onHold(let deferred, let status):
            if let oldCard, !completed {
                messages.append(deferred.contains(where: { $0.id == oldCard.id }) ? "나중에 할 행동으로 옮겼어요." : "행동을 완료했어요.")
            }
            switch status {
            case .waiting: messages.append(waitingTitle(nil))
            case .problem(let problem): messages.append(waitingTitle(problem))
            case .noAction: messages.append("나중에 할 행동. 지금 할 수 있는 다른 행동이 없어요.")
            }
        case .preparingGoal(let question, let criteria, let problem):
            // 오류는 화면처럼 원인 뒤에 다음 행동을 붙여 읽는다.
            messages.append(problem.map { problemAnnouncement($0, reason: goalReason(for: $0)) }
                ?? question ?? (criteria == nil ? "목표를 정리하고 있어요." : "완료 조건을 확인해 주세요."))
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
