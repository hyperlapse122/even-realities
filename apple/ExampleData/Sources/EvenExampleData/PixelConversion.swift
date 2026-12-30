import Foundation

public enum PixelConversionError: Error { case incompleteRGBA }

/// Converts premultiplied RGBA bytes to the Rust image API's straight ARGB words.
public func straightARGB(fromPremultipliedRGBA data: Data) throws -> [UInt32] {
    guard data.count.isMultiple(of: 4) else { throw PixelConversionError.incompleteRGBA }
    let bytes = [UInt8](data)
    var result: [UInt32] = []
    result.reserveCapacity(bytes.count / 4)
    for index in stride(from: 0, to: bytes.count, by: 4) {
        let alpha = UInt32(bytes[index + 3])
        guard alpha != 0 else { result.append(0); continue }
        func channel(_ value: UInt8) -> UInt32 { min(255, (UInt32(value) * 255 + alpha / 2) / alpha) }
        result.append((alpha << 24) | (channel(bytes[index]) << 16) | (channel(bytes[index + 1]) << 8) | channel(bytes[index + 2]))
    }
    return result
}
