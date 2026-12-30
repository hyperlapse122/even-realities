import XCTest
import EvenExampleData

final class SpeechPCMTests: XCTestCase {
    func testAudibilityUsesPCM16LittleEndianAndMinimumSampleCount() {
        XCTAssertFalse(hasAudiblePCM16(Data()))
        XCTAssertFalse(hasAudiblePCM16(Data(repeating: 0, count: 320)))
        XCTAssertFalse(hasAudiblePCM16(Data(Array(repeating: [UInt8(0x00), 0x01], count: 159).flatMap { $0 })))
        XCTAssertTrue(hasAudiblePCM16(Data(Array(repeating: [UInt8(0x00), 0x01], count: 160).flatMap { $0 })))
        XCTAssertTrue(hasAudiblePCM16(Data(Array(repeating: [UInt8(0x00), 0xff], count: 160).flatMap { $0 })))
    }
}
