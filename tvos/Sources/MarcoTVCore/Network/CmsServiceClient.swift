// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

public enum CmsServiceDestination: Hashable, Sendable {
    case favorites, history, downloads, feedback, account, notices, version
}

struct CmsNavigationRow: Decodable, Sendable {
    let isPage: Bool
    let code: String?
    let url: String?

    var destination: CmsServiceDestination? {
        guard isPage, let code, let url else { return nil }
        switch (code, url) {
        case ("favorite", "/user/favorite"): return .favorites
        case ("history", "/user/history"): return .history
        case ("download", "/user/download"): return .downloads
        case ("feedback", "/user/feedback"): return .feedback
        case ("account", "/user/account"), ("profile", "/user/profile"): return .account
        case ("notice", "/user/notice"): return .notices
        case ("version", "/user/version"): return .version
        default: return nil
        }
    }

    private enum CodingKeys: String, CodingKey { case action, code, url }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        let numeric = try? fields.decode(Int.self, forKey: .action)
        let text = try? fields.decode(String.self, forKey: .action)
        isPage = numeric == 0 || text?.lowercased() == "page"
        code = try fields.decodeIfPresent(String.self, forKey: .code)
        url = try fields.decodeIfPresent(String.self, forKey: .url)
    }
}

public struct CmsServiceVersion: Decodable, Sendable {
    public let isSupported: Bool?
    public let hasUpdate: Bool
    public let isForce: Bool
    public let versionName: String?
    public let versionCode: Int
    public let description: String?
    let browserDownloadUrl: String?
}

public struct CmsPublishedContentService: Decodable, Sendable {
    public let code: String
    public let configPath: String
}

public struct CmsServiceConfiguration: Decodable, Sendable {
    public let version: CmsServiceVersion?
    public let contentService: CmsPublishedContentService?
    private let navs: [CmsNavigationRow]

    public var destinations: [CmsServiceDestination] { CmsServiceClient.destinations(navs) }
}

public struct CmsServiceClient: Sendable {
    private let cms: CmsHTTPS
    private let versionCode: Int

    public init?(origin: String, versionCode: Int) {
        guard let cms = CmsHTTPS(origin: origin), versionCode >= 0 else { return nil }
        self.cms = cms
        self.versionCode = versionCode
    }

    public func initialize() async throws -> CmsServiceConfiguration {
        try Self.decode(try await CmsHTTPS.receive(request(.initialize)))
    }

    public func navigation() async throws -> [CmsServiceDestination] {
        let rows: [CmsNavigationRow] = try Self.decode(try await CmsHTTPS.receive(request(.navigation)))
        return Self.destinations(rows)
    }

    public func version() async throws -> CmsServiceVersion {
        try Self.decode(try await CmsHTTPS.receive(request(.version)))
    }

    public func browserPage(_ version: CmsServiceVersion) -> URL? {
        guard version.isSupported != false,
              version.hasUpdate,
              let value = version.browserDownloadUrl,
              value.utf8.count <= 2048,
              value.rangeOfCharacter(from: .controlCharacters) == nil,
              !value.contains("\\"),
              let components = URLComponents(string: value),
              components.user == nil, components.password == nil,
              components.fragment == nil,
              !components.percentEncodedPath.isEmpty,
              components.scheme?.lowercased() == "https",
              let url = components.url
        else { return nil }
        var origin = components
        origin.path = ""
        origin.query = nil
        guard let value = origin.string, CmsHTTPS(origin: value)?.identifier == cms.identifier else { return nil }
        return url
    }

    public func publishedContentURL(_ service: CmsPublishedContentService) -> URL? {
        guard service.code.range(of: #"\A[A-Za-z0-9][A-Za-z0-9_-]{0,63}\z"#, options: .regularExpression) != nil,
              service.configPath == "/api/app/tvbox/\(service.code)/config" else { return nil }
        return cms.request(path: service.configPath)?.url
    }

    public func publishedContent(_ service: CmsPublishedContentService) async throws -> CmsConfig {
        guard let url = publishedContentURL(service),
              let request = cms.request(path: service.configPath) else { throw CmsHTTPS.Failure.invalidResponse }
        let response = try await CmsHTTPS.receive(request, maxBytes: 2 * 1024 * 1024)
        guard response.status == 200, let raw = String(data: response.data, encoding: .utf8)
        else { throw CmsHTTPS.Failure.invalidResponse }
        return try CmsParser.parseConfig(raw, origin: url.absoluteString, subscriptionId: "official-\(service.code)")
    }

    static func destinations(_ rows: [CmsNavigationRow]) -> [CmsServiceDestination] {
        var seen = Set<CmsServiceDestination>()
        return rows.compactMap(\.destination).filter { seen.insert($0).inserted }
    }

    enum Action {
        case initialize, version, navigation
    }

    func request(_ action: Action) throws -> URLRequest {
        var release = [
            URLQueryItem(name: "platform", value: "appletv"),
            URLQueryItem(name: "versionCode", value: String(versionCode))
        ]
        let request: URLRequest?
        switch action {
        case .initialize:
            release.append(URLQueryItem(name: "includeAds", value: "false"))
            request = cms.request(path: "/api/app/config/init", query: release)
        case .version:
            request = cms.request(path: "/api/app/version/check", query: release)
        case .navigation:
            request = cms.request(path: "/api/app/nav/list")
        }
        guard let request else { throw CmsHTTPS.Failure.invalidResponse }
        return request
    }

    static func decode<Value: Decodable>(_ response: (data: Data, status: Int)) throws -> Value {
        guard response.status == 200 else { throw CmsHTTPS.Failure.invalidResponse }
        let envelope = try JSONDecoder().decode(Envelope<Value>.self, from: response.data)
        return envelope.data
    }

    private struct Envelope<Value: Decodable>: Decodable {
        let data: Value

        private enum CodingKeys: String, CodingKey { case statusCode, succeeded, data, errors }

        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy: CodingKeys.self)
            let code = try fields.decode(Int.self, forKey: .statusCode)
            let succeeded = try fields.decode(Bool.self, forKey: .succeeded)
            let noErrors = try !fields.contains(.errors) || fields.decodeNil(forKey: .errors)
            guard code == 200, succeeded, noErrors else { throw CmsHTTPS.Failure.invalidResponse }
            data = try fields.decode(Value.self, forKey: .data)
        }
    }
}
