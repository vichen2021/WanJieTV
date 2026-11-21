// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

public struct CmsLibraryIdentity: Hashable, Sendable {
    public let sourceKey: String
    public let itemId: String

    public init?(sourceKey: String, itemId: String) {
        guard Self.isOpaque(sourceKey, max: 128), Self.isOpaque(itemId, max: 512) else { return nil }
        self.sourceKey = sourceKey
        self.itemId = itemId
    }

    private static func isOpaque(_ value: String, max: Int) -> Bool {
        !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            value.utf16.count <= max &&
            value.rangeOfCharacter(from: .controlCharacters) == nil &&
            !value.contains("://")
    }

    var query: [URLQueryItem] {
        [URLQueryItem(name: "sourceKey", value: sourceKey), URLQueryItem(name: "itemId", value: itemId)]
    }
}

public struct CmsLibraryPage<Row: Decodable & Sendable>: Decodable, Sendable {
    public let totalCount: Int
    public let items: [Row]
}

public struct CmsFavorite: Decodable, Identifiable, Sendable {
    public let id: UUID
    public let resourceId: UUID
    let sourceKey: String?
    let itemId: String?
    public let vodName: String?
    public let favoriteTime: String?

    public var identity: CmsLibraryIdentity? {
        guard let sourceKey, let itemId else { return nil }
        return CmsLibraryIdentity(sourceKey: sourceKey, itemId: itemId)
    }
}

public struct CmsHistoryEntry: Decodable, Identifiable, Sendable {
    public let id: UUID
    let sourceKey: String?
    let itemId: String?
    public let vodName: String?
    public let fj: String?
    public let seek: Double
    public let total: Double
    public let source: String?
    public let playTime: String?

    public var identity: CmsLibraryIdentity? {
        guard let sourceKey, let itemId else { return nil }
        return CmsLibraryIdentity(sourceKey: sourceKey, itemId: itemId)
    }

    public var progress: Double {
        guard total > 0, total.isFinite, seek.isFinite else { return 0 }
        return min(max(seek / total, 0), 1)
    }
}

public struct CmsHistoryProgress: Sendable {
    let identity: CmsLibraryIdentity
    let title: String
    let episode: String
    let source: String
    let positionMs: Int
    let durationMs: Int
    let playedAt: Date

    public init(
        identity: CmsLibraryIdentity, title: String, episode: String, source: String,
        positionMs: Int, durationMs: Int, playedAt: Date
    ) {
        self.identity = identity
        self.title = title
        self.episode = episode
        self.source = source
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.playedAt = playedAt
    }
}

struct CmsLibraryClient: Sendable {
    let cms: CmsHTTPS

    func favorites(_ access: String, offset: Int, limit: Int) async throws -> CmsLibraryPage<CmsFavorite> {
        try await get("/favorite/list", access: access, query: Self.page(offset, limit))
    }

    func isFavorite(_ access: String, identity: CmsLibraryIdentity) async throws -> Bool {
        try await get("/favorite/check", access: access, query: identity.query)
    }

    func setFavorite(_ access: String, identity: CmsLibraryIdentity, title: String, enabled: Bool) async throws -> Bool {
        let body = FavoriteChange(
            sourceKey: identity.sourceKey, itemId: identity.itemId, resourceId: nil,
            vodName: title, isFavorited: enabled
        )
        return try await changeFavorite(access, body: body)
    }

    func removeFavorite(_ access: String, favorite: CmsFavorite) async throws -> Bool {
        if let identity = favorite.identity {
            return try await setFavorite(access, identity: identity, title: favorite.vodName ?? "", enabled: false)
        }
        let body = FavoriteChange(
            sourceKey: nil, itemId: nil, resourceId: favorite.resourceId,
            vodName: nil, isFavorited: false
        )
        return try await changeFavorite(access, body: body)
    }

    private func changeFavorite(_ access: String, body: FavoriteChange) async throws -> Bool {
        let response = try await send("/favorite/toggle", method: "POST", access: access, body: JSONEncoder().encode(body))
        let result: FavoriteResult = try CmsServiceClient.decode(response)
        return result.isFavorited
    }

    func histories(_ access: String, offset: Int, limit: Int) async throws -> CmsLibraryPage<CmsHistoryEntry> {
        try await get("/history/list", access: access, query: Self.page(offset, limit))
    }

    func last(_ access: String, identity: CmsLibraryIdentity) async throws -> CmsHistoryEntry? {
        let response = try await send("/history/last", access: access, query: identity.query)
        if response.status == 204 { return nil }
        return try CmsServiceClient.decode(response)
    }

    func record(_ access: String, progress: CmsHistoryProgress) async throws {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let body = HistoryWrite(
            sourceKey: progress.identity.sourceKey, itemId: progress.identity.itemId,
            vodName: progress.title, fj: progress.episode, source: progress.source,
            seek: Double(max(0, progress.positionMs)) / 1000,
            total: Double(max(0, progress.durationMs)) / 1000,
            subTitle: progress.episode,
            playedAt: formatter.string(from: progress.playedAt)
        )
        try await write("/history/record", method: "POST", access: access, body: JSONEncoder().encode(body))
    }

    func delete(_ access: String, ids: [UUID]) async throws {
        guard !ids.isEmpty else { return }
        try await write("/history", method: "DELETE", access: access, body: JSONEncoder().encode(["ids": ids]))
    }

    func clear(_ access: String) async throws {
        try await write("/history/clear", method: "DELETE", access: access)
    }

    private func get<Value: Decodable>(_ path: String, access: String, query: [URLQueryItem]) async throws -> Value {
        try CmsServiceClient.decode(try await send(path, access: access, query: query))
    }

    private func write(_ path: String, method: String, access: String, body: Data? = nil) async throws {
        let response = try await send(path, method: method, access: access, body: body)
        if response.status != 204 {
            let _: CmsEmptyResult? = try CmsServiceClient.decode(response)
        }
    }

    private func send(
        _ path: String, method: String = "GET", access: String,
        query: [URLQueryItem]? = nil, body: Data? = nil
    ) async throws -> (data: Data, status: Int) {
        guard MemberTokens.isValidBearer(access),
              var request = cms.request(path: "/api/app/member" + path, method: method, query: query)
        else { throw MemberAccountError.unavailable }
        request.setValue("Bearer \(access)", forHTTPHeaderField: "Authorization")
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = body
        }
        let response = try await CmsHTTPS.receive(request)
        if response.status == 401 || response.status == 403 { throw MemberAccountError.unauthorized }
        if response.status == 200,
           let envelope = try? JSONDecoder().decode(ReplyCode.self, from: response.data),
           envelope.statusCode == 401 {
            throw MemberAccountError.unauthorized
        }
        return response
    }

    private static func page(_ offset: Int, _ limit: Int) -> [URLQueryItem] {
        [
            URLQueryItem(name: "skipCount", value: String(max(0, offset))),
            URLQueryItem(name: "maxResultCount", value: String(min(100, max(1, limit))))
        ]
    }

    private struct FavoriteChange: Encodable {
        let sourceKey: String?
        let itemId: String?
        let resourceId: UUID?
        let vodName: String?
        let isFavorited: Bool
        let resourceType = "vod"
    }

    private struct FavoriteResult: Decodable { let isFavorited: Bool }
    private struct ReplyCode: Decodable { let statusCode: Int }

    private struct HistoryWrite: Encodable {
        let sourceKey: String
        let itemId: String
        let vodName: String
        let fj: String
        let source: String
        let seek: Double
        let total: Double
        let subTitle: String
        let playedAt: String
    }

    private struct CmsEmptyResult: Decodable {}
}
