// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Combine
import Foundation
import Security

@MainActor
public final class MemberAccount: ObservableObject {
    public enum Phase: Equatable {
        case initial, guest, working, retry, signedIn, signingOut, retrySignOut
    }

    public enum Feedback: Equatable {
        case credentialsRejected, registrationRejected, expired, unavailable, storage
        case signOutStorage, signOutUnconfirmed
    }

    @Published public private(set) var phase: Phase = .initial
    @Published public private(set) var profile: MemberProfile?
    @Published public private(set) var feedback: Feedback?

    static let installationKey = "wj_member_installation"
    private let endpoint: MemberAccountEndpoint
    private let library: CmsLibraryClient?
    private let keychain: KeychainStoreProtocol
    private var revision = 0
    private var accessToken: String?
    private var accessExpiresAt = Date.distantPast
    private var unsavedRefresh: String?
    private var protectedRequestActive = false
    private var protectedRequestWaiters: [CheckedContinuation<Void, Never>] = []
    private var guestInitializationInProgress = false
    private var guestInitializationKey: String { endpoint.refreshKey + ".guest" }
    private var guestSecretKey: String { endpoint.refreshKey + ".guestSecret" }

    public convenience init?(origin: String, keychain: KeychainStoreProtocol) {
        guard let endpoint = MemberAccountClient(origin: origin), let cms = CmsHTTPS(origin: origin) else { return nil }
        self.init(endpoint: endpoint, keychain: keychain, library: CmsLibraryClient(cms: cms))
    }

    init(endpoint: MemberAccountEndpoint, keychain: KeychainStoreProtocol, library: CmsLibraryClient? = nil) {
        self.endpoint = endpoint
        self.keychain = keychain
        self.library = library
    }

    public func restoreIfNeeded() async {
        guard phase == .initial else { return }
        await reloadProfile()
    }

    public func clearFeedback() {
        feedback = nil
    }

    public func initializeGuestInstallation() async throws {
        guard phase == .guest, !guestInitializationInProgress else { throw MemberAccountError.rejected }
        guestInitializationInProgress = true
        defer { guestInitializationInProgress = false }
        if try keychain.data(forAccount: guestInitializationKey) == Data([1]) { return }
        let secret: String
        if let data = try keychain.data(forAccount: guestSecretKey),
           let saved = String(data: data, encoding: .utf8),
           saved.range(of: #"\A[a-f0-9]{64}\z"#, options: .regularExpression) != nil {
            secret = saved
        } else {
            var bytes = [UInt8](repeating: 0, count: 32)
            let status = bytes.withUnsafeMutableBytes { buffer in
                SecRandomCopyBytes(kSecRandomDefault, buffer.count, buffer.baseAddress!)
            }
            guard status == errSecSuccess else { throw MemberAccountError.storage }
            secret = bytes.map { String(format: "%02x", $0) }.joined()
            try keychain.setData(Data(secret.utf8), forAccount: guestSecretKey)
        }
        try await endpoint.initializeGuest(secret: secret)
        try keychain.setData(Data([1]), forAccount: guestInitializationKey)
    }

    public func claimLegacyLibrary(owner: UUID) throws -> Bool {
        guard profile?.id == owner else { return false }
        let key = endpoint.refreshKey + ".legacyOwner"
        let identity = Data(owner.uuidString.utf8)
        if let existing = try keychain.data(forAccount: key) {
            return existing == identity
        }
        try keychain.setData(identity, forAccount: key)
        return true
    }

    public func loadAccountProfile() async throws -> MemberProfile {
        let details = try await performAuthenticated { try await self.endpoint.accountProfile($0) }
        try acceptProfile(details)
        return details
    }

    public func updateAccountProfile(_ changes: MemberProfileUpdate) async throws {
        try await performAuthenticated { try await self.endpoint.updateProfile($0, changes: changes) }
        _ = try? await loadAccountProfile()
    }

    public func changePassword(old: String, new: String, confirmation: String) async throws {
        try await performAuthenticated {
            try await self.endpoint.changePassword($0, old: old, new: new, confirmation: confirmation)
        }
    }

    public func sendFeedback(content: String, contact: String?) async throws {
        try await performAuthenticated {
            try await self.endpoint.sendFeedback($0, content: content, contact: contact)
        }
    }

    public func favoritePage(offset: Int = 0, limit: Int = 20) async throws -> CmsLibraryPage<CmsFavorite> {
        try await useLibrary { try await $0.favorites($1, offset: offset, limit: limit) }
    }

    public func isFavorite(_ identity: CmsLibraryIdentity) async throws -> Bool {
        try await useLibrary { try await $0.isFavorite($1, identity: identity) }
    }

    @discardableResult
    public func setFavorite(_ identity: CmsLibraryIdentity, title: String, enabled: Bool) async throws -> Bool {
        try await useLibrary { try await $0.setFavorite($1, identity: identity, title: title, enabled: enabled) }
    }

