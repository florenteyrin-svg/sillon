package app.sillon.data

import kotlinx.serialization.Serializable

/** How the DJ goes from a song (left at [aOut] seconds) to the next one (which goes on from [bIn]). */
@Serializable
data class MixTransition(
    val status: String = "",
    val aOut: Double = 0.0,
    val bIn: Double = 0.0,
    val length: Double = 0.0,
)
