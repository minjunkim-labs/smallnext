import Foundation
import XCTest
@testable import SmallnextCore
import Auth
import Security
@testable import Smallnext

@MainActor
final class UserServerAITests: XCTestCase {
    func testAppBundleIncludesServerConfigurationKeys() {
        for key in ["SmallnextAPIBaseURL", "SmallnextSupabaseURL", "SmallnextSupabasePublishableKey",
                    "SmallnextAuthCaptchaURL", "SmallnextTurnstileSiteKey", "SmallnextPrivacyPolicyURL"] {
            XCTAssertNotNil(Bundle.main.object(forInfoDictionaryKey: key) as? String, key)
        }
    }

    #if DEBUG
    func testInvalidSettingsAndOffFlagNeverCreateIdentity() async throws {
        let previous = UserDefaults.standard.object(forKey: "user_server_ai")
        defer {
            if let previous { UserDefaults.standard.set(previous, forKey: "user_server_ai") }
            else { UserDefaults.standard.removeObject(forKey: "user_server_ai") }
        }
        let defaults = try XCTUnwrap(UserDefaults(suiteName: UUID().uuidString))
        let valid = ["SmallnextAPIBaseURL": "https://api.example.invalid",
                     "SmallnextSupabaseURL": "https://project.example.invalid",
                     "SmallnextSupabasePublishableKey": "sb_publishable_synthetic",
                     "SmallnextPrivacyPolicyURL": "https://example.invalid/privacy"]
        var cases = [[String: String]]()
        for key in valid.keys {
            for value in [nil, "", "$(UNRESOLVED)", " "] as [String?] {
                var info = valid
                info[key] = value
                cases.append(info)
            }
        }
        for key in ["SmallnextAPIBaseURL", "SmallnextSupabaseURL"] {
            for value in ["http://example.invalid", "https://user:password@example.invalid", "https://example.invalid/path"] {
                var info = valid
                info[key] = value
                cases.append(info)
            }
        }
        var plainPolicy = valid
        plainPolicy["SmallnextPrivacyPolicyURL"] = "http://example.invalid/privacy"
        cases.append(plainPolicy)
        var secret = valid
        secret["SmallnextSupabasePublishableKey"] = "sb_secret_invalid"
        cases.append(secret)
        var partialCaptcha = valid
        partialCaptcha["SmallnextAuthCaptchaURL"] = "https://captcha.example.invalid"
        cases.append(partialCaptcha)
        partialCaptcha["SmallnextTurnstileSiteKey"] = "invalid key"
        cases.append(partialCaptcha)
        UserDefaults.standard.set(true, forKey: "user_server_ai")
        var creations = 0
        for info in cases {
            let bundle = try settingsBundle(info)
            let setup = try XCTUnwrap(UserServerAI.configured(bundle: bundle, defaults: defaults) { _, _, _ in
                creations += 1
                return self.fixture().identity
            })
            XCTAssertNil(setup.account)
            let provider = setup.provider
            do {
                _ = try await provider.suggest(SuggestionRequest(kind: .firstAction, goal: "정리", currentAction: nil, completedTasks: []))
                XCTFail("invalid settings must stay unavailable")
            } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        }
        XCTAssertEqual(creations, 0)
        UserDefaults.standard.set(false, forKey: "user_server_ai")
        XCTAssertNil(UserServerAI.configured(bundle: try settingsBundle(valid), defaults: defaults) { _, _, _ in
            creations += 1
            return self.fixture().identity
        })
        XCTAssertEqual(creations, 0)
        UserDefaults.standard.set(true, forKey: "user_server_ai")
        XCTAssertTrue(UserServerAI.configured(bundle: try settingsBundle(valid), defaults: defaults) { _, _, _ in
            creations += 1
            return self.fixture().identity
        }?.provider is ConsentGatedProvider)
        XCTAssertEqual(creations, 1)
        var captchaSettings = valid
        captchaSettings["SmallnextAuthCaptchaURL"] = "https://captcha.example.invalid"
        captchaSettings["SmallnextTurnstileSiteKey"] = "synthetic-site"
        XCTAssertNotNil(UserServerAI.configured(bundle: try settingsBundle(captchaSettings), defaults: defaults) { _, _, captcha in
            XCTAssertEqual(captcha?.siteKey, "synthetic-site")
            return self.fixture().identity
        })
    }

