@testable import CamView
import XCTest

final class CameraUrlTests: XCTestCase {
    func testReolinkPresetUsesTwoDigitChannelAndCredentials() {
        let camera = Camera(name: "Gate", brand: .reolink, host: "192.168.1.10", username: "admin", password: "p@ss:W0rd#1", channel: 3)
        XCTAssertEqual(camera.streamUrl(.main), "rtsp://admin:p%40ss%3AW0rd%231@192.168.1.10/Preview_03_main")
        XCTAssertEqual(camera.streamUrl(.sub), "rtsp://admin:p%40ss%3AW0rd%231@192.168.1.10/Preview_03_sub")
    }

    func testDahuaPresetUsesOnvifMode() {
        let camera = Camera(name: "Yard", brand: .dahua, host: "10.0.0.5", port: 5544, channel: 2)
        XCTAssertEqual(camera.streamUrl(.sub), "rtsp://10.0.0.5:5544/cam/realmonitor?channel=2&subtype=1&unicast=true&proto=Onvif")
    }

    func testHikvisionPreset() {
        let camera = Camera(name: "Door", brand: .hikvision, host: "cam.example.com", channel: 4)
        XCTAssertEqual(camera.streamUrl(.main), "rtsp://cam.example.com/Streaming/Channels/401")
        XCTAssertEqual(camera.streamUrl(.sub), "rtsp://cam.example.com/Streaming/Channels/402")
    }

    func testCustomUrlOverridesPresetAndGetsCredentials() {
        let camera = Camera(name: "X", brand: .reolink, host: "192.168.1.10", username: "u", password: "p", customMainUrl: " rtsp://192.168.1.10/h264Preview_01_main ")
        XCTAssertEqual(camera.streamUrl(.main), "rtsp://u:p@192.168.1.10/h264Preview_01_main")
        XCTAssertEqual(camera.streamUrl(.sub), "rtsp://u:p@192.168.1.10/Preview_01_sub")
    }

    func testCustomCameraFallsBackToItsOnlyStream() {
        let camera = Camera(name: "X", brand: .custom, customMainUrl: "rtsp://h/live")
        XCTAssertNil(camera.streamUrl(.sub))
        XCTAssertEqual(camera.resolveStream(.sub), .main)
        XCTAssertNil(Camera(name: "Y", brand: .custom).resolveStream(.main))
    }

    func testIpv6HostIsBracketed() {
        XCTAssertEqual(RtspUrl.build(host: "fe80::1", port: 554, pathAndQuery: "live", username: "", password: ""), "rtsp://[fe80::1]/live")
    }

    func testParseTakesTheLastAtSignAndDecodes() {
        let parsed = RtspUrl.parse("rtsp://admin:p@ss@192.168.1.10:554/stream")
        XCTAssertEqual(parsed, RtspUrl.Parsed(url: "rtsp://192.168.1.10:554/stream", username: "admin", password: "p@ss"))
        XCTAssertEqual(RtspUrl.parse("rtsp://a%20b:c%3Ad@h/x").password, "c:d")
        XCTAssertEqual(RtspUrl.parse("rtsp://h/x").username, "")
    }

    func testRedactHidesThePassword() {
        XCTAssertEqual(RtspUrl.redact("rtsp://admin:secret@h/x"), "rtsp://admin:****@h/x")
        XCTAssertEqual(RtspUrl.redact("rtsp://h/x"), "rtsp://h/x")
    }

    func testPercentEncodingRoundTripsUnicode() {
        let password = "pässwörd/€"
        XCTAssertEqual(RtspUrl.percentDecode(RtspUrl.percentEncode(password)), password)
        XCTAssertEqual(RtspUrl.percentEncode("a-b_c.d~"), "a-b_c.d~")
    }

    func testIsRtsp() {
        XCTAssertTrue(RtspUrl.isRtsp("rtsp://h/x"))
        XCTAssertTrue(RtspUrl.isRtsp("RTSPS://h"))
        XCTAssertFalse(RtspUrl.isRtsp("rtsp://"))
        XCTAssertFalse(RtspUrl.isRtsp("http://h"))
    }

