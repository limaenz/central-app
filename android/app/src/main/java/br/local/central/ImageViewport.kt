package br.local.central

import kotlin.math.max
import kotlin.math.min

internal const val MaxImageZoom = 6f

internal data class ImagePose(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** Translation is relative to the center of the fitted image, in screen pixels. */
internal class ImageViewport(width: Int, height: Int, imageWidth: Int, imageHeight: Int) {
    val centerX = width / 2f
    val centerY = height / 2f
    val fit = min(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
    private val halfWidth = imageWidth * fit / 2
    private val halfHeight = imageHeight * fit / 2

    fun transform(
        pose: ImagePose, zoom: Float, focusX: Float = centerX, focusY: Float = centerY,
        panX: Float = 0f, panY: Float = 0f,
    ): ImagePose {
        val scale = zoom.coerceIn(1f, MaxImageZoom)
        if (scale == 1f) return ImagePose()
        // The same point on the image stays beneath the fingers, even at the zoom limit.
        val ratio = scale / pose.zoom
        val limitX = max(0f, halfWidth * scale - centerX)
        val limitY = max(0f, halfHeight * scale - centerY)
        fun axis(offset: Float, focus: Float, pan: Float, limit: Float) =
            (offset * ratio + focus * (1f - ratio) + pan).coerceIn(-limit, limit)
        return ImagePose(scale, axis(pose.x, focusX - centerX, panX, limitX),
            axis(pose.y, focusY - centerY, panY, limitY))
    }
}
