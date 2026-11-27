package com.cognitivefirewall.android.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceBrandTest {
    @Test
    fun manufacturerAndBrandMapToTheGuideShownFirst() {
        assertEquals(DeviceBrand.PIXEL, deviceBrandOf("Google", "google"))
        assertEquals(DeviceBrand.SAMSUNG, deviceBrandOf("samsung", "samsung"))
        assertEquals(DeviceBrand.XIAOMI, deviceBrandOf("Xiaomi", "Redmi"))
        assertEquals(DeviceBrand.XIAOMI, deviceBrandOf("Xiaomi", "POCO"))
        assertEquals(DeviceBrand.OPPO_ONEPLUS, deviceBrandOf("OnePlus", "OnePlus"))
        assertEquals(DeviceBrand.OPPO_ONEPLUS, deviceBrandOf("realme", "realme"))
        assertEquals(DeviceBrand.VIVO, deviceBrandOf("vivo", "iQOO"))
        assertEquals(DeviceBrand.HUAWEI_HONOR, deviceBrandOf("HONOR", "HONOR"))
        assertEquals(DeviceBrand.HUAWEI_HONOR, deviceBrandOf("HUAWEI", "HUAWEI"))
        assertEquals(DeviceBrand.OTHER, deviceBrandOf("Fairphone", "Fairphone"))
        assertEquals(DeviceBrand.OTHER, deviceBrandOf(null, null))
    }

    @Test
    fun everyBrandStaysReachableWithTheDetectedOneFirst() {
        for (b in DeviceBrand.entries) {
            val order = brandGuideOrder(b)
            assertEquals(b, order.first())
            assertEquals(DeviceBrand.entries.toSet(), order.toSet())
            assertEquals(DeviceBrand.entries.size, order.size)
        }
    }
}
