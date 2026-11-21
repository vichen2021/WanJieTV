// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import Foundation

public struct MemberProfile: Decodable, Equatable, Sendable {
    public let id: UUID
    public let memberName: String
    public let nickName: String
    public let groupName: String?
    public let endTime: String?
    public let email: String?
    public let portrait: String?
}

public struct MemberProfileUpdate: Encodable, Sendable {
    let nickName: String?
    let portrait: String?
    let email: String?

    public init(nickName: String? = nil, portrait: String? = nil, email: String? = nil) {
        self.nickName = nickName
        self.portrait = portrait
        self.email = email
    }
}

struct MemberTokens: Decodable, Sendable {
    let accessToken: String
    let refreshToken: String
    let expiresIn: Int

    var isValid: Bool {
        expiresIn > 0 && expiresIn <= 31_536_000 &&
            Self.isValidBearer(accessToken) && Self.isValidBearer(refreshToken)
    }

    static func isValidBearer(_ value: String) -> Bool {
        value.utf8.count <= 8192 &&
            value.range(of: #"\A[A-Za-z0-9._~+/=-]+\z"#, options: .regularExpression) != nil
    }
}

struct MemberSession: Decodable, Sendable {
    let tokens: MemberTokens
    let member: MemberProfile

    init(tokens: MemberTokens, member: MemberProfile) {
        self.tokens = tokens
        self.member = member
    }

    init(from decoder: Decoder) throws {
        tokens = try MemberTokens(from: decoder)
        member = try decoder.container(keyedBy: CodingKeys.self).decode(MemberProfile.self, forKey: .member)
    }

    private enum CodingKeys: String, CodingKey { case member }
}

public enum MemberAccountError: Error, Equatable {
    case unauthorized
    case expired
    case rejected
    case unavailable
    case storage
}

protocol MemberAccountEndpoint: Sendable {
    var refreshKey: String { get }
    func authenticate(memberName: String, password: String, nickname: String?, deviceID: String) async throws -> MemberSession
    func refresh(_ token: String) async throws -> MemberTokens
    func profile(_ access: String) async throws -> MemberProfile
    func logout(_ access: String) async throws
    func initializeGuest(secret: String) async throws
    func logoutAll(_ access: String) async throws
    func accountProfile(_ access: String) async throws -> MemberProfile
    func updateProfile(_ access: String, changes: MemberProfileUpdate) async throws
    func changePassword(_ access: String, old: String, new: String, confirmation: String) async throws
    func sendFeedback(_ access: String, content: String, contact: String?) async throws
}

struct MemberAccountClient: MemberAccountEndpoint {
    private let cms: CmsHTTPS
    let refreshKey: String

    init?(origin: String) {
        guard let cms = CmsHTTPS(origin: origin) else { return nil }
        self.cms = cms
        let originHash = SHA256.hash(data: Data(cms.identifier.utf8))
        let suffix = originHash.map { String(format: "%02x", $0) }.joined()
        refreshKey = "wj_member_refresh_\(suffix)"
    }

    func authenticate(memberName: String, password: String, nickname: String?, deviceID: String) async throws -> MemberSession {
        let credentials = Credentials(
            memberName: memberName,
            password: password,
            nickName: nickname?.isEmpty == true ? nil : nickname,
            deviceId: deviceID
        )
        let body = try JSONEncoder().encode(credentials)
        let action: Action = nickname == nil ? .login : .register
        let response = try await send(action, body: body)
        let session: MemberSession = try Self.decode(response, for: action)
        guard session.tokens.isValid else { throw MemberAccountError.unavailable }
        return session
    }

    func refresh(_ token: String) async throws -> MemberTokens {
        let response = try await send(.refresh, bearer: token)
        let tokens: MemberTokens = try Self.decode(response, for: .refresh)
        guard tokens.isValid else { throw MemberAccountError.unavailable }
        return tokens
    }

    func profile(_ access: String) async throws -> MemberProfile {
        let response = try await send(.profile, bearer: access)
        return try Self.decode(response, for: .profile)
    }

    func logout(_ access: String) async throws {
        try Self.validateEmpty(try await send(.logout, bearer: access), for: .logout)
    }

    func initializeGuest(secret: String) async throws {
        guard secret.range(of: #"\A[a-f0-9]{64}\z"#, options: .regularExpression) != nil else {
            throw MemberAccountError.rejected
        }
        let body = try JSONEncoder().encode(["installationSecret": secret, "deviceType": "appletv"])
        let response = try await send(.deviceRegister, body: body)
        let session: MemberSession = try Self.decode(response, for: .deviceRegister)
        guard session.tokens.isValid else { throw MemberAccountError.unavailable }
        // Device initialization does not grant library access to a guest.
        try? await logout(session.tokens.accessToken)
    }

    func logoutAll(_ access: String) async throws {
        try Self.validateEmpty(try await send(.logoutAll, bearer: access), for: .logoutAll)
    }

    func accountProfile(_ access: String) async throws -> MemberProfile {
        try Self.decode(try await send(.accountProfile, bearer: access), for: .accountProfile)
    }

