package com.seagazer.nikz.data

/** 64-bin RGB histogram of a photo, each channel normalized to 0..1. */
class HistogramData(
    val red: FloatArray,
    val green: FloatArray,
    val blue: FloatArray,
) {
    companion object {
        const val BINS = 64
    }
}

/**
 * Builds a normalized RGB histogram from ARGB pixels. Fully transparent pixels are ignored; the
 * normalization peak skips the two extreme (clipped black / white) bins unless the photo consists
 * only of clipped values, so a large sky or shadow area does not flatten the rest of the graph.
 * Returns null when there are no opaque pixels.
 */
fun computeHistogram(argbPixels: IntArray): HistogramData? {
    val bins = HistogramData.BINS
    val red = IntArray(bins)
    val green = IntArray(bins)
    val blue = IntArray(bins)
    var opaque = 0
    for (pixel in argbPixels) {
        if (((pixel ushr 24) and 0xFF) == 0) continue
        opaque++
        red[((pixel shr 16) and 0xFF) * bins / 256]++
        green[((pixel shr 8) and 0xFF) * bins / 256]++
        blue[(pixel and 0xFF) * bins / 256]++
    }
    if (opaque == 0) return null
    var peak = 0
    for (i in 1 until bins - 1) {
        peak = maxOf(peak, red[i], green[i], blue[i])
    }
    if (peak == 0) {
        for (i in 0 until bins) {
            peak = maxOf(peak, red[i], green[i], blue[i])
        }
    }
    if (peak == 0) return null
    val scale = 1f / peak
    return HistogramData(
        red = FloatArray(bins) { red[it] * scale },
        green = FloatArray(bins) { green[it] * scale },
        blue = FloatArray(bins) { blue[it] * scale },
    )
}
