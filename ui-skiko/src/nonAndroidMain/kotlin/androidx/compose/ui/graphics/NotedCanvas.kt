/*
 * Copyright 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:OptIn(InternalComposeUiApi::class)
@file:JvmName("SkiaBackedCanvas_skikoKt")

package androidx.compose.ui.graphics

// Compose's own file (ui-skiko 1.13.0, SkiaBackedCanvas.nonAndroid.kt), which it takes the place of, with [SkiaBackedCanvas.notes].

import androidx.compose.ui.InternalComposeUiApi
import kotlin.jvm.JvmName
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastForEach
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.Canvas as SkCanvas
import org.jetbrains.skia.ClipMode as SkClipMode
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Matrix44
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.use

/**
 * Convert the [org.jetbrains.skia.Canvas] instance into a Compose-compatible Canvas
 */
fun SkCanvas.asComposeCanvas(): Canvas = SkiaBackedCanvas().apply { internalSkiaCanvas = this@asComposeCanvas }

/**
 * Provides access to the underlying [org.jetbrains.skia.Canvas] instance.
 *
 * It throws an exception if accessed on unsupported types.
 */
val Canvas.skiaCanvas: SkCanvas
    get() {
        require(this is SkiaBackedCanvas) {
            "Extracting skia canvas reference is only supported from androidx.compose.ui.graphics.SkiaBackedCanvas instances but received ${this::class}"
        }
        // What is drawn with it, the notes can't tell.
        notes?.unknown()
        return internalSkiaCanvas
    }

@Deprecated(
    message = "Naming alignment to avoid ambiguity: use [Canvas.skiaCanvas] extension instead",
    replaceWith = ReplaceWith("skiaCanvas", "androidx.compose.ui.graphics.skiaCanvas"),
)
val Canvas.nativeCanvas: SkCanvas
    get() = skiaCanvas

// Stub canvas instance used to keep the internal canvas parameter non-null during its
// scoped usage and prevent unnecessary byte code null checks from being generated
private val EmptyCanvas = Surface.makeNull(1,1).canvas

/**
 * Holder class that is used to issue scoped calls to a [Canvas]
 * without having to allocate a SkiaBackedCanvas on each draw call.
 *
 * **Do not use in functions that can be called concurrently
 * from different threads** The methods are not thread safe.
 */
@InternalComposeUiApi
class SkiaCanvasHolder(skiaCanvas : SkCanvas? = null) {
    @PublishedApi
    internal val skiaBackedCanvas = SkiaBackedCanvas().apply { internalSkiaCanvas = skiaCanvas ?: EmptyCanvas }

    inline fun drawInto(targetCanvas: SkCanvas, crossinline block: Canvas.() -> Unit) {
        val previousCanvas = skiaBackedCanvas.internalSkiaCanvas
        skiaBackedCanvas.internalSkiaCanvas = targetCanvas
        try {
            skiaBackedCanvas.block()
        } finally {
            skiaBackedCanvas.internalSkiaCanvas = previousCanvas
        }
    }
}

@PublishedApi
@InternalComposeUiApi
internal class SkiaBackedCanvas : Canvas {

    // Keep the internal canvas as a var prevent having to allocate a SkiaBackedCanvas
    // instance on each draw call
    @PublishedApi
    internal var internalSkiaCanvas: SkCanvas = EmptyCanvas

    /** Takes down what is drawn, where a window wants to know what of its picture changed. */
    internal var notes: DrawnNotes? = null

    override fun save() {
        internalSkiaCanvas.save()
        notes?.save()
    }

    override fun restore() {
        internalSkiaCanvas.restore()
        notes?.restore()
    }

    override fun saveLayer(bounds: Rect, paint: Paint) {
        internalSkiaCanvas.saveLayer(
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            paint.skiaPaint
        )
        notes?.saveLayer(rectKey(bounds.left, bounds.top, bounds.right, bounds.bottom), paint.skiaPaint)
    }

    override fun translate(dx: Float, dy: Float) {
        internalSkiaCanvas.translate(dx, dy)
        notes?.place(Place(1f, 0f, 0f, 1f, dx, dy))
    }

    override fun scale(sx: Float, sy: Float) {
        internalSkiaCanvas.scale(sx, sy)
        notes?.place(Place(sx, 0f, 0f, sy, 0f, 0f))
    }

    override fun rotate(degrees: Float) {
        internalSkiaCanvas.rotate(degrees)
        notes?.let {
            val turn = degrees * kotlin.math.PI / 180
            val cos = kotlin.math.cos(turn).toFloat()
            val sin = kotlin.math.sin(turn).toFloat()
            it.place(Place(cos, sin, -sin, cos, 0f, 0f))
        }
    }

