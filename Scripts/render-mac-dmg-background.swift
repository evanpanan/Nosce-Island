import AppKit

let width = 640
let height = 360

func drawCentered(_ text: String, size: CGFloat, weight: NSFont.Weight, color: NSColor, y: CGFloat) {
    let title = NSAttributedString(string: text, attributes: [
        .font: NSFont.systemFont(ofSize: size, weight: weight),
        .foregroundColor: color,
    ])
    title.draw(at: NSPoint(x: (CGFloat(width) - title.size().width) / 2, y: y))
}

func render(to url: URL, scale: Int) throws {
    let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!
    let context = CGContext(
        data: nil, width: width * scale, height: height * scale, bitsPerComponent: 8,
        bytesPerRow: 0, space: colorSpace, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    )!
    context.scaleBy(x: CGFloat(scale), y: CGFloat(scale))
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: false)
    defer { NSGraphicsContext.restoreGraphicsState() }

    let light = NSColor(srgbRed: 0.95, green: 0.97, blue: 0.94, alpha: 1)
    let green = NSColor(srgbRed: 0.86, green: 0.92, blue: 0.88, alpha: 1)
    NSGradient(starting: light, ending: green)?.draw(
        in: NSRect(x: 0, y: 0, width: width, height: height), angle: 260
    )

    let ink = NSColor(srgbRed: 0.10, green: 0.23, blue: 0.18, alpha: 1)
    let secondary = NSColor(srgbRed: 0.23, green: 0.38, blue: 0.31, alpha: 1)
    drawCentered("将 Nosce Island 拖入「应用程序」", size: 23, weight: .semibold, color: ink, y: 278)
    drawCentered("复制完成后，从「应用程序」打开", size: 14, weight: .regular, color: secondary, y: 47)

    let arrow = NSBezierPath()
    arrow.move(to: NSPoint(x: 299, y: 177))
    arrow.line(to: NSPoint(x: 341, y: 177))
    arrow.move(to: NSPoint(x: 328, y: 190))
    arrow.line(to: NSPoint(x: 341, y: 177))
    arrow.line(to: NSPoint(x: 328, y: 164))
    arrow.lineWidth = 2.5
    arrow.lineCapStyle = .round
    arrow.lineJoinStyle = .round
    secondary.setStroke()
    arrow.stroke()

    let bitmap = NSBitmapImageRep(cgImage: context.makeImage()!)
    try bitmap.representation(using: .png, properties: [:])!.write(to: url)
}

let destination = URL(fileURLWithPath: CommandLine.arguments[1])
let retina = destination.deletingLastPathComponent()
    .appendingPathComponent(destination.deletingPathExtension().lastPathComponent + "@2x.png")
try render(to: destination, scale: 1)
try render(to: retina, scale: 2)
