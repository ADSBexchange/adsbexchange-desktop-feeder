package com.adsbexchange.feeder.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Small 3D aircraft for the tilted radar, drawn without any library. Ported from the ADS-B Exchange
 * feeder image's web pages (a design by Fillipe Romero).
 *
 * A model is a list of flat faces. Its axes: x to the right wing, y to the nose, z up; wing tips are
 * about 10 from the middle. To draw one, its faces are turned, the ones facing away are skipped, and
 * the rest are painted from far to near.
 */

internal class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = V3(x * k, y * k, z * k)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun unit() = sqrt(this dot this).let { if (it == 0.0) this else this * (1 / it) }
    fun mirrored() = V3(-x, y, z)
}

private fun v(x: Number, y: Number, z: Number) = V3(x.toDouble(), y.toDouble(), z.toDouble())
private fun between(a: V3, b: V3, part: Double) = a + (b - a) * part
private fun centre(points: List<V3>) = points.reduce(V3::plus) * (1.0 / points.size)

internal class Face(val points: List<V3>, val normal: V3, val kind: Kind = Kind.SKIN) {
    enum class Kind {
        SKIN, GLASS,
        /** A turning propeller or rotor: a disc you can see through. */
        DISC,
        /** A rotor blade: seen from both sides. */
        BLADE,
    }
}

/** The shapes there are; which one an aircraft gets is [AircraftModel.of]. */
internal enum class AircraftModel(val size: Double, build: () -> List<Face>) {
    JET(1.0, {
        body(listOf(v(10.6, 0.2, -0.3), v(9.8, 0.75, -0.15), v(8.2, 1.2, 0), v(-4, 1.2, 0), v(-7.5, 0.8, 0.3), v(-10.2, 0.2, 0.7)), glass = 8.1..9.8) +
            wings(v(0.8, 3.4, -0.6), v(0.8, -1.6, -0.6), v(10.2, -3.2, 0.5), v(10.2, -4.6, 0.5), 0.22) +
            pair(body(listOf(v(3.7, 0.75, -1.5), v(2.4, 0.85, -1.5), v(0.6, 0.5, -1.4)), x = 3.7, sides = 8)) +
            wings(v(0.3, -7.2, 0.6), v(0.3, -9.4, 0.6), v(4.2, -9.2, 0.9), v(4.2, -10.3, 0.9), 0.14, 2) +
            plate(v(0, -5.8, 0.9), v(0, -9.4, 0.7), v(0, -9, 4.8), v(0, -10.6, 4.8), v(0.16, 0, 0), 2)
    }),
    HEAVY(1.2, {
        body(listOf(v(11, 0.25, -0.35), v(10.1, 0.95, -0.15), v(8.4, 1.45, 0), v(-4, 1.45, 0), v(-7.8, 0.95, 0.35), v(-10.8, 0.2, 0.8)), glass = 8.3..10.1) +
            wings(v(1, 4.2, -0.7), v(1, -1.8, -0.7), v(11.4, -3.8, 0.9), v(11.4, -5.1, 0.9), 0.25) +
            pair(body(listOf(v(4, 0.8, -1.7), v(2.6, 0.9, -1.7), v(0.7, 0.5, -1.6)), x = 4.0, sides = 8)) +
            pair(body(listOf(v(1.3, 0.75, -1.2), v(0, 0.85, -1.2), v(-1.8, 0.45, -1.1)), x = 7.6, sides = 8)) +
            wings(v(0.3, -7.5, 0.7), v(0.3, -10, 0.7), v(4.8, -9.8, 1.1), v(4.8, -11, 1.1), 0.15, 2) +
            plate(v(0, -6, 1.1), v(0, -10, 0.9), v(0, -9.6, 5.4), v(0, -11.3, 5.4), v(0.18, 0, 0), 2)
    }),
    LIGHT(0.85, {
        body(listOf(v(7.6, 0.4, -0.2), v(7, 0.8, -0.2), v(4, 1.05, -0.1), v(2.2, 1.3, 0.2), v(-0.8, 1.25, 0.2), v(-4, 0.6, 0.2), v(-8.2, 0.2, 0.4)), glass = 1.9..4.1) +
            disc(v(0, 7.6, -0.2), 2.5, rotor = false) +
            wings(v(0, 2.8, 1.6), v(0, -0.5, 1.6), v(10.2, 2.4, 1.9), v(10.2, 0, 1.9), 0.22) +
            wings(v(0.1, -6, 0.4), v(0.1, -8, 0.4), v(3.6, -6.6, 0.4), v(3.6, -7.9, 0.4), 0.13, 2) +
            plate(v(0, -5, 0.6), v(0, -8, 0.5), v(0, -7.4, 3.4), v(0, -8.6, 3.4), v(0.14, 0, 0), 2)
    }),
    HELICOPTER(0.95, {
        body(listOf(v(7, 0.35, -0.5), v(6, 1.2, -0.2), v(3.8, 1.8, 0), v(0.5, 1.8, 0.1), v(-2, 0.8, 0.6), v(-9.4, 0.25, 1)), glass = 2.6..6.9) +
            body(listOf(v(1.8, 0.4, 2), v(1, 0.7, 2.1), v(-0.6, 0.4, 2)), sides = 6) +
            pair(body(listOf(v(5.2, 0.16, -2.6), v(-2.4, 0.16, -2.6)), x = 1.7, sides = 4)) +
            pair(plate(v(1.7, 3.6, -2.5), v(1.7, 3.2, -2.5), v(0.9, 3.6, -1.2), v(0.9, 3.2, -1.2), v(0.1, 0, 0))) +
            pair(plate(v(1.7, -0.6, -2.5), v(1.7, -1, -2.5), v(0.9, -0.6, -1.2), v(0.9, -1, -1.2), v(0.1, 0, 0))) +
            plate(v(0, -7.8, 0.8), v(0, -9.4, 0.8), v(0, -9.2, 3.4), v(0, -10.2, 3.4), v(0.14, 0, 0)) +
            wings(v(0.1, -7, 0.9), v(0.1, -8, 0.9), v(2, -7.2, 0.9), v(2, -8, 0.9), 0.1, 1) +
            disc(v(0, 0.6, 2.9), 9.0, rotor = true) + blade(0.6) + blade(0.6 + PI / 2)
    });