    func testNextChannelCopyKeepsLogin() {
        let camera = Camera(name: "A 1", brand: .reolink, host: "h", username: "u", password: "p", channel: 1)
        let next = camera.forNextChannel(name: "A 2")
        XCTAssertEqual(next?.channel, 2)
        XCTAssertEqual(next?.password, "p")
        XCTAssertNotEqual(next?.id, camera.id)
        XCTAssertNil(Camera(name: "c", brand: .reolink, host: "h", channel: 64).forNextChannel(name: "x"))
        XCTAssertNil(Camera(name: "c", brand: .custom, customMainUrl: "rtsp://h/x").forNextChannel(name: "x"))
    }
}

final class HostAddressTests: XCTestCase {
    func testIpv4() {
        XCTAssertTrue(HostAddress.isIpv4("192.168.1.64"))
        XCTAssertTrue(HostAddress.isIpv4("0.0.0.0"))
        XCTAssertFalse(HostAddress.isIpv4("256.1.1.1"))
        XCTAssertFalse(HostAddress.isIpv4("01.1.1.1"))
        XCTAssertFalse(HostAddress.isIpv4("1.1.1"))
        XCTAssertFalse(HostAddress.isIpv4("1.1.1."))
        XCTAssertFalse(HostAddress.isIpv4("a.b.c.d"))
    }

    func testNeedsLetters() {
        XCTAssertFalse(HostAddress.needsLetters("192.168.1.6"))
        XCTAssertTrue(HostAddress.needsLetters("cam.example.com"))
    }
}

final class GroupsAndNamingTests: XCTestCase {
    private let admin = CameraGroup(id: "g1", name: "Administration")
    private let yard = CameraGroup(id: "g2", name: "Yard", hiddenFromLive: true)

    func testOrderIsGroupByGroupThenUngrouped() {
        let cameras = [
            Camera(id: "a", name: "a", brand: .custom),
            Camera(id: "b", name: "b", brand: .custom, groupId: "g2"),
            Camera(id: "c", name: "c", brand: .custom, groupId: "g1"),
            Camera(id: "d", name: "d", brand: .custom, groupId: "gone"),
        ]
        XCTAssertEqual(orderByGroup(cameras, [admin, yard]).map(\.id), ["c", "b", "a", "d"])
    }

    func testLiveViewSkipsHiddenCamerasAndHiddenGroups() {
        let cameras = [
            Camera(id: "a", name: "a", brand: .custom, groupId: "g1"),
            Camera(id: "b", name: "b", brand: .custom, groupId: "g1", hiddenFromLive: true),
            Camera(id: "c", name: "c", brand: .custom, groupId: "g2"),
            Camera(id: "d", name: "d", brand: .custom),
        ]
        XCTAssertEqual(camerasForLiveView(cameras, [admin, yard]).map(\.id), ["a", "d"])
    }

    func testAutomaticNames() {
        XCTAssertEqual(CameraNaming.automaticNumber("Administration 12", groupName: "Administration"), 12)
        XCTAssertNil(CameraNaming.automaticNumber("Administration 012", groupName: "Administration"))
        XCTAssertNil(CameraNaming.automaticNumber("Administration", groupName: "Administration"))
        XCTAssertNil(CameraNaming.automaticNumber("Front door", groupName: "Administration"))
        XCTAssertEqual(CameraNaming.nextName(groupName: "Yard", existingNames: ["Yard 1", "Yard 4", "Gate"]), "Yard 5")
        XCTAssertEqual(CameraNaming.nextName(groupName: "Yard", existingNames: []), "Yard 1")
    }
}

final class LayoutTests: XCTestCase {
    func testEveryLayoutCoversTheAreaWithoutOverlap() {
        for layout in LayoutCatalog.all {
            let area = layout.cells.reduce(0) { $0 + $1.width * $1.height }
            if layout.id == "2+1" {
                // Two big tiles over a centred small one: the bottom corners stay empty, as on NVRs.
                XCTAssertLessThan(area, 1)
            } else {
                XCTAssertEqual(area, 1, accuracy: 0.0001, layout.id)
            }
            for (i, a) in layout.cells.enumerated() {
                for b in layout.cells.dropFirst(i + 1) {
                    let overlaps = a.left < b.right - 0.0001 && b.left < a.right - 0.0001 && a.top < b.bottom - 0.0001 && b.top < a.bottom - 0.0001
                    XCTAssertFalse(overlaps, layout.id)
                }
            }
        }
    }