    func updateProfile(_ access: String, changes: MemberProfileUpdate) async throws {
        try await mutate(.updateProfile, access: access, payload: changes)
    }

    func changePassword(_ access: String, old: String, new: String, confirmation: String) async throws {
        try await mutate(.password, access: access, payload: [
            "oldPassword": old, "newPassword": new, "confirmPassword": confirmation
        ])
    }

    func sendFeedback(_ access: String, content: String, contact: String?) async throws {
        let message = content.trimmingCharacters(in: .whitespacesAndNewlines)
        let address = contact?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard (10...1000).contains(message.utf16.count), address.utf16.count <= 100 else {
            throw MemberAccountError.rejected
        }
        var fields = ["content": message]
        if !address.isEmpty { fields["contact"] = address }
        try await mutate(.feedback, access: access, payload: fields)
    }

    private func mutate<T: Encodable>(_ action: Action, access: String, payload: T) async throws {
        let body = try JSONEncoder().encode(payload)
        try Self.validateEmpty(try await send(action, bearer: access, body: body), for: action)
    }

    private func send(_ action: Action, bearer: String? = nil, body: Data? = nil) async throws -> (data: Data, status: Int) {
        let response = try await CmsHTTPS.receive(request(action, bearer: bearer, body: body))
        try Self.validateCode(response.status, for: action)
        return response
    }

    func request(_ action: Action, bearer: String? = nil, body: Data? = nil) throws -> URLRequest {
        guard var request = cms.request(path: action.path, method: action.method)
        else { throw MemberAccountError.unavailable }
        switch action {
        case .login, .register, .deviceRegister:
            guard bearer == nil else { throw MemberAccountError.rejected }
        default:
            guard let bearer, MemberTokens.isValidBearer(bearer) else { throw MemberAccountError.unauthorized }
            request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization")
        }
        if let body {
            guard body.count <= 8192 else { throw MemberAccountError.rejected }
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = body
        }
        return request
    }

    static func decode<T: Decodable>(_ response: (data: Data, status: Int), for action: Action) throws -> T {
        try validateCode(response.status, for: action)
        let decoder = JSONDecoder()
        try validate(decoder.decode(Status.self, from: response.data), for: action)
        return try decoder.decode(Payload<T>.self, from: response.data).data
    }

    static func validateEmpty(_ response: (data: Data, status: Int), for action: Action) throws {
        try validateCode(response.status, for: action)
        if response.status == 204 { return }
        try validate(JSONDecoder().decode(Status.self, from: response.data), for: action)
    }

    private static func validate(_ response: Status, for action: Action) throws {
        // ABP may put a field validation or an incorrect old password in the HTTP-200 envelope.
        if response.statusCode == 403 && action.acceptsBusinessRejection {
            throw MemberAccountError.rejected
        }
        try validateCode(response.statusCode, for: action)
        guard response.succeeded, !response.hasErrors else { throw MemberAccountError.unavailable }
    }

    private static func validateCode(_ code: Int, for action: Action) throws {
        switch code {
        case 200, 204:
            return
        case 401, 403:
            throw MemberAccountError.unauthorized
        case 400, 409, 422:
            throw action.acceptsBusinessRejection ? MemberAccountError.rejected : MemberAccountError.unavailable
        default:
            throw MemberAccountError.unavailable
        }
    }

    enum Action: String {
        case login, register, refresh, profile, logout
        case logoutAll = "logout-all"
        case deviceRegister = "device-register"
        case accountProfile, updateProfile, password, feedback

        var path: String {
            switch self {
            case .accountProfile, .updateProfile: return "/api/app/member/profile/profile"
            case .password: return "/api/app/member/profile/password"
            case .feedback: return "/api/app/feedback"
            default: return "/api/app/member/auth/\(rawValue)"
            }
        }

        var method: String {
            switch self {
            case .profile, .accountProfile: return "GET"
            case .updateProfile, .password: return "PUT"
            default: return "POST"
            }
        }

        var acceptsBusinessRejection: Bool {
            switch self {
            case .login, .register, .deviceRegister, .updateProfile, .password, .feedback: return true
            default: return false
            }
        }
    }

    private struct Credentials: Encodable {
        let memberName: String
        let password: String
        let nickName: String?
        let deviceId: String
        let deviceType = "appletv"
    }

    private struct Status: Decodable {
        let statusCode: Int
        let succeeded: Bool
        let hasErrors: Bool

        private enum CodingKeys: String, CodingKey { case statusCode, succeeded, errors }

        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy: CodingKeys.self)
            statusCode = try fields.decode(Int.self, forKey: .statusCode)
            succeeded = try fields.decode(Bool.self, forKey: .succeeded)
            if fields.contains(.errors) {
                hasErrors = try !fields.decodeNil(forKey: .errors)
            } else {
                hasErrors = false
            }
        }
    }

    private struct Payload<Value: Decodable>: Decodable {
        let data: Value
    }
}
