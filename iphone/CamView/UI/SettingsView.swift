import SwiftUI

struct SettingsView: View {
    @ObservedObject var settings: AppSettings
    @EnvironmentObject private var lock: AppLock
    @Environment(\.dismiss) private var dismiss

    @State private var pinFlow: PinView.Flow?
    @State private var pinIsSet = false
    @State private var confirmation: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Picture quality", selection: $settings.quality) {
                        ForEach(QualityMode.allCases) { Text($0.label).tag($0) }
                    }
                } footer: {
                    Text(settings.quality.description)
                }
                Section {
                    Picker("Network transport", selection: $settings.forceTcp) {
                        Text("TCP (most reliable)").tag(true)
                        Text("UDP (lower overhead)").tag(false)
                    }
                    Picker("Video scaling", selection: $settings.scaleMode) {
                        ForEach(ScaleMode.allCases) { Text($0.label).tag($0) }
                    }
                    Toggle("Camera names on tiles", isOn: $settings.showNames)
                    Toggle("Sound in full screen", isOn: $settings.audioInFullScreen)
                    Picker("Automatic page rotation", selection: $settings.pageTourSeconds) {
                        ForEach(AppSettings.tourChoices, id: \.self) { seconds in
                            Text(seconds == 0 ? "Off" : seconds < 60 ? "\(seconds) s" : "\(seconds / 60) min").tag(seconds)
                        }
                    }
                } footer: {
                    Text("UDP has less overhead but may show broken pictures on Wi-Fi.")
                }
                Section {
                    Toggle("Keep the screen on", isOn: $settings.keepScreenOn)
                } footer: {
                    Text("While the live view is open, so the phone or iPad can be used as a camera monitor.")
                }
                Section {
                    if pinIsSet {
                        Button("Change PIN") { pinFlow = .change }
                        Button("Turn off PIN lock", role: .destructive) { pinFlow = .turnOff }
                    } else {
                        Button("Turn on PIN lock") { pinFlow = .set }
                    }
                } header: {
                    Text("PIN lock")
                } footer: {
                    Text(pinIsSet
                         ? "The PIN is asked when the app opens and whenever it comes back from the background."
                         : "Ask for a PIN before showing any camera.")
                }
                Section {
                    LabeledContent("Version", value: Self.version)
                } footer: {
                    Text("Video playback by VLCKit (VideoLAN), under the LGPL 2.1.")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .onAppear { pinIsSet = lock.pins.isPinSet }
            .fullScreenCover(item: $pinFlow) { flow in
                PinView(pins: lock.pins, flow: flow) { message in
                    pinFlow = nil
                    pinIsSet = lock.pins.isPinSet
                    confirmation = message
                } onCancel: {
                    pinFlow = nil
                }
            }
            .alert(confirmation ?? "", isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } })) {
                Button("OK", role: .cancel) {}
            }
        }
    }

    private static var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(short) (\(build))"
    }
}
