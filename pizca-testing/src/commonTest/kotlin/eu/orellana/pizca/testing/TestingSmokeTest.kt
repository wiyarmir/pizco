package eu.orellana.pizca.testing

import eu.orellana.pizca.Pizca
import kotlin.test.Test
import kotlin.test.assertEquals

class TestingSmokeTest {
    @Test fun coreVersionMatches() = assertEquals(Pizca.VERSION, PizcaTesting.coreVersion)
}
