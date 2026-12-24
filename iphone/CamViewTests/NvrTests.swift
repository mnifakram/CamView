@testable import CamView
import XCTest

final class NvrTests: XCTestCase {
    private let nvr = Nvr(id: "n", name: "Reolink", brand: .reolink, host: "10.0.0.2", username: "admin", password: "pw", lastChannel: 4)

    private func single(_ id: String, _ channel: Int, host: String = "10.0.0.2", password: String = "pw") -> Camera {
        Camera(id: id, name: id, brand: .reolink, host: host, username: "admin", password: password, channel: channel)
    }

    private func channel(_ channel: Int, in data: CameraData) -> Camera? { data.cameras.first { $0.channel == channel } }

    func testNewNvrAddsOnlyTheChannelsThatAreOnInAGroupOfItsName() {
        let data = CameraData().saving(nvr, shownChannels: [1, 2, 4], newChannelsGroup: .namedAfterNvr, combine: false)
        XCTAssertEqual(data.groups.map(\.name), ["Reolink"])
        XCTAssertEqual(data.cameras.map(\.name), ["Reolink 1", "Reolink 2", "Reolink 4"])
        XCTAssertEqual(channel(4, in: data)?.streamUrl(.main), "rtsp://admin:pw@10.0.0.2/Preview_04_main")
        XCTAssertEqual(data.nvrs.map(\.channels), [1...4])
    }

    func testChangingTheAddressChangesEveryChannelAndNothingElse() {
        let before = CameraData().saving(nvr, shownChannels: [1, 3], newChannelsGroup: .none, combine: false)
        var moved = nvr
        moved.host = "10.0.0.7"
        moved.password = "new"
        let after = before.saving(moved, shownChannels: [1, 3], newChannelsGroup: .none, combine: false)
        XCTAssertEqual(after.cameras, before.cameras.map(moved.connect))
        XCTAssertEqual(after.cameras.map(\.host), ["10.0.0.7", "10.0.0.7"])
    }

    func testSwitchingAChannelOffHidesItAndKeepsItsNameAndPlace() {
        var renamed = CameraData().saving(nvr, shownChannels: [1, 2, 3], newChannelsGroup: .none, combine: false)
        renamed.cameras[1].name = "Gate"
        let off = renamed.saving(nvr, shownChannels: [1, 3], newChannelsGroup: .none, combine: false)
        XCTAssertEqual(off.cameras.map(\.name), ["Reolink 1", "Gate", "Reolink 3"])
        XCTAssertEqual(off.cameras.map(\.hiddenFromLive), [false, true, false])
        XCTAssertEqual(off.saving(nvr, shownChannels: [1, 2, 3], newChannelsGroup: .none, combine: false), renamed)
    }

    func testShrinkingTheRangeDeletesTheCamerasOutsideIt() {
        let data = CameraData().saving(nvr, shownChannels: [1, 2, 3, 4], newChannelsGroup: .none, combine: false)
        var smaller = nvr
        smaller.lastChannel = 2
        XCTAssertEqual(data.camerasOutsideRange(of: smaller).map(\.channel), [3, 4])
        XCTAssertEqual(data.saving(smaller, shownChannels: [1, 2, 3, 4], newChannelsGroup: .none, combine: false).cameras.map(\.channel), [1, 2])
    }

    func testAddedChannelsContinueTheNumbersOfAGroupThatUsesThem() {
        var camera = single("x", 1, host: "other")
        camera.name = "Yard 2"
        camera.groupId = "g"
        let data = CameraData(cameras: [camera], groups: [CameraGroup(id: "g", name: "Yard")])
        let added = data.saving(nvr, shownChannels: [1, 2], newChannelsGroup: .existing("g"), combine: false)
        XCTAssertEqual(added.cameras.map(\.name), ["Yard 2", "Yard 3", "Yard 4"])
        XCTAssertEqual(added.groups, data.groups)
    }

    func testCombiningTakesOverOtherEntriesOfTheSameDevice() {
        let other = Nvr(id: "m", name: "Old", brand: .reolink, host: "10.0.0.2", username: "old", firstChannel: 6, lastChannel: 7)
        var six = other.camera(channel: 6, name: "Six")
        six.hiddenFromLive = true
        let data = CameraData(cameras: [six, single("a", 2), single("far", 2, host: "10.0.0.3")], nvrs: [other])
        XCTAssertTrue(data.hasOthers(onDeviceOf: nvr))
        let combined = data.saving(nvr, shownChannels: [1, 2], newChannelsGroup: .none, combine: true)
        XCTAssertEqual(combined.nvrs.map(\.id), ["n"])
        XCTAssertEqual(combined.nvrs[0].channels, 1...6)
        XCTAssertEqual(combined.cameras.map(\.name), ["Six", "a", "far", "Reolink 1"])
        XCTAssertEqual(channel(6, in: combined)?.hiddenFromLive, true)
        XCTAssertEqual(channel(6, in: combined)?.username, "admin")
        XCTAssertNil(combined.cameras.first { $0.id == "far" }?.nvrId)
        XCTAssertFalse(combined.hasOthers(onDeviceOf: nvr))
    }

    func testConversionKeepsNamesOrderGroupsAndHiddenState() {
        var a = single("a", 5), b = single("b", 2), e = single("e", 3)
        a.groupId = "g"
        b.hiddenFromLive = true
        e.customMainUrl = "rtsp://10.0.0.2/x"
        let cameras = [a, b, single("c", 1, password: "different"), single("d", 1, host: "10.0.0.8"), e]
        let data = CameraData(cameras: cameras, groups: [CameraGroup(id: "g", name: "Yard")]).withNvrsFromSharedAddresses()
        XCTAssertEqual(data.nvrs.map(\.name), ["Reolink NVR"])
        XCTAssertEqual(data.nvrs[0].channels, 2...5)
        XCTAssertEqual(data.cameras.map { var copy = $0; copy.nvrId = nil; return copy }, cameras)
        XCTAssertEqual(data.cameras(ofNvr: data.nvrs[0].id).map(\.id), ["a", "b"])
    }

    func testMovingAChannelOutsideTheRangeWidensIt() {
        var data = CameraData().saving(nvr, shownChannels: [1], newChannelsGroup: .none, combine: false)
        data.cameras[0].channel = 9
        data.cameras[0].host = "ignored"
        let moved = data.normalized()
        XCTAssertEqual(moved.nvrs[0].channels, 1...9)
        XCTAssertEqual(moved.cameras[0].host, "10.0.0.2")
    }

    func testDeletingAnNvrDeletesItsCameras() {
        let data = CameraData(cameras: [single("far", 1, host: "x")]).saving(nvr, shownChannels: [1, 2], newChannelsGroup: .none, combine: false)
        XCTAssertEqual(data.deletingNvr("n").cameras.map(\.id), ["far"])
    }
}
