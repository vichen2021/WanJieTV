// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoTVCore

final class MemberAccountTests: XCTestCase {
    func testAccountRequestsSendBearerOnlyToProtectedCMSPaths() throws {
        let client = try XCTUnwrap(MemberAccountClient(origin: "https://cms.example.test"))
        let login = try client.request(.login)
        XCTAssertEqual(login.httpMethod, "POST")
        XCTAssertEqual(login.url?.path, "/api/app/member/auth/login")
        XCTAssertNil(login.value(forHTTPHeaderField: "Authorization"))
        XCTAssertThrowsError(try client.request(.login, bearer: "example"))

        let refresh = try client.request(.refresh, bearer: "example")
        XCTAssertEqual(refresh.httpMethod, "POST")
        XCTAssertEqual(refresh.url?.path, "/api/app/member/auth/refresh")
        XCTAssertNil(refresh.url?.query)
        XCTAssertEqual(refresh.value(forHTTPHeaderField: "Authorization"), "Bearer example")
        XCTAssertThrowsError(try client.request(.profile))
    }

    func testBusinessRefreshErrorsDistinguishExpiredCredentialsFromServiceOutages() {
        for (code, expected) in [(401, MemberAccountError.unauthorized), (403, .unauthorized), (503, .unavailable)] {
            let body = Data(#"{"statusCode":\#(code),"succeeded":false,"data":null,"errors":null}"#.utf8)
            XCTAssertThrowsError(try MemberAccountClient.decode((body, 200), for: .refresh) as MemberTokens) {
                XCTAssertEqual($0 as? MemberAccountError, expected)
            }
        }
    }

    func testProtectedProfilePasswordFeedbackAndRevokePaths() throws {
        let client = try XCTUnwrap(MemberAccountClient(origin: "https://cms.example.test"))
        let cases: [(MemberAccountClient.Action, String, String)] = [
            (.accountProfile, "GET", "/api/app/member/profile/profile"),
            (.updateProfile, "PUT", "/api/app/member/profile/profile"),
            (.password, "PUT", "/api/app/member/profile/password"),
            (.feedback, "POST", "/api/app/feedback"),
            (.logoutAll, "POST", "/api/app/member/auth/logout-all")
        ]
        for (action, method, path) in cases {
            let request = try client.request(action, bearer: "access")
            XCTAssertEqual(request.url?.host, "cms.example.test")
            XCTAssertEqual(request.url?.path, path)
            XCTAssertNil(request.url?.query)
            XCTAssertEqual(request.httpMethod, method)
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer access")
            XCTAssertThrowsError(try client.request(action))
        }
    }

    func testWrongPasswordBusinessErrorDoesNotExpireTheSession() {
        let rejected = Data(#"{"statusCode":403,"succeeded":false,"data":null,"errors":{"message":"原密码错误"}}"#.utf8)
        XCTAssertThrowsError(try MemberAccountClient.validateEmpty((rejected, 200), for: .password)) {
            XCTAssertEqual($0 as? MemberAccountError, .rejected)
        }
        XCTAssertThrowsError(try MemberAccountClient.validateEmpty((Data(), 401), for: .password)) {
            XCTAssertEqual($0 as? MemberAccountError, .unauthorized)
        }
        XCTAssertNoThrow(try MemberAccountClient.validateEmpty((Data(), 204), for: .password))
    }

    @MainActor
    func testGuestOpeningAccountDoesNotContactTheServer() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)

        await account.restoreIfNeeded()

        XCTAssertEqual(account.phase, .guest)
        let calls = await endpoint.refreshCount
        XCTAssertEqual(calls, 0)
        XCTAssertNil(try keychain.data(forAccount: MemberAccount.installationKey))
    }

    @MainActor
    func testRestoreRotatesRefreshOnceAndOfflineRetryUsesTheSavedReplacement() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        try keychain.setData(Data("previous".utf8), forAccount: endpoint.refreshKey)
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        await endpoint.setProfileOffline(true)

        async let a: Void = account.restoreIfNeeded()
        async let b: Void = account.restoreIfNeeded()
        _ = await (a, b)

        XCTAssertEqual(account.phase, .retry)
        let refreshes = await endpoint.refreshCount
        XCTAssertEqual(refreshes, 1)
        XCTAssertEqual(try keychain.data(forAccount: endpoint.refreshKey), Data("rotated".utf8))

