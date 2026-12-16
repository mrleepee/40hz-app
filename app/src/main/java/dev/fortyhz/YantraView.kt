package dev.fortyhz

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Generative yantra: interlocking up/down triangles inside a circle, two lotus rings,
 * a gated square (bhupura) and rotating outer aura rings. Upward shapes are colour A
 * (e.g. orange), downward shapes colour B (e.g. blue), from the chosen [Palette]. The 40 Hz drive comes from [LightDrive];
 * slow rotation, breathing and hue drift sit on top, at well under 1 Hz.
 */
class YantraView(ctx: Context) : View(ctx) {

    var mode = LightMode.FLASH
    var palette = Palette.ORANGE_BLUE
    private var presentNanos = 0L
    private var drawPhase = Double.NaN
    private var t0 = 0L
    var lastPhase = Double.NaN; private set

    private val up = ArrayList<Path>()
    private val down = ArrayList<Path>()
    private val lotus16 = Path()
    private val lotus8 = Path()
    private val bhupura = Path()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val aura = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    init { buildPaths() }

    /** Called once per display frame with its expected presentation time and the 40 Hz phase to show. */
    fun frame(expectedPresentNanos: Long, phase: Double) {
        if (t0 == 0L) t0 = expectedPresentNanos
        presentNanos = expectedPresentNanos
        drawPhase = phase
        invalidate()
    }

    private fun tri(apexY: Float, baseY: Float, r: Float, p: Path) {
        // base is a chord of the circle of radius r; y grows downwards on screen
        val hw = sqrt((r * r - baseY * baseY).coerceAtLeast(0f))
        p.moveTo(0f, apexY); p.lineTo(-hw, baseY); p.lineTo(hw, baseY); p.close()
    }

    private fun petals(path: Path, count: Int, r1: Float, r2: Float, offset: Double) {
        val w = PI / count
        for (i in 0 until count) {
            val th = 2 * PI * i / count + offset
            fun x(r: Float, a: Double) = (r * cos(a)).toFloat()
            fun y(r: Float, a: Double) = (r * sin(a)).toFloat()
            path.moveTo(x(r1, th - w), y(r1, th - w))
            path.quadTo(x(r2 * 1.02f, th - w * 0.9), y(r2 * 1.02f, th - w * 0.9), x(r2, th), y(r2, th))
            path.quadTo(x(r2 * 1.02f, th + w * 0.9), y(r2 * 1.02f, th + w * 0.9), x(r1, th + w), y(r1, th + w))
        }
    }

    private fun buildPaths() {
        val r = 0.5f
        // Sri-yantra-like set: 4 upward (apex up = negative y) and 5 downward triangles.
        listOf(-1.00f to 0.80f, -0.62f to 0.58f, -0.40f to 0.35f, -0.20f to 0.15f).forEach { (a, b) ->
            up += Path().also { tri(a * r, b * r, r, it) }
        }
        listOf(1.00f to -0.80f, 0.62f to -0.58f, 0.38f to -0.35f, 0.12f to -0.16f, 0.42f to 0.08f).forEach { (a, b) ->
            down += Path().also { tri(a * r, b * r, r, it) }
        }
        petals(lotus8, 8, 0.55f, 0.68f, 0.0)
        petals(lotus16, 16, 0.70f, 0.82f, PI / 16)
        // Bhupura: square with T-shaped gates on every side.
        val s = 0.88f; val g = 0.16f; val e = 0.06f; val d1 = 0.05f; val d = 0.10f
        val side = listOf(-s to s, -g to s, -g to s + d1, -g - e to s + d1, -g - e to s + d,
            g + e to s + d, g + e to s + d1, g to s + d1, g to s, s to s)
        var first = true
        for (k in 0 until 4) {
            val c = cos(-k * PI / 2).toFloat(); val sn = sin(-k * PI / 2).toFloat()
            for ((x, y) in side) {
                val rx = x * c - y * sn; val ry = x * sn + y * c
                if (first) { bhupura.moveTo(rx, ry); first = false } else bhupura.lineTo(rx, ry)
            }
        }
        bhupura.close()
    }