    public func removeFavorite(_ row: CmsFavorite) async throws {
        _ = try await useLibrary { try await $0.removeFavorite($1, favorite: row) }
    }

    public func historyPage(offset: Int = 0, limit: Int = 20) async throws -> CmsLibraryPage<CmsHistoryEntry> {
        try await useLibrary { try await $0.histories($1, offset: offset, limit: limit) }
    }

    public func lastHistory(_ identity: CmsLibraryIdentity) async throws -> CmsHistoryEntry? {
        try await useLibrary { try await $0.last($1, identity: identity) }
    }

    public func recordHistory(_ progress: CmsHistoryProgress) async throws {
        try await useLibrary { try await $0.record($1, progress: progress) }
    }

    public func removeHistory(_ id: UUID) async throws {
        try await useLibrary { try await $0.delete($1, ids: [id]) }
    }

    public func clearHistory() async throws {
        try await useLibrary { try await $0.clear($1) }
    }

    private func useLibrary<Result>(_ work: (CmsLibraryClient, String) async throws -> Result) async throws -> Result {
        guard let library else { throw MemberAccountError.unavailable }
        return try await performAuthenticated(showProgress: false) { try await work(library, $0) }
    }

    @discardableResult
    public func signOutEverywhere() async -> Bool {
        do {
            try await performAuthenticated { try await self.endpoint.logoutAll($0) }
            revision += 1
            let cleared = clearCredentials()
            feedback = cleared ? nil : .signOutStorage
            phase = cleared ? .guest : .retrySignOut
            return cleared
        } catch {
            if phase == .signedIn { feedback = .unavailable }
            return false
        }
    }

    private func performAuthenticated<Result>(
        showProgress: Bool = true,
        _ work: (String) async throws -> Result
    ) async throws -> Result {
        try Task.checkCancellation()
        let currentRevision = revision
        while protectedRequestActive {
            await withCheckedContinuation { protectedRequestWaiters.append($0) }
            try Task.checkCancellation()
            guard revision == currentRevision else { throw CancellationError() }
        }
        guard phase == .signedIn else { throw MemberAccountError.unauthorized }
        protectedRequestActive = true
        defer {
            protectedRequestActive = false
            let waiting = protectedRequestWaiters
            protectedRequestWaiters = []
            waiting.forEach { $0.resume() }
        }
        if showProgress { _ = beginWork() }
        do {
            try saveRefreshIfNeeded()
            let initialAccess = usableAccess
            var access = initialAccess
            if access == nil { access = try await renewAccess(revision: currentRevision) }
            guard revision == currentRevision else { throw CancellationError() }
            guard let access else { throw MemberAccountError.expired }
            let result: Result
            do {
                result = try await work(access)
            } catch MemberAccountError.unauthorized where initialAccess != nil && revision == currentRevision {
                guard let renewed = try await renewAccess(revision: currentRevision) else { throw MemberAccountError.expired }
                guard revision == currentRevision else { throw CancellationError() }
                result = try await work(renewed)
            }
            guard revision == currentRevision else { throw CancellationError() }
            phase = .signedIn
            return result
        } catch {
            guard revision == currentRevision else { throw CancellationError() }
            if let accountError = error as? MemberAccountError,
               accountError == .expired || accountError == .unauthorized {
                handleProfileError(MemberAccountError.expired)
            } else {
                phase = .signedIn
            }
            throw error
        }
    }

    private func acceptProfile(_ details: MemberProfile) throws {
        guard phase == .signedIn, profile?.id == details.id else { throw MemberAccountError.unavailable }
        profile = details
    }

    public func reloadProfile() async {
        guard phase == .initial || phase == .retry || phase == .signedIn else { return }
        let currentRevision = beginWork()
        do {
            try saveRefreshIfNeeded()
            let existingAccess = usableAccess
            let access: String?
            if let existingAccess {
                access = existingAccess
            } else {
                access = try await renewAccess(revision: currentRevision)
            }
            guard revision == currentRevision else { return }
            guard let access else {
                phase = .guest
                return
            }

            let freshProfile: MemberProfile
            do {
                freshProfile = try await endpoint.profile(access)
            } catch MemberAccountError.unauthorized where existingAccess != nil && revision == currentRevision {
                guard let renewed = try await renewAccess(revision: currentRevision) else { throw MemberAccountError.expired }
                guard revision == currentRevision else { return }
                freshProfile = try await endpoint.profile(renewed)
            }
            guard revision == currentRevision else { return }
            if let profile, profile.id != freshProfile.id { throw MemberAccountError.unavailable }
            profile = freshProfile
            phase = .signedIn
        } catch {
            guard revision == currentRevision else { return }
            handleProfileError(error)
        }
    }

