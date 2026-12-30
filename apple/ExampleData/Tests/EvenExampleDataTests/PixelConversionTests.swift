import XCTest
import EvenExampleData

final class PixelConversionTests: XCTestCase {
    func testPremultipliedPixelsConvertToStraightARGB() throws {
        XCTAssertEqual(try straightARGB(fromPremultipliedRGBA: Data([255, 0, 0, 255, 64, 32, 0, 128, 99, 99, 99, 0])), [0xffff0000, 0x80804000, 0])
        XCTAssertThrowsError(try straightARGB(fromPremultipliedRGBA: Data([1, 2, 3])))
    }
}
