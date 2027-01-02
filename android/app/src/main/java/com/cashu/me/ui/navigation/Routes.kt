package com.cashu.me.ui.navigation

/**
 * Compose Navigation routes.
 *
 * Top-level tab routes are bare strings used as `NavController` `startDestination`s and tab keys.
 * Pushed detail destinations take typed arguments embedded in the route path.
 *
 * Send/Receive flows and Scanner/Contactless are intentionally NOT routes:
 * flows are modal bottom sheets (`ui.shell.WalletFlowSheetHost`) and camera
 * surfaces are shell overlays (`ui.shell.CashuApp`).
 */
object Routes {
    // Top-level tabs
    const val HOME = "home"
    const val HISTORY = "history"
    const val MINTS = "mints"

    // With arguments
    const val MINT_DETAIL = "mints/{mintUrl}"
    // Keep the legacy `fresh` query in the route pattern so restored back stacks
    // from earlier builds continue to resolve. Success behavior is now uniform.
    // `history` marks a request reopened from History or Home: it wears Back
    // instead of the Close a new request from Receive has.
    const val CASHU_REQUEST_DETAIL = "request/{requestId}?fresh={fresh}&history={history}"
    const val REQUEST_TECHNICAL_DETAILS = "request/{requestId}/details"

    // A Lightning invoice, reusable invoice or Bitcoin address just made in
    // Receive. Reopened from Home or History it is one of the pages below.
    const val RECEIVE_REQUEST = "receive/{quoteId}"

    // A transaction's receipt and the pages it pushes, opened from Home or History.
    const val TRANSACTION_DETAIL = "transaction/{txId}"
    const val TRANSACTION_TECHNICAL_DETAILS = "transaction/{txId}/details"
    const val TRANSACTION_PENDING_ECASH = "transaction/{txId}/pending-ecash"
    const val DESCRIPTION = "description?label={label}&text={text}"

    // Wallet settings and sub-screens
    const val SETTINGS = "settings"
    const val SETTINGS_BACKUP_RESTORE = "settings/backup-restore"
    const val SETTINGS_RESTORE = "settings/backup-restore/restore"
    const val SETTINGS_RECOVER_DEPOSIT = "settings/backup-restore/recover-deposit"
    const val SETTINGS_APP_LOCK = "settings/app-lock"
    const val SETTINGS_CONTACTLESS = "settings/contactless"
    const val SETTINGS_NEARBY = "settings/nearby"
    const val SETTINGS_NEARBY_RECEIVER = "settings/nearby/receiver/{key}"
    const val SETTINGS_LIGHTNING = "settings/lightning"
    const val SETTINGS_P2PK = "settings/p2pk"
    const val SETTINGS_P2PK_ADVANCED = "settings/p2pk/advanced"
    const val SETTINGS_P2PK_KEY = "settings/p2pk/key/{keyId}"
    const val SETTINGS_NOSTR = "settings/nostr"
    const val SETTINGS_NWC = "settings/nostr/wallet-connect"
    const val SETTINGS_PRIVACY = "settings/privacy"
    const val SETTINGS_LICENSES = "settings/licenses"

    /** Top tabs in display order. */
    val TopTabs: List<TopTab> = listOf(
        TopTab.Home,
        TopTab.History,
        TopTab.Mints,
    )
}

enum class TopTab(val route: String, val label: String) {
    Home(Routes.HOME, "Wallet"),
    History(Routes.HISTORY, "History"),
    Mints(Routes.MINTS, "Mints"),
}
