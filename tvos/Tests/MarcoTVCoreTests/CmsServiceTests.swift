// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoTVCore

final class CmsServiceTests: XCTestCase {
    func testAppleTVStartupAndVersionRequestsNeverRequestAds() throws {
        let client = try XCTUnwrap(CmsServiceClient(origin: "https://cms.example.test", versionCode: 27))
        let request = try client.request(.initialize)
        XCTAssertEqual(request.url?.path, "/api/app/config/init")
        let query = URLComponents(url: try XCTUnwrap(request.url), resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query, [
            URLQueryItem(name: "platform", value: "appletv"),
            URLQueryItem(name: "versionCode", value: "27"),
            URLQueryItem(name: "includeAds", value: "false")
        ])
        XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(try client.request(.navigation).url?.path, "/api/app/nav/list")
        XCTAssertEqual(try client.request(.version).url?.path, "/api/app/version/check")
    }

    func testNavigationOnlyResolvesKnownInternalPagePairs() throws {
        let payload = Data(#"""
        {"statusCode":200,"succeeded":true,"data":[
          {"action":"Page","code":"favorite","url":"/user/favorite"},
          {"action":0,"code":"feedback","url":"/user/feedback"},
          {"action":0,"code":"history","url":"https://example.test/user/history"},
          {"action":2,"code":"history","url":"/user/history"},
          {"action":"Browser","code":"download","url":"/user/download"},
          {"action":"page","code":"history","url":"/user/history"},
          {"action":0,"code":"favorite","url":"/user/favorite"},
          {"action":0,"code":"history","url":"/user/history?next=/"},
          {"action":4,"code":"help","extra":"<script>alert(1)</script>"}
        ]}
        """#.utf8)
        let rows: [CmsNavigationRow] = try CmsServiceClient.decode((payload, 200))
        XCTAssertEqual(CmsServiceClient.destinations(rows), [.favorites, .feedback, .history])
    }

    func testBrowserDestinationIsValidatedAndOnlyPublishedUpdateOpens() throws {
        let client = try XCTUnwrap(CmsServiceClient(origin: "https://cms.example.test", versionCode: 27))
        for text in ["http://cms.example.test/page", "https://external.example.test/release",
                     "https://user@cms.example.test/page", "https://cms.example.test\\@external.example.test",
                     "https://cms.example.test:444/download", "javascript:noop()"] {
            XCTAssertNil(client.browserPage(try version(text)), text)
        }
        XCTAssertEqual(client.browserPage(try version("https://cms.example.test/releases/appletv"))?.path, "/releases/appletv")
        XCTAssertNil(client.browserPage(try version("https://cms.example.test/releases/appletv", update: false)))
    }

    func testOfficialContentIsRestrictedToTheIssuedCMSPath() throws {
        let client = try XCTUnwrap(CmsServiceClient(origin: "https://cms.example.test", versionCode: 27))
        func service(_ path: String) throws -> CmsPublishedContentService {
            try JSONDecoder().decode(
                CmsPublishedContentService.self,
                from: JSONSerialization.data(withJSONObject: ["code": "otv", "configPath": path])
            )
        }
        XCTAssertEqual(client.publishedContentURL(try service("/api/app/tvbox/otv/config"))?.host, "cms.example.test")
        XCTAssertNil(client.publishedContentURL(try service("https://example.test/api/app/tvbox/otv/config")))
        XCTAssertNil(client.publishedContentURL(try service("/api/app/tvbox/other/config")))
    }

    func testOpaqueLibraryIdentityPreservesPlusAndLegacyRowsRemainUnmapped() throws {
        let cms = try XCTUnwrap(CmsHTTPS(origin: "https://cms.example.test"))
        let identity = try XCTUnwrap(CmsLibraryIdentity(sourceKey: "video+main", itemId: "movie+part#1"))
        let request = try XCTUnwrap(cms.request(path: "/api/app/member/history/last", query: identity.query))
        XCTAssertTrue(try XCTUnwrap(request.url?.absoluteString).contains("sourceKey=video%2Bmain"))
        XCTAssertTrue(try XCTUnwrap(request.url?.absoluteString).contains("itemId=movie%2Bpart%231"))
        XCTAssertNil(CmsLibraryIdentity(sourceKey: "video", itemId: "https://media.example.test/title"))

        let payload = Data(#"""
        {"statusCode":200,"succeeded":true,"data":{"totalCount":2,"items":[
          {"id":"9bd33232-4288-4e66-b9c3-bdf2eca11f16","sourceKey":"video+main","itemId":"movie+part#1","seek":15.5,"total":120},
          {"id":"a1bf218b-4573-4ddb-bba5-a0013528858d","vodId":"0f618017-345e-431e-b169-aac198b7f368","seek":15,"total":120}
        ]}}
        """#.utf8)
        let page: CmsLibraryPage<CmsHistoryEntry> = try CmsServiceClient.decode((payload, 200))
        XCTAssertEqual(page.totalCount, 2)
        XCTAssertEqual(page.items.first?.identity, identity)
        XCTAssertNil(page.items.last?.identity)
    }

    private func version(_ url: String, update: Bool = true) throws -> CmsServiceVersion {
        let data = try JSONSerialization.data(withJSONObject: [
            "hasUpdate": update,
            "browserDownloadUrl": url,
            "isForce": false,
            "versionCode": 28
        ])
        return try JSONDecoder().decode(CmsServiceVersion.self, from: data)
    }
}
