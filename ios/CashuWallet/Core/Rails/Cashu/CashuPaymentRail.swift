import Foundation

/// The ecash rail, as an adapter over the existing `WalletManager`. It exposes
/// balance, activity and availability so the registry can aggregate, and
/// answers `canPay` for routing. It does not run payments: with Private on,
/// the existing Send and Receive flows run unchanged.
@MainActor
final class CashuPaymentRail: PaymentRail {
    let id = PaymentRailID.cashu
    let privacy = PaymentPrivacy.private

    private weak var walletManager: WalletManager?

    init(walletManager: WalletManager) {
        self.walletManager = walletManager
    }

    private var mints: [MintInfo] { walletManager?.mints ?? [] }

    var isAvailable: Bool { !mints.isEmpty }

    var balance: RailBalance {
        RailBalance(
            spendableSat: walletManager?.balance ?? 0,
            pendingIncomingSat: walletManager?.pendingBalance ?? 0,
            pendingOutgoingSat: 0
        )
    }

    var activity: [RailActivity] {
        (walletManager?.transactions ?? [])
            .filter { CurrencyRegistry.isSatoshiUnit($0.unit) }
            .map { transaction in
                RailActivity(
                    id: transaction.id,
                    railID: id,
                    direction: transaction.type == .incoming ? .incoming : .outgoing,
                    amountSat: transaction.amount,
                    feeSat: transaction.fee > 0 ? transaction.fee : nil,
                    feeRateSatPerVb: nil,
                    date: transaction.date,
                    confirmations: transaction.status == .pending ? 0 : 1,
                    blockHeight: nil,
                    counterparty: nil,
                    ownAddress: nil,
                    reference: transaction.preimage,
                    canSpeedUp: false
                )
            }
    }

    func canPay(_ destination: PaymentDestination) -> Bool {
        switch destination.kind {
        case .bitcoinAddress:
            return destination.isSatUnit && mints.contains { $0.supportedMeltMethods.contains(.onchain) }
        case .lightningInvoice:
            return mints.contains { $0.supportedMeltMethods.contains(.bolt11) }
        case .lightningOffer:
            return mints.contains { $0.supportedMeltMethods.contains(.bolt12) }
        case .lightningAddress:
            return mints.contains {
                $0.supportedMeltMethods.contains(.bolt11) || $0.supportedMeltMethods.contains(.bolt12)
            }
        case .cashuToken, .cashuRequest:
            return isAvailable
        }
    }

    /// Receive uses the active mint, as the Receive screen does.
    func canReceive(_ kind: ReceiveKind) -> Bool {
        let methods = walletManager?.activeMint?.supportedMintMethods ?? []
        switch kind {
        case .onchainAddress: return methods.contains(.onchain)
        case .lightningInvoice: return methods.contains(.bolt11)
        case .reusableOffer: return methods.contains(.bolt12)
        case .ecash: return isAvailable
        }
    }

    func refresh() async {
        guard let walletManager else { return }
        await walletManager.syncPendingMintQuotes(force: true)
        await walletManager.checkAllPendingTokens()
    }
}