        await endpoint.setProfileOffline(false)
        await account.reloadProfile()
        XCTAssertEqual(account.phase, .signedIn)
        XCTAssertEqual(account.profile?.memberName, "test_user")
        let finalRefreshes = await endpoint.refreshCount
        XCTAssertEqual(finalRefreshes, 1)
    }

    @MainActor
    func testRefreshRejectionClearsOnlyTheSavedSessionForThisOrigin() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        try keychain.setData(Data("previous".utf8), forAccount: endpoint.refreshKey)
        try keychain.setData(Data("other".utf8), forAccount: "other-origin")
        await endpoint.rejectRefresh()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)

        await account.restoreIfNeeded()

        XCTAssertEqual(account.phase, .guest)
        XCTAssertEqual(account.feedback, .expired)
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
        XCTAssertNotNil(try keychain.data(forAccount: "other-origin"))
    }

    @MainActor
    func testSignOutClearsSessionAndRetainsTheInstallationID() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        await account.restoreIfNeeded()
        await account.signIn(memberName: "test_user", password: "sample_pwd", nickname: nil)
        XCTAssertNotNil(try keychain.data(forAccount: MemberAccount.installationKey))
        XCTAssertEqual(try keychain.data(forAccount: endpoint.refreshKey), Data("initial".utf8))

        await account.signOut()

        XCTAssertEqual(account.phase, .guest)
        XCTAssertNil(account.profile)
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
        XCTAssertNotNil(try keychain.data(forAccount: MemberAccount.installationKey))
        let revokedAccess = await endpoint.revokedAccess
        XCTAssertEqual(revokedAccess, "access")
    }

    @MainActor
    func testSignOutRevokesTheSavedSessionAfterAColdStartRefreshFails() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        try keychain.setData(Data("previous".utf8), forAccount: endpoint.refreshKey)
        await endpoint.setRefreshOffline(true)
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        await account.restoreIfNeeded()
        XCTAssertEqual(account.phase, .retry)

        await endpoint.setRefreshOffline(false)
        await account.signOut()

        let refreshes = await endpoint.refreshCount
        let revokedAccess = await endpoint.revokedAccess
        XCTAssertEqual(refreshes, 2)
        XCTAssertEqual(revokedAccess, "rotated-access")
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
    }

    @MainActor
    func testSignOutRenewsAccessWhenTheServerRejectsTheExistingAccess() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        await account.restoreIfNeeded()
        await account.signIn(memberName: "test_user", password: "sample_pwd", nickname: nil)
        await endpoint.rejectOriginalAccessAtLogout()

        await account.signOut()

        let refreshes = await endpoint.refreshCount
        let revokedAccess = await endpoint.revokedAccess
        XCTAssertEqual(refreshes, 1)
        XCTAssertEqual(revokedAccess, "rotated-access")
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
    }

    @MainActor
    func testSignOutRetainsAnExplicitRetryWhenKeychainWillNotClear() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = ClearFailingKeychain()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        await account.restoreIfNeeded()
        await account.signIn(memberName: "test_user", password: "sample_pwd", nickname: nil)

        let firstResult = await account.signOut()

        XCTAssertFalse(firstResult)
        XCTAssertEqual(account.phase, .retrySignOut)
        XCTAssertEqual(account.feedback, .signOutStorage)
        XCTAssertNil(account.profile)
        XCTAssertEqual(try keychain.data(forAccount: endpoint.refreshKey), Data("initial".utf8))

        await account.reloadProfile()
        XCTAssertEqual(account.phase, .retrySignOut)

        keychain.allowClearing()
        let retryResult = await account.signOut()
        XCTAssertTrue(retryResult)
        XCTAssertEqual(account.phase, .guest)
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
    }

    @MainActor
    func testLateRefreshAfterSignOutCannotRestoreCredentials() async throws {
        let endpoint = try TestMemberEndpoint()
        let keychain = InMemoryKeychainStore()
        try keychain.setData(Data("previous".utf8), forAccount: endpoint.refreshKey)
        await endpoint.pauseRefresh()
        let account = MemberAccount(endpoint: endpoint, keychain: keychain)
        let restoring = Task { await account.restoreIfNeeded() }
        await endpoint.waitForRefresh()

        await account.signOut()
        await endpoint.resumeRefresh()
        await restoring.value

        XCTAssertEqual(account.phase, .guest)
        XCTAssertNil(account.profile)
        XCTAssertNil(try keychain.data(forAccount: endpoint.refreshKey))
        let revokedAccess = await endpoint.revokedAccess
        XCTAssertEqual(revokedAccess, "rotated-access")
    }
}

