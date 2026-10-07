package es.wiyarmir.pizco.testing.generated

/**
 * The JVM and the android host test read system property `PIZCO_SEQUENCE_SEED`; the apple and js
 * targets return null (fixed seed).
 */
expect fun sequenceSeedOverride(): Long?
