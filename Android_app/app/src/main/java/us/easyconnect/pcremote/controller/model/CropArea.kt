package us.easyconnect.pcremote.controller.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The part of an image being cropped out: a rectangle of fixed shape that
 * always lies fully inside the image.
 *
 * @param aspect width / height of the rectangle.
 * @param zoom 1 takes the largest rectangle that fits; 2 half its width, and so on.
 * @param centerX centre of the rectangle, in image pixels.
 */
data class CropArea(
    val imageWidth: Int,
    val imageHeight: Int,
    val aspect: Float,
    val zoom: Float = 1f,
    val centerX: Float = imageWidth / 2f,
    val centerY: Float = imageHeight / 2f,
) {
    val width: Float get() = min(imageWidth.toFloat(), imageHeight * aspect) / zoom
    val height: Float get() = width / aspect
    val left: Float get() = centerX - width / 2
    val top: Float get() = centerY - height / 2

    /**
     * Applies a pan / pinch made on a view in which this area appears
     * [viewWidth] pixels wide. The image follows the fingers.
     *
     * @param focusX the pinch's centre, relative to the centre of the area in the view.
     */
    fun transformed(
        panX: Float,
        panY: Float,
        zoomBy: Float,
        focusX: Float,
        focusY: Float,
        viewWidth: Float,
    ): CropArea {
        val before = viewWidth / width // view pixels per image pixel
        val zoomed = copy(zoom = (zoom * zoomBy).coerceIn(1f, MAX_ZOOM))
        val after = viewWidth / zoomed.width
        // Keep the image point under the fingers where it is, then pan.
        return zoomed.copy(
            centerX = centerX + focusX / before - focusX / after - panX / after,
            centerY = centerY + focusY / before - focusY / after - panY / after,
        ).clamped()
    }

    /** Size to save the crop at: never enlarged, longer side at most [maxSide]. */
    fun outputSize(maxSide: Int): Pair<Int, Int> {
        val scale = min(1f, maxSide / max(width, height))
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    private fun clamped(): CropArea {
        // max() guards against rounding making the range empty.
        val halfW = width / 2
        val halfH = height / 2
        return copy(
            centerX = centerX.coerceIn(halfW, max(halfW, imageWidth - halfW)),
            centerY = centerY.coerceIn(halfH, max(halfH, imageHeight - halfH)),
        )
    }

    companion object {
        const val MAX_ZOOM = 8f
    }
}
