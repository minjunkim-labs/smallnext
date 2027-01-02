#if DEBUG
import Foundation

public struct DebugActionSuggestionProvider: ActionSuggestionProvider {
    let delay: Duration

    public init(delay: Duration = .milliseconds(400)) {
        self.delay = delay
    }

    static let exampleGoals: [String] = examples.map(\.goal)
    private static let smallerPrefix = "첫 부분만: "

    public func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        try await Task.sleep(for: delay)
        if request.kind == .goalPreparation {
            if ["정리하기", "준비하기", "공부하기"].contains(request.goal),
               request.context.currentState == nil, request.blocker == nil,
               request.context.materialExcerpt == nil, request.context.answers.isEmpty {
                return .question("무엇을 하려는지 한 가지 알려 주세요.")
            }
            return .goalSummary("‘\(request.goal)’ 목표를 다 마쳤어요")
        }
        // 대체: 대체 행동 하나를 돌려준다. 그 행동도 보류했으면 후보가 없다.
        if request.kind == .replacement {
            var replacement = Self.step("목표에 대해 떠오르는 생각 한 줄 적기", "생각 한 줄이 남아요", 3)
            replacement.targetName = "떠오른 생각"
            replacement.targetDescription = "지금 목표에 대해 떠오르는 생각을 적는 메모예요."
            let used = request.deferredTasks.contains(replacement.task) || request.completedTasks.contains(replacement.task)
            return used ? .noAction : .action(replacement)
        }
        // 더 작게: 이미 나눈 행동을 막힘 원인 없이 다시 나누면 확인 질문을 돌려준다.
        if request.kind == .smaller, let current = request.currentAction {
            if request.blocker == nil, !request.splitSources.isEmpty {
                return .question("어디에서 가장 먼저 막히나요?")
            }
            return .action(Self.step(Self.smallerPrefix + current.task, "첫 부분 하나가 끝났어요", max(1, current.estimatedMinutes / 2)))
        }
        let count = request.completedTasks.count
        let example = Self.examples.first { $0.goal == request.goal }
        let steps = example?.steps ?? Self.general
        var action = count < steps.count ? steps[count] : Self.continued(count)
        action.targetName = example?.target ?? "선택한 자료"
        action.targetDescription = example?.description ?? "앞에서 고른 한 자료로 이어서 진행해요."
        return .action(action)
    }

    private static func step(_ task: String, _ doneWhen: String, _ minutes: Int) -> ProposedAction {
        ProposedAction(task: task, doneWhen: doneWhen, estimatedMinutes: minutes, marksGoalComplete: false)
    }

    private static func continued(_ count: Int) -> ProposedAction {
        step("다음 한 가지 고르기 (\(count))", "다음 한 가지가 한 줄로 남아요", 5)
    }

    private static let general: [ProposedAction] = [
        step("목표와 관련된 첫 자료 하나 열기", "자료가 화면에 보여요", 3),
        step("연 자료에서 지금 할 한 가지를 고르기", "고른 한 가지가 한 줄로 남아요", 5),
        step("고른 한 가지를 짧게 실행하기", "고른 한 가지를 해 봤어요", 10),
        step("실행한 결과를 한 줄로 남기기", "결과 한 줄이 남아요", 5),
    ]

    private static let examples: [(goal: String, target: String, description: String, steps: [ProposedAction])] = [
        (
            "이력서 정리하기",
            "이력서",
            "지금 고른 이력서 파일 하나를 정리해요.",
            [
                step("이력서 파일 하나 열기", "파일이 화면에 보여요", 3),
                step("최근 경력 한 항목의 기간 확인하기", "기간을 확인했어요", 5),
                step("그 경력 설명에서 한 문장 고치기", "고친 문장이 남아요", 12),
                step("고친 이력서 저장하기", "이력서가 저장돼 있어요", 2),
            ]
        ),
        (
            "분기 업무 보고서 초안 쓰기",
            "업무 보고서",
            "지금 고른 업무 보고서 문서에 초안을 남겨요.",
            [
                step("업무 보고서 문서 하나 열기", "문서가 화면에 보여요", 3),
                step("이번 분기에 끝낸 업무 하나 적기", "업무 이름이 한 줄 남아요", 8),
                step("그 업무의 결과를 한 문장으로 적기", "결과 문장이 한 줄 남아요", 10),
                step("적은 문장을 문서에 저장하기", "문장이 문서에 저장돼 있어요", 2),
            ]
        ),
        (
            "통계 기초 단원 하나 학습하기",
            "학습 단원",
            "지금 연 학습 자료의 한 단원으로 이어서 진행해요.",
            [
                step("학습 자료에서 다음 단원 열기", "단원이 화면에 보여요", 3),
                step("그 단원의 첫 소제목 읽기", "소제목을 읽었어요", 8),
                step("기억할 한 문장 적기", "문장 한 줄이 남아요", 10),
                step("그 문장을 다시 볼 곳에 두기", "문장이 그 자리에 있어요", 4),
            ]
        ),
        (
            "개인 프로젝트로 베란다 화분 옮겨 심기",
            "화분",
            "앞에서 정한 화분 하나를 새 자리로 옮겨요.",
            [
                step("옮길 화분 하나 정하기", "옮길 화분이 정해져요", 3),
                step("새 자리와 흙이 있는지 확인하기", "자리와 흙이 있는지 확인했어요", 5),
                step("화분을 새 자리로 옮기기", "화분이 새 자리에 있어요", 12),
                step("옮긴 뒤 상태를 한 줄로 남기기", "상태 한 줄이 남아요", 4),
            ]
        ),
    ]
}
#endif