    val faces: List<Face> by lazy(LazyThreadSafetyMode.PUBLICATION, build)

    companion object {
        /**
         * By ADS-B's emitter category, all an aircraft says about its type: one that doesn't say gets
         * the ordinary jet. Null for what none of these look like (a balloon, a skydiver, an obstacle).
         */
        fun of(category: String?): AircraftModel? = when (category) {
            "A1", "B1", "B4", "B6" -> LIGHT
            "A5" -> HEAVY
            "A7" -> HELICOPTER
            "B2", "B3", "B7", "C1", "C2", "C3", "C4", "C5" -> null
            else -> JET
        }

        private const val STEEPEST = 28.0

        /** Nose up or down, degrees. Real climbs are only a few degrees, so they're shown three times as steep. */
        fun pitch(rateFpm: Int?, speedKt: Double?): Double {
            if (rateFpm == null || abs(rateFpm) < 200) return 0.0
            val angle = Math.toDegrees(atan2(rateFpm.toDouble(), maxOf(60.0, speedKt ?: 150.0) * FPM_PER_KT))
            return (angle * 3).coerceIn(-STEEPEST, STEEPEST)
        }

        private const val FPM_PER_KT = 101.27
    }
}

// ---- Parts ---------------------------------------------------------------------------------

/** Faces of a part without dents: "outside" is then simply away from its middle. */
private fun solid(polygons: List<List<V3>>): List<Face> {
    val middle = centre(polygons.flatten())
    return polygons.map { points ->
        val n = ((points[1] - points[0]) cross (points[2] - points[0])).unit()
        Face(points, if ((n dot (centre(points) - middle)) < 0) n * -1.0 else n)
    }
}

/** Joins outlines that have the same number of points, and closes the ends: the sides, then the first and last outline. */
private fun loft(outlines: List<List<V3>>): List<List<V3>> =
    outlines.zipWithNext().flatMap { (a, b) -> b.indices.map { i -> ((i + 1) % b.size).let { next -> listOf(a[i], b[i], b[next], a[next]) } } } +
        listOf(outlines.first(), outlines.last())

