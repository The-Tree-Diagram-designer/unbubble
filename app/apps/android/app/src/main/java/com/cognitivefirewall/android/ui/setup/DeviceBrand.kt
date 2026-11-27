package com.cognitivefirewall.android.ui.setup

/*
 * Per-brand "allow autostart / unrestricted battery" guidance (OEM ROMs may kill background
 * services). Display only: nothing here changes a setting or weakens a privacy gate. The paths shown for each brand
 * are documentation-derived and UNVERIFIED on these devices; the copy says so.
 */

enum class DeviceBrand {
    /** Google Pixel, stock Android: no extra step is normally needed. */
    PIXEL,
    SAMSUNG,

    /** Xiaomi, Redmi, POCO (MIUI / HyperOS). */
    XIAOMI,

    /** OPPO, OnePlus, realme (ColorOS / OxygenOS / realme UI). */
    OPPO_ONEPLUS,

    /** vivo, iQOO (OriginOS / Funtouch OS). */
    VIVO,

    /** Huawei, Honor (EMUI / HarmonyOS / MagicOS). */
    HUAWEI_HONOR,
    OTHER,
}

/** Maps `Build.MANUFACTURER` / `Build.BRAND` (case-insensitive) to the guide to show first. */
fun deviceBrandOf(manufacturer: String?, brand: String?): DeviceBrand {
    val names = listOfNotNull(manufacturer, brand).map { it.trim().lowercase() }
    fun any(vararg keys: String) = names.any { it in keys }
    return when {
        any("google") -> DeviceBrand.PIXEL
        any("samsung") -> DeviceBrand.SAMSUNG
        any("xiaomi", "redmi", "poco") -> DeviceBrand.XIAOMI
        any("oppo", "oneplus", "realme") -> DeviceBrand.OPPO_ONEPLUS
        any("vivo", "iqoo") -> DeviceBrand.VIVO
        any("huawei", "honor") -> DeviceBrand.HUAWEI_HONOR
        else -> DeviceBrand.OTHER
    }
}

/** The detected brand first, then the others in a fixed order (every brand stays reachable). */
fun brandGuideOrder(detected: DeviceBrand): List<DeviceBrand> = listOf(detected) + DeviceBrand.entries.filter { it != detected }
