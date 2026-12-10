import SwiftUI

/// Contactless spending limits, on the same single-canvas settings recipe as
/// its siblings (`SettingsSectionGroup` + `SettingsSectionFooter`). A save is
/// confirmed by the app's toast; the button keeps its words.
struct ContactlessSettingsView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var perTap = "1000"
    @State private var daily = "10000"
    @State private var error: String?
    @State private var ready = false
    @State private var saving = false

    private var limits: ContactlessLimits? {
        guard let tap = UInt64(perTap), let day = UInt64(daily) else { return nil }
        let value = ContactlessLimits(perTap: tap, daily: day)
        return value.isValid ? value : nil
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                SettingsSectionGroup("Limits") {
                    limitRow(
                        "Per-tap limit",
                        placeholder: "1000",
                        text: $perTap,
                        accessibilityLabel: "Per-tap limit in sats"
                    )
                    limitRow(
                        "Daily limit",
                        placeholder: "10000",
                        text: $daily,
                        accessibilityLabel: "Daily limit in sats"
                    )
                }
                SettingsSectionFooter {
                    Text("Payments above the per-tap limit require device authentication. Set it to 0 to authenticate every tap. The daily limit stops further contactless payments.")
                }

                Button(action: save) {
                    LoadingButtonLabel(title: "Save limits", isLoading: saving)
                }
                .glassButton()
                .disabled(!ready || saving || limits == nil)
                // The loading label hides itself from VoiceOver, so the
                // button carries its own name.
                .accessibilityLabel("Save limits")
                .accessibilityValue(saving ? "In progress" : "")
                .padding(.top, 12)

                // Under the button, so an error after a tap moves nothing the
                // finger is on.
                if let error {
                    InlineNotice(message: error, severity: .error)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.top, 12)
                        .transition(.opacity)
                }

                SettingsSectionFooter {
                    Text("Limits include fees. Interrupted payments also count toward the daily limit. The daily limit applies across wallets on this device and resets at midnight UTC.")
                }
                .padding(.top, 8)
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: error)
        }
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle("Contactless")
        .toolbarBackground(.hidden, for: .navigationBar)
        .task {
            do {
                let state = try ContactlessSpendPolicy.shared.state()
                perTap = String(state.limits.perTap); daily = String(state.limits.daily)
                ready = true
            } catch { self.error = error.localizedDescription }
        }
    }

    /// A label on the left and the amount typed on the right, in sats.
    private func limitRow(
        _ title: String,
        placeholder: String,
        text: Binding<String>,
        accessibilityLabel: String
    ) -> some View {
        HStack(spacing: 12) {
            Text(title)
                .font(.body)
                .foregroundStyle(.primary)
            Spacer(minLength: 8)
            TextField(placeholder, text: text)
                .font(.body)
                .monospacedDigit()
                .keyboardType(.numberPad)
                .multilineTextAlignment(.trailing)
                .fixedSize()
                .accessibilityLabel(accessibilityLabel)
                .disabled(saving)
            Text("sats")
                .font(.body)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
    }

    private func save() {
        guard let limits else { return }
        saving = true
        error = nil
        Task { @MainActor in
            defer { saving = false }
            guard await AppLockManager.shared.authenticateContactless(reason: "Change contactless limits") else {
                error = ContactlessPaymentError.authentication.localizedDescription
                return
            }
            do {
                try Task.checkCancellation()
                try ContactlessSpendPolicy.shared.saveLimits(limits)
                HapticFeedback.selection()
                ConfirmationToast.show("Saved contactless limits")
            } catch { self.error = error.localizedDescription }
        }
    }
}
