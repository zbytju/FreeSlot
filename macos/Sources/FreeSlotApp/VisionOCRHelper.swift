import AppKit
import Foundation
import Vision

struct OCRTextBox {
    let text: String
    /// Vision normalized coordinates (origin at bottom-left, 0..1)
    let normalizedRect: CGRect
}

enum VisionOCRHelper {

    static func recognizeTextLines(in cgImage: CGImage) -> [OCRTextBox] {
        var results: [OCRTextBox] = []
        let request = VNRecognizeTextRequest { req, _ in
            guard let observations = req.results as? [VNRecognizedTextObservation] else { return }
            for obs in observations {
                guard let top = obs.topCandidates(1).first else { continue }
                let str = top.string.trimmingCharacters(in: .whitespacesAndNewlines)
                if !str.isEmpty {
                    results.append(OCRTextBox(text: str, normalizedRect: obs.boundingBox))
                }
            }
        }
        request.recognitionLanguages = ["zh-Hans", "zh-Hant", "en-US"]
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true

        let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
        try? handler.perform([request])
        return results
    }

    static func recognizeFullText(from imageURL: URL) -> String? {
        guard let nsImage = NSImage(contentsOf: imageURL),
              let cgImage = nsImage.cgImage(forProposedRect: nil, context: nil, hints: nil) else {
            return nil
        }
        let boxes = recognizeTextLines(in: cgImage)
            .sorted { a, b in
                if abs(a.normalizedRect.midY - b.normalizedRect.midY) > 0.015 {
                    return a.normalizedRect.midY > b.normalizedRect.midY
                }
                return a.normalizedRect.minX < b.normalizedRect.minX
            }
        let joined = boxes.map { $0.text }.joined(separator: "\n")
        return joined.isEmpty ? nil : joined
    }

    /// Locate the best matching bubble box inside the right-hand message pane (x > 0.28).
    static func findBestMatchingMessageBox(anchor: String, in boxes: [OCRTextBox]) -> OCRTextBox? {
        let cleanAnchor = compactForMatch(anchor)
        guard !cleanAnchor.isEmpty else { return nil }

        // Only inspect right-hand chat pane (avoid matching left sidebar preview) and above bottom input box (y > 0.18)
        let chatBoxes = boxes.filter { box in
            box.normalizedRect.minX > 0.28 &&
            box.normalizedRect.midY > 0.18 &&
            box.normalizedRect.midY < 0.92
        }

        var bestBox: OCRTextBox?
        var bestScore: Double = 0.0

        for box in chatBoxes {
            let candidate = compactForMatch(box.text)
            if candidate.isEmpty { continue }
            let score = similarityScore(anchor: cleanAnchor, candidate: candidate)
            if score > bestScore {
                bestScore = score
                bestBox = box
            }
        }

        return bestScore >= 0.35 ? bestBox : nil
    }

    /// Find the "复制" / "Copy" context menu item after right-clicking a WeChat bubble.
    static func findCopyMenuItem(in boxes: [OCRTextBox]) -> OCRTextBox? {
        // Exact match first
        if let exact = boxes.first(where: {
            let t = $0.text.trimmingCharacters(in: .whitespacesAndNewlines)
            return t == "复制" || t.lowercased() == "copy"
        }) {
            return exact
        }
        // Prefix / shortcut suffix match fallback (e.g. "Copy ⌘C" or "复制 ⌘C")
        return boxes.first(where: {
            let t = $0.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = t.lowercased()
            return (t.hasPrefix("复制") && t.count <= 6) ||
                   (lower.hasPrefix("copy") && t.count <= 8 && !lower.contains("link") && !lower.contains("image"))
        })
    }

    /// Convert a Vision normalized rect (origin bottom-left) inside `captureRect` (AppKit/CG top-left coords)
    /// into a global CGEvent screen point (origin top-left).
    static func screenPoint(for normalizedRect: CGRect, inside captureRect: CGRect) -> CGPoint {
        let x = captureRect.origin.x + normalizedRect.midX * captureRect.width
        let y = captureRect.origin.y + (1.0 - normalizedRect.midY) * captureRect.height
        return CGPoint(x: x, y: y)
    }

    private static func compactForMatch(_ text: String) -> String {
        let filtered = text.unicodeScalars.filter { scalar in
            !CharacterSet.whitespacesAndNewlines.contains(scalar) &&
            !CharacterSet.punctuationCharacters.contains(scalar)
        }
        return String(String.UnicodeScalarView(filtered)).lowercased()
    }

    private static func similarityScore(anchor: String, candidate: String) -> Double {
        if candidate.contains(anchor) || anchor.contains(candidate) {
            let minLen = Double(min(anchor.count, candidate.count))
            let maxLen = Double(max(anchor.count, candidate.count))
            return max(0.75, minLen / max(1.0, maxLen))
        }
        let anchorChars = Array(anchor.prefix(18))
        let candSet = Set(candidate)
        let hits = anchorChars.filter { candSet.contains($0) }.count
        return Double(hits) / Double(max(1, anchorChars.count))
    }
}
