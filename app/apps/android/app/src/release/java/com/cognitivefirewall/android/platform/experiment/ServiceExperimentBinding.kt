package com.cognitivefirewall.android.platform.experiment

/**
 * Release builds: no experiment, ever. The debug build type has its own file with the same name (src/debug); release
 * variants compile only src/main + src/release, so no debug experiment code is in a release APK (ExperimentGatingTest).
 */
internal object ServiceExperimentBinding {
    @Suppress("UNUSED_PARAMETER")
    fun captureRecord(app: String, record: Map<String, Any?>) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun step(step: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun marker(kind: String, text: String) = Unit

    fun create(host: () -> ServiceExperimentHost): ServiceExperiment? = null
}

/** Closed numeric trace only; never content, title, question answers or identifiers from the source app. Release builds emit nothing. */
object ReadingTraceBinding {
    @Suppress("UNUSED_PARAMETER")
    fun diagnostic(event: Int, value: Long) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun record(session: Long, event: Int, atMs: Long, durationMs: Long) = Unit
}
