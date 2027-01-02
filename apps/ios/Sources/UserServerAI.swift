import Foundation
import SmallnextCore
import Auth
import Security

/// 사용자 서버의 주소와 Supabase 익명 신원을 연결한다.
enum UserServerAI {
    @MainActor
    static func configured(
        bundle: Bundle = .main, defaults: UserDefaults = .standard, session: URLSession = .shared,
        identityFactory: (URL, String, TurnstileConfiguration?) -> SupabaseAnonymousIdentity = { url, key, captcha in
            SupabaseAnonymousIdentity(projectURL: url, publishableKey: key, captcha: captcha)
        }
    ) -> (provider: any ActionSuggestionProvider, account: AnonymousAccount?)? {
        guard FeatureFlags.userServerAI else { return nil }
        func value(_ key: String) -> String? {
            guard let value = bundle.object(forInfoDictionaryKey: key) as? String,
                  !value.isEmpty, !value.contains("$("),
                  !value.contains(where: { $0.isWhitespace }) else { return nil }
            return value
        }
        var address = value("SmallnextAPIBaseURL")
        #if DEBUG
        address = defaults.string(forKey: "server_ai_url") ?? address
        #endif
        guard let address, let url = URL(string: address),
              let project = value("SmallnextSupabaseURL"), let projectURL = URL(string: project),
              let key = value("SmallnextSupabasePublishableKey"),
              key.range(of: #"^sb_publishable_[A-Za-z0-9_-]+$"#, options: .regularExpression) != nil,
              HTTPActionSuggestionProvider.endpoint(url, schemes: ["https"]),
              HTTPActionSuggestionProvider.endpoint(projectURL, schemes: ["https"]),
              // The consent sheet must be able to open the privacy policy before anything is sent.
              AIConsent.privacyPolicyURL(info: bundle.infoDictionary ?? [:]) != nil
        else { return (UnavailableSuggestionProvider(), nil) }
        // Validate both endpoints before initializing an Auth client or reading its Keychain.
        let captcha: TurnstileConfiguration?
        do { captcha = try TurnstileConfiguration.load(info: bundle.infoDictionary ?? [:]) }
        catch { return (UnavailableSuggestionProvider(), nil) }
        let identity = identityFactory(projectURL, key, captcha)
        let server = HTTPActionSuggestionProvider.server(baseURL: url, token: {
            let token = try await identity.idToken()
            // 가입·갱신을 기다리는 동안 철회할 수 있어 보내기 직전에 다시 확인한다.
            guard UserDefaults.standard.bool(forKey: AIConsent.key) else { throw SuggestionFailure.unavailable }
            return token
        }, session: session)
        return (ConsentGatedProvider(base: server),
                AnonymousAccount(baseURL: url, identity: identity))
    }
}

/// 동의 여부와 관계없이 서버의 익명 계정을 지울 수 있게 한다(App Review 5.1.1(v)).
@MainActor
struct AnonymousAccount {
    let baseURL: URL
    let identity: SupabaseAnonymousIdentity

    var exists: Bool { identity.hasSession }

    func delete() async throws {
        try await identity.deleteAccount { try await HTTPActionSuggestionProvider.deleteAccount(baseURL: baseURL, token: $0) }
    }

    /// 동의를 철회했으면 보내지 않는다. 토큰을 갱신하는 동안 철회할 수 있어 보내기 직전에 다시 확인한다.
    func report(_ suggestion: ReportableSuggestion, reason: ReportReason) async throws {
        guard UserDefaults.standard.bool(forKey: AIConsent.key) else { throw SuggestionFailure.unavailable }
        let token = try await identity.existingToken()
        guard UserDefaults.standard.bool(forKey: AIConsent.key) else { throw SuggestionFailure.unavailable }
        try await HTTPActionSuggestionProvider.report(suggestion, reason: reason, baseURL: baseURL, token: token)
    }
}

/// The SDK refreshes sessions and persists them in Keychain. Progress stays in GRDB.
@MainActor
final class SupabaseAnonymousIdentity {
    private let auth: AuthClient
    private let storage: any AuthLocalStorage
    private let storageKey: String
    private var signingIn: Task<Session, Error>?
    private let captchaToken: (@MainActor @Sendable () async throws -> String)?
    private var signInWaiters: Set<UUID> = []
    private var awaitingCaptcha = false

    convenience init(projectURL: URL, publishableKey: String, captcha: TurnstileConfiguration? = nil) {
        let storage = SessionKeychain(service: "dev.smallnext.app.supabase")
        let key = "session.\(projectURL.host ?? "")"
        let auth = AuthClient(
            url: projectURL.appendingPathComponent("auth/v1"),
            headers: ["apikey": publishableKey], storageKey: key, localStorage: storage,
            autoRefreshToken: false, emitLocalSessionAsInitialSession: true
        )
        let token: (@MainActor @Sendable () async throws -> String)?
        if let captcha { token = { try await TurnstileChallenge.shared.token(configuration: captcha) } }
        else { token = nil }
        self.init(auth: auth, storage: storage, storageKey: key, captchaToken: token)
    }

    init(auth: AuthClient, storage: any AuthLocalStorage, storageKey: String,
         captchaToken: (@MainActor @Sendable () async throws -> String)? = nil) {
        self.auth = auth
        self.storage = storage
        self.storageKey = storageKey
        self.captchaToken = captchaToken
    }

