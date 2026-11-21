// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoTVCore

final class NoticeClientTests: XCTestCase {
    func testBuildsAReadOnlyRequestFromTheConfiguredOrigin() throws {
        let client = try XCTUnwrap(NoticeClient(origin: " https://cms.example.test:8443/ "))
        XCTAssertEqual(client.request.httpMethod, "GET")
        XCTAssertEqual(client.request.url?.absoluteString, "https://cms.example.test:8443/api/app/notice/list?maxResultCount=10")
        XCTAssertNil(client.request.value(forHTTPHeaderField: "Authorization"))
    }

    func testRejectsOriginsWithOtherURLComponents() {
        let https = "https" + "://"
        for origin in [
            "", "http://cms.example.test", https, "\(https)user@cms.example.test",
            "https://cms.example.test/api", "\(https)cms.example.test?", "\(https)cms.example.test#",
            "https://cms.example.test:65536", "https://cms.example.test:", "\(https)$(SERVER_HOST)",
        ] {
            XCTAssertNil(NoticeClient(origin: origin), origin)
        }
    }

    func testDecodesTheABPEnvelopeAndPresentsPlainText() throws {
        let payload = Data(#"""
        {"statusCode":200,"succeeded":true,"errors":null,"data":[{
          "id":"c2e3a4d5-1234-5678-9abc-123456789012","title":"维护 &amp; 更新","intro":null,
          "content":"<p>今晚维护。<br>请稍候。</p><script>hidden</script><p><a href='https://cms.example.test'>说明</a>&#33;</p>",
          "isTop":true,"isForce":false,"creationTime":"2026-11-21 18:14:49"
        }]}
        """#.utf8)
        let notices = try NoticeClient.decode(payload)
        let notice = try XCTUnwrap(notices.first)
        XCTAssertEqual(notice.title, "维护 & 更新")
        XCTAssertEqual(notice.content, "今晚维护。\n请稍候。\n说明!")
        XCTAssertTrue(notice.isTop)
        XCTAssertEqual(notice.creationDate, "2026-11-21")
    }

    func testABPErrorsAreFailuresEvenWithAListPresent() {
        for payload in [
            #"{"statusCode":500,"succeeded":true,"data":[],"errors":null}"#,
            #"{"statusCode":200,"succeeded":false,"data":[],"errors":"failed"}"#,
            #"{"statusCode":200,"succeeded":true,"data":[],"errors":"failed"}"#,
            #"{"statusCode":200,"succeeded":true,"data":null,"errors":null}"#,
        ] {
            XCTAssertThrowsError(try NoticeClient.decode(Data(payload.utf8)), payload)
        }
    }

    func testEmptySuccessAndOversizedResponseAreDistinct() throws {
        let payload = Data(#"{"statusCode":200,"succeeded":true,"data":[],"errors":null}"#.utf8)
        XCTAssertTrue(try NoticeClient.decode(payload).isEmpty)
        XCTAssertThrowsError(try NoticeClient.decode(Data(repeating: 0x20, count: 256 * 1024 + 1))) {
            XCTAssertEqual($0 as? NoticeClient.Failure, .responseTooLarge)
        }
    }
}
