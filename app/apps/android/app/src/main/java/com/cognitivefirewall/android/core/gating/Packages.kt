package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference package catalogs (sensitive tiers).
 *
 * Best-effort and user-extendable: Android package IDs vary by region, OEM and app version, so
 * these lists can never be complete. They only ever narrow what may be scanned. The lists MUST be
 * identical (content and order) to the TypeScript reference; the shared vector file pins them under
 * `catalogs` and the JVM tests compare. Nothing here requires QUERY_ALL_PACKAGES.
 */

/**
 * Curated sensitive categories. Renamed in contract 2.5.0 (breaking for the vector file):
 * `bank` -> `banking`, `crypto` -> `brokerage_crypto` (now also brokerages), `private_messenger` -> `messenger`.
 */
@Serializable
enum class SensitiveCategory(val appCategory: AppSensitivityCategory) {
    @SerialName("banking") BANKING(AppSensitivityCategory.BANKING),
    @SerialName("payments_wallet") PAYMENTS_WALLET(AppSensitivityCategory.PAYMENTS_WALLET),
    @SerialName("brokerage_crypto") BROKERAGE_CRYPTO(AppSensitivityCategory.BROKERAGE_CRYPTO),
    @SerialName("password_manager") PASSWORD_MANAGER(AppSensitivityCategory.PASSWORD_MANAGER),
    @SerialName("authenticator") AUTHENTICATOR(AppSensitivityCategory.AUTHENTICATOR),
    @SerialName("messenger") MESSENGER(AppSensitivityCategory.MESSENGER),
    @SerialName("sms") SMS(AppSensitivityCategory.SMS),
    @SerialName("email") EMAIL(AppSensitivityCategory.EMAIL),
}

/**
 * Tiers. BLOCKED (not selectable): never read in any scope, and no grant, confirmation or policy
 * can change that. WARN (selectable with a strong warning): read only after an explicit, confirmed user allow
 * (`explicit_user_action` + `confirmSensitive`, recorded as `sensitiveConfirmed`). NORMAL: an ordinary app
 * the user may select.
 */
@Serializable
enum class AppSensitivityTier {
    @SerialName("blocked") BLOCKED,
    @SerialName("warn") WARN,
    @SerialName("normal") NORMAL,
}

/**
 * Every category [classifyAppSensitivity] reports: the curated ones plus SYSTEM (never-scan surfaces:
 * system UI, launchers, keyboards, settings and permission UI), OWN_APP (this app), UNIDENTIFIED (malformed
 * package id) and USER_LISTED (the user's own extra sensitive list).
 */
@Serializable
enum class AppSensitivityCategory {
    @SerialName("banking") BANKING,
    @SerialName("payments_wallet") PAYMENTS_WALLET,
    @SerialName("brokerage_crypto") BROKERAGE_CRYPTO,
    @SerialName("password_manager") PASSWORD_MANAGER,
    @SerialName("authenticator") AUTHENTICATOR,
    @SerialName("messenger") MESSENGER,
    @SerialName("sms") SMS,
    @SerialName("email") EMAIL,
    @SerialName("system") SYSTEM,
    @SerialName("own_app") OWN_APP,
    @SerialName("unidentified") UNIDENTIFIED,
    @SerialName("user_listed") USER_LISTED,
}

/**
 * Normative category -> tier map (pinned in the vector file as `catalogs.categoryTiers`, in category order;
 * never NORMAL).
 */
val SENSITIVE_CATEGORY_TIERS: Map<AppSensitivityCategory, AppSensitivityTier> = linkedMapOf(
    AppSensitivityCategory.BANKING to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.PAYMENTS_WALLET to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.BROKERAGE_CRYPTO to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.PASSWORD_MANAGER to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.AUTHENTICATOR to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.MESSENGER to AppSensitivityTier.WARN,
    AppSensitivityCategory.SMS to AppSensitivityTier.WARN,
    AppSensitivityCategory.EMAIL to AppSensitivityTier.WARN,
    AppSensitivityCategory.SYSTEM to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.OWN_APP to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.UNIDENTIFIED to AppSensitivityTier.BLOCKED,
    AppSensitivityCategory.USER_LISTED to AppSensitivityTier.WARN,
)

