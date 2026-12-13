package com.ismartcoding.plain.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ismartcoding.plain.MindCoreBrand
import com.ismartcoding.plain.i18n.*
import com.ismartcoding.plain.ui.base.CopyIconButton
import com.ismartcoding.plain.ui.base.PFeatureBanner
import com.ismartcoding.plain.ui.base.PFilledButton
import com.ismartcoding.plain.ui.theme.dialogSheetBackground
import org.jetbrains.compose.resources.stringResource
import com.ismartcoding.plain.ui.resources.Res as UiRes
import com.ismartcoding.plain.ui.resources.rocket as ui_drawable_rocket

/**
 * "Buy me a coffee" banner for MindCore-Desk. Opens a dialog listing the five supported USD
 * stablecoins (USDT, USDC, DAI, FDUSD, PYUSD). No PayPal / Ko-fi / WeChat / sponsor links.
 * Wallet addresses live in [MindCoreBrand.COFFEE_WALLETS].
 */
@Composable
fun PDonationBanner(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }
    if (showDialog) {
        StablecoinCoffeeDialog { showDialog = false }
    }

    PFeatureBanner(
        modifier = modifier,
        tag = stringResource(Res.string.donation),
        title = stringResource(Res.string.donation_title),
        description = stringResource(Res.string.donation_desc),
        buttonText = stringResource(Res.string.buy_me_a_coffee),
        onClick = {
            onClick?.invoke()
            showDialog = true
        },
        tagIcon = UiRes.drawable.ui_drawable_rocket,
        buttonIcon = UiRes.drawable.ui_drawable_rocket,
    )
}

@Composable
fun StablecoinCoffeeDialog(onDismiss: () -> Unit) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.dialogSheetBackground,
        onDismissRequest = onDismiss,
        title = { Text("Buy Oluwatobi (IAM) a coffee") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Support ${MindCoreBrand.PRODUCT_NAME} with crypto or a USD stablecoin. Always check the network before sending.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                MindCoreBrand.COFFEE_WALLETS.forEach { wallet ->
                    StablecoinRow(wallet)
                }
            }
        },
        confirmButton = {
            PFilledButton(text = "Close", buttonSize = ButtonSize.MEDIUM, onClick = onDismiss)
        },
    )
}

@Composable
private fun StablecoinRow(wallet: MindCoreBrand.StablecoinWallet) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${wallet.symbol} • ${wallet.name}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = wallet.network,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (wallet.hasAddress) wallet.address else MindCoreBrand.ADDRESS_PLACEHOLDER,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (wallet.hasAddress) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (wallet.hasAddress) {
                CopyIconButton(
                    text = wallet.address,
                    clipLabel = "${wallet.symbol} address",
                    onCopied = { ToastManager.showSuccessToast("${wallet.symbol} address copied") },
                )
            }
        }
    }
}
