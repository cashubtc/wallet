enum WalletMnemonicRollback {
    static func restore(
        previousMnemonic: String?,
        secureStorage: SecureStorageProtocol
    ) throws {
        if let previousMnemonic {
            try secureStorage.saveSecret(
                previousMnemonic,
                forKey: StorageKeys.Secure.mnemonic
            )
        } else {
            try secureStorage.deleteSecret(forKey: StorageKeys.Secure.mnemonic)
        }
    }
}
