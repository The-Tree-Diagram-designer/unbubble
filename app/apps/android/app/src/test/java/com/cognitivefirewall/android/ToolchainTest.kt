package com.cognitivefirewall.android

import org.junit.Assert.assertNotNull
import org.junit.Test

class ToolchainTest {
    @Test
    fun sharedVectorsAreOnTheTestClasspath() {
        assertNotNull(javaClass.classLoader?.getResource("protection-machine.v1.json"))
    }
}