    /// 토큰을 받는 동안 철회하면 서버로 아무것도 보내지 않는다. 동의가 남아 있으면 한 번 보낸다.
    func testConsentWithdrawnWhileObtainingTheTokenSendsNothing() async throws {
        let keys = ["user_server_ai", AIConsent.key]
        let previous = keys.map { UserDefaults.standard.object(forKey: $0) }
        defer {
            for (key, value) in zip(keys, previous) {
                if let value { UserDefaults.standard.set(value, forKey: key) }
                else { UserDefaults.standard.removeObject(forKey: key) }
            }
        }
        UserDefaults.standard.set(true, forKey: "user_server_ai")
        let defaults = try XCTUnwrap(UserDefaults(suiteName: UUID().uuidString))
        let bundle = try settingsBundle(["SmallnextAPIBaseURL": "https://api.example.invalid",
                                         "SmallnextSupabaseURL": "https://project.example.invalid",
                                         "SmallnextSupabasePublishableKey": "sb_publishable_synthetic",
                                         "SmallnextPrivacyPolicyURL": "https://example.invalid/privacy"])
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [OfflineTransport.self]
        let urlSession = URLSession(configuration: configuration)
        defer { urlSession.invalidateAndCancel() }
        for withdraws in [false, true] {
            let expected: SuggestionFailure = withdraws ? .unavailable : .connectionLost
            OfflineTransport.log.reset()
            UserDefaults.standard.set(true, forKey: AIConsent.key)
            let f = fixture(captchaToken: {
                if withdraws { UserDefaults.standard.set(false, forKey: AIConsent.key) }
                return "synthetic-captcha"
            })
            let setup = try XCTUnwrap(UserServerAI.configured(bundle: bundle, defaults: defaults, session: urlSession) { _, _, _ in f.identity })
            do {
                _ = try await setup.provider.suggest(SuggestionRequest(kind: .firstAction, goal: "정리", currentAction: nil, completedTasks: []))
                XCTFail("must fail")
            } catch { XCTAssertEqual(error as? SuggestionFailure, expected) }
            let authPaths = await f.transport.paths
            XCTAssertEqual(authPaths, ["/auth/v1/signup"])
            XCTAssertEqual(OfflineTransport.log.paths, withdraws ? [] : ["/v1/suggestions"])
        }
    }