    public func signIn(memberName: String, password: String, nickname: String?) async {
        guard phase == .guest else { return }
        let currentRevision = beginWork()
        do {
            let session = try await endpoint.authenticate(
                memberName: memberName, password: password, nickname: nickname,
                deviceID: installationID()
            )
            guard revision == currentRevision else {
                try? await endpoint.logout(session.tokens.accessToken)
                return
            }
            install(session.tokens)
            profile = session.member
            try saveRefreshIfNeeded()
            phase = .signedIn
        } catch {
            guard revision == currentRevision else { return }
            if profile != nil {
                handleProfileError(error)
                return
            }
            phase = .guest
            switch error as? MemberAccountError {
            case .unauthorized, .rejected:
                feedback = nickname == nil ? .credentialsRejected : .registrationRejected
            case .storage:
                feedback = .storage
            default:
                feedback = .unavailable
            }
            return
        }
        await reloadProfile()
    }

    @discardableResult
    public func signOut() async -> Bool {
        guard phase != .signingOut else { return false }
        let access = usableAccess
        let pendingRefresh = unsavedRefresh
        let wasWorking = phase == .working || protectedRequestActive
        let refresh = pendingRefresh ?? (try? savedRefresh())

        revision += 1
        phase = .signingOut
        feedback = nil
        let cleared = clearCredentials()
        let revoked = await revokeSession(access: access, refresh: wasWorking ? nil : refresh)
        if cleared {
            feedback = revoked ? nil : .signOutUnconfirmed
            phase = .guest
        } else {
            feedback = .signOutStorage
            phase = .retrySignOut
        }
        return cleared
    }

    private func revokeSession(access: String?, refresh: String?) async -> Bool {
        if let access {
            do {
                try await endpoint.logout(access)
                return true
            } catch MemberAccountError.unauthorized {
                // An expired access token can still have a valid refresh token.
            } catch {
                return false
            }
        }
        guard let refresh else { return access == nil }
        let rotated: MemberTokens
        do {
            rotated = try await endpoint.refresh(refresh)
        } catch MemberAccountError.unauthorized {
            return true
        } catch {
            return false
        }
        do {
            try await endpoint.logout(rotated.accessToken)
            return true
        } catch {
            return false
        }
    }

    private var usableAccess: String? {
        accessExpiresAt.timeIntervalSinceNow > 5 ? accessToken : nil
    }

    private func beginWork() -> Int {
        phase = .working
        feedback = nil
        return revision
    }

    private func renewAccess(revision expectedRevision: Int) async throws -> String? {
        guard let refresh = try savedRefresh() else { return nil }
        let rotated: MemberTokens
        do {
            rotated = try await endpoint.refresh(refresh)
        } catch MemberAccountError.unauthorized {
            throw MemberAccountError.expired
        }
        guard revision == expectedRevision else {
            try? await endpoint.logout(rotated.accessToken)
            return nil
        }
        install(rotated)
        try saveRefreshIfNeeded()
        return rotated.accessToken
    }

    private func install(_ tokens: MemberTokens) {
        accessToken = tokens.accessToken
        accessExpiresAt = Date().addingTimeInterval(TimeInterval(tokens.expiresIn))
        unsavedRefresh = tokens.refreshToken
    }

    private func savedRefresh() throws -> String? {
        do {
            guard let record = try keychain.data(forAccount: endpoint.refreshKey), !record.isEmpty else { return nil }
            guard let token = String(data: record, encoding: .utf8), MemberTokens.isValidBearer(token)
            else { throw MemberAccountError.expired }
            return token
        } catch let error as MemberAccountError {
            throw error
        } catch {
            throw MemberAccountError.storage
        }
    }

    private func saveRefreshIfNeeded() throws {
        guard let token = unsavedRefresh else { return }
        do {
            try keychain.setData(Data(token.utf8), forAccount: endpoint.refreshKey)
            unsavedRefresh = nil
        } catch {
            throw MemberAccountError.storage
        }
    }

    private func installationID() throws -> String {
        do {
            if let data = try keychain.data(forAccount: Self.installationKey),
               let saved = String(data: data, encoding: .utf8), UUID(uuidString: saved) != nil {
                return saved
            }
            let created = UUID().uuidString.lowercased()
            try keychain.setData(Data(created.utf8), forAccount: Self.installationKey)
            return created
        } catch {
            throw MemberAccountError.storage
        }
    }

    private func handleProfileError(_ error: Error) {
        switch error as? MemberAccountError {
        case .expired:
            let cleared = clearCredentials()
            feedback = cleared ? .expired : .signOutStorage
            phase = cleared ? .guest : .retrySignOut
        case .storage:
            feedback = .storage
            phase = .retry
        default:
            feedback = .unavailable
            phase = .retry
        }
    }

    private func clearCredentials() -> Bool {
        profile = nil
        accessToken = nil
        accessExpiresAt = .distantPast
        unsavedRefresh = nil
        do {
            try keychain.removeData(forAccount: endpoint.refreshKey)
            return true
        } catch {
            do {
                try keychain.setData(Data(), forAccount: endpoint.refreshKey)
                return true
            } catch {
                return false
            }
        }
    }
}
