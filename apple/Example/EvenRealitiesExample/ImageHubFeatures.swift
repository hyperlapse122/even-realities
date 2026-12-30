import CoreGraphics
import ImageIO
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers
import UIKit
import EvenRealities
import EvenExampleData

private struct PreparedPhoto: Sendable {
    let width: UInt32
    let height: UInt32
    let argb: [UInt32]
    let preview: Data
}

@MainActor
final class ImageHubModel: ObservableObject {
    @Published private(set) var preview: Data?
    @Published private(set) var dimensions = ""
    @Published private(set) var processing = false
    @Published private(set) var error: String?
    private var photo: PreparedPhoto?
    private var loadGeneration: UInt64 = 0
    private var sessionID: UInt32 = 1

    func load(_ item: PhotosPickerItem) async {
        loadGeneration &+= 1
        let generation = loadGeneration
        processing = true; error = nil
        defer { if generation == loadGeneration { processing = false } }
        do {
            guard let data = try await item.loadTransferable(type: Data.self) else { throw ImageFailure.message("The selected photo could not be read.") }
            guard data.count <= 20_000_000 else { throw ImageFailure.message("Choose an image smaller than 20 MB.") }
            try Task.checkCancellation()
            let task = Task.detached(priority: .userInitiated) { try preparePhoto(data) }
            let prepared = try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
            guard !Task.isCancelled, generation == loadGeneration else { return }
            photo = prepared; preview = prepared.preview
            dimensions = "\(prepared.width) × \(prepared.height)"
        } catch {
            guard !Task.isCancelled, generation == loadGeneration else { return }
            self.error = error.localizedDescription
        }
    }

    func sendPhoto(title: String, client: EvenRealitiesClient) async {
        guard let photo else { error = "Choose an image first."; return }
        processing = true; error = nil
        let session = nextSession()
        do {
            let task = Task.detached(priority: .userInitiated) { () throws -> String in
                let fields: [String: Any] = ["title": title, "sessionId": session, "width": photo.width, "height": photo.height, "argb": photo.argb]
                let bytes = try JSONSerialization.data(withJSONObject: fields)
                guard let text = String(data: bytes, encoding: .utf8) else { throw ImageFailure.message("Could not encode the image.") }
                return text
            }
            let payload = try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
            guard !Task.isCancelled else { processing = false; return }
            client.performAction("action.glassapps.g2-even-hub-show-bitmap", payload: payload)
            error = client.error; processing = false
        } catch { self.error = error.localizedDescription; processing = false }
    }

    func send(_ action: String, fields: [String: Any], client: EvenRealitiesClient) {
        var values = fields; values["sessionId"] = nextSession()
        guard let data = try? JSONSerialization.data(withJSONObject: values), let payload = String(data: data, encoding: .utf8) else { error = "Could not encode the request."; return }
        client.performAction(action, payload: payload)
        error = client.error
    }

    private func nextSession() -> UInt32 { sessionID = sessionID == UInt32.max ? 1 : sessionID + 1; return sessionID }
}

private enum ImageFailure: LocalizedError {
    case message(String)
    var errorDescription: String? { if case .message(let value) = self { return value }; return nil }
}

private func preparePhoto(_ data: Data) throws -> PreparedPhoto {
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 576] as CFDictionary),
          image.width > 0, image.height > 0, image.width <= 576, image.height <= 576 else { throw ImageFailure.message("This image format is not supported.") }
    try Task.checkCancellation()
    var rgba = [UInt8](repeating: 0, count: image.width * image.height * 4)
    let drawn = rgba.withUnsafeMutableBytes { buffer -> Bool in
        guard let context = CGContext(data: buffer.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue) else { return false }
        context.translateBy(x: 0, y: CGFloat(image.height)); context.scaleBy(x: 1, y: -1)
        context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        return true
    }
    guard drawn else { throw ImageFailure.message("The photo could not be decoded.") }
    let preview = NSMutableData()
    guard let destination = CGImageDestinationCreateWithData(preview, UTType.png.identifier as CFString, 1, nil) else { throw ImageFailure.message("Could not prepare the preview.") }
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { throw ImageFailure.message("Could not prepare the preview.") }
    return PreparedPhoto(width: UInt32(image.width), height: UInt32(image.height), argb: try straightARGB(fromPremultipliedRGBA: Data(rgba)), preview: preview as Data)
}

