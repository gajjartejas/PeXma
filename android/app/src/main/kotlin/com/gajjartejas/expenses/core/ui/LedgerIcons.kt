package com.gajjartejas.expenses.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BakeryDining
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Chair
import androidx.compose.material.icons.outlined.Checkroom
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Hotel
import androidx.compose.material.icons.outlined.Icecream
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalBar
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.LocalGasStation
import androidx.compose.material.icons.outlined.LocalParking
import androidx.compose.material.icons.outlined.LocalPharmacy
import androidx.compose.material.icons.outlined.LocalPizza
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.LocalTaxi
import androidx.compose.material.icons.outlined.Luggage
import androidx.compose.material.icons.outlined.LunchDining
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Percent
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.ShoppingBasket
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Theaters
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.TwoWheeler
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material.icons.outlined.Wallet
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material.icons.outlined.Yard
import androidx.compose.ui.graphics.vector.ImageVector
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.TransactionType

/** An icon that a record can have. It is stored by [name]. [words] help to find it. */
data class NamedIcon(val name: String, val label: String, val words: String, val vector: ImageVector)

object LedgerIcons {
    /** The icons to choose from, by group. The web app has the same ones: shared/icons.json keeps both equal. */
    val groups: List<Pair<String, List<NamedIcon>>> = listOf(
        "Shopping" to listOf(
            NamedIcon("shopping_bag", "Shopping bag", "store buy", Icons.Outlined.ShoppingBag),
            NamedIcon("shopping_cart", "Cart", "supermarket groceries trolley", Icons.Outlined.ShoppingCart),
            NamedIcon("shopping_basket", "Basket", "groceries market", Icons.Outlined.ShoppingBasket),
            NamedIcon("storefront", "Shop", "store merchant", Icons.Outlined.Storefront),
            NamedIcon("checkroom", "Clothes", "fashion hanger dress", Icons.Outlined.Checkroom),
            NamedIcon("devices", "Devices", "electronics laptop computer", Icons.Outlined.Devices),
            NamedIcon("local_shipping", "Delivery", "truck courier parcel", Icons.Outlined.LocalShipping),
        ),
        "Food and drink" to listOf(
            NamedIcon("restaurant", "Restaurant", "food dining eat", Icons.Outlined.Restaurant),
            NamedIcon("local_cafe", "Coffee", "tea cafe cup", Icons.Outlined.LocalCafe),
            NamedIcon("lunch_dining", "Burger", "fast food lunch snack", Icons.Outlined.LunchDining),
            NamedIcon("local_pizza", "Pizza", "food", Icons.Outlined.LocalPizza),
            NamedIcon("bakery_dining", "Bakery", "bread croissant", Icons.Outlined.BakeryDining),
            NamedIcon("cake", "Cake", "birthday sweet", Icons.Outlined.Cake),
            NamedIcon("icecream", "Ice cream", "dessert", Icons.Outlined.Icecream),
            NamedIcon("cookie", "Cookie", "snack biscuit", Icons.Outlined.Cookie),
            NamedIcon("local_bar", "Drinks", "bar wine cocktail", Icons.Outlined.LocalBar),
        ),
        "Home and bills" to listOf(
            NamedIcon("home", "Home", "house rent", Icons.Outlined.Home),
            NamedIcon("chair", "Furniture", "sofa", Icons.Outlined.Chair),
            NamedIcon("lightbulb", "Light", "lamp idea", Icons.Outlined.Lightbulb),
            NamedIcon("bolt", "Electricity", "power energy", Icons.Outlined.Bolt),
            NamedIcon("water_drop", "Water", "bill", Icons.Outlined.WaterDrop),
            NamedIcon("local_fire_department", "Gas", "fire heating cooking", Icons.Outlined.LocalFireDepartment),
            NamedIcon("wifi", "Internet", "broadband network", Icons.Outlined.Wifi),
            NamedIcon("smartphone", "Phone", "mobile recharge upi", Icons.Outlined.Smartphone),
            NamedIcon("tv", "Television", "screen dth", Icons.Outlined.Tv),
            NamedIcon("receipt", "Bill", "invoice", Icons.Outlined.Receipt),
            NamedIcon("build", "Repairs", "tools service maintenance", Icons.Outlined.Build),
            NamedIcon("cleaning_services", "Cleaning", "broom maid", Icons.Outlined.CleaningServices),
            NamedIcon("yard", "Garden", "plant flower", Icons.Outlined.Yard),
        ),
        "Travel" to listOf(
            NamedIcon("directions_car", "Car", "drive vehicle", Icons.Outlined.DirectionsCar),
            NamedIcon("local_gas_station", "Fuel", "petrol diesel", Icons.Outlined.LocalGasStation),
            NamedIcon("two_wheeler", "Bike", "scooter motorcycle", Icons.Outlined.TwoWheeler),
            NamedIcon("directions_bus", "Bus", "transport", Icons.Outlined.DirectionsBus),
            NamedIcon("train", "Train", "metro railway", Icons.Outlined.Train),
            NamedIcon("local_taxi", "Taxi", "cab ride", Icons.Outlined.LocalTaxi),
            NamedIcon("flight", "Flight", "plane airline", Icons.Outlined.Flight),
            NamedIcon("hotel", "Hotel", "bed stay", Icons.Outlined.Hotel),
            NamedIcon("luggage", "Luggage", "trip bag", Icons.Outlined.Luggage),
            NamedIcon("beach_access", "Holiday", "beach umbrella vacation", Icons.Outlined.BeachAccess),
            NamedIcon("local_parking", "Parking", "toll", Icons.Outlined.LocalParking),
        ),
        "Health and care" to listOf(
            NamedIcon("favorite", "Health", "heart love", Icons.Outlined.FavoriteBorder),
            NamedIcon("medical_services", "Doctor", "hospital medicine", Icons.Outlined.MedicalServices),
            NamedIcon("local_pharmacy", "Pharmacy", "medicine chemist", Icons.Outlined.LocalPharmacy),
            NamedIcon("fitness_center", "Gym", "fitness sport", Icons.Outlined.FitnessCenter),
            NamedIcon("spa", "Beauty", "salon wellness", Icons.Outlined.Spa),
            NamedIcon("content_cut", "Haircut", "barber scissors salon", Icons.Outlined.ContentCut),
            NamedIcon("child_care", "Child", "baby kids", Icons.Outlined.ChildCare),
            NamedIcon("pets", "Pet", "dog cat vet", Icons.Outlined.Pets),
        ),
        "Free time" to listOf(
            NamedIcon("movie", "Film", "video ott streaming", Icons.Outlined.Movie),
            NamedIcon("theaters", "Cinema", "movie entertainment", Icons.Outlined.Theaters),
            NamedIcon("headphones", "Headphones", "audio podcast", Icons.Outlined.Headphones),
            NamedIcon("music_note", "Music", "song", Icons.Outlined.MusicNote),
            NamedIcon("sports_esports", "Games", "gaming console", Icons.Outlined.SportsEsports),
            NamedIcon("sports_soccer", "Sport", "football cricket", Icons.Outlined.SportsSoccer),
            NamedIcon("photo_camera", "Camera", "photo", Icons.Outlined.PhotoCamera),
            NamedIcon("palette", "Art", "hobby paint", Icons.Outlined.Palette),
            NamedIcon("menu_book", "Books", "reading", Icons.AutoMirrored.Outlined.MenuBook),
            NamedIcon("school", "Education", "college course fees", Icons.Outlined.School),
            NamedIcon("celebration", "Party", "festival diwali", Icons.Outlined.Celebration),
            NamedIcon("card_giftcard", "Gift", "present voucher", Icons.Outlined.CardGiftcard),
            NamedIcon("volunteer_activism", "Donation", "charity temple", Icons.Outlined.VolunteerActivism),
        ),
        "Money and work" to listOf(
            NamedIcon("account_balance", "Bank", "account", Icons.Outlined.AccountBalance),
            NamedIcon("credit_card", "Card", "debit credit", Icons.Outlined.CreditCard),
            NamedIcon("account_balance_wallet", "Wallet", "purse", Icons.Outlined.AccountBalanceWallet),
            NamedIcon("savings", "Savings", "piggy bank deposit ppf", Icons.Outlined.Savings),
            NamedIcon("payments", "Cash", "money notes", Icons.Outlined.Payments),
            NamedIcon("currency_rupee", "Rupee", "money inr", Icons.Outlined.CurrencyRupee),
            NamedIcon("qr_code", "QR code", "upi scan pay", Icons.Outlined.QrCode),
            NamedIcon("trending_up", "Investment", "stocks mutual fund", Icons.AutoMirrored.Outlined.TrendingUp),
            NamedIcon("percent", "Percent", "tax interest discount", Icons.Outlined.Percent),
            NamedIcon("verified_user", "Insurance", "shield policy", Icons.Outlined.VerifiedUser),
            NamedIcon("work", "Work", "office salary business", Icons.Outlined.Work),
        ),
        "Online" to listOf(
            NamedIcon("cloud", "Cloud", "storage", Icons.Outlined.Cloud),
            NamedIcon("language", "Website", "web internet domain", Icons.Outlined.Language),
            NamedIcon("dns", "Hosting", "server", Icons.Outlined.Dns),
            NamedIcon("apps", "Apps", "software subscription", Icons.Outlined.Apps),
            NamedIcon("star", "Star", "favourite other", Icons.Outlined.Star),
        ),
    )

    private val byName = groups.flatMap { it.second }.associateBy { it.name }

    /** The icon with this name, or null for an emoji or a name that only a newer version of the app knows. */
    fun named(name: String?): NamedIcon? = byName[name]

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
