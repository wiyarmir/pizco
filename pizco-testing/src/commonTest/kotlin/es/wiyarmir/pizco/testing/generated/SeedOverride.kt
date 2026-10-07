package es.wiyarmir.pizco.testing.generated

/**
 * JVM reads system property `PIZCO_SEQUENCE_SEED`; every other target returns null (fixed seed).
 */
expect fun sequenceSeedOverride(): Long?