struct ImageHubSection: View {
    @ObservedObject var model: ImageHubModel
    @ObservedObject var client: EvenRealitiesClient
    @State private var selection: PhotosPickerItem?
    @State private var title = "EvenRealities"
    @State private var pageText = ""
    @State private var interval = 200
    @State private var menu = "Translate\nNotes\nQuicklist\nEven AI"
    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }

    var body: some View {
        Section("EvenHub image") {
            TextField("Page title", text: $title)
            // A modifier on a section that is still off the screen would not run, so the picker loads the photo itself.
            PhotosPicker("Choose photo", selection: Binding(get: { selection }, set: { item in
                selection = item
                if let item { Task { await model.load(item) } }
            }), matching: .images).accessibilityIdentifier("image-hub-choose")
            if let bytes = model.preview, let image = UIImage(data: bytes) {
                Image(uiImage: image).resizable().scaledToFit().frame(maxHeight: 180).accessibilityLabel("Selected photo")
                Text(model.dimensions).font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("image-hub-size")
            }
            if model.processing { ProgressView("Preparing image…") }
            if client.snapshot.hubImageActive {
                LabeledContent("Acknowledged fragments", value: "\(client.snapshot.hubFragmentsSent) / \(client.snapshot.hubFragmentsTotal)")
                LabeledContent("Acknowledged image bytes", value: "\(client.snapshot.hubBytesSent)")
                Button("Cancel image transfer", role: .destructive) { client.performAction("action.glassapps.g2-even-hub-cancel-image") }
            } else if client.snapshot.hubPageOpen { Text("EvenHub page open (device acknowledged).") }
            Button("Show selected photo on glasses") { Task { await model.sendPhoto(title: title, client: client) } }
                .disabled(model.preview == nil || model.processing || client.snapshot.hubImageActive || !ready).accessibilityIdentifier("action-glassapps-g2-even-hub-show-bitmap")
            ActionConstraint(id: "action.glassapps.g2-even-hub-show-bitmap")
            Button("Show sample image") { model.send("action.glassapps.g2-even-hub-show-sample-image", fields: ["title": title], client: client) }
                .disabled(model.processing || client.snapshot.hubImageActive || !ready).accessibilityIdentifier("action-glassapps-g2-even-hub-show-sample-image")
            Button("Rebuild image page") { model.send("action.glassapps.g2-even-hub-rebuild-image", fields: ["title": title], client: client) }
                .disabled(model.processing || client.snapshot.hubImageActive || !client.snapshot.hubPageOpen || !ready).accessibilityIdentifier("action-glassapps-g2-even-hub-rebuild-image")
            HubReport(live: client.hubLiveReport, image: client.hubImageReport)
            if let error = model.error ?? client.snapshot.hubError ?? client.error { Text(error).foregroundStyle(.red) }
            Text("Selected photos stay on this phone unless you send them. A request is not proof that the glasses displayed it.").font(.footnote).foregroundStyle(.secondary)
        }
        Section("EvenHub text page") {
            TextField("Page text", text: $pageText, axis: .vertical).lineLimit(2...6)
            Button("Show text page") { model.send("action.console.g2-even-hub-show", fields: ["title": title, "body": pageText], client: client) }
                .disabled(!ready || client.snapshot.hubImageActive).accessibilityIdentifier("action-console-g2-even-hub-show")
            Button("Close page") { model.send("action.console.g2-even-hub-close", fields: [:], client: client) }
                .disabled(!ready).accessibilityIdentifier("action-console-g2-even-hub-close")
        }
        Section("Motion") {
            Stepper("Reading interval: \(interval) ms", value: $interval, in: 100...1000, step: 100)
            Button("Turn motion on") { model.send("action.glassapps.g2-even-hub-set-imu", fields: ["enabled": true, "intervalMs": interval], client: client) }
                .disabled(!ready).accessibilityIdentifier("action-glassapps-g2-even-hub-set-imu")
            Button("Turn motion off") { model.send("action.glassapps.g2-even-hub-set-imu", fields: ["enabled": false, "intervalMs": interval], client: client) }
                .disabled(!ready).accessibilityIdentifier("action-glassapps-g2-even-hub-set-imu-off")
        }
        Section("EvenHub menu") {
            TextField("Items, one per line", text: $menu, axis: .vertical).lineLimit(2...10)
            Button("Show menu on glasses") {
                let names = menu.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }.prefix(10)
                let items = names.enumerated().map { ["name": $0.element, "itemId": $0.offset + 1] as [String: Any] }
                model.send("action.glassapps.g2-even-hub-show-menu", fields: ["title": String(title.prefix(14)), "items": items], client: client)
            }.disabled(model.processing || client.snapshot.hubImageActive || !ready).accessibilityIdentifier("action-glassapps-g2-even-hub-show-menu")
        }
    }
}
