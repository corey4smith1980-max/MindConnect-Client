package com.ismartcoding.plain

/**
 * MindCore-Desk product identity, credits and "Buy me a coffee" crypto wallets.
 *
 * Product-facing credits only. Third-party/open-source copyright notices stay in the
 * LICENSE / NOTICE files shipped with the source and are intentionally NOT changed here.
 */
object MindCoreBrand {
    const val PRODUCT_NAME = "MindCore-Desk"
    const val WEBSITE = "https://mindcore.network"
    const val SUPPORT_EMAIL = "support@mindcore.network"

    /** Shown in Settings > About. Only the owner (Corey, nickname IAM) is credited. */
    const val DEVELOPER_NAME = "Corey"
    const val DEVELOPER_NICKNAME = "IAM"
    const val CREDITS_LINE = "Developed by IAM (Corey) for MindCore-Desk"

    data class StablecoinWallet(
        val symbol: String,
        val name: String,
        val network: String,
        /** Leave blank until the owner supplies the address; the UI shows "coming soon". */
        val address: String,
    ) {
        val hasAddress: Boolean get() = address.isNotBlank()
    }

    /** Shown in the UI for every wallet until the owner supplies a real address. */
    const val ADDRESS_PLACEHOLDER = "Address coming soon"

    /**
     * "Buy me a coffee" crypto wallets (major coins + stablecoins), each with its network.
     * TODO(owner/IAM): paste the receiving address for each entry before publishing a release.
     * No real addresses are baked yet; the UI shows [ADDRESS_PLACEHOLDER].
     */
    val COFFEE_WALLETS: List<StablecoinWallet> = listOf(
        StablecoinWallet(symbol = "BTC", name = "Bitcoin", network = "Bitcoin (BTC)", address = ""),
        StablecoinWallet(symbol = "USDT", name = "Tether USD", network = "Tron (TRC-20)", address = ""),
        StablecoinWallet(symbol = "USDT", name = "Tether USD", network = "Ethereum (ERC-20)", address = ""),
        StablecoinWallet(symbol = "ETH", name = "Ether", network = "Ethereum (ERC-20)", address = ""),
        StablecoinWallet(symbol = "USDC", name = "USD Coin", network = "Ethereum (ERC-20)", address = ""),
        StablecoinWallet(symbol = "LTC", name = "Litecoin", network = "Litecoin (LTC)", address = ""),
        StablecoinWallet(symbol = "XMR", name = "Monero", network = "Monero (XMR)", address = ""),
        StablecoinWallet(symbol = "DAI", name = "Dai", network = "Ethereum (ERC-20)", address = ""),
        StablecoinWallet(symbol = "FDUSD", name = "First Digital USD", network = "BNB Smart Chain (BEP-20)", address = ""),
        StablecoinWallet(symbol = "PYUSD", name = "PayPal USD", network = "Ethereum (ERC-20)", address = ""),
    )
}