private actor TestMemberEndpoint: MemberAccountEndpoint {
    nonisolated let refreshKey = "test.cms.refresh"
    let sample: MemberProfile
    private(set) var refreshCount = 0
    private(set) var revokedAccess: String?
    private var profileOffline = false
    private var refreshOffline = false
    private var refreshRejected = false
    private var rejectOriginalAccess = false
    private var shouldPauseRefresh = false
    private var pausedRefresh: CheckedContinuation<Void, Never>?
    private var awaitingRefresh: CheckedContinuation<Void, Never>?

    init() throws {
        sample = try JSONDecoder().decode(MemberProfile.self, from: Data(
            #"{"id":"c2e3a4d5-1234-5678-9abc-123456789012","memberName":"test_user","nickName":"电视用户"}"#.utf8
        ))
    }

    func authenticate(memberName: String, password: String, nickname: String?, deviceID: String) async throws -> MemberSession {
        MemberSession(tokens: MemberTokens(accessToken: "access", refreshToken: "initial", expiresIn: 1800), member: sample)
    }

    func refresh(_ token: String) async throws -> MemberTokens {
        refreshCount += 1
        try await Task.sleep(nanoseconds: 20_000_000)
        if shouldPauseRefresh {
            await withCheckedContinuation { continuation in
                pausedRefresh = continuation
                awaitingRefresh?.resume()
                awaitingRefresh = nil
            }
        }
        if refreshRejected { throw MemberAccountError.unauthorized }
        if refreshOffline { throw MemberAccountError.unavailable }
        return MemberTokens(accessToken: "rotated-access", refreshToken: "rotated", expiresIn: 1800)
    }

    func profile(_ access: String) async throws -> MemberProfile {
        if profileOffline { throw MemberAccountError.unavailable }
        return sample
    }

    func logout(_ access: String) async throws {
        if rejectOriginalAccess && access == "access" { throw MemberAccountError.unauthorized }
        revokedAccess = access
    }

    func logoutAll(_ access: String) async throws { try await logout(access) }
    func initializeGuest(secret: String) async throws {}
    func accountProfile(_ access: String) async throws -> MemberProfile { try await profile(access) }
    func updateProfile(_ access: String, changes: MemberProfileUpdate) async throws {}
    func changePassword(_ access: String, old: String, new: String, confirmation: String) async throws {}
    func sendFeedback(_ access: String, content: String, contact: String?) async throws {}

    func setProfileOffline(_ offline: Bool) { profileOffline = offline }
    func setRefreshOffline(_ offline: Bool) { refreshOffline = offline }
    func rejectOriginalAccessAtLogout() { rejectOriginalAccess = true }
    func rejectRefresh() { refreshRejected = true }
    func pauseRefresh() { shouldPauseRefresh = true }
    func waitForRefresh() async {
        if pausedRefresh != nil { return }
        await withCheckedContinuation { awaitingRefresh = $0 }
    }
    func resumeRefresh() {
        pausedRefresh?.resume()
        pausedRefresh = nil
    }
}

private final class ClearFailingKeychain: KeychainStoreProtocol, @unchecked Sendable {
    private let backing = InMemoryKeychainStore()
    private let lock = NSLock()
    private var canClear = false

    func setData(_ data: Data, forAccount account: String) throws {
        if data.isEmpty { try checkClear() }
        try backing.setData(data, forAccount: account)
    }

    func data(forAccount account: String) throws -> Data? {
        try backing.data(forAccount: account)
    }

    func removeData(forAccount account: String) throws {
        try checkClear()
        try backing.removeData(forAccount: account)
    }

    func allowClearing() {
        lock.lock()
        canClear = true
        lock.unlock()
    }

    private func checkClear() throws {
        lock.lock()
        defer { lock.unlock() }
        if !canClear { throw MemberAccountError.storage }
    }
}
