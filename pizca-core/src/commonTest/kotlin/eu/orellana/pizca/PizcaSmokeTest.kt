package eu.orellana.pizca

import kotlin.test.Test
import kotlin.test.assertEquals

class PizcaSmokeTest {
    @Test fun versionIsSet() = assertEquals("0.1.0-SNAPSHOT", Pizca.VERSION)
}
