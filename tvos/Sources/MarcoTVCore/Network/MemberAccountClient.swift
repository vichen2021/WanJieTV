// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import Foundation

public struct MemberProfile: Decodable, Equatable, Sendable {
    public let id: UUID
    public let memberName: String
    public let nickName: String
    public let groupName: String?
    public let endTime: String?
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

enum MemberAccountError: Error, Equatable {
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
        let response = try await send(.logout, bearer: access)
        if response.status != 204 {
            try Self.validate(JSONDecoder().decode(Status.self, from: response.data), for: .logout)
        }
    }

    private func send(_ action: Action, bearer: String? = nil, body: Data? = nil) async throws -> (data: Data, status: Int) {
        let response = try await CmsHTTPS.receive(request(action, bearer: bearer, body: body))
        try Self.validateCode(response.status, for: action)
        return response
    }

    func request(_ action: Action, bearer: String? = nil, body: Data? = nil) throws -> URLRequest {
        guard var request = cms.request(
            path: "/api/app/member/auth/\(action.rawValue)", method: action == .profile ? "GET" : "POST"
        ) else { throw MemberAccountError.unavailable }
        switch action {
        case .login, .register:
            guard bearer == nil else { throw MemberAccountError.rejected }
        case .refresh, .profile, .logout:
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

    private static func validate(_ response: Status, for action: Action) throws {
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
            throw action == .login || action == .register ? MemberAccountError.rejected : MemberAccountError.unavailable
        default:
            throw MemberAccountError.unavailable
        }
    }

    enum Action: String { case login, register, refresh, profile, logout }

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
