import SwiftUI

/// The address row of a camera or an NVR, with the switch between the number pad and the full keyboard.
struct HostFields: View {
    @Binding var host: String
    @Binding var isName: Bool

    var body: some View {
        TextField(isName ? "camera.example.com" : "192.168.1.64", text: $host)
            .keyboardType(isName ? .URL : .decimalPad)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .textContentType(.URL)
            .accessibilityLabel("IP address or host name")
            .onChange(of: host) { host in
                if HostAddress.needsLetters(host) { isName = true }
            }
        Toggle("The address is a host name (for example DDNS)", isOn: $isName)
            .font(.footnote)
    }

    /// What is wrong with the typed address, or nil.
    static func error(host: String, isName: Bool) -> String? {
        let host = host.trimmingCharacters(in: .whitespaces)
        if host.isEmpty { return "Enter the camera or NVR address" }
        if !isName && !HostAddress.isIpv4(host) { return "Enter an IP address such as 192.168.1.64, or turn on the host name switch" }
        return nil
    }
}

struct PortField: View {
    @Binding var text: String

    var body: some View {
        LabeledContent("RTSP port") {
            TextField("554", text: $text)
                .keyboardType(.numberPad)
                .multilineTextAlignment(.trailing)
        }
    }

    static func number(_ text: String) -> Int? {
        Int(text).flatMap { (1...65535).contains($0) ? $0 : nil }
    }

    static func error(_ text: String) -> String? {
        number(text) == nil ? "Enter a port between 1 and 65535" : nil
    }
}

struct LoginSection: View {
    @Binding var username: String
    @Binding var password: String
    @State private var showPassword = false

    var body: some View {
        Section("Login") {
            TextField("Username", text: $username)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.username)
            HStack {
                Group {
                    if showPassword {
                        TextField("Password", text: $password)
                    } else {
                        SecureField("Password", text: $password)
                    }
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.password)
                Button { showPassword.toggle() } label: {
                    Image(systemName: showPassword ? "eye.slash" : "eye").foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(showPassword ? "Hide password" : "Show password")
            }
        }
    }
}

/// The 16:9 preview at the top of a form, with `hint` until a test starts.
struct StreamPreview: View {
    let player: CameraPlayer?
    let hint: String

    var body: some View {
        ZStack {
            Color.black
            if let player {
                PreviewTile(player: player)
            } else {
                Text(hint)
                    .font(.footnote)
                    .foregroundStyle(.white.opacity(0.7))
                    .multilineTextAlignment(.center)
                    .padding()
            }
        }
        .aspectRatio(16.0 / 9.0, contentMode: .fit)
        .listRowInsets(EdgeInsets())
    }
}

/// The "Done" button above the number pads, which have no Return key.
struct KeyboardDoneButton: ToolbarContent {
    var body: some ToolbarContent {
        ToolbarItemGroup(placement: .keyboard) {
            Spacer()
            Button("Done") {
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            }
        }
    }
}

/// The preview player of a form.
private struct PreviewTile: View {
    @ObservedObject var player: CameraPlayer

    var body: some View {
        ZStack {
            VideoSurface(player: player)
            PreviewStatusLabel(text: statusText).padding()
        }
    }

    /// Nil while the picture shows.
    private var statusText: String? {
        switch player.status {
        case .connecting, .playing: player.hasPicture ? nil : "Connecting…"
        case .retrying(let failure, _): "\(failure.message)\nRetrying…"
        case .stopped(let failure): failure.message
        }
    }
}

/// The status text over a preview. It is a UIKit label because SwiftUI stops redrawing its own text in
/// a form row while VLC plays in that row: "Connecting…" would stay over the picture.
private struct PreviewStatusLabel: UIViewRepresentable {
    let text: String?

    func makeUIView(context: Context) -> UILabel {
        let label = UILabel()
        label.font = .preferredFont(forTextStyle: .footnote)
        label.adjustsFontForContentSizeCategory = true
        label.textColor = .white.withAlphaComponent(0.8)
        label.textAlignment = .center
        label.numberOfLines = 0
        label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return label
    }

    func updateUIView(_ label: UILabel, context: Context) {
        label.text = text
        label.isHidden = text == nil
    }
}
