import Accelerate
import CoreGraphics
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers
import Vision

private enum DetectorError: LocalizedError {
    case usage
    case partialFrame(Int, Int)
    case invalidImage
    case cannotWriteDemo(String)
    case unsupportedVehicleClassifier

    var errorDescription: String? {
        switch self {
        case .usage:
            return "Usage: detect-markings WIDTH HEIGHT [--classify] [--visual] [--accurate] or detect-markings --demo-images DIRECTORY"
        case let .partialFrame(count, expected):
            return "Truncated RGB24 frame: read \(count) of \(expected) bytes."
        case .invalidImage:
            return "Could not create an RGB24 image from the input frame."
        case let .cannotWriteDemo(name):
            return "Could not write demo image \(name)."
        case .unsupportedVehicleClassifier:
            return "Apple Vision did not report any supported vehicle classifications."
        }
    }
}

private struct Hit: Encodable {
    let text: String?
    let confidence: Float
    let x: CGFloat
    let y: CGFloat
    let w: CGFloat
    let h: CGFloat
    let vehicleConfidence: Float?

    enum CodingKeys: String, CodingKey {
        case text, confidence, x, y, w, h
        case vehicleConfidence = "vehicle_confidence"
    }
}

private struct Detection: Encodable {
    let hits: [Hit]
}

private final class MarkingDetector {
    private let markings: NSRegularExpression
    private let textRequest = VNRecognizeTextRequest()
    private let vehicleRequest: VNClassifyImageRequest?
    private let vehicleIdentifiers: Set<String>
    private let useVehicleContext: Bool
    private let useVisualFallback: Bool

    init(classify: Bool, visual: Bool, accurate: Bool) throws {
        markings = try NSRegularExpression(
            pattern: #"\b(?:POLICE|SHERIFF|STATE[\s-]+TROOPER|HIGHWAY[\s-]+PATROL)\b"#,
            options: .caseInsensitive
        )
        textRequest.recognitionLevel = accurate ? .accurate : .fast
        textRequest.recognitionLanguages = ["en-US"]
        textRequest.usesLanguageCorrection = false
        textRequest.minimumTextHeight = 0.015

        useVehicleContext = classify
        useVisualFallback = visual
        if classify || visual {
            let request = VNClassifyImageRequest()
            let vehicleLabels: Set<String> = [
                "automobile", "car", "engine_vehicle", "police_car", "semi_truck",
                "sportscar", "suv", "truck", "van", "vehicle",
            ]
            let supported = Set(try request.supportedIdentifiers())
            vehicleIdentifiers = vehicleLabels.intersection(supported)
            guard (!classify || !vehicleIdentifiers.isEmpty), (!visual || supported.contains("police_car"))
            else { throw DetectorError.unsupportedVehicleClassifier }
            vehicleRequest = request
        } else {
            vehicleIdentifiers = []
            vehicleRequest = nil
        }
    }

    func inspect(_ image: CGImage) throws -> Detection {
        try VNImageRequestHandler(cgImage: image).perform([textRequest])
        var hits: [Hit] = []
        for observation in textRequest.results ?? [] {
            guard let candidate = observation.topCandidates(1).first else { continue }
            let line = candidate.string
            for match in markings.matches(in: line, range: NSRange(line.startIndex..., in: line)) {
                guard let range = Range(match.range, in: line) else { continue }
                let bounds = (try? candidate.boundingBox(for: range))?.boundingBox ?? observation.boundingBox
                let text = line[range].uppercased().split { $0.isWhitespace || $0 == "-" }.joined(separator: " ")
                hits.append(Hit(
                    text: text,
                    confidence: candidate.confidence,
                    x: bounds.minX,
                    y: 1 - bounds.maxY,
                    w: bounds.width,
                    h: bounds.height,
                    vehicleConfidence: try vehicleConfidence(around: bounds, in: image)
                ))
            }
        }
        if hits.isEmpty, useVisualFallback, let vehicleRequest {
            try VNImageRequestHandler(cgImage: image).perform([vehicleRequest])
            if let score = vehicleRequest.results?.first(where: { $0.identifier == "police_car" })?.confidence,
               score >= 0.65 {
                // Scene classification provides a view direction but no precise location within it.
                hits.append(Hit(text: nil, confidence: score, x: 0, y: 0, w: 1, h: 1,
                                vehicleConfidence: score))
            }
        }
        return Detection(hits: hits)
    }

