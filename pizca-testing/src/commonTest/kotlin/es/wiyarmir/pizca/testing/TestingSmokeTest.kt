package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.Pizca
import kotlin.test.Test
import kotlin.test.assertEquals

class TestingSmokeTest {
    @Test fun coreVersionMatches() = assertEquals(Pizca.VERSION, PizcaTesting.coreVersion)
}