/**
 * A round body along y, from steps given as (y, radius, height). Long steps are split, which keeps
 * the far-to-near order right.
 */
private fun body(steps: List<V3>, x: Double = 0.0, sides: Int = 10, glass: ClosedFloatingPointRange<Double>? = null): List<Face> {
    val rings = steps.zipWithNext().flatMap { (a, b) ->
        val pieces = ceil(abs(b.x - a.x) / 2).toInt()
        List(pieces) { between(a, b, it.toDouble() / pieces) }
    } + steps.last()
    val outlines = rings.map { r ->
        List(sides) { side ->
            val angle = (side + 0.5) / sides * 2 * PI
            V3(x + r.y * sin(angle), r.x, r.z + r.y * cos(angle))
        }
    }
    return solid(loft(outlines)).map { f ->
        if (glass != null && centre(f.points).y in glass && f.normal.z > 0.25) Face(f.points, f.normal, Face.Kind.GLASS) else f
    }
}

/** A wing, tailplane or fin between two edges, each given front and back. [thick] is the direction and half of its thickness. */
private fun plate(rootFront: V3, rootBack: V3, tipFront: V3, tipBack: V3, thick: V3, pieces: Int = 1): List<Face> {
    fun edge(part: Double): List<V3> {
        val front = between(rootFront, tipFront, part)
        val back = between(rootBack, tipBack, part)
        val thickest = between(front, back, 0.3)
        return listOf(front, thickest + thick, back + thick, thickest - thick)
    }
    return (0 until pieces).flatMap { i ->
        val faces = solid(loft(listOf(edge(i.toDouble() / pieces), edge((i + 1.0) / pieces))))
        // Where two pieces meet there is nothing to see.
        faces.filterIndexed { j, _ -> (j != faces.size - 2 || i == 0) && (j != faces.size - 1 || i == pieces - 1) }
    }
}

private fun pair(faces: List<Face>) = faces + faces.map { f -> Face(f.points.map(V3::mirrored), f.normal.mirrored(), f.kind) }
private fun wings(rootFront: V3, rootBack: V3, tipFront: V3, tipBack: V3, half: Double, pieces: Int = 4) =
    pair(plate(rootFront, rootBack, tipFront, tipBack, V3(0.0, 0.0, half), pieces))

private fun disc(middle: V3, radius: Double, rotor: Boolean): List<Face> = listOf(Face(
    List(16) { i ->
        val a = radius * cos(i * PI / 8)
        val b = radius * sin(i * PI / 8)
        middle + if (rotor) V3(a, b, 0.0) else V3(a, 0.0, b)
    },
    if (rotor) V3(0.0, 0.0, 1.0) else V3(0.0, 1.0, 0.0), Face.Kind.DISC,
))

private fun blade(angle: Double): Face {
    val along = V3(sin(angle), cos(angle), 0.0) * 9.0
    val across = V3(cos(angle), -sin(angle), 0.0) * 0.28
    val up = V3(0.0, 0.0, 2.95)
    return Face(listOf(along * -1.0 - across, along * -1.0 + across, along + across, along - across).map { it + up },
        V3(0.0, 0.0, 1.0), Face.Kind.BLADE)
}

// ---- Drawing -------------------------------------------------------------------------------

/** Over the viewer's left shoulder: right, up, towards the viewer. */
private val LIGHT_FROM = V3(-0.45, 0.75, 0.55).unit()

/**
 * Turns model axes into right, up and towards the viewer. [turnDeg] is clockwise from the top of the
 * picture, [squash] as in [TiltedView].
 */
internal class Turner(turnDeg: Double, pitchDeg: Double, private val squash: Double) {
    private val sinTurn = sin(Math.toRadians(turnDeg))
    private val cosTurn = cos(Math.toRadians(turnDeg))
    private val sinPitch = sin(Math.toRadians(pitchDeg))
    private val cosPitch = cos(Math.toRadians(pitchDeg))
    private val tilt = sqrt(1 - squash * squash)

    fun place(p: V3): V3 {
        val forward = p.y * cosPitch - p.z * sinPitch
        val up = p.y * sinPitch + p.z * cosPitch
        val away = forward * cosTurn - p.x * sinTurn
        return V3(p.x * cosTurn + forward * sinTurn, away * squash + up * tilt, up * squash - away * tilt)
    }
}