    private func vehicleConfidence(around textBounds: CGRect, in image: CGImage) throws -> Float? {
        guard useVehicleContext, let vehicleRequest else { return nil }
        let cropWidth = max(0.20, textBounds.width * 3)
        let cropHeight = max(0.18, textBounds.height * 6)
        let imageBounds = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        let cropBounds = CGRect(
            x: (textBounds.midX - cropWidth / 2) * imageBounds.width,
            y: (1 - textBounds.midY - cropHeight / 2) * imageBounds.height,
            width: cropWidth * imageBounds.width,
            height: cropHeight * imageBounds.height
        ).integral.intersection(imageBounds)
        guard let crop = image.cropping(to: cropBounds) else { return 0 }
        try VNImageRequestHandler(cgImage: crop).perform([vehicleRequest])
        return vehicleRequest.results?
            .filter { vehicleIdentifiers.contains($0.identifier) }
            .map(\.confidence)
            .max() ?? 0
    }
}

private func readFrame(byteCount: Int, from input: FileHandle) throws -> Data? {
    guard var frame = try input.read(upToCount: byteCount), !frame.isEmpty else { return nil }
    while frame.count < byteCount {
        guard let chunk = try input.read(upToCount: byteCount - frame.count), !chunk.isEmpty else {
            throw DetectorError.partialFrame(frame.count, byteCount)
        }
        frame.append(chunk)
    }
    return frame
}

private func makeImage(_ frame: Data, width: Int, height: Int) throws -> CGImage {
    var bgra = Data(count: width * height * 4)
    let conversion = bgra.withUnsafeMutableBytes { destination in
        frame.withUnsafeBytes { source in
            var input = vImage_Buffer(
                data: UnsafeMutableRawPointer(mutating: source.baseAddress),
                height: vImagePixelCount(height), width: vImagePixelCount(width), rowBytes: width * 3
            )
            var output = vImage_Buffer(
                data: destination.baseAddress,
                height: vImagePixelCount(height), width: vImagePixelCount(width), rowBytes: width * 4
            )
            return vImageConvert_RGB888toBGRA8888(&input, nil, 255, &output, false, 0)
        }
    }
    let bitmapInfo: CGBitmapInfo = [
        .byteOrder32Little, CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedFirst.rawValue),
    ]
    guard conversion == kvImageNoError, let provider = CGDataProvider(data: bgra as CFData),
        let image = CGImage(
            width: width,
            height: height,
            bitsPerComponent: 8,
            bitsPerPixel: 32,
            bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: bitmapInfo,
            provider: provider,
            decode: nil,
            shouldInterpolate: false,
            intent: .defaultIntent
        ) else { throw DetectorError.invalidImage }
    return image
}

