package es.wiyarmir.pizco.testing.generated

actual fun sequenceSeedOverride(): Long? = System.getProperty("PIZCO_SEQUENCE_SEED")?.toLongOrNull()
