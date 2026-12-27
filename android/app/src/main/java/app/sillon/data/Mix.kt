package app.sillon.data

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** How the DJ goes from a song (left at [aOut] seconds) to the next one (which goes on from [bIn]). */
@Serializable
data class MixTransition(
    val status: String = "",
    val aOut: Double = 0.0,
    val bIn: Double = 0.0,
    val length: Double = 0.0,
    val style: String = "",
    val bpmFrom: Double = 0.0,
    val bpmTo: Double = 0.0,
) {
    /** "Mix 96 → 120 BPM". */
    fun label(): String = if (bpmFrom > 0 && bpmTo > 0) "Mix ${bpmFrom.roundToInt()} → ${bpmTo.roundToInt()} BPM" else "Mix"
}
