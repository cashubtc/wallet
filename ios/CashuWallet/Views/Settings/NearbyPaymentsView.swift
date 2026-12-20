import SwiftUI

/// Settings › Nearby payments: the name nearby phones see, the receivers you
/// chose to remember, and (folded away) your own key.
struct NearbyPaymentsView: View {
    @ObservedObject private var coordinator = BitchatPaymentCoordinator.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var detailsOpen = false

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                NearbyNameField(name: coordinator.localNickname) { saved in
                    coordinator.updateLocalNickname(saved)
                }
                .padding(.top, 8)

                SettingsSectionGroup(NearbyCopy.rememberedReceivers) {
                    if coordinator.rememberedPeers.isEmpty {
                        SettingsSectionFooter {
                            Text(NearbyCopy.rememberedEmpty)
                        }
                    } else {
                        ForEach(coordinator.rememberedPeers) { peer in
                            NavigationLink {
                                NearbyReceiverDetailView(
                                    noisePublicKeyHex: peer.noisePublicKeyHex
                                )
                            } label: {
                                HStack(spacing: 14) {
                                    MintAvatarView(iconUrl: nil, name: peer.savedLabel, size: 36)

                                    Text(peer.savedLabel)
                                        .font(.body)
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                        .truncationMode(.tail)

                                    Spacer(minLength: 8)

                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.tertiary)
                                        .accessibilityHidden(true)
                                }
                                .padding(.horizontal, 8)
                                .padding(.vertical, 12)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
                            .accessibilityIdentifier("nearbyRememberedReceiver")
                        }
                    }
                }

                if !coordinator.localShortFingerprint.isEmpty {
                    VStack(spacing: 0) {
                        Button {
                            HapticFeedback.selection()
                            withAnimation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip) {
                                detailsOpen.toggle()
                            }
                        } label: {
                            HStack(spacing: 14) {
                                Text(NearbyCopy.details)
                                    .cashuText(.body)
                                    .foregroundStyle(.primary)

                                Spacer(minLength: 8)

                                Image(systemName: detailsOpen ? "chevron.up" : "chevron.down")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.tertiary)
                                    .accessibilityHidden(true)
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 14)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityValue(detailsOpen ? "Expanded" : "Collapsed")
                        .accessibilityIdentifier("nearbyDetails")

                        if detailsOpen {
                            VStack(spacing: 0) {
                                NearbySettingsValueRow(
                                    label: NearbyCopy.key,
                                    value: coordinator.localShortFingerprint,
                                    spoken: coordinator.localShortFingerprint,
                                    monospaced: true
                                )
                            }
                            .transition(.opacity)
                        }
                    }
                    .padding(.top, 12)
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(NearbyCopy.settingsTitle)
        .toolbarBackground(.hidden, for: .navigationBar)
        .accessibilityIdentifier("nearbyPayments")
        .onAppear {
            coordinator.refreshIdentityMetadata()
        }
    }
}

/// One remembered receiver: rename, the name their phone gives itself when it
/// differs, and Forget. Pops once forgotten.
struct NearbyReceiverDetailView: View {
    let noisePublicKeyHex: String

    @ObservedObject private var coordinator = BitchatPaymentCoordinator.shared
    @Environment(\.dismiss) private var dismiss

    private var peer: RememberedBitchatPeer? {
        coordinator.rememberedPeers.first {
            $0.noisePublicKeyHex.caseInsensitiveCompare(noisePublicKeyHex) == .orderedSame
        }
    }

    var body: some View {
        Group {
            if let peer {
                ScrollView {
                    VStack(spacing: 0) {
                        NearbyNameField(
                            name: peer.savedLabel,
                            label: NearbyCopy.name,
                            allowsBlank: false
                        ) { newName in
                            coordinator.renameRememberedPeer(
                                noisePublicKeyHex: peer.noisePublicKeyHex,
                                newLabel: newName
                            )
                        }
                        .padding(.top, 8)

                        VStack(spacing: 0) {
                            let theirName = peer.lastSeenNickname.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !theirName.isEmpty && theirName != peer.savedLabel.trimmingCharacters(in: .whitespacesAndNewlines) {
                                NearbySettingsValueRow(
                                    label: NearbyCopy.theirName,
                                    value: theirName,
                                    spoken: theirName,
                                    monospaced: false
                                )
                            }
                            if !peer.shortFingerprint.isEmpty {
                                NearbySettingsValueRow(
                                    label: NearbyCopy.key,
                                    value: peer.shortFingerprint,
                                    spoken: peer.shortFingerprint,
                                    monospaced: true
                                )
                            }
                        }
                        .padding(.top, 12)

                        Button(role: .destructive) {
                            HapticFeedback.selection()
                            coordinator.forgetRememberedPeer(noisePublicKeyHex: peer.noisePublicKeyHex)
                            dismiss()
                        } label: {
                            Text(NearbyCopy.forgetReceiver)
                                .font(.body.weight(.medium))
                                .foregroundStyle(.red)
                                .padding(.vertical, 14)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.plain)
                        .padding(.top, 24)
                    }
                    .padding(.horizontal)
                    .padding(.bottom, 32)
                }
                .scrollDismissesKeyboard(.interactively)
                .navigationTitle(peer.savedLabel)
                .toolbarBackground(.hidden, for: .navigationBar)
                .accessibilityIdentifier("nearbyReceiver")
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
    }
}

private struct NearbySettingsValueRow: View {
    let label: String
    let value: String
    let spoken: String
    let monospaced: Bool

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    Text(label)
                        .cashuText(.body)
                        .foregroundStyle(.primary)

                    valueText
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                HStack(spacing: 12) {
                    Text(label)
                        .cashuText(.body)
                        .foregroundStyle(.primary)

                    Spacer(minLength: 8)

                    valueText
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 14)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label), \(spoken)")
    }

    @ViewBuilder
    private var valueText: some View {
        if monospaced {
            Text(value)
                .cashuText(.monoBody)
                .foregroundStyle(.secondary)
        } else {
            Text(value)
                .cashuText(.callout)
                .foregroundStyle(.secondary)
        }
    }
}
