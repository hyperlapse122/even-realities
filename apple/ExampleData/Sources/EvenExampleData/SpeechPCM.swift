import Foundation

/// Original Even AI minimum for a recording eligible for transcription.
public func hasAudiblePCM16(_ pcm: Data, threshold: Int = 256, minimumSamples: Int = 160) -> Bool {
    var audible = 0
    let bytes = [UInt8](pcm)
    for index in stride(from: 0, to: bytes.count - (bytes.count % 2), by: 2) {
        let bits = UInt16(bytes[index]) | (UInt16(bytes[index + 1]) << 8)
        if abs(Int(Int16(bitPattern: bits))) >= threshold { audible += 1 }
        if audible >= minimumSamples { return true }
    }
    return false
}