    /// Keychain을 읽지 못하면 세션이 있다고 본다. 삭제 버튼을 숨기지 않기 위해서다.
    var hasSession: Bool {
        do { return try storage.retrieve(key: storageKey) != nil } catch { return true }
    }

    /// 세션이 없으면 계정을 만들지 않고 끝낸다. 서버에서 지운 뒤에만 이 기기의 세션을 지운다.
    func deleteAccount(_ send: (String) async throws -> Void) async throws {
        do {
            guard try storage.retrieve(key: storageKey) != nil else { return }
            // A stored value the SDK cannot read must not be reported as a deleted account.
            guard auth.currentSession != nil else { throw SuggestionFailure.unavailable }
            let session = try await auth.session
            guard session.user.isAnonymous else { throw SuggestionFailure.unavailable }
            do { try await send(session.accessToken) } catch SuggestionFailure.rejected {
                // A lost 204 leaves this session behind. Auth then reports that the account no longer exists.
                guard await accountIsGone(session.accessToken) else { throw SuggestionFailure.unavailable }
            }
        } catch {
            if Task.isCancelled || error is CancellationError { throw CancellationError() }
            throw SuggestionFailure.unavailable
        }
        // The SDK removes the stored session before its logout request, which the deleted account rejects.
        try? await auth.signOut(scope: .local)
    }

    private func accountIsGone(_ token: String) async -> Bool {
        do {
            _ = try await auth.user(jwt: token)
            return false
        } catch let AuthError.api(_, code, _, _) {
            return code == .userNotFound
        } catch {
            return false
        }
    }

    /// 이미 있는 세션의 토큰이다. 필요하면 갱신한다. 세션이 없거나 읽지 못하면 계정을 만들지 않고(CAPTCHA도 열지 않고) 사용 불가로 끝난다.
    func existingToken() async throws -> String {
        guard (try? storage.retrieve(key: storageKey)) != nil, auth.currentSession != nil else { throw SuggestionFailure.unavailable }
        return try await idToken()
    }

    func idToken() async throws -> String {
        try Task.checkCancellation()
        do {
            // The SDK treats a storage read error as no session. Never create a user while Keychain is locked.
            _ = try storage.retrieve(key: storageKey)
            if let current = auth.currentSession {
                guard current.user.isAnonymous else { throw SuggestionFailure.rejected }
            } else {
                let waiter = UUID()
                signInWaiters.insert(waiter)
                defer { signInWaiters.remove(waiter) }
                let task: Task<Session, Error>
                if let existing = signingIn { task = existing }
                else {
                    task = Task { [self] in
                        defer { signingIn = nil; awaitingCaptcha = false }
                        guard !signInWaiters.isEmpty else { throw CancellationError() }
                        awaitingCaptcha = captchaToken != nil
                        let token = try await captchaToken?()
                        awaitingCaptcha = false
                        try Task.checkCancellation()
                        if captchaToken != nil {
                            guard let token, !token.isEmpty, token.utf8.count <= 4096,
                                  !token.contains(where: { $0.isWhitespace }) else { throw SuggestionFailure.unavailable }
                        }
                        return try await auth.signInAnonymously(captchaToken: token)
                    }
                    signingIn = task
                }
                _ = try await withTaskCancellationHandler {
                    try await task.value
                } onCancel: {
                    Task { @MainActor in
                        self.signInWaiters.remove(waiter)
                        if self.signInWaiters.isEmpty && self.awaitingCaptcha { self.signingIn?.cancel() }
                    }
                }
            }
            try Task.checkCancellation()
            let session = try await auth.session
            try Task.checkCancellation()
            guard session.user.isAnonymous else { throw SuggestionFailure.rejected }
            // Refuse a token whose persistence write failed or whose session was replaced.
            guard auth.currentSession?.accessToken == session.accessToken else { throw SuggestionFailure.unavailable }
            return session.accessToken
        } catch {
            if Task.isCancelled || error is CancellationError { throw CancellationError() }
            if let failure = error as? SuggestionFailure { throw failure }
            // 가입·갱신이 서버에 닿지 못하면 연결 문제다. Android도 시간 초과를 구분할 수 없어 두 앱 모두 연결 끊김으로 본다.
            if let error = error as? URLError {
                switch error.code {
                case .notConnectedToInternet, .networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed, .timedOut:
                    throw SuggestionFailure.connectionLost
                default: break
                }
            }
            throw SuggestionFailure.unavailable
        }
    }
}

/// 익명 세션을 두는 Keychain이다. SDK의 저장소는 항목이 없을 때도 오류를 던져 잠긴 Keychain과 구분되지 않는다.
/// 항목이 없으면 `nil`을 주고, 읽지 못할 때만 오류를 던진다. 저장 형식과 자리는 SDK 저장소 그대로다.
struct SessionKeychain: AuthLocalStorage {
    private let service: String
    private let keychain: KeychainLocalStorage

    init(service: String) {
        self.service = service
        keychain = KeychainLocalStorage(service: service)
    }

    func store(key: String, value: Data) throws { try keychain.store(key: key, value: value) }

    func retrieve(key: String) throws -> Data? {
        let status = SecItemCopyMatching([
            kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: key
        ] as CFDictionary, nil)
        return status == errSecItemNotFound ? nil : try keychain.retrieve(key: key)
    }

    func remove(key: String) throws { try keychain.remove(key: key) }
}
