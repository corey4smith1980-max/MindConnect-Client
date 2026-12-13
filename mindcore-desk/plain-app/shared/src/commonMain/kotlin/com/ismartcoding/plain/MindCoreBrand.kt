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

    /** Shown in Settings > About. Personal developer credit only; the org stays MindCore. */
    const val DEVELOPER_NAME = "Oluwatobi (IAM)"
    const val DEVELOPER_NICKNAME = "Oluwatobi (IAM)"
    const val CREDITS_LINE = "Developed by Oluwatobi (IAM) for MindCore-Desk"

    data class StablecoinWallet(
        val symbol: String,
        val name: String,
        val network: String,
        val address: String,
    ) {
        val hasAddress: Boolean get() = address.isNotBlank()
    }

    /** Shown in the UI only if a wallet address is still blank. */
    const val ADDRESS_PLACEHOLDER = "Address coming soon"

    val COFFEE_WALLETS: List<StablecoinWallet> = listOf(
        StablecoinWallet(symbol = "BTC", name = "Bitcoin", network = "Bitcoin (BTC)", address = "bc1qj0rsjcek22nuxrjlm8yajp7lm5rl37235yvzxk"),
        StablecoinWallet(symbol = "USDT", name = "Tether USD", network = "Tron (TRC-20)", address = "TP5xpj5MQo5NPecyt7Cm9Q6vQAWFCYNrdX"),
        StablecoinWallet(symbol = "USDT", name = "Tether USD", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
        StablecoinWallet(symbol = "ETH", name = "Ether", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
        StablecoinWallet(symbol = "USDC", name = "USD Coin", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
        StablecoinWallet(symbol = "LTC", name = "Litecoin", network = "Litecoin (LTC)", address = "ltc1qg0e63gvgxxx0yz3n246ap374ad279rauk0wvqp"),
        StablecoinWallet(symbol = "XMR", name = "Monero", network = "Monero (XMR)", address = "877ivcbNoQaWJQKYvnLHuaWpybvJzV8iJhHpnsCGjeJpZEX6TcxEspRin7S4K3zaFx1Hfm5Y8c8HBSXNRqvoQ7p6218J5K6"),
        StablecoinWallet(symbol = "DAI", name = "Dai", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
        StablecoinWallet(symbol = "FDUSD", name = "First Digital USD", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
        StablecoinWallet(symbol = "PYUSD", name = "PayPal USD", network = "Ethereum (ERC-20)", address = "0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0"),
    )
}
