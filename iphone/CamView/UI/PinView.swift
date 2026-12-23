import SwiftUI

/// Entering, choosing and changing the PIN on a number keypad.
struct PinView: View {
    enum Flow: String, Identifiable {
        /// The app is locked: the PIN opens it.
        case unlock
        /// Choose a PIN, then type it again.
        case set
        /// The current PIN, then a new one twice.
        case change
        /// The current PIN removes the lock.
        case turnOff

        var id: String { rawValue }
    }

    private enum Step {
        case current, new, confirm(String)
    }

    let pins: PinStore
    let flow: Flow
    /// Called with a message to confirm the change (nil when unlocking).
    let onDone: (String?) -> Void
    var onCancel: (() -> Void)?

    @State private var step: Step
    @State private var digits = ""
    @State private var message: String?
    @State private var waitUntil: Date?
    @State private var shake = 0

    init(pins: PinStore, flow: Flow, onDone: @escaping (String?) -> Void, onCancel: (() -> Void)? = nil) {
        self.pins = pins
        self.flow = flow
        self.onDone = onDone
        self.onCancel = onCancel
        _step = State(initialValue: flow == .set ? .new : .current)
    }

    var body: some View {
        VStack(spacing: 20) {
            HStack {
                if let onCancel {
                    Button("Cancel", action: onCancel)
                }
                Spacer()
            }
            .frame(height: 44)
            Spacer(minLength: 0)
            Image(systemName: "lock.fill").font(.largeTitle).foregroundStyle(Color.accentColor)
            Text(title).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
            // Room for two lines whatever the step says, so the keypad does not move between steps.
            Text(subtitle ?? " ").font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .frame(minHeight: 44, alignment: .top)
            dots.modifier(Shake(animatableData: CGFloat(shake)))
            TimelineView(.periodic(from: .now, by: 1)) { context in
                Text(statusText(now: context.date) ?? " ")
                    .font(.callout)
                    .foregroundStyle(.red)
                    .multilineTextAlignment(.center)
                    .frame(minHeight: 44)
            }
            keypad
            Spacer(minLength: 0)
            if flow == .unlock {
                Text("Forgot the PIN? Delete and reinstall the app. That also deletes the saved cameras.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(24)
        .frame(maxWidth: 420)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
        .onAppear {
            let remaining = pins.remainingWait()
            if remaining > 0 { waitUntil = Date().addingTimeInterval(remaining) }
        }
    }

    // MARK: - Texts

    private var title: String {
        switch step {
        case .current: flow == .unlock ? "Enter your PIN" : "Enter your current PIN"
        case .new: "Choose a PIN"
        case .confirm: "Enter the new PIN again"
        }
    }

    private var subtitle: String? {
        switch step {
        case .current: flow == .unlock ? "CamView is locked." : nil
        case .new: "4 to 8 digits. You will need it every time the app opens."
        case .confirm: "To make sure it was typed correctly."
        }
    }

    private func statusText(now: Date) -> String? {
        if let waitUntil, waitUntil > now {
            let seconds = Int(waitUntil.timeIntervalSince(now).rounded(.up))
            let time = seconds >= 60 ? "\(seconds / 60) min \(seconds % 60) s" : "\(seconds) s"
            return "Too many wrong tries. Try again in \(time)."
        }
        return message
    }

    private var isWaiting: Bool { (waitUntil ?? .distantPast) > Date() }

    /// The lock and the current-PIN steps know the PIN's length and check it at the last digit.
    private var expectedLength: Int? {
        if case .current = step { return pins.pinLength }
        return nil
    }

    // MARK: - Keypad

    private var dots: some View {
        HStack(spacing: 14) {
            let count = expectedLength ?? max(digits.count, PinPolicy.minLength)
            ForEach(0..<count, id: \.self) { i in
                Circle()
                    .fill(i < digits.count ? Color.primary : Color.clear)
                    .overlay(Circle().stroke(Color.secondary, lineWidth: 1.5))
                    .frame(width: 14, height: 14)
            }
        }
        .frame(height: 20)
        .accessibilityElement()
        .accessibilityLabel("\(digits.count) digits entered")
    }

    private var keypad: some View {
        let rows = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["⌫", "0", "OK"]]
        return VStack(spacing: 12) {
            ForEach(rows, id: \.self) { row in
                HStack(spacing: 24) {
                    ForEach(row, id: \.self) { key in keyButton(key) }
                }
            }
        }
    }

    @ViewBuilder
    private func keyButton(_ key: String) -> some View {
        let isOk = key == "OK"
        let hidden = isOk && expectedLength != nil
        Button { press(key) } label: {
            Group {
                if key == "⌫" { Image(systemName: "delete.left") } else { Text(key) }
            }
            .font(isOk ? .headline : .title)
            .frame(width: 76, height: 76)
            .background(Circle().fill(key == "⌫" || isOk ? Color.clear : Color(.secondarySystemBackground)))
        }
        .buttonStyle(.plain)
        .opacity(hidden ? 0 : 1)
        .disabled(hidden || isWaiting)
        .accessibilityLabel(key == "⌫" ? "Delete" : key)
    }

    private func press(_ key: String) {
        switch key {
        case "⌫":
            if !digits.isEmpty { digits.removeLast() }
        case "OK":
            submit()
        default:
            guard digits.count < PinPolicy.maxLength else { return }
            digits.append(key)
            message = nil
            if let expected = expectedLength, digits.count == expected { submit() }
        }
    }

    // MARK: - Checking

    private func submit() {
        switch step {
        case .current:
            checkCurrent()
        case .new:
            guard PinPolicy.isValid(digits) else {
                fail("Enter at least 4 digits, then choose OK.")
                return
            }
            step = .confirm(digits)
            digits = ""
        case .confirm(let first):
            guard digits == first else {
                step = .new
                fail("The two PINs were different. Choose a PIN again.")
                return
            }
            do {
                try pins.setPin(digits)
                onDone(flow == .change ? "PIN changed." : "PIN lock is on.")
            } catch {
                step = .new
                fail("The PIN could not be saved. Try again.")
            }
        }
    }

    private func checkCurrent() {
        switch pins.check(digits) {
        case .correct:
            digits = ""
            switch flow {
            case .unlock: onDone(nil)
            case .turnOff:
                pins.clearPin()
                onDone("PIN lock is off.")
            case .change: step = .new
            case .set: step = .new
            }
        case .wrong(let attemptsBeforeWait, let wait):
            if wait > 0 { waitUntil = Date().addingTimeInterval(wait) }
            fail(attemptsBeforeWait == 0 && wait == 0 ? "Wrong PIN. After one more wrong try you will have to wait." : "Wrong PIN.")
        case .mustWait(let remaining):
            waitUntil = Date().addingTimeInterval(remaining)
            digits = ""
        }
    }

    private func fail(_ text: String) {
        message = text
        digits = ""
        withAnimation(.default) { shake += 1 }
        UINotificationFeedbackGenerator().notificationOccurred(.error)
    }
}

/// The side-to-side shake of a wrong PIN.
private struct Shake: GeometryEffect {
    var animatableData: CGFloat

    func effectValue(size: CGSize) -> ProjectionTransform {
        ProjectionTransform(CGAffineTransform(translationX: 10 * sin(animatableData * .pi * 4), y: 0))
    }
}
