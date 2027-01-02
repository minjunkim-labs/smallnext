import Foundation
import FirebaseCore
import FirebaseCrashlytics
import SmallnextCore
import SwiftUI

/// 기기에 남은 오류 기록을 다루는 SDK 호출이다. 테스트는 가짜로 바꾼다.
@MainActor
protocol CrashReporter {
    /// 보내지 않은 오류 기록이 있을 때만 부른다.
    func check(found: @escaping @MainActor () -> Void)
    func send()
    func delete()
}

/// 오류 기록을 보낼지에 대한 선택이다. 앱이 꺼진 적이 없으면 묻지 않는다.
/// 고르기 전에는 기록을 기기에만 두고, 다음 실행에서 한 번 묻는다. 꺼 두면 Firebase를 시작하지 않는다.
@Observable @MainActor
final class CrashReports {
    static let key = "crash_report_consent"

    private(set) var allowed = false
    /// 지난 실행의 오류 기록을 보낼지 묻는 중이다.
    var asking = false
    @ObservationIgnored private var reporter: (any CrashReporter)?
    private let defaults: UserDefaults
    private let start: @MainActor () -> (any CrashReporter)?

    init(defaults: UserDefaults = .standard, start: @escaping @MainActor () -> (any CrashReporter)?) {
        self.defaults = defaults
        self.start = start
        switch defaults.object(forKey: Self.key) as? Bool {
        case true?:
            allowed = true
            opened()?.send()
        case nil:
            opened()?.check { [weak self] in self?.asking = true }
        case false?:
            break
        }
    }

    /// 지난 실행의 기록에 대한 답이다. 이후의 기록에도 같은 선택을 쓴다.
    func answer(_ allow: Bool) {
        store(allow)
        if allow { reporter?.send() } else { reporter?.delete() }
    }

    /// `AI와 내 정보`에서 켜고 끈다. 끄면 이후의 기록을 보내지 않는다. SDK가 이미 보내기 시작한 기록은 취소하지 못한다. 켜도 그전에 남은 기록은 보내지 않는다.
    func set(_ allow: Bool) {
        store(allow)
        if allow { opened()?.delete() } else { reporter?.delete() }
    }

    private func store(_ allow: Bool) {
        defaults.set(allow, forKey: Self.key)
        allowed = allow
        asking = false
    }

    private func opened() -> (any CrashReporter)? {
        if reporter == nil { reporter = start() }
        return reporter
    }
}

enum CrashReporting {
    /// 끄는 자리(`AI와 내 정보`)는 핵심 흐름과 서버 AI를 켠 앱에만 있다. 끌 수 없는 앱에서는 묻지도 보내지도 않는다.
    static func usesReports(crashReporting: Bool, coreFlow: Bool, serverAI: Bool) -> Bool {
        crashReporting && coreFlow && serverAI
    }

    /// 플래그가 꺼져 있거나 설정이 잘못되면 nil이다. 그때는 묻지 않고 설정도 보이지 않는다.
    @MainActor
    static func reports(enabled: Bool = usesReports(crashReporting: FeatureFlags.iosCrashReporting,
                                                    coreFlow: FeatureFlags.iosCoreFlow, serverAI: FeatureFlags.userServerAI),
                        info: [String: Any] = Bundle.main.infoDictionary ?? [:]) -> CrashReports? {
        guard enabled, let options = FirebaseClientConfiguration.options(info: info) else { return nil }
        let reports = CrashReports { start(options) }
        #if DEBUG
        if UserDefaults.standard.bool(forKey: "crashlytics_test_crash") {
            DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
                fatalError("Smallnext Crashlytics synthetic validation")
            }
        }
        #endif
        return reports
    }

    @MainActor
    private static func start(_ options: FirebaseOptions) -> (any CrashReporter)? {
        if FirebaseApp.app() == nil { FirebaseApp.configure(options: options) }
        guard let app = FirebaseApp.app(), app.options.googleAppID == options.googleAppID,
              app.options.projectID == options.projectID, app.options.bundleID == options.bundleID,
              app.options.apiKey == options.apiKey else { return nil }
        app.isDataCollectionDefaultEnabled = false
        // A true override survives later launches, even after the user turns reports off.
        Crashlytics.crashlytics().setCrashlyticsCollectionEnabled(false)
        return CrashlyticsReporter()
    }
}

private struct CrashlyticsReporter: CrashReporter {
    func check(found: @escaping @MainActor () -> Void) {
        // SDK가 부르는 스레드에 기대지 않고 메인으로 옮긴다.
        Crashlytics.crashlytics().checkForUnsentReports { @Sendable hasReports in
            guard hasReports else { return }
            Task { @MainActor in found() }
        }
    }

    func send() { Crashlytics.crashlytics().sendUnsentReports() }

    func delete() { Crashlytics.crashlytics().deleteUnsentReports() }
}

extension View {
    /// 지난번에 앱이 꺼졌고 아직 고르지 않았을 때만 묻는다.
    func crashReportPrompt(_ reports: CrashReports?) -> some View {
        alert("오류 기록을 보낼까요?", isPresented: Binding(
            get: { reports?.asking ?? false },
            set: { if !$0 { reports?.asking = false } }
        )) {
            Button("보내기") { reports?.answer(true) }
            Button("보내지 않기", role: .cancel) { reports?.answer(false) }
        } message: {
            Text("지난번에 앱이 갑자기 꺼졌어요. 문제가 난 위치와 오류 메시지, 기기 정보, 앱 설치 식별자를 Google(Firebase)에 보내 고치는 데 써요. 목표와 답은 따로 담지 않아요.\n\n‘보내기’를 고르면 다음부터 묻지 않고 보내요. ‘목표’의 ‘AI와 내 정보’에서 언제든 끌 수 있어요.")
        }
    }
}

/// `AI와 내 정보`에서 오류 기록 보내기를 켜고 끈다.
struct CrashReportSetting: View {
    @Environment(CrashReports.self) private var reports: CrashReports?

    var body: some View {
        if let reports {
            VStack(alignment: .leading, spacing: FireflySpacing.command) {
                koreanText(Self.status(reports.allowed))
                    .fixedSize(horizontal: false, vertical: true)
                Button {
                    reports.set(!reports.allowed)
                    AccessibilityNotification.Announcement(Self.status(reports.allowed)).post()
                } label: { koreanText(reports.allowed ? "오류 기록 보내기 끄기" : "오류 기록 보내기 켜기") }
                    .buttonStyle(.fireflyOutline)
                    .accessibilityHint("앱의 오류 기록을 Google(Firebase)에 보내는 설정이에요.")
            }
        }
    }

    private static func status(_ allowed: Bool) -> String {
        allowed ? "앱에 문제가 생기면 오류 기록을 보내요" : "앱에 문제가 생겨도 오류 기록을 보내지 않아요"
    }
}