    func testTileCountsAndIdsMatchTheTvApp() {
        let sizes = Dictionary(uniqueKeysWithValues: LayoutCatalog.all.map { ($0.id, $0.size) })
        XCTAssertEqual(sizes, ["1": 1, "1x2": 2, "1+2": 3, "2+1": 3, "2x2": 4, "1+5": 6, "1+7": 8, "2x4": 8, "3x3": 9, "2+8": 10, "1+12": 13, "4x4": 16])
        XCTAssertEqual(LayoutCatalog.byId("nope").id, "2x2")
    }

    func testBigTilesComeFirst() {
        let layout = LayoutCatalog.byId("1+5")
        XCTAssertEqual(layout.cells[0].width, 2.0 / 3, accuracy: 0.0001)
        XCTAssertEqual(layout.cells[1].width, 1.0 / 3, accuracy: 0.0001)
    }

    func testPaging() {
        XCTAssertEqual(Paging.pageCount(cameraCount: 0, tilesPerPage: 4), 1)
        XCTAssertEqual(Paging.pageCount(cameraCount: 9, tilesPerPage: 4), 3)
        XCTAssertEqual(Paging.clampPage(7, cameraCount: 9, tilesPerPage: 4), 2)
        XCTAssertEqual(Paging.clampPage(-1, cameraCount: 9, tilesPerPage: 4), 0)
        XCTAssertEqual(Paging.firstIndex(page: 2, tilesPerPage: 4), 8)
    }
}

final class QualityAndFailureTests: XCTestCase {
    func testStreamChoice() {
        XCTAssertEqual(QualityMode.fluent.preferredStream(tilesOnScreen: 1), .sub)
        XCTAssertEqual(QualityMode.balanced.preferredStream(tilesOnScreen: 1), .main)
        XCTAssertEqual(QualityMode.balanced.preferredStream(tilesOnScreen: 4), .sub)
        XCTAssertEqual(QualityMode.clear.preferredStream(tilesOnScreen: 16), .main)
        XCTAssertEqual(QualityMode.fromId("bogus"), .balanced)
    }

    func testRtspStatusCodes() {
        XCTAssertEqual(StreamFailure.fromRtspStatus(401).kind, .auth)
        XCTAssertEqual(StreamFailure.fromRtspStatus(403).kind, .auth)
        XCTAssertEqual(StreamFailure.fromRtspStatus(404).kind, .notFound)
        XCTAssertEqual(StreamFailure.fromRtspStatus(453).kind, .busy)
        XCTAssertEqual(StreamFailure.fromRtspStatus(500).message, "Camera error 500")
        XCTAssertTrue(StreamFailure(kind: .auth).stopsRetrying)
        XCTAssertFalse(StreamFailure(kind: .unreachable).stopsRetrying)
    }

    func testNoPicture() {
        XCTAssertEqual(StreamFailure.noPicture(wasPlaying: true, hasEverPlayed: true, isNvrChannel: true, mediaArrived: true), .stalled)
        XCTAssertEqual(StreamFailure.noPicture(wasPlaying: false, hasEverPlayed: false, isNvrChannel: true, mediaArrived: true), .slow)
        XCTAssertEqual(StreamFailure.noPicture(wasPlaying: false, hasEverPlayed: false, isNvrChannel: true, mediaArrived: false), .emptyChannel)
        XCTAssertEqual(StreamFailure.noPicture(wasPlaying: false, hasEverPlayed: true, isNvrChannel: true, mediaArrived: false), .noVideo)
        XCTAssertEqual(StreamFailure.noPicture(wasPlaying: false, hasEverPlayed: false, isNvrChannel: false, mediaArrived: false), .noVideo)
    }
}
