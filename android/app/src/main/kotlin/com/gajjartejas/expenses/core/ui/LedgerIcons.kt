package com.gajjartejas.expenses.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Checkroom
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LocalGasStation
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Percent
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.ShoppingBasket
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Theaters
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Wallet
import androidx.compose.ui.graphics.vector.ImageVector
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.TransactionType

object LedgerIcons {
    val categoryChoices: List<Pair<String, ImageVector>> = listOf(
        "shopping_bag" to Icons.Outlined.ShoppingBag,
        "devices" to Icons.Outlined.Devices,
        "restaurant" to Icons.Outlined.Restaurant,
        "shopping_basket" to Icons.Outlined.ShoppingBasket,
        "cookie" to Icons.Outlined.Cookie,
        "checkroom" to Icons.Outlined.Checkroom,
        "home" to Icons.Outlined.Home,
        "cloud" to Icons.Outlined.Cloud,
        "language" to Icons.Outlined.Language,
        "dns" to Icons.Outlined.Dns,
        "apps" to Icons.Outlined.Apps,
        "movie" to Icons.Outlined.Movie,
        "directions_car" to Icons.Outlined.DirectionsCar,
        "local_gas_station" to Icons.Outlined.LocalGasStation,
        "build" to Icons.Outlined.Build,
        "verified_user" to Icons.Outlined.VerifiedUser,
        "receipt" to Icons.Outlined.Receipt,
        "favorite" to Icons.Outlined.FavoriteBorder,
        "theaters" to Icons.Outlined.Theaters,
        "payments" to Icons.Outlined.Payments,
        "percent" to Icons.Outlined.Percent,
    )

    private val byName = categoryChoices.toMap()

    fun category(name: String?): ImageVector = name?.let { byName[it] } ?: Icons.Outlined.Category

    fun source(type: PaymentSourceType): ImageVector = when (type) {
        PaymentSourceType.BANK_ACCOUNT -> Icons.Outlined.AccountBalance
        PaymentSourceType.CREDIT_CARD -> Icons.Outlined.CreditCard
        PaymentSourceType.CASH -> Icons.Outlined.Payments
        PaymentSourceType.DIGITAL_WALLET -> Icons.Outlined.AccountBalanceWallet
        PaymentSourceType.INVESTMENT_ACCOUNT -> Icons.Outlined.TrendingUp
        PaymentSourceType.PPF -> Icons.Outlined.Savings
        PaymentSourceType.OTHER -> Icons.Outlined.Wallet
    }

    fun transaction(type: TransactionType): ImageVector = when (type) {
        TransactionType.PURCHASE -> Icons.Outlined.ShoppingBag
        TransactionType.CASHBACK -> Icons.Outlined.Redeem
        TransactionType.REFUND -> Icons.AutoMirrored.Outlined.Undo
        TransactionType.REVERSAL -> Icons.AutoMirrored.Outlined.Undo
        TransactionType.TRANSFER -> Icons.Outlined.SwapHoriz
        TransactionType.PAYMENT -> Icons.Outlined.CreditCard
        TransactionType.ADJUSTMENT -> Icons.Outlined.EditNote
        TransactionType.INTEREST -> Icons.Outlined.Percent
        TransactionType.FOREX_FEE -> Icons.Outlined.CurrencyExchange
        TransactionType.TAX, TransactionType.BANK_FEE -> Icons.AutoMirrored.Outlined.ReceiptLong
        TransactionType.DEPOSIT, TransactionType.WITHDRAWAL, TransactionType.INVESTMENT -> Icons.Outlined.AccountBalance
        TransactionType.OTHER -> Icons.Outlined.Receipt
    }
}