    override fun onDraw(canvas: Canvas) {
        val t = (presentNanos - t0) / 1e9
        val phase = drawPhase
        lastPhase = phase
        val level = LightDrive.levelFor(mode, phase)
        if (mode == LightMode.MAX) { drawMax(canvas, t, level > 0.5); return }

        val (baseA, baseB) = LightDrive.baseColours(palette, t) // complementary pair, slow hue drift
        val (a, b) = LightDrive.frameColours(mode, baseA, baseB, level)
        val ca = a.argb(); val cb = b.argb()

        canvas.drawColor(Color.BLACK)
        val cx = width / 2f; val cy = height / 2f
        val unit = min(width, height) / 2f * 0.96f
        val dp = resources.displayMetrics.density

        // Outer aura: concentric ripples drifting slowly outward, alternating A/B, fading with distance.
        aura.strokeWidth = 3f * dp
        val spacing = unit * 0.12f
        val drift = ((t / 7.0) % 1.0).toFloat() * 2 * spacing // one ring pair every 7 s
        val maxR = sqrt(cx * cx + cy * cy)
        var k = 0
        var rr = unit * 1.02f + drift - 2 * spacing
        while (rr < maxR) {
            if (rr > unit * 1.0f) {
                val fade = (1.0 - 0.6 * (rr - unit) / (maxR - unit)).coerceIn(0.2, 1.0) * 0.6
                aura.color = (if (k % 2 == 0) a else b).scale(fade).argb()
                canvas.drawCircle(cx, cy, rr, aura)
            }
            rr += spacing; k++
        }

        canvas.save()
        canvas.translate(cx, cy)
        val breathe = 1f + 0.035f * sin(2 * PI * t / 9).toFloat()
        canvas.scale(unit * breathe, unit * breathe)
        stroke.strokeWidth = 2.5f * dp / unit
        stroke.color = cb; canvas.drawPath(bhupura, stroke) // gated square stays upright
        canvas.rotate((t * 2.0).toFloat()) // the rest turns once every 3 minutes
        stroke.color = ca
        canvas.drawCircle(0f, 0f, 0.84f, stroke); canvas.drawCircle(0f, 0f, 0.86f, stroke)

        canvas.save(); canvas.rotate((t * 6).toFloat())
        fill.color = a.argb(70); canvas.drawPath(lotus16, fill); stroke.color = ca; canvas.drawPath(lotus16, stroke)
        canvas.restore()
        canvas.save(); canvas.rotate((-t * 9).toFloat())
        fill.color = b.argb(80); canvas.drawPath(lotus8, fill); stroke.color = cb; canvas.drawPath(lotus8, stroke)
        canvas.restore()

        stroke.color = cb; canvas.drawCircle(0f, 0f, 0.52f, stroke)

        fill.color = a.argb(60); stroke.color = ca
        for (p in up) { canvas.drawPath(p, fill); canvas.drawPath(p, stroke) }
        fill.color = b.argb(60); stroke.color = cb
        for (p in down) { canvas.drawPath(p, fill); canvas.drawPath(p, stroke) }

        fill.color = ca; canvas.drawCircle(0f, 0f, 0.035f, fill) // bindu
        canvas.restore()
    }

    /**
     * Max mode: on the one "on" frame per cycle the whole screen is flooded with the palette's
     * field colour and the yantra is drawn over it in the complementary colour; the two "off"
     * frames are black. Maximum luminance, full modulation depth and the whole visual field.
     */
    private fun drawMax(canvas: Canvas, t: Double, on: Boolean) {
        if (!on) { canvas.drawColor(Color.BLACK); return }
        val (field, figure) = LightDrive.maxColours(palette, t)
        val cf = figure.argb()
        canvas.drawColor(field.argb())
        val cx = width / 2f; val cy = height / 2f
        val unit = min(width, height) / 2f * 0.96f
        val dp = resources.displayMetrics.density

        // thin outward ripples in the figure colour, so the field stays dominant
        aura.strokeWidth = 2f * dp; aura.color = cf
        val spacing = unit * 0.16f
        val drift = ((t / 7.0) % 1.0).toFloat() * spacing
        val maxR = sqrt(cx * cx + cy * cy)
        var rr = unit * 1.02f + drift
        while (rr < maxR) { canvas.drawCircle(cx, cy, rr, aura); rr += spacing }

        canvas.save()
        canvas.translate(cx, cy)
        val breathe = 1f + 0.02f * sin(2 * PI * t / 9).toFloat()
        canvas.scale(unit * breathe, unit * breathe)
        stroke.strokeWidth = 4f * dp / unit
        stroke.color = cf
        canvas.drawPath(bhupura, stroke)
        canvas.rotate((t * 2.0).toFloat())
        canvas.drawCircle(0f, 0f, 0.85f, stroke)
        canvas.save(); canvas.rotate((t * 6).toFloat()); canvas.drawPath(lotus16, stroke); canvas.restore()
        canvas.save(); canvas.rotate((-t * 9).toFloat()); canvas.drawPath(lotus8, stroke); canvas.restore()
        canvas.drawCircle(0f, 0f, 0.52f, stroke)
        for (p in up) canvas.drawPath(p, stroke)
        for (p in down) canvas.drawPath(p, stroke)
        fill.color = cf; canvas.drawCircle(0f, 0f, 0.04f, fill) // bindu
        canvas.restore()
    }
}
