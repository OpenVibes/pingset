import SwiftUI

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }
}

/// The three dark themes of the web app (Dark, Midnight, Dim).
enum ThemeName: String, CaseIterable, Identifiable {
    case dark, midnight, dim
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
}

enum Density: String, CaseIterable, Identifiable {
    case comfortable, compact
    var id: String { rawValue }
}

enum TextSize: String, CaseIterable, Identifiable {
    case sm, md, lg
    var id: String { rawValue }
    var label: String { ["sm": "Small", "md": "Medium", "lg": "Large"][rawValue]! }
    var body: CGFloat { ["sm": 15, "md": 16, "lg": 17.5][rawValue]! }
}

/// Colours of the active theme. Read through `P` (palette) everywhere.
struct Palette {
    var bg, surface, elevated, border, borderStrong, bubbleOwn, bubbleOwnBorder, bubbleOther: Color

    static func of(_ t: ThemeName) -> Palette {
        switch t {
        case .dark:
            Palette(bg: Color(hex: 0x0E1114), surface: Color(hex: 0x15191F), elevated: Color(hex: 0x1C222B),
                    border: Color(hex: 0x262E3A), borderStrong: Color(hex: 0x344050), bubbleOwn: Color(hex: 0x112A2A),
                    bubbleOwnBorder: Color(hex: 0x1C4746), bubbleOther: Color(hex: 0x1C222B))
        case .midnight:
            Palette(bg: Color(hex: 0x080A0D), surface: Color(hex: 0x0F1318), elevated: Color(hex: 0x161B22),
                    border: Color(hex: 0x212832), borderStrong: Color(hex: 0x2E3746), bubbleOwn: Color(hex: 0x0D2323),
                    bubbleOwnBorder: Color(hex: 0x173D3C), bubbleOther: Color(hex: 0x161B22))
        case .dim:
            Palette(bg: Color(hex: 0x141920), surface: Color(hex: 0x1B222C), elevated: Color(hex: 0x232B37),
                    border: Color(hex: 0x2E3846), borderStrong: Color(hex: 0x3D4A5C), bubbleOwn: Color(hex: 0x153333),
                    bubbleOwnBorder: Color(hex: 0x215250), bubbleOther: Color(hex: 0x232B37))
        }
    }
}

/// Fixed colours shared by every theme.
enum C {
    static let text = Color(hex: 0xE6EDF3)
    static let muted = Color(hex: 0x8B949E)
    static let accent = Color(hex: 0x14B8A6)
    static let accentPressed = Color(hex: 0x0D9488)
    static let accentSoft = Color(hex: 0x14B8A6, alpha: 0.14)
    static let accentInk = Color(hex: 0x042420)
    static let success = Color(hex: 0x22C55E)
    static let danger = Color(hex: 0xEF4444)
    static let warning = Color(hex: 0xF59E0B)

    /// Avatar colours, picked by a hash of the user or chat id.
    static let avatars: [Color] = [0x0F766E, 0x1D4ED8, 0x7C3AED, 0xBE185D, 0xB45309, 0x15803D, 0x0369A1, 0x9F1239]
        .map { Color(hex: $0) }
}

/// Device-local look settings, kept in UserDefaults and shared through the environment.
@Observable final class Look {
    var theme: ThemeName { didSet { UserDefaults.standard.set(theme.rawValue, forKey: "theme") } }
    var density: Density { didSet { UserDefaults.standard.set(density.rawValue, forKey: "density") } }
    var textSize: TextSize { didSet { UserDefaults.standard.set(textSize.rawValue, forKey: "textSize") } }

    init() {
        let d = UserDefaults.standard
        theme = ThemeName(rawValue: d.string(forKey: "TEST_THEME") ?? d.string(forKey: "theme") ?? "") ?? .dark
        density = Density(rawValue: d.string(forKey: "density") ?? "") ?? .comfortable
        textSize = TextSize(rawValue: d.string(forKey: "textSize") ?? "") ?? .md
    }

    var p: Palette { Palette.of(theme) }
    var bubblePad: EdgeInsets { density == .compact ? EdgeInsets(top: 6, leading: 10, bottom: 6, trailing: 10) : EdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12) }
    var rowPad: CGFloat { density == .compact ? 6 : 10 }
    var bodyFont: Font { .system(size: textSize.body) }
}

struct Card<Content: View>: View {
    @Environment(Look.self) private var look
    @ViewBuilder var content: Content
    var body: some View {
        content
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(look.p.surface, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(look.p.border))
    }
}

struct PrimaryButtonStyle: ButtonStyle {
    var danger = false
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(danger ? .white : C.accentInk)
            .padding(.vertical, 12).padding(.horizontal, 18)
            .frame(maxWidth: .infinity)
            .background((danger ? C.danger : (configuration.isPressed ? C.accentPressed : C.accent)), in: RoundedRectangle(cornerRadius: 9))
    }
}

struct FieldStyle: ViewModifier {
    @Environment(Look.self) private var look
    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 12).padding(.vertical, 11)
            .background(look.p.elevated, in: RoundedRectangle(cornerRadius: 9))
            .overlay(RoundedRectangle(cornerRadius: 9).stroke(look.p.border))
    }
}

extension View {
    func field() -> some View { modifier(FieldStyle()) }

    /// Lists and forms on the theme's background instead of the system grey.
    func themedList(_ look: Look) -> some View {
        scrollContentBackground(.hidden).background(look.p.bg)
    }

    func rowBackground(_ look: Look) -> some View { listRowBackground(look.p.surface) }
}
