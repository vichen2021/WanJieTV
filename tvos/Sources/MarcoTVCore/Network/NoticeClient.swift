// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

public struct AppNotice: Identifiable, Sendable {
    public let id: UUID
    public let title: String
    public let intro: String
    public let content: String
    public let isTop: Bool
    public let creationDate: String?
}

public struct NoticeClient: Sendable {
    private static let maxResults = 10
    let request: URLRequest

    public init?(origin: String) {
        guard let cms = CmsHTTPS(origin: origin),
              let request = cms.request(
                path: "/api/app/notice/list",
                query: [URLQueryItem(name: "maxResultCount", value: String(Self.maxResults))]
              )
        else { return nil }
        self.request = request
    }

    public func list() async throws -> [AppNotice] {
        do {
            let response = try await CmsHTTPS.receive(request)
            guard (200...299).contains(response.status) else { throw Failure.invalidResponse }
            return try Self.decode(response.data)
        } catch CmsHTTPS.Failure.responseTooLarge {
            throw Failure.responseTooLarge
        }
    }

    static func decode(_ data: Data) throws -> [AppNotice] {
        guard data.count <= CmsHTTPS.maxResponseBytes else { throw Failure.responseTooLarge }
        let envelope = try JSONDecoder().decode(NoticeEnvelope.self, from: data)
        var seen = Set<UUID>()
        return envelope.items.prefix(maxResults).compactMap { item in
            guard seen.insert(item.id).inserted else { return nil }
            return AppNotice(
                id: item.id,
                title: NoticeText.plain(item.title, limit: 160),
                intro: NoticeText.plain(item.intro ?? "", limit: 480),
                content: NoticeText.plain(item.content ?? "", limit: 16_000),
                isTop: item.isTop,
                creationDate: item.creationTime.range(of: #"\A[0-9]{4}-[0-9]{2}-[0-9]{2}(?=[T ]|\z)"#, options: .regularExpression)
                    .map { String(item.creationTime[$0]) }
            )
        }
    }

    enum Failure: Error, Equatable {
        case invalidResponse
        case responseTooLarge
    }
}

private struct NoticeEnvelope: Decodable {
    let items: [Item]

    private enum CodingKeys: String, CodingKey {
        case statusCode, succeeded, data, errors
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        guard try values.decode(Int.self, forKey: .statusCode) == 200,
              try values.decode(Bool.self, forKey: .succeeded)
        else { throw NoticeClient.Failure.invalidResponse }
        if values.contains(.errors), try !values.decodeNil(forKey: .errors) {
            throw NoticeClient.Failure.invalidResponse
        }
        items = try values.decode([Item].self, forKey: .data)
    }

    struct Item: Decodable {
        let id: UUID
        let title: String
        let intro: String?
        let content: String?
        let isTop: Bool
        let isForce: Bool
        let creationTime: String
    }
}

private enum NoticeText {
    private static let entities = [
        "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": " ",
        "ndash": "–", "mdash": "—", "hellip": "…", "ldquo": "“", "rdquo": "”",
        "lsquo": "‘", "rsquo": "’", "bull": "•", "middot": "·",
    ]
    private static let entityPattern = try! NSRegularExpression(pattern: #"&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});"#)

    static func plain(_ value: String, limit: Int) -> String {
        // Flatten rich formatting without an HTML renderer or attribute expansion.
        let text = value
            .replacingOccurrences(of: #"(?is)<(script|style|head)\b[^<>]*+>.*?(?:</\1\s*>|\z)|<!--.*?(?:-->|\z)"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"(?i)<\s*(?:br\b[^<>]*+|/(?:p|div|li|h[1-6]|tr|blockquote|section)\s*)>"#, with: "\n", options: .regularExpression)
            .replacingOccurrences(of: #"(?is)</?[a-z][a-z0-9:-]*+(?:\s++(?:"[^"]*"|'[^']*'|[^<>"'])*+|/?)>"#, with: "", options: .regularExpression)
        let decoded = decodeEntities(text)
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: #"[\x00-\x08\x0B-\x1F\x7F-\x9F\u202A-\u202E\u2066-\u2069]"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"(?m)^[\t ]+|[\t ]+$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\n{3,}"#, with: "\n\n", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let excerpt = decoded.unicodeScalars.prefix(limit + 1)
        guard excerpt.count > limit else { return decoded }
        return String(String.UnicodeScalarView(excerpt.prefix(limit))) + "…"
    }

    private static func decodeEntities(_ text: String) -> String {
        var result = ""
        var cursor = text.startIndex
        for match in entityPattern.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
            guard let range = Range(match.range, in: text), let nameRange = Range(match.range(at: 1), in: text) else {
                continue
            }
            result.append(contentsOf: text[cursor..<range.lowerBound])
            let name = text[nameRange]
            if name.hasPrefix("#") {
                let hexadecimal = name.hasPrefix("#x")
                let digits = name.dropFirst(hexadecimal ? 2 : 1)
                if let codePoint = UInt32(digits, radix: hexadecimal ? 16 : 10), let scalar = UnicodeScalar(codePoint) {
                    result.unicodeScalars.append(scalar)
                }
            } else {
                result += entities[String(name)] ?? String(text[range])
            }
            cursor = range.upperBound
        }
        result.append(contentsOf: text[cursor...])
        return result
    }
}