    func testBundledUserServerFlagIsOff() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "feature-flags", withExtension: "json"))
        XCTAssertFalse(FeatureFlags.isEnabled("user_server_ai", registry: try Data(contentsOf: url)))
    }
    #endif

    func testConcurrentAnonymousSignInIsSharedAndSessionIsReused() async throws {
        let f = fixture(delay: true)
        async let first = f.identity.idToken()
        async let second = f.identity.idToken()
        let tokens = try await [first, second]
        XCTAssertEqual(tokens, ["synthetic-access", "synthetic-access"])
        let again = try await f.identity.idToken()
        XCTAssertEqual(again, "synthetic-access")
        let requests = await f.transport.paths
        XCTAssertEqual(requests, ["/auth/v1/signup"])
        XCTAssertNotNil(try f.storage.retrieve(key: "test-session"))
    }

    func testRestoredSessionRefreshesWithoutAnotherAnonymousSignUp() async throws {
        let f = fixture()
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(expired: true)))
        async let first = f.identity.idToken()
        async let second = f.identity.idToken()
        let tokens = try await [first, second]
        XCTAssertEqual(tokens, ["synthetic-access", "synthetic-access"])
        let requests = await f.transport.paths
        XCTAssertEqual(requests, ["/auth/v1/token"])
    }

    func testRefreshFailureDoesNotCreateAnotherAnonymousAccount() async throws {
        let f = fixture(status: 401)
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(expired: true)))
        do { _ = try await f.identity.idToken(); XCTFail("must reject expired session") }
        catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        let requests = await f.transport.paths
        XCTAssertEqual(requests, ["/auth/v1/token"])
    }

    /// 가입·갱신이 서버에 닿지 못하면 사용 불가가 아니라 연결 끊김이다. 다른 URLError와 Auth 거절은 사용 불가로 남는다.
    func testNetworkFailureDuringSignUpOrRefreshIsConnectionLost() async throws {
        let codes: [(URLError.Code, SuggestionFailure)] = [
            (.notConnectedToInternet, .connectionLost), (.cannotConnectToHost, .connectionLost),
            (.cannotFindHost, .connectionLost), (.timedOut, .connectionLost), (.badServerResponse, .unavailable),
        ]
        for expired in [false, true] {
            for (code, expected) in codes {
                let f = fixture()
                if expired { try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(expired: true))) }
                await f.transport.fail(with: URLError(code))
                do { _ = try await f.identity.idToken(); XCTFail("must fail") }
                catch { XCTAssertEqual(error as? SuggestionFailure, expected, "\(code)") }
                // SDK는 전송 오류에 스스로 다시 보낼 수 있다. 갱신 실패가 새 가입으로 이어지지 않는지만 본다.
                let requests = await f.transport.paths
                XCTAssertEqual(Set(requests), [expired ? "/auth/v1/token" : "/auth/v1/signup"], "\(code)")
            }
        }
    }

    func testAuthenticationFailureDoesNotRetry() async throws {
        let f = fixture(status: 403, delay: true)
        let first = Task { try await f.identity.idToken() }
        let second = Task { try await f.identity.idToken() }
        for task in [first, second] {
            do { _ = try await task.value; XCTFail("must fail") }
            catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        }
        let requests = await f.transport.paths
        XCTAssertEqual(requests, ["/auth/v1/signup"])
        do { _ = try await f.identity.idToken(); XCTFail("must fail") }
        catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        let afterExplicitRetry = await f.transport.paths
        XCTAssertEqual(afterExplicitRetry.count, 2)
    }

    func testCancellationDoesNotReturnTokenOrCancelAnotherWaiter() async throws {
        let f = fixture(delay: true)
        let cancelled = Task { try await f.identity.idToken() }
        for _ in 0..<100 {
            if await !f.transport.paths.isEmpty { break }
            try await Task.sleep(for: .milliseconds(5))
        }
        cancelled.cancel()
        let other = Task { try await f.identity.idToken() }
        do { _ = try await cancelled.value; XCTFail("must cancel") }
        catch { XCTAssertTrue(error is CancellationError) }
        let value = try await other.value
        XCTAssertEqual(value, "synthetic-access")
        let requests = await f.transport.paths
        XCTAssertEqual(requests, ["/auth/v1/signup"])
    }

    func testStorageFailureNeverCreatesAccountOrReturnsUnpersistedToken() async throws {
        for readFailure in [true, false] {
            let f = fixture()
            f.storage.failReads = readFailure
            f.storage.failWrites = !readFailure
            do { _ = try await f.identity.idToken(); XCTFail("must fail closed") }
            catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
            let requests = await f.transport.paths
            XCTAssertEqual(requests.count, readFailure ? 0 : 1)
        }
    }

    func testNonAnonymousSessionIsRejectedWithoutNetwork() async throws {
        let f = fixture()
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(anonymous: false)))
        do { _ = try await f.identity.idToken(); XCTFail("must reject") }
        catch { XCTAssertEqual(error as? SuggestionFailure, .rejected) }
        let requests = await f.transport.paths
        XCTAssertTrue(requests.isEmpty)
    }

    func testSDKSessionStorageUsesProtectedNonSynchronizingKeychain() throws {
        let service = "dev.smallnext.app.auth-test.\(UUID().uuidString)"
        let storage = SessionKeychain(service: service)
        defer { try? storage.remove(key: "session") }
        let bytes = Data("synthetic-session".utf8)
        try storage.store(key: "session", value: bytes)
        XCTAssertEqual(try storage.retrieve(key: "session"), bytes)
        var result: CFTypeRef?
        let status = SecItemCopyMatching([
            kSecClass: kSecClassGenericPassword, kSecAttrService: service,
            kSecAttrAccount: "session", kSecReturnAttributes: true
        ] as CFDictionary, &result)
        XCTAssertEqual(status, errSecSuccess)
        let attributes = try XCTUnwrap(result as? [String: Any])
        XCTAssertEqual(attributes[kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlock as String)
        XCTAssertNotEqual(attributes[kSecAttrSynchronizable as String] as? Bool, true)
    }

    /// 처음 쓰는 기기의 Keychain에는 세션이 없다. 이때 가입하고, 삭제는 계정을 만들지 않고 끝나야 한다.
    func testFirstUseWithAnEmptyKeychainSignsUpAndHasNoAccountToDelete() async throws {
        let service = "dev.smallnext.app.auth-test.\(UUID().uuidString)"
        XCTAssertThrowsError(try KeychainLocalStorage(service: service).retrieve(key: "test-session"),
                             "the SDK storage now returns nil for a missing item; SessionKeychain can go")
        let storage = SessionKeychain(service: service)
        defer { try? storage.remove(key: "test-session") }
        XCTAssertNil(try storage.retrieve(key: "test-session"))
        let transport = AuthTransport(status: 200, delay: false)
        let identity = SupabaseAnonymousIdentity(auth: authClient(storage: storage, transport: transport),
                                                 storage: storage, storageKey: "test-session")
        XCTAssertFalse(identity.hasSession)
        try await identity.deleteAccount { _ in XCTFail("no session means no account to delete") }
        let before = await transport.paths
        XCTAssertEqual(before, [])

        let token = try await identity.idToken()
        XCTAssertEqual(token, "synthetic-access")
        XCTAssertTrue(identity.hasSession)
        let paths = await transport.paths
        XCTAssertEqual(paths, ["/auth/v1/signup"])
    }

    func testNewAnonymousSignInSharesCaptchaAndSendsItsTokenOnce() async throws {
        var challenges = 0
        let f = fixture(delay: true, captchaToken: { challenges += 1; return "synthetic-captcha" })
        async let first = f.identity.idToken()
        async let second = f.identity.idToken()
        _ = try await [first, second]
        XCTAssertEqual(challenges, 1)
        let tokens = await f.transport.captchaTokens
        XCTAssertEqual(tokens, ["synthetic-captcha"])
    }

    func testExistingSessionRefreshDoesNotAskForCaptcha() async throws {
        var challenges = 0
        let f = fixture(captchaToken: { challenges += 1; throw SuggestionFailure.unavailable })
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(expired: true)))
        _ = try await f.identity.idToken()
        XCTAssertEqual(challenges, 0)
        let paths = await f.transport.paths
        XCTAssertEqual(paths, ["/auth/v1/token"])
    }

    func testCaptchaFailureAndEmptyTokenNeverCreateAccount() async throws {
        for token in [nil, "", "invalid token"] as [String?] {
            let f = fixture(captchaToken: {
                guard let token else { throw SuggestionFailure.unavailable }
                return token
            })
            do { _ = try await f.identity.idToken(); XCTFail("must fail closed") }
            catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
            let paths = await f.transport.paths
            XCTAssertTrue(paths.isEmpty)
        }
    }

    func testCancellingOnlyCaptchaWaiterDismissesChallengeWithoutSignUp() async throws {
        let challenge = TurnstileChallenge()
        let configuration = try TurnstileConfiguration(origin: URL(string: "https://captcha.example.invalid")!, siteKey: "synthetic-site")
        let f = fixture(captchaToken: { try await challenge.token(configuration: configuration) })
        let task = Task { try await f.identity.idToken() }
        for _ in 0..<100 where challenge.request == nil { await Task.yield() }
        XCTAssertNotNil(challenge.request)
        task.cancel()
        do { _ = try await task.value; XCTFail("must cancel") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertNil(challenge.request)
        let paths = await f.transport.paths
        XCTAssertTrue(paths.isEmpty)
    }

    func testCaptchaUserCancellationNeverCreatesAccount() async throws {
        let f = fixture(captchaToken: { throw CancellationError() })
        do { _ = try await f.identity.idToken(); XCTFail("must cancel") }
        catch { XCTAssertTrue(error is CancellationError) }
        let paths = await f.transport.paths
        XCTAssertTrue(paths.isEmpty)
    }

    func testCancellingOneWaiterDoesNotCancelSharedChallenge() async throws {
        let challenge = TurnstileChallenge()
        let configuration = try TurnstileConfiguration(origin: URL(string: "https://captcha.example.invalid")!, siteKey: "synthetic-site")
        let f = fixture(captchaToken: { try await challenge.token(configuration: configuration) })
        let first = Task { try await f.identity.idToken() }
        let second = Task { try await f.identity.idToken() }
        for _ in 0..<100 where challenge.request == nil { await Task.yield() }
        let request = try XCTUnwrap(challenge.request)
        first.cancel()
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(challenge.request?.id, request.id)
        challenge.finish(id: request.id, result: .success("synthetic-captcha"))
        do { _ = try await first.value; XCTFail("must cancel") }
        catch { XCTAssertTrue(error is CancellationError) }
        _ = try await second.value
        let paths = await f.transport.paths
        XCTAssertEqual(paths, ["/auth/v1/signup"])
    }

    private func settingsBundle(_ settings: [String: String]) throws -> Bundle {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".bundle")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        addTeardownBlock { try FileManager.default.removeItem(at: directory) }
        var info = settings
        info["CFBundleIdentifier"] = "dev.smallnext.app.settings-test"
        try PropertyListSerialization.data(fromPropertyList: info, format: .xml, options: 0)
            .write(to: directory.appendingPathComponent("Info.plist"))
        return try XCTUnwrap(Bundle(url: directory))
    }

    func testAccountDeletionNeverSignsUpAndKeepsTheSessionUntilTheServerDeletes() async throws {
        let empty = fixture()
        XCTAssertFalse(empty.identity.hasSession)
        try await empty.identity.deleteAccount { _ in XCTFail("no session means no account to delete") }
        let emptyPaths = await empty.transport.paths
        XCTAssertEqual(emptyPaths, [])

        let failing = fixture()
        try failing.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        do {
            try await failing.identity.deleteAccount { _ in throw URLError(.notConnectedToInternet) }
            XCTFail("must fail")
        } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        XCTAssertTrue(failing.identity.hasSession)

        let f = fixture()
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        var sent: [String] = []
        try await f.identity.deleteAccount { sent.append($0) }
        XCTAssertEqual(sent, ["synthetic-old"])
        XCTAssertFalse(f.identity.hasSession)
        let paths = await f.transport.paths
        XCTAssertFalse(paths.contains("/auth/v1/signup"))

        // A lost 204: the retry is rejected, and Auth confirms the account is gone.
        let lost = fixture()
        try lost.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        do {
            try await lost.identity.deleteAccount { _ in throw SuggestionFailure.rejected }
            XCTFail("an existing account must not count as deleted")
        } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        XCTAssertTrue(lost.identity.hasSession)
        await lost.transport.removeUser()
        try await lost.identity.deleteAccount { _ in throw SuggestionFailure.rejected }
        XCTAssertFalse(lost.identity.hasSession)

        let unreadable = fixture()
        try unreadable.storage.store(key: "test-session", value: Data("not a session".utf8))
        XCTAssertTrue(unreadable.identity.hasSession)
        do {
            try await unreadable.identity.deleteAccount { _ in XCTFail("an unreadable session must not send") }
            XCTFail("an unreadable session must not count as deleted")
        } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }

        let locked = fixture()
        try locked.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        locked.storage.failReads = true
        XCTAssertTrue(locked.identity.hasSession, "an unreadable Keychain must not hide the delete button")
        do {
            try await locked.identity.deleteAccount { _ in XCTFail("locked Keychain must not send") }
            XCTFail("must fail")
        } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
    }

    /// 신고 때문에 새 익명 계정을 만들거나 CAPTCHA를 열지 않는다.
    func testExistingTokenNeverSignsUp() async throws {
        let empty = fixture(captchaToken: { XCTFail("must not ask for CAPTCHA"); return "synthetic" })
        do { _ = try await empty.identity.existingToken(); XCTFail("no session means no token") }
        catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        let emptyPaths = await empty.transport.paths
        XCTAssertEqual(emptyPaths, [])

        let f = fixture()
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        let token = try await f.identity.existingToken()
        XCTAssertEqual(token, "synthetic-old")

        let locked = fixture()
        try locked.storage.store(key: "test-session", value: JSONEncoder().encode(session()))
        locked.storage.failReads = true
        do { _ = try await locked.identity.existingToken(); XCTFail("locked Keychain must not send") }
        catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
    }

    func testReportIsNotSentWithoutConsent() async throws {
        let previous = UserDefaults.standard.object(forKey: AIConsent.key)
        defer {
            if let previous { UserDefaults.standard.set(previous, forKey: AIConsent.key) }
            else { UserDefaults.standard.removeObject(forKey: AIConsent.key) }
        }
        UserDefaults.standard.set(false, forKey: AIConsent.key)
        let f = fixture()
        // 만료된 세션이라 토큰을 얻으려 했다면 갱신 요청이 남는다.
        try f.storage.store(key: "test-session", value: JSONEncoder().encode(session(expired: true)))
        let account = AnonymousAccount(baseURL: URL(string: "https://api.example.invalid")!, identity: f.identity)
        do {
            try await account.report(ReportableSuggestion(kind: .action, text: "펜 하나 옮기기"), reason: .wrong)
            XCTFail("must not send")
        } catch { XCTAssertEqual(error as? SuggestionFailure, .unavailable) }
        let paths = await f.transport.paths
        XCTAssertEqual(paths, [])
    }

    private func session(expired: Bool = false, anonymous: Bool = true) -> Session {
        Session(accessToken: "synthetic-old", tokenType: "bearer", expiresIn: 3600,
                expiresAt: Date().timeIntervalSince1970 + (expired ? -60 : 3600), refreshToken: "synthetic-refresh",
                user: User(id: UUID(), appMetadata: [:], userMetadata: [:], aud: "authenticated",
                           createdAt: Date(), updatedAt: Date(), isAnonymous: anonymous))
    }

    private func fixture(status: Int = 200, delay: Bool = false,
                         captchaToken: (@MainActor @Sendable () async throws -> String)? = nil) -> (identity: SupabaseAnonymousIdentity, transport: AuthTransport, storage: MemoryAuthStorage) {
        let storage = MemoryAuthStorage()
        let transport = AuthTransport(status: status, delay: delay)
        return (SupabaseAnonymousIdentity(auth: authClient(storage: storage, transport: transport), storage: storage,
                                          storageKey: "test-session", captchaToken: captchaToken), transport, storage)
    }

    private func authClient(storage: any AuthLocalStorage, transport: AuthTransport) -> AuthClient {
        AuthClient(url: URL(string: "https://auth.example.invalid/auth/v1")!,
                   headers: ["apikey": "sb_publishable_synthetic"], storageKey: "test-session", localStorage: storage,
                   fetch: { try await transport.fetch($0) }, autoRefreshToken: false,
                   emitLocalSessionAsInitialSession: true)
    }
}

