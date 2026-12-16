import SwiftUI

/// Contactless spending limits, on the same single-canvas settings recipe as
/// its siblings (`SettingsSectionGroup` + `SettingsSectionFooter`). A save is
/// confirmed by the app's toast; the button keeps its words.
struct ContactlessSettingsView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @FocusState private var focusedField: Field?

    private enum Field: Hashable { case perTap, daily }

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
                    VStack(spacing: 14) {
                        limitField(
                            "Per-tap limit",
                            placeholder: "1000",
                            text: $perTap,
                            field: .perTap,
                            accessibilityLabel: "Per-tap limit in sats"
                        )
                        limitField(
                            "Daily limit",
                            placeholder: "10000",
                            text: $daily,
                            field: .daily,
                            accessibilityLabel: "Daily limit in sats"
                        )
                    }
                    .padding(.top, 4)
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

    /// A labeled rounded input field for an amount in sats.
    private func limitField(
        _ title: String,
        placeholder: String,
        text: Binding<String>,
        field: Field,
        accessibilityLabel: String
    ) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 2)

            HStack(spacing: 10) {
                TextField(placeholder, text: text)
                    .font(.body)
                    .monospacedDigit()
                    .keyboardType(.numberPad)
                    .focused($focusedField, equals: field)
                    .accessibilityLabel(accessibilityLabel)
                    .disabled(saving)

                Text("sats")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            .padding(14)
            .liquidGlassInput(in: RoundedRectangle(cornerRadius: 14))
            .contentShape(RoundedRectangle(cornerRadius: 14))
            .onTapGesture {
                if !saving { focusedField = field }
            }
        }
    }

    private func save() {
        focusedField = nil
        guard let limits else { return }
        saving = true
        error = nil
        Task { @MainActor in
            defer { saving = false }
            guard await AppLockManager.shared.authenticateContactless(reason: "Change contactless limits") else {
                // A cancelled prompt is not an error, and the payment wording
                // would not fit a settings save.
                error = ContactlessPaymentError.limitsAuthenticationMessage(
                    deviceAuthenticationAvailable: AppLockManager.canEvaluate()
                )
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
