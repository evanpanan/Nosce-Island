import SwiftUI

/// Named colors also follow the chart's local light/dark override.
enum MarketPalette {
    static let accent = Color("BrandAccent")
    static let loss = Color("MarketLoss")
    static let ink = Color("IslandInk")
    static let paper = Color("IslandPaper")
    static let surface = Color("IslandSurface")
    static let muted = Color("IslandMuted")
    static let tint = Color("IslandTint")
    static let rule = Color("IslandRule")
    static let brandSurface = Color(red: 12 / 255.0, green: 41 / 255.0, blue: 50 / 255.0)
    static let mint = Color(red: 0.322, green: 0.878, blue: 0.694)
    static let rose = Color(red: 1, green: 0.443, blue: 0.541)

    static func price(_ tone: QuotePriceTone, darkSurface: Bool = false) -> Color {
        switch tone {
        case .green: return darkSurface ? mint : accent
        case .red: return darkSurface ? rose : loss
        case .neutral: return .secondary
        }
    }
}

/// The count includes every saved asset. Only advancing/declining live 24h quotes
/// participate in the split, so a missing quote never looks like a flat trade.
struct MarketBreadthHeader: View, Equatable {
    let total: Int
    let rising: Int
    let falling: Int
    let redUp: Bool

    private var up: Color { redUp ? MarketPalette.rose : MarketPalette.mint }
    private var down: Color { redUp ? MarketPalette.mint : MarketPalette.rose }

    var body: some View {
        VStack(spacing: 12) {
            HStack(spacing: 7) {
                Image("WaveMark").resizable().scaledToFit().frame(width: 35, height: 35)
                    .frame(width: 23, height: 17).accessibilityHidden(true)
                Text(tr("自选", "Watchlist")).font(.system(size: 13, weight: .semibold))
                Text(String(total)).font(.system(size: 14, weight: .bold)).monospacedDigit()
                Spacer(minLength: 5)
                Text("24h").foregroundStyle(.white.opacity(0.76))
                HStack(spacing: 3) { Image(systemName: "arrow.up.right"); Text(String(rising)) }
                    .foregroundStyle(up).accessibilityElement(children: .ignore)
                    .accessibilityLabel(tr("上涨", "Up") + " \(rising)")
                HStack(spacing: 3) { Image(systemName: "arrow.down.right"); Text(String(falling)) }
                    .foregroundStyle(down).accessibilityElement(children: .ignore)
                    .accessibilityLabel(tr("下跌", "Down") + " \(falling)")
            }
            .font(.system(size: 13, weight: .semibold).monospacedDigit())
            .lineLimit(1).minimumScaleFactor(0.72)
            GeometryReader { geo in
                let count = rising + falling
                let gap: CGFloat = rising > 0 && falling > 0 ? 3 : 0
                HStack(spacing: gap) {
                    if rising > 0 {
                        Capsule().fill(up).frame(width: max(0, geo.size.width - gap) * CGFloat(rising) / CGFloat(max(1, count)))
                    }
                    if falling > 0 { Capsule().fill(down) }
                    if count == 0 { Capsule().fill(.white.opacity(0.18)) }
                }
            }.frame(height: 5).accessibilityHidden(true)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 15).padding(.vertical, 14)
        .background {
            MarketPalette.brandSurface
                .overlay(alignment: .trailing) {
                    Canvas { context, size in
                        for index in 0..<12 {
                            let y = CGFloat(index) * 5
                            var path = Path()
                            path.move(to: CGPoint(x: 0, y: y + 28))
                            path.addCurve(to: CGPoint(x: size.width, y: y - 18),
                                          control1: CGPoint(x: 54, y: y - 52),
                                          control2: CGPoint(x: 92, y: y + 65))
                            context.stroke(path, with: .color(.white.opacity(0.055)), lineWidth: 0.8)
                        }
                    }.frame(width: 155)
                }
        }
        .clipShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
        .accessibilityElement(children: .combine)
        .accessibilityHint(tr("自选涨跌分布", "Watchlist advances and declines"))
    }
}

/// Fixed-height choices keep the plot and sidebar still when the active item changes.
struct IslandChoiceStrip<Value: Hashable>: View {
    let title: String
    @Binding var selection: Value
    let options: [(Value, String)]
    @Environment(\.colorScheme) private var scheme
    #if os(macOS)
    @State private var hovered: Value?
    private let height: CGFloat = 26
    #else
    private let height: CGFloat = 36
    #endif

    var body: some View {
        HStack(spacing: 2) {
            ForEach(options, id: \.0) { value, label in
                let selected = selection == value
                Button {
                    if !selected { selection = value }
                } label: {
                    Text(label)
                        .font(.system(size: height > 30 ? 13 : 12, weight: selected ? .semibold : .medium))
                        .lineLimit(1).minimumScaleFactor(0.7)
                        .foregroundStyle(selected ? (scheme == .dark ? MarketPalette.paper : .white) : MarketPalette.muted)
                        .padding(.horizontal, 3)
                        .frame(maxWidth: .infinity, minHeight: height)
                        .background {
                            if selected { RoundedRectangle(cornerRadius: 7).fill(MarketPalette.accent) }
                            #if os(macOS)
                            if !selected && hovered == value { RoundedRectangle(cornerRadius: 7).fill(MarketPalette.rule) }
                            #endif
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
                #if os(macOS)
                .onHover { inside in
                    if inside { hovered = value } else if hovered == value { hovered = nil }
                }
                #endif
            }
        }
        .padding(3)
        .background(MarketPalette.paper, in: RoundedRectangle(cornerRadius: 10))
        .accessibilityElement(children: .contain)
        .accessibilityLabel(title)
    }
}

struct MarketPageControls: View {
    let page: Int
    let more: Bool
    let loading: Bool
    let failed: Bool
    let select: (Int) -> Void

    var body: some View {
        HStack {
            Button(tr("上一页", "Previous")) { select(page - 1) }.disabled(page == 1)
            Spacer()
            if loading { ProgressView().controlSize(.small) }
            else if failed { Text(tr("排名暂不可用", "Rankings are temporarily unavailable")).font(.caption) }
            else { Text(String(page)).monospacedDigit() }
            Spacer()
            Button(tr("下一页", "Next")) { select(page + 1) }.disabled(!more)
        }.buttonStyle(.borderless).disabled(loading)
    }
}