#if DEBUG
/// 앱 서버로 나가는 요청을 기록하고 연결 실패로 끝낸다.
private final class OfflineTransport: URLProtocol, @unchecked Sendable {
    static let log = Log()
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.log.record(request.url?.path ?? "")
        client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
    }
    override func stopLoading() { }

    final class Log: @unchecked Sendable {
        private let lock = NSLock()
        private var values: [String] = []
        var paths: [String] { lock.withLock { values } }
        func record(_ path: String) { lock.withLock { values.append(path) } }
        func reset() { lock.withLock { values = [] } }
    }
}
#endif

private actor AuthTransport {
    let status: Int
    let delay: Bool
    var paths: [String] = []
    var captchaTokens: [String?] = []
    var missingUser = false
    /// 가입·갱신 요청이 서버에 닿지 못한 것처럼 던질 오류다.
    var failure: URLError?
    init(status: Int, delay: Bool) { self.status = status; self.delay = delay }
    func removeUser() { missingUser = true }
    func fail(with error: URLError) { failure = error }
    func fetch(_ request: URLRequest) async throws -> (Data, URLResponse) {
        paths.append(request.url!.path)
        if let failure, request.url!.path != "/auth/v1/user" { throw failure }
        if request.url!.path == "/auth/v1/user" {
            let body: [String: Any] = missingUser
                ? ["code": "user_not_found", "message": "User from sub claim in JWT does not exist"]
                : ["id": "00000000-0000-0000-0000-000000000001", "aud": "authenticated", "app_metadata": [:],
                   "user_metadata": [:], "is_anonymous": true,
                   "created_at": "2026-01-01T00:00:00Z", "updated_at": "2026-01-01T00:00:00Z"]
            return (try JSONSerialization.data(withJSONObject: body),
                    HTTPURLResponse(url: request.url!, statusCode: missingUser ? 403 : 200, httpVersion: "HTTP/1.1",
                                    headerFields: ["X-Supabase-Api-Version": "2024-01-01"])!)
        }
        if let body = request.httpBody,
           let value = try JSONSerialization.jsonObject(with: body) as? [String: Any] {
            captchaTokens.append((value["gotrue_meta_security"] as? [String: Any])?["captcha_token"] as? String)
        }
        if delay { try await Task.sleep(for: .milliseconds(100)) }
        let body: [String: Any] = status == 200 ? [
            "access_token": "synthetic-access", "token_type": "bearer", "expires_in": 3600,
            "expires_at": Date().timeIntervalSince1970 + 3600, "refresh_token": "synthetic-refresh-new",
            "user": ["id": "00000000-0000-0000-0000-000000000001", "aud": "authenticated",
                     "app_metadata": [:], "user_metadata": [:], "is_anonymous": true,
                     "created_at": "2026-01-01T00:00:00Z", "updated_at": "2026-01-01T00:00:00Z"]
        ] : ["msg": "synthetic rejection", "error_code": "invalid_credentials"]
        return (try JSONSerialization.data(withJSONObject: body),
                HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1", headerFields: [:])!)
    }
}

private final class MemoryAuthStorage: AuthLocalStorage, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    var failReads = false
    var failWrites = false
    func store(key: String, value: Data) throws {
        lock.lock(); defer { lock.unlock() }
        if failWrites { throw SuggestionFailure.unavailable }
        values[key] = value
    }
    func retrieve(key: String) throws -> Data? {
        lock.lock(); defer { lock.unlock() }
        if failReads { throw SuggestionFailure.unavailable }
        return values[key]
    }
    func remove(key: String) throws {
        lock.lock(); defer { lock.unlock() }
        values.removeValue(forKey: key)
    }
}