private func writeDemoImages(to directory: URL) throws {
    let font = CTFontCreateWithName("Helvetica-Bold" as CFString, 55, nil)
    for (name, lettering) in [("plain.png", ""), ("marked.png", "POLICE")] {
        guard let context = CGContext(
            data: nil, width: 640, height: 360, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { throw DetectorError.cannotWriteDemo(name) }

        context.setFillColor(red: 0.77, green: 0.83, blue: 0.88, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: 640, height: 360))
        context.setFillColor(red: 0.32, green: 0.35, blue: 0.38, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: 640, height: 143))
        context.setFillColor(red: 0.96, green: 0.90, blue: 0.69, alpha: 1)
        context.fill(CGRect(x: 0, y: 43, width: 640, height: 4))

        context.setFillColor(red: 0.13, green: 0.20, blue: 0.29, alpha: 1)
        context.addLines(between: [
            CGPoint(x: 136, y: 195), CGPoint(x: 209, y: 275), CGPoint(x: 390, y: 275),
            CGPoint(x: 481, y: 195),
        ])
        context.fillPath()
        context.addPath(CGPath(
            roundedRect: CGRect(x: 76, y: 116, width: 488, height: 106),
            cornerWidth: 27, cornerHeight: 27, transform: nil
        ))
        context.fillPath()

        context.setFillColor(red: 0.46, green: 0.57, blue: 0.67, alpha: 1)
        context.addLines(between: [
            CGPoint(x: 176, y: 223), CGPoint(x: 219, y: 263), CGPoint(x: 300, y: 263),
            CGPoint(x: 300, y: 223),
        ])
        context.fillPath()
        context.addLines(between: [
            CGPoint(x: 311, y: 223), CGPoint(x: 311, y: 263), CGPoint(x: 384, y: 263),
            CGPoint(x: 435, y: 223),
        ])
        context.fillPath()

        context.setFillColor(red: 0.96, green: 0.96, blue: 0.94, alpha: 1)
        context.fill(CGRect(x: 174, y: 144, width: 298, height: 65))
        for x in [178, 463] {
            context.setFillColor(gray: 0.09, alpha: 1)
            context.fillEllipse(in: CGRect(x: x - 41, y: 80, width: 82, height: 82))
            context.setFillColor(red: 0.64, green: 0.69, blue: 0.73, alpha: 1)
            context.fillEllipse(in: CGRect(x: x - 23, y: 98, width: 46, height: 46))
        }

        let text = NSAttributedString(string: lettering, attributes: [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): CGColor(gray: 0.04, alpha: 1),
        ])
        let line = CTLineCreateWithAttributedString(text)
        let textWidth = CTLineGetTypographicBounds(line, nil, nil, nil)
        context.textPosition = CGPoint(x: 323 - textWidth / 2, y: 158)
        CTLineDraw(line, context)

        guard let image = context.makeImage(), let output = CGImageDestinationCreateWithURL(
            directory.appendingPathComponent(name) as CFURL, UTType.png.identifier as CFString, 1, nil
        ) else { throw DetectorError.cannotWriteDemo(name) }
        CGImageDestinationAddImage(output, image, nil)
        guard CGImageDestinationFinalize(output) else { throw DetectorError.cannotWriteDemo(name) }
    }
}

private func run() throws {
    let args = Array(CommandLine.arguments.dropFirst())
    if args.count == 2 && args[0] == "--demo-images" {
        try writeDemoImages(to: URL(fileURLWithPath: args[1], isDirectory: true))
        return
    }
    let options = Set(args.dropFirst(2))
    guard args.count >= 2, options.count == args.count - 2,
        options.isSubset(of: ["--classify", "--visual", "--accurate"]),
        let width = Int(args[0]), (1...8192).contains(width),
        let height = Int(args[1]), (1...8192).contains(height) else { throw DetectorError.usage }

    let detector = try MarkingDetector(
        classify: options.contains("--classify"),
        visual: options.contains("--visual"),
        accurate: options.contains("--accurate")
    )
    let bytesPerFrame = width * height * 3
    let encoder = JSONEncoder()

    while try autoreleasepool(invoking: {
        guard let frame = try readFrame(byteCount: bytesPerFrame, from: .standardInput) else { return false }
        let image = try makeImage(frame, width: width, height: height)
        var result = try encoder.encode(detector.inspect(image))
        result.append(0x0A)
        try FileHandle.standardOutput.write(contentsOf: result)
        return true
    }) {}
}

do {
    try run()
} catch {
    let message = "Vision detector: \(error.localizedDescription)\n"
    FileHandle.standardError.write(Data(message.utf8))
    exit(EXIT_FAILURE)
}