/** No model reaches further than this from its middle, whichever way it's turned. */
internal const val EXTENT = 16f

/** How an aircraft is drawn, apart from where. */
internal data class ModelLook(val model: AircraftModel, val color: Color, val turnDeg: Double, val pitchDeg: Double, val squash: Double)

/**
 * Draws one aircraft around [at]. [scale] is the pixels for one unit of the model. The faces are
 * filled without smoothing their edges, as smoothed ones leave hairlines between them (and closing
 * those with outlines takes several times as long): draw it larger, and scale it down.
 */
private fun DrawScope.drawModel(look: ModelLook, at: Offset, scale: Float) {
    val turner = Turner(look.turnDeg, look.pitchDeg, look.squash)
    val k = scale * look.model.size
    class Seen(val face: Face, val path: Path, val depth: Double, val light: Double)
    val seen = look.model.faces.mapNotNull { face ->
        val normal = turner.place(face.normal)
        if (normal.z <= 0 && face.kind != Face.Kind.DISC && face.kind != Face.Kind.BLADE) return@mapNotNull null
        val points = face.points.map(turner::place)
        val path = Path()
        points.forEachIndexed { i, p ->
            val x = at.x + (p.x * k).toFloat()
            val y = at.y - (p.y * k).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        Seen(face, path, centre(points).z, maxOf(0.0, normal dot LIGHT_FROM))
    }.sortedBy { it.depth }

    // A dark edge first, so it stands out from paths and other aircraft.
    val paint = Paint().apply { isAntiAlias = false }
    paint.style = PaintingStyle.Stroke
    paint.strokeWidth = 2.5f * density
    paint.color = Color.Black
    for (s in seen) if (s.face.kind != Face.Kind.DISC) drawContext.canvas.drawPath(s.path, paint)
    paint.style = PaintingStyle.Fill
    for (s in seen) {
        if (s.face.kind == Face.Kind.DISC) {
            paint.color = look.color.copy(alpha = 0.2f)
            drawContext.canvas.drawPath(s.path, paint)
            continue
        }
        val strength = when (s.face.kind) {
            Face.Kind.GLASS -> 0.22 + s.light * 0.2
            Face.Kind.BLADE -> 0.85
            else -> 0.52 + s.light * 0.6
        }.toFloat()
        val c = look.color
        paint.color = Color((c.red * strength).coerceAtMost(1f), (c.green * strength).coerceAtMost(1f), (c.blue * strength).coerceAtMost(1f))
        drawContext.canvas.drawPath(s.path, paint)
    }
}

/**
 * Aircraft as pictures, kept and used again: each has over a hundred faces, and drawing a busy sky
 * from those every time is too slow for a replay. Turned to the nearest few degrees for that.
 */
internal class ModelPictures {
    private data class Key(val look: ModelLook, val scale: Float)

    private val pictures = object : LinkedHashMap<Key, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Key, ImageBitmap>) = size > MAX
    }

    fun draw(scope: DrawScope, look: ModelLook, at: Offset, scale: Float) {
        fun step(value: Double, size: Double) = (value / size).roundToInt() * size
        val rounded = look.copy(turnDeg = step((look.turnDeg % 360 + 360) % 360, 4.0) % 360, pitchDeg = step(look.pitchDeg, 4.0),
            squash = step(look.squash, 0.05).coerceAtMost(1.0))
        val half = ceil(scale * EXTENT).toInt()
        val picture = pictures.getOrPut(Key(rounded, scale)) {
            val large = ImageBitmap(4 * half, 4 * half)
            CanvasDrawScope().draw(Density(2 * scope.density), LayoutDirection.Ltr, Canvas(large), Size(4f * half, 4f * half)) {
                drawModel(rounded, Offset(2f * half, 2f * half), 2 * scale)
            }
            ImageBitmap(2 * half, 2 * half).also { image ->
                Canvas(image).drawImageRect(large, dstSize = IntSize(2 * half, 2 * half), paint = Paint().apply { filterQuality = FilterQuality.Low })
            }
        }
        scope.drawImage(picture, Offset(at.x - half, at.y - half))
    }

    private companion object {
        const val MAX = 600
    }
}
