// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

struct CmsHTTPS: Sendable {
    static let maxResponseBytes = 256 * 1024
    static let requestTimeout: TimeInterval = 10
    private let origin: URLComponents

    init?(origin: String) {
        let value = origin.trimmingCharacters(in: .whitespacesAndNewlines)
        let hostname = #"[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"#
        let authority = #"(?:\#(hostname)(?:\.\#(hostname))*\.?|\[[0-9A-Fa-f:.]+\])(?::[0-9]{1,5})?"#
        guard value.utf8.count <= 1024,
              value.range(of: #"\A(?i:https)://\#(authority)/?\z"#, options: .regularExpression) != nil,
              var components = URLComponents(string: value),
              let host = components.percentEncodedHost, !host.isEmpty,
              components.port.map({ (1...65535).contains($0) }) ?? true
        else { return nil }

        components.scheme = "https"
        components.percentEncodedHost = host.lowercased()
        components.path = ""
        if components.port == 443 { components.port = nil }
        guard components.url != nil else { return nil }
        self.origin = components
    }

    var identifier: String { origin.string ?? "" }

    func request(path: String, method: String = "GET", query: [URLQueryItem]? = nil) -> URLRequest? {
        var components = origin
        components.path = path
        components.queryItems = query
        components.percentEncodedQuery = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = components.url else { return nil }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: Self.requestTimeout)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        return request
    }

    static func receive(_ request: URLRequest, maxBytes: Int = maxResponseBytes) async throws -> (data: Data, status: Int) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = requestTimeout
        configuration.timeoutIntervalForResource = 15
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        let session = URLSession(configuration: configuration, delegate: RejectRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }

        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse else { throw Failure.invalidResponse }
        guard (200...299).contains(http.statusCode) else { return (Data(), http.statusCode) }
        guard http.expectedContentLength <= Int64(maxBytes) else { throw Failure.responseTooLarge }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maxBytes else { throw Failure.responseTooLarge }
            data.append(byte)
        }
        try Task.checkCancellation()
        return (data, http.statusCode)
    }

    enum Failure: Error {
        case invalidResponse
        case responseTooLarge
    }
}

private final class RejectRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