    override fun skew(sx: Float, sy: Float) {
        internalSkiaCanvas.skew(sx, sy)
        notes?.place(Place(1f, sy, sx, 1f, 0f, 0f))
    }

    override fun concat(matrix: Matrix) {
        if (!matrix.isIdentity()) {
            internalSkiaCanvas.concat(matrix.toSkia())
            notes?.let {
                if (matrix[0, 3] == 0f && matrix[1, 3] == 0f && matrix[3, 3] == 1f) {
                    it.place(Place(matrix[0, 0], matrix[0, 1], matrix[1, 0], matrix[1, 1], matrix[3, 0], matrix[3, 1]))
                } else {
                    var key = 1L
                    for (value in matrix.values) key = key.with(value)
                    it.bend(key)
                }
            }
        }
    }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) {
        val antiAlias = true
        internalSkiaCanvas.clipRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            mode = clipOp.toSkia(),
            antiAlias = antiAlias
        )
        notes?.clip(rectKey(left, top, right, bottom).with(if (clipOp == ClipOp.Difference) 1 else 0), if (clipOp == ClipOp.Difference) null else Area.of(left, top, right, bottom))
    }

    override fun clipPath(path: Path, clipOp: ClipOp) {
        val antiAlias = true
        val skiaPath = path.materializeSkiaPath()
        internalSkiaCanvas.clipPath(skiaPath, clipOp.toSkia(), antiAlias)
        notes?.clip(skiaPath.key().with(if (clipOp == ClipOp.Difference) 1 else 0), if (clipOp == ClipOp.Difference) null else skiaPath.area())
    }

    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) {
        internalSkiaCanvas.drawLine(
            x0 = p1.x,
            y0 = p1.y,
            x1 = p2.x,
            y1 = p2.y,
            paint = paint.skiaPaint,
        )
        notes?.piece(10, rectKey(p1.x, p1.y, p2.x, p2.y), Area.of(p1.x, p1.y, p2.x, p2.y), paint.skiaPaint, stroked = true) {
            it.drawLine(
                    x0 = p1.x,
                    y0 = p1.y,
                    x1 = p2.x,
                    y1 = p2.y,
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
        internalSkiaCanvas.drawRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            paint = paint.skiaPaint,
        )
        notes?.piece(11, rectKey(left, top, right, bottom), Area.of(left, top, right, bottom), paint.skiaPaint) {
            it.drawRect(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint
    ) {
        internalSkiaCanvas.drawRRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            radii = floatArrayOf(radiusX, radiusY),
            paint = paint.skiaPaint,
        )
        notes?.piece(12, rectKey(left, top, right, bottom).with(radiusX).with(radiusY), Area.of(left, top, right, bottom), paint.skiaPaint) {
            it.drawRRect(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    radii = floatArrayOf(radiusX, radiusY),
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
        internalSkiaCanvas.drawOval(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            paint = paint.skiaPaint,
        )
        notes?.piece(13, rectKey(left, top, right, bottom), Area.of(left, top, right, bottom), paint.skiaPaint) {
            it.drawOval(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawCircle(center: Offset, radius: Float, paint: Paint) {
        internalSkiaCanvas.drawCircle(
            x = center.x,
            y = center.y,
            radius = radius,
            paint = paint.skiaPaint,
        )
        notes?.piece(14, rectKey(center.x, center.y, radius, 0f), Area.of(center.x - radius, center.y - radius, center.x + radius, center.y + radius), paint.skiaPaint) {
            it.drawCircle(
                    x = center.x,
                    y = center.y,
                    radius = radius,
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint
    ) {
        internalSkiaCanvas.drawArc(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            startAngle = startAngle,
            sweepAngle = sweepAngle,
            includeCenter = useCenter,
            paint = paint.skiaPaint,
        )
        notes?.piece(15, rectKey(left, top, right, bottom).with(startAngle).with(sweepAngle).with(if (useCenter) 1 else 0), Area.of(left, top, right, bottom), paint.skiaPaint, miter = true) {
            it.drawArc(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    startAngle = startAngle,
                    sweepAngle = sweepAngle,
                    includeCenter = useCenter,
                    paint = paint.skiaPaint,
                )
        }
    }

    override fun drawPath(path: Path, paint: Paint) {
        val skiaPath = path.materializeSkiaPath()
        internalSkiaCanvas.drawPath(
            path = skiaPath,
            paint = paint.skiaPaint,
        )
        notes?.piece(16, skiaPath.key(), skiaPath.area(), paint.skiaPaint, miter = true) { it.drawPath(skiaPath, paint.skiaPaint) }
    }

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) {
        drawImageRect(
            image = image,
            srcLeft = 0f,
            srcTop = 0f,
            srcRight = image.width.toFloat(),
            srcBottom = image.height.toFloat(),
            dstLeft = topLeftOffset.x,
            dstTop = topLeftOffset.y,
            dstRight = topLeftOffset.x + image.width.toFloat(),
            dstBottom = topLeftOffset.y + image.height.toFloat(),
            paint = paint,
        )
    }

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint
    ) {
        drawImageRect(
            image = image,
            srcLeft = srcOffset.x.toFloat(),
            srcTop = srcOffset.y.toFloat(),
            srcRight = srcOffset.x.toFloat() + srcSize.width.toFloat(),
            srcBottom = srcOffset.y.toFloat() + srcSize.height.toFloat(),
            dstLeft = dstOffset.x.toFloat(),
            dstTop = dstOffset.y.toFloat(),
            dstRight = dstOffset.x.toFloat() + dstSize.width.toFloat(),
            dstBottom = dstOffset.y.toFloat() + dstSize.height.toFloat(),
            paint = paint,
        )
    }

    // TODO(demin): probably this method should be in the common Canvas
    private fun drawImageRect(
        image: ImageBitmap,
        srcLeft: Float,
        srcTop: Float,
        srcRight: Float,
        srcBottom: Float,
        dstLeft: Float,
        dstTop: Float,
        dstRight: Float,
        dstBottom: Float,
        paint: Paint
    ) {
        val bitmap = image.asSkiaBitmap()

        Image.makeFromBitmap(bitmap).use { skiaImage ->
            internalSkiaCanvas.drawImageRect(
                image = skiaImage,
                srcLeft = srcLeft,
                srcTop = srcTop,
                srcRight = srcRight,
                srcBottom = srcBottom,
                dstLeft = dstLeft,
                dstTop = dstTop,
                dstRight = dstRight,
                dstBottom = dstBottom,
                samplingMode = paint.filterQuality.toSkia(),
                paint = paint.skiaPaint,
                strict = true,
            )
            notes?.piece(
                17,
                rectKey(srcLeft, srcTop, srcRight, srcBottom).with(rectKey(dstLeft, dstTop, dstRight, dstBottom)).with(bitmap.generationId).with(paint.filterQuality.hashCode()),
                Area.of(dstLeft, dstTop, dstRight, dstBottom), paint.skiaPaint,
            ) { it.drawImageRect(skiaImage, srcLeft, srcTop, srcRight, srcBottom, dstLeft, dstTop, dstRight, dstBottom, paint.filterQuality.toSkia(), paint.skiaPaint, true) }
        }
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) {
        when (pointMode) {
            // Draw a line between each pair of points, each point has at most one line
            // If the number of points is odd, then the last point is ignored.
            PointMode.Lines -> drawLines(points, paint, 2)

            // Connect each adjacent point with a line
            PointMode.Polygon -> drawLines(points, paint, 1)

            // Draw a point at each provided coordinate
            PointMode.Points -> drawPoints(points, paint)
        }
    }

    override fun enableZ() = Unit

    override fun disableZ() = Unit

    private fun drawPoints(points: List<Offset>, paint: Paint) {
        val skiaPaint = paint.skiaPaint
        points.fastForEach { point ->
            internalSkiaCanvas.drawPoint(
                x = point.x,
                y = point.y,
                paint = skiaPaint,
            )
            noted(point.x, point.y, skiaPaint)
        }
    }

    private fun noted(x: Float, y: Float, paint: SkPaint) {
        notes?.piece(18, rectKey(x, y, 0f, 0f), Area.of(x, y, x, y).outset(0.5f), paint, stroked = true) { it.drawPoint(x, y, paint) }
    }

    private fun noted(x1: Float, y1: Float, x2: Float, y2: Float, paint: SkPaint) {
        notes?.piece(10, rectKey(x1, y1, x2, y2), Area.of(x1, y1, x2, y2), paint, stroked = true) { it.drawLine(x1, y1, x2, y2, paint) }
    }

    /**
     * Draw lines connecting points based on the corresponding step.
     *
     * ex. 3 points with a step of 1 would draw 2 lines between the first and second points
     * and another between the second and third
     *
     * ex. 4 points with a step of 2 would draw 2 lines between the first and second and another
     * between the third and fourth. If there is an odd number of points, the last point is
     * ignored
     *
     * @see drawRawLines
     */
    private fun drawLines(points: List<Offset>, paint: Paint, stepBy: Int) {
        if (points.size >= 2) {
            val skiaPaint = paint.skiaPaint
            var i = 0
            while (i < points.size - 1) {
                val p1 = points[i]
                val p2 = points[i + 1]
                internalSkiaCanvas.drawLine(p1.x, p1.y, p2.x, p2.y, skiaPaint)
                noted(p1.x, p1.y, p2.x, p2.y, skiaPaint)
                i += stepBy
            }
        }
    }

    /**
     * @throws IllegalArgumentException if a non even number of points is provided
     */
    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) {
        if (points.size % 2 != 0) {
            throw IllegalArgumentException("points must have an even number of values")
        }
        when (pointMode) {
            PointMode.Lines -> drawRawLines(points, paint, 2)
            PointMode.Polygon -> drawRawLines(points, paint, 1)
            PointMode.Points -> drawRawPoints(points, paint, 2)
        }
    }

    private fun drawRawPoints(points: FloatArray, paint: Paint, stepBy: Int) {
        if (points.size % 2 == 0) {
            val skiaPaint = paint.skiaPaint
            var i = 0
            while (i < points.size - 1) {
                val x = points[i]
                val y = points[i + 1]
                internalSkiaCanvas.drawPoint(x, y, skiaPaint)
                noted(x, y, skiaPaint)
                i += stepBy
            }
        }
    }

    /**
     * Draw lines connecting points based on the corresponding step. The points are interpreted
     * as x, y coordinate pairs in alternating index positions
     *
     * ex. 3 points with a step of 1 would draw 2 lines between the first and second points
     * and another between the second and third
     *
     * ex. 4 points with a step of 2 would draw 2 lines between the first and second and another
     * between the third and fourth. If there is an odd number of points, the last point is
     * ignored
     *
     * @see drawLines
     */
    private fun drawRawLines(points: FloatArray, paint: Paint, stepBy: Int) {
        // Float array is treated as alternative set of x and y coordinates
        // x1, y1, x2, y2, x3, y3, ... etc.
        if (points.size >= 4 && points.size % 2 == 0) {
            val skiaPaint = paint.skiaPaint
            var i = 0
            while (i < points.size - 3) {
                val x1 = points[i]
                val y1 = points[i + 1]
                val x2 = points[i + 2]
                val y2 = points[i + 3]
                internalSkiaCanvas.drawLine(x1, y1, x2, y2, skiaPaint)
                noted(x1, y1, x2, y2, skiaPaint)
                i += stepBy * 2
            }
        }
    }

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) {
        notes?.let { notes ->
            // Its numbers may change in place, so it never counts as the same.
            val xs = vertices.positions.filterIndexed { i, _ -> i % 2 == 0 }
            val ys = vertices.positions.filterIndexed { i, _ -> i % 2 == 1 }
            notes.measured(19, notes.name(Any()), if (xs.isEmpty()) Area.EMPTY else Area.of(xs.min(), ys.min(), xs.max(), ys.max()))
        }
        internalSkiaCanvas.drawVertices(
            vertexMode = vertices.vertexMode.toSkiaVertexMode(),
            positions = vertices.positions,
            colors = vertices.colors,
            texCoords = vertices.textureCoordinates,
            indices = vertices.indices,
            blendMode = blendMode.toSkia(),
            paint = paint.skiaPaint,
        )
    }

    private fun rectKey(left: Float, top: Float, right: Float, bottom: Float) = 1L.with(left).with(top).with(right).with(bottom)

    /** Skia numbers each content of a path anew. */
    private fun org.jetbrains.skia.Path.key() = generationId.toLong()
    private fun org.jetbrains.skia.Path.area() = bounds.let { Area.of(it.left, it.top, it.right, it.bottom) }

    private fun ClipOp.toSkia() = when (this) {
        ClipOp.Difference -> SkClipMode.DIFFERENCE
        ClipOp.Intersect -> SkClipMode.INTERSECT
        else -> SkClipMode.INTERSECT
    }

    private fun Matrix.toSkia() = Matrix44(
        this[0, 0],
        this[1, 0],
        this[2, 0],
        this[3, 0],

        this[0, 1],
        this[1, 1],
        this[2, 1],
        this[3, 1],

        this[0, 2],
        this[1, 2],
        this[2, 2],
        this[3, 2],

        this[0, 3],
        this[1, 3],
        this[2, 3],
        this[3, 3]
    )

    // These constants are chosen to correspond the old implementation of SkFilterQuality:
    // https://github.com/google/skia/blob/1f193df9b393d50da39570dab77a0bb5d28ec8ef/src/image/SkImage.cpp#L809
    // https://github.com/google/skia/blob/1f193df9b393d50da39570dab77a0bb5d28ec8ef/include/core/SkSamplingOptions.h#L86
    private fun FilterQuality.toSkia(): SamplingMode = when (this) {
        FilterQuality.Low -> FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
        FilterQuality.Medium -> FilterMipmap(FilterMode.LINEAR, MipmapMode.NEAREST)
        FilterQuality.High -> CubicResampler(1 / 3.0f, 1 / 3.0f)
        else -> FilterMipmap(FilterMode.NEAREST, MipmapMode.NONE)
    }
}