/** Tier of a category (every category has one; see [SENSITIVE_CATEGORY_TIERS]). */
fun tierOf(category: AppSensitivityCategory): AppSensitivityTier = SENSITIVE_CATEGORY_TIERS.getValue(category)

data class SensitivePackageEntry(val appId: String, val category: SensitiveCategory)

/** Curated well-known packages excluded by default (US / EU / China). Only IDs we are confident exist. */
val SENSITIVE_PACKAGE_CATALOG: List<SensitivePackageEntry> = listOf(
    // Payments / wallets
    SensitivePackageEntry("com.google.android.apps.walletnfcrel", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.google.android.apps.nbu.paisa.user", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.samsung.android.spay", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.paypal.android.p2pmobile", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.venmo", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.squareup.cash", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.zellepay.zelle", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.revolut.revolut", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.transferwise.android", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.eg.android.AlipayGphone", SensitiveCategory.PAYMENTS_WALLET),
    SensitivePackageEntry("com.unionpay", SensitiveCategory.PAYMENTS_WALLET),
    // Banks
    SensitivePackageEntry("com.chase.sig.android", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.wf.wellsfargomobile", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.infonow.bofa", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.konylabs.capitalone", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.citi.citimobile", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.usaa.mobile.android.usaa", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.americanexpress.android.acctsvcs.us", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.barclays.android.barclaysmobilebanking", SensitiveCategory.BANKING),
    SensitivePackageEntry("uk.co.hsbc.hsbcukmobilebanking", SensitiveCategory.BANKING),
    SensitivePackageEntry("co.uk.getmondo", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.starlingbank.android", SensitiveCategory.BANKING),
    SensitivePackageEntry("de.number26.android", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.starfinanz.smob.android.sfinanzstatus", SensitiveCategory.BANKING),
    SensitivePackageEntry("cmb.pb", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.icbc", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.chinamworld.main", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.chinamworld.bocmbci", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.android.bankabc", SensitiveCategory.BANKING),
    SensitivePackageEntry("com.bankcomm.Bankcomm", SensitiveCategory.BANKING),
    // Brokerages, crypto exchanges / wallets
    SensitivePackageEntry("com.robinhood.android", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("com.fidelity.android", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("com.schwab.mobile", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("com.coinbase.android", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("com.binance.dev", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("com.wallet.crypto.trustapp", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitivePackageEntry("io.metamask", SensitiveCategory.BROKERAGE_CRYPTO),
    // Private messengers
    SensitivePackageEntry("com.whatsapp", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.whatsapp.w4b", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("org.telegram.messenger", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("org.thoughtcrime.securesms", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.facebook.orca", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("jp.naver.line.android", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.viber.voip", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.kakao.talk", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("ch.threema.app", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.discord", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.tencent.mm", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.tencent.mobileqq", SensitiveCategory.MESSENGER),
    SensitivePackageEntry("com.alibaba.android.rimet", SensitiveCategory.MESSENGER),
    // SMS / MMS
    SensitivePackageEntry("com.google.android.apps.messaging", SensitiveCategory.SMS),
    SensitivePackageEntry("com.samsung.android.messaging", SensitiveCategory.SMS),
    SensitivePackageEntry("com.android.mms", SensitiveCategory.SMS),
    SensitivePackageEntry("com.android.messaging", SensitiveCategory.SMS),
    // Email
    SensitivePackageEntry("com.google.android.gm", SensitiveCategory.EMAIL),
    SensitivePackageEntry("com.microsoft.office.outlook", SensitiveCategory.EMAIL),
    SensitivePackageEntry("com.yahoo.mobile.client.android.mail", SensitiveCategory.EMAIL),
    SensitivePackageEntry("ch.protonmail.android", SensitiveCategory.EMAIL),
    SensitivePackageEntry("com.samsung.android.email.provider", SensitiveCategory.EMAIL),
    // Password managers
    SensitivePackageEntry("com.x8bit.bitwarden", SensitiveCategory.PASSWORD_MANAGER),
    SensitivePackageEntry("com.agilebits.onepassword", SensitiveCategory.PASSWORD_MANAGER),
    SensitivePackageEntry("com.lastpass.lpandroid", SensitiveCategory.PASSWORD_MANAGER),
    SensitivePackageEntry("com.dashlane", SensitiveCategory.PASSWORD_MANAGER),
    SensitivePackageEntry("keepass2android.keepass2android", SensitiveCategory.PASSWORD_MANAGER),
    SensitivePackageEntry("com.kunzisoft.keepass.free", SensitiveCategory.PASSWORD_MANAGER),
    // Authenticators
    SensitivePackageEntry("com.google.android.apps.authenticator2", SensitiveCategory.AUTHENTICATOR),
    SensitivePackageEntry("com.azure.authenticator", SensitiveCategory.AUTHENTICATOR),
    SensitivePackageEntry("com.authy.authy", SensitiveCategory.AUTHENTICATOR),
    SensitivePackageEntry("com.duosecurity.duomobile", SensitiveCategory.AUTHENTICATOR),
    SensitivePackageEntry("org.fedorahosted.freeotp", SensitiveCategory.AUTHENTICATOR),
    SensitivePackageEntry("com.beemdevelopment.aegis", SensitiveCategory.AUTHENTICATOR),
)

val DEFAULT_SENSITIVE_PACKAGES: List<String> = SENSITIVE_PACKAGE_CATALOG.map { it.appId }

data class SensitiveTokenEntry(val token: String, val category: SensitiveCategory)

/**
 * Lower-case substrings that classify an otherwise unknown package (token heuristic).
 * Deliberately broad (fail closed). Order is normative: the first matching token wins, and every
 * BLOCKED-tier token comes before every WARN-tier token, so a package matching both (e.g. "paychat") is
 * not selectable. Finance / payment / brokerage-crypto / password / authenticator tokens -> BLOCKED;
 * messenger-like tokens -> WARN. A blocked false positive (e.g. "auth" in "author", "exchange" in
 * "stackexchange") makes that unknown app unselectable until the catalogs are fixed.
 */
val SENSITIVE_TOKEN_CATALOG: List<SensitiveTokenEntry> = listOf(
    // blocked: banking
    SensitiveTokenEntry("bank", SensitiveCategory.BANKING),
    // blocked: payments_wallet
    SensitiveTokenEntry("pay", SensitiveCategory.PAYMENTS_WALLET),
    SensitiveTokenEntry("wallet", SensitiveCategory.PAYMENTS_WALLET),
    // blocked: banking
    SensitiveTokenEntry("financ", SensitiveCategory.BANKING),
    SensitiveTokenEntry("credit", SensitiveCategory.BANKING),
    SensitiveTokenEntry("loan", SensitiveCategory.BANKING),
    // blocked: brokerage_crypto
    SensitiveTokenEntry("crypto", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitiveTokenEntry("coin", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitiveTokenEntry("binance", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitiveTokenEntry("securities", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitiveTokenEntry("broker", SensitiveCategory.BROKERAGE_CRYPTO),
    SensitiveTokenEntry("exchange", SensitiveCategory.BROKERAGE_CRYPTO),
    // blocked: authenticator
    SensitiveTokenEntry("auth", SensitiveCategory.AUTHENTICATOR),
    SensitiveTokenEntry("otp", SensitiveCategory.AUTHENTICATOR),
    SensitiveTokenEntry("2fa", SensitiveCategory.AUTHENTICATOR),
    // blocked: password_manager
    SensitiveTokenEntry("password", SensitiveCategory.PASSWORD_MANAGER),
    SensitiveTokenEntry("passwd", SensitiveCategory.PASSWORD_MANAGER),
    SensitiveTokenEntry("passkey", SensitiveCategory.PASSWORD_MANAGER),
    SensitiveTokenEntry("keepass", SensitiveCategory.PASSWORD_MANAGER),
    SensitiveTokenEntry("keychain", SensitiveCategory.PASSWORD_MANAGER),
    SensitiveTokenEntry("vault", SensitiveCategory.PASSWORD_MANAGER),
    // blocked: banking
    SensitiveTokenEntry("yinhang", SensitiveCategory.BANKING),
    // blocked: payments_wallet
    SensitiveTokenEntry("zhifu", SensitiveCategory.PAYMENTS_WALLET),
    SensitiveTokenEntry("qianbao", SensitiveCategory.PAYMENTS_WALLET),
    // blocked: banking
    SensitiveTokenEntry("jinrong", SensitiveCategory.BANKING),
    // blocked: brokerage_crypto
    SensitiveTokenEntry("zhengquan", SensitiveCategory.BROKERAGE_CRYPTO),
    // blocked: banking
    SensitiveTokenEntry("xinyongka", SensitiveCategory.BANKING),
    SensitiveTokenEntry("licai", SensitiveCategory.BANKING),
    // warn: messenger
    SensitiveTokenEntry("messenger", SensitiveCategory.MESSENGER),
    SensitiveTokenEntry("messag", SensitiveCategory.MESSENGER),
    SensitiveTokenEntry("chat", SensitiveCategory.MESSENGER),
    // warn: sms
    SensitiveTokenEntry("sms", SensitiveCategory.SMS),
    SensitiveTokenEntry("mms", SensitiveCategory.SMS),
    // warn: email
    SensitiveTokenEntry("mail", SensitiveCategory.EMAIL),
)

/** The tokens alone, in normative order (all blocked-tier tokens first). */
val SENSITIVE_PACKAGE_TOKENS: List<String> = SENSITIVE_TOKEN_CATALOG.map { it.token }

@Serializable
enum class NeverScanCategory {
    @SerialName("system") SYSTEM,
    @SerialName("system_ui") SYSTEM_UI,
    @SerialName("launcher") LAUNCHER,
    @SerialName("input_method") INPUT_METHOD,
    @SerialName("permission_controller") PERMISSION_CONTROLLER,
    @SerialName("package_installer") PACKAGE_INSTALLER,
    @SerialName("settings") SETTINGS,
    @SerialName("system_services") SYSTEM_SERVICES,
    @SerialName("accessibility") ACCESSIBILITY,
}

data class NeverScanEntry(val appId: String, val category: NeverScanCategory)

/**
 * Surfaces that are never scanned and never prompted for: not attributable to one app (shade,
 * launcher widgets, keyboards) or security UI (permissions, sign-in, settings). At runtime the
 * Android layer must add the default HOME and enabled IME packages via `extraNeverScanPackages`.
 */
val NEVER_SCAN_CATALOG: List<NeverScanEntry> = listOf(
    NeverScanEntry("android", NeverScanCategory.SYSTEM),
    NeverScanEntry("com.android.systemui", NeverScanCategory.SYSTEM_UI),
    NeverScanEntry("com.google.android.apps.nexuslauncher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.android.launcher3", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.android.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.sec.android.app.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.miui.home", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.huawei.android.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.oppo.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.bbk.launcher2", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.teslacoilsw.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.microsoft.launcher", NeverScanCategory.LAUNCHER),
    NeverScanEntry("com.google.android.inputmethod.latin", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.android.inputmethod.latin", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.google.android.inputmethod.pinyin", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.samsung.android.honeyboard", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.touchtype.swiftkey", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.baidu.input", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.sohu.inputmethod.sogou", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.iflytek.inputmethod", NeverScanCategory.INPUT_METHOD),
    NeverScanEntry("com.google.android.permissioncontroller", NeverScanCategory.PERMISSION_CONTROLLER),
    NeverScanEntry("com.android.permissioncontroller", NeverScanCategory.PERMISSION_CONTROLLER),
    NeverScanEntry("com.google.android.packageinstaller", NeverScanCategory.PACKAGE_INSTALLER),
    NeverScanEntry("com.android.packageinstaller", NeverScanCategory.PACKAGE_INSTALLER),
    NeverScanEntry("com.android.settings", NeverScanCategory.SETTINGS),
    NeverScanEntry("com.google.android.gms", NeverScanCategory.SYSTEM_SERVICES),
    NeverScanEntry("com.google.android.marvin.talkback", NeverScanCategory.ACCESSIBILITY),
)

val NEVER_SCAN_PACKAGES: List<String> = NEVER_SCAN_CATALOG.map { it.appId }

/**
 * Our own applicationIds, identical to the TypeScript reference so the default config equals the
 * vectors' `defaultConfig`. `app.unbubble` is the installed id in app/build.gradle.kts (`.debug`
 * covers a possible applicationIdSuffix); `com.cognitivefirewall.android` is the id of earlier experimental builds
 * (they can still be installed next to it on a test device), and the `.app` ids are older candidate ids.
 * Production code must still build its config with [SelectiveAppsConfig.withRuntimeSurfaces] passing
 * `BuildConfig.APPLICATION_ID`: our own UI shows analysis results and manual inputs and must never
 * be fed back into analysis.
 */
val OWN_PACKAGE_PLACEHOLDERS: List<String> = listOf(
    "app.unbubble",
    "app.unbubble.debug",
    "com.cognitivefirewall.android",
    "com.cognitivefirewall.android.debug",
    "com.cognitivefirewall.app",
    "com.cognitivefirewall.app.debug",
)

private val ANDROID_PACKAGE_RE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

/** Android applicationId syntax (>= 2 dot-separated segments, <= 256 chars). Whole-string match. */
fun isWellFormedPackageName(appId: String): Boolean = appId.length <= 256 && ANDROID_PACKAGE_RE.matches(appId)

/** Why a package is (or is not) default-excluded. */
sealed interface SensitiveMatch {
    /** True for status "sensitive", false for "unknown" (the `status` field of the TS SensitiveMatch). */
    val isSensitive: Boolean

    data class Curated(val category: SensitiveCategory) : SensitiveMatch {
        override val isSensitive get() = true
    }

    data object UserList : SensitiveMatch {
        override val isSensitive get() = true
    }

    data class Token(val token: String, val category: SensitiveCategory) : SensitiveMatch {
        override val isSensitive get() = true
    }

    /** Malformed IDs fail closed as sensitive. */
    data object Malformed : SensitiveMatch {
        override val isSensitive get() = true
    }

    data object None : SensitiveMatch {
        override val isSensitive get() = false
    }
}

private val CURATED: Map<String, SensitiveCategory> = SENSITIVE_PACKAGE_CATALOG.associate { it.appId to it.category }

/**
 * Explains why a package is (or is not) default-excluded. Malformed IDs fail closed as sensitive. Does not
 * look at never-scan surfaces or our own package; [classifyAppSensitivity] does.
 */
fun matchSensitivePackage(appId: String, extraSensitive: List<String> = emptyList()): SensitiveMatch {
    if (!isWellFormedPackageName(appId)) return SensitiveMatch.Malformed
    CURATED[appId]?.let { return SensitiveMatch.Curated(it) }
    if (appId in extraSensitive) return SensitiveMatch.UserList
    // Well-formed IDs are ASCII, so locale-independent lowercasing equals JS toLowerCase().
    val lower = appId.lowercase()
    val hit = SENSITIVE_TOKEN_CATALOG.firstOrNull { lower.contains(it.token) }
    if (hit != null) return SensitiveMatch.Token(hit.token, hit.category)
    return SensitiveMatch.None
}

/** Default status for a package with no user grant: only ever SENSITIVE (pre-excluded) or UNKNOWN. */
fun classifySensitivePackage(appId: String, extraSensitive: List<String> = emptyList()): AppGrantStatus =
    if (matchSensitivePackage(appId, extraSensitive).isSensitive) AppGrantStatus.SENSITIVE else AppGrantStatus.UNKNOWN

private val NEVER_SCAN: Set<String> = NEVER_SCAN_PACKAGES.toHashSet()

fun isNeverScanPackage(appId: String, extraNeverScan: List<String> = emptyList()): Boolean =
    appId in NEVER_SCAN || appId in extraNeverScan
