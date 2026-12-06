/*
 * Copyright (c) 2026 Marco Morosi
 *
 * Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * Module: platform/mosaic
 *
 * One screen for every device that watches (SCREEN_EACH). WFSS sends one
 * picture to every viewer of a sharing (section 26, one encoder for all),
 * so the virtual screens of the devices travel together, side by side, in
 * one picture: the mosaic. Each receiver shows only its own cell; the
 * protocol is untouched, and a receiver that knows nothing of this shows
 * the whole mosaic.
 *
 * The convention (DEVIATIONS.md, the same in the Android app):
 *   - cells of one size, exactly 16:9, in one row, left to right;
 *   - at most MAX_CELLS cells;
 *   - a new device always gets a new cell at the end of the row;
 *   - a cell let go stays in its place, drawn as free, until every cell
 *     after it is free too: the cell of a device never moves while it
 *     watches, so a receiver keeps the cell it took (the last one, when
 *     its session began).
 * Only when the row is full is a free cell in the middle given to a new
 * device; its receiver can then pick its cell by hand.
 *
 * Privacy: every receiver gets the whole picture, the screens of the other
 * devices included (see the warning on the Share page). The cells hold no
 * name: a preparing cell only says that a screen is being made.
 *
 * Threads: grab() and again() on the encoding thread only; the changes of
 * the cells (add, attach, moveToEnd, remove) from any thread. Everything
 * that touches the cells or the picture holds one lock; the picture is
 * only reallocated or wiped inside grab(), when the encoder no longer
 * reads the frame it was given before. The frames of the cells are copied
 * into the mosaic under that lock, so a cell may be closed from any
 * thread holding it.
 */

/** The pure rules of the mosaic, shared in spirit with the Android app (ui/Mosaic.kt there). */
object MosaicLayout {
    const val MAX_CELLS = 4

    /** Width and height of one cell: the smallest 16:9 box that holds every size, with a height that is a multiple of 18. */
    fun cellSize(sizes: List<Pair<Int, Int>>): Pair<Int, Int> {
        var w = 0
        var h = 0
        for ((a, b) in sizes) {
            if (a > w) w = a
            if (b > h) h = b
        }
        if (w <= 0 || h <= 0) {
            w = DEFAULT_W
            h = DEFAULT_H
        }
        w = w.coerceAtMost(LIMIT)
        h = h.coerceAtMost(LIMIT)
        val needH = max(h, ceil(w * 9.0 / 16.0).toInt())
        val units = ceil(needH / 18.0).toInt().coerceAtLeast(1)
        return units * 32 to units * 18
    }

    /**
     * The cells after one is let go at [index]: it becomes free (null), and
     * the free cells at the end of the row go away.
     */
    fun <T> release(cells: MutableList<T?>, index: Int) {
        if (index !in cells.indices) return
        cells[index] = null
        while (cells.isNotEmpty() && cells.last() == null) cells.removeAt(cells.size - 1)
    }

    /** Where a new cell goes: the end of the row, or the first free cell when the row is full; -1 when there is none. */
    fun <T> placeFor(cells: List<T?>): Int = when {
        cells.size < MAX_CELLS -> cells.size
        else -> cells.indexOfFirst { it == null }
    }

    const val DEFAULT_W = 1920
    const val DEFAULT_H = 1080
    private const val LIMIT = 7680
}

/** What a cell shows when it has no picture of its own. */
private enum class Art { PREPARING, FREE }

class MosaicCapture(
    private val onEvent: (String) -> Unit,
    /** The size of the mosaic changed: called on the encoding thread, outside the lock. */
    private val onResize: (Int, Int) -> Unit
) : ScreenCapture {

    private class Cell(val key: Long) {
        var capture: ScreenCapture? = null
        var w = 0
        var h = 0
    }

    private val gate = ReentrantLock()
    private val cells = ArrayList<Cell?>()

    @Volatile
    private var closed = false

    private var layoutDirty = true
    private var picture: ByteBuffer? = null
    private var ints: java.nio.IntBuffer? = null
    private var cellW = 0
    private var cellH = 0
    private var count = 0
    private var lastView: CapturedFrame? = null
    private var animatedAt = 0L
    private val art = MosaicArt()
    private var rowScratch = ByteArray(0)

    @Volatile
    override var width: Int = MosaicLayout.DEFAULT_W
        private set

    @Volatile
    override var height: Int = MosaicLayout.DEFAULT_H
        private set

    override val label: String = "mosaic of the virtual screens"

    /** The number of cells in the row now (at least 1: the waiting cell). */
    val cellCount: Int get() = gate.withLock { max(1, cells.size) }

    init {
        // The size before the first grab: one waiting cell.
        val (w, h) = MosaicLayout.cellSize(emptyList())
        width = w
        height = h
    }

    // ------------------------------------------------------------ changes

    /** A new cell for [key], preparing; its index, or -1 when the row is full. */
    fun add(key: Long): Int = gate.withLock {
        if (closed) return -1
        if (cells.any { it?.key == key }) return cells.indexOfFirst { it?.key == key }
        val at = MosaicLayout.placeFor(cells)
        if (at < 0) return -1
        if (at == cells.size) cells.add(Cell(key)) else cells[at] = Cell(key)
        layoutDirty = true
        at
    }

    /** The picture of the cell of [key]. False (and the capture left to the caller) when the cell is gone. */
    fun attach(key: Long, capture: ScreenCapture): Boolean = gate.withLock {
        val cell = if (closed) null else cells.firstOrNull { it?.key == key }
        if (cell == null) return false
        cell.capture?.let { old -> if (old !== capture) runCatching { old.close() } }
        cell.capture = capture
        cell.w = capture.width
        cell.h = capture.height
        layoutDirty = true
        true
    }

    /**
     * The cell of [key] at the end of the row, with its picture: a device
     * that watches again while its screen was kept. Its old place becomes
     * free. False when the row is full: the cell stays where it is.
     */
    fun moveToEnd(key: Long): Boolean = gate.withLock {
        val i = cells.indexOfFirst { it?.key == key }
        if (i < 0 || closed) return false
        if (i == cells.size - 1) return true
        if (cells.size >= MosaicLayout.MAX_CELLS) return false
        val cell = cells[i]
        cells[i] = null
        cells.add(cell)
        layoutDirty = true
        true
    }

    /** The cell of [key] is let go and its picture closed. */
    fun remove(key: Long) = gate.withLock {
        val i = cells.indexOfFirst { it?.key == key }
        if (i < 0) return
        val cell = cells[i]
        MosaicLayout.release(cells, i)
        cell?.capture?.let { runCatching { it.close() } }
        layoutDirty = true
    }

    /** The index of the cell of [key] in the row, or -1. */
    fun indexOf(key: Long): Int = gate.withLock { cells.indexOfFirst { it?.key == key } }

    // ------------------------------------------------------------ capture

    override fun grab(timeoutMs: Int): CapturedFrame? {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(0) * 1_000_000L
        while (true) {
            if (closed) throw IllegalStateException("the mosaic was closed")
            var resized: Pair<Int, Int>? = null
            val frame = gate.withLock {
                val before = width to height
                val f = poll()
                if (before != (width to height)) resized = width to height
                f
            }
            resized?.let { (w, h) -> runCatching { onResize(w, h) } }
            if (frame != null) return frame
            if (System.nanoTime() >= deadline) return null
            try {
                Thread.sleep(POLL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }

    override fun again(): CapturedFrame? = if (closed) null else gate.withLock { lastView }

    override fun setActive(active: Boolean) {
        gate.withLock { cells.forEach { c -> c?.capture?.let { runCatching { it.setActive(active) } } } }
    }

    override fun close() {
        gate.withLock {
            if (closed) return
            closed = true
            cells.forEach { c -> c?.capture?.let { runCatching { it.close() } } }
            cells.clear()
            lastView = null
            wipe()
            picture = null
            ints = null
            rowScratch.fill(0)
        }
    }

    // ------------------------------------------------------------ inside

    /** One look at every cell; the mosaic when something changed. Under the lock. */
    private fun poll(): CapturedFrame? {
        var changed = false
        if (layoutDirty || picture == null) {
            relayout()
            changed = true
        }
        val buffer = picture ?: return null
        for (i in cells.indices) {
            val cell = cells[i] ?: continue
            val cap = cell.capture ?: continue
            val f = try {
                cap.grab(0)
            } catch (e: Exception) {
                // The desktop ended that virtual screen: the cell waits for the coordinator.
                cell.capture = null
                runCatching { cap.close() }
                onEvent("one each: a virtual screen ended (${e.message ?: "gone"})")
                drawArt(i, Art.PREPARING)
                changed = true
                continue
            } ?: continue
            if (f.width != cell.w || f.height != cell.h) {
                cell.w = f.width
                cell.h = f.height
                // A new size of a screen: the cells are measured again at the next look.
                layoutDirty = true
            }
            blit(buffer, i, f)
            changed = true
        }
        // The waiting cells turn, about 15 times a second.
        val now = System.nanoTime()
        if (now - animatedAt >= ANIMATION_NS) {
            val waiting = if (cells.isEmpty()) listOf(0) else cells.indices.filter { cells[it] != null && cells[it]?.capture == null }
            if (waiting.isNotEmpty()) {
                animatedAt = now
                val turn = ((now / 1_000_000L) % TURN_MS).toFloat() / TURN_MS * 360f
                for (i in waiting) drawSpinner(i, turn)
                changed = true
            }
        }
        if (!changed) return null
        return CapturedFrame(buffer, width * 4, width, height, PIXEL_BGR0, now / 1000L).also { lastView = it }
    }

    private fun relayout() {
        layoutDirty = false
        val sizes = cells.mapNotNull { c -> c?.takeIf { it.capture != null && it.w > 0 && it.h > 0 }?.let { it.w to it.h } }
        val (cw, ch) = MosaicLayout.cellSize(sizes)
        val n = max(1, cells.size)
        val w = cw * n
        val h = ch
        if (picture == null || w != width || h != height) {
            wipe()
            val made = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.LITTLE_ENDIAN)
            picture = made
            ints = made.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            lastView = null
        }
        cellW = cw
        cellH = ch
        count = n
        width = w
        height = h
        val buffer = picture ?: return
        if (cells.isEmpty()) {
            drawArt(0, Art.PREPARING)
            return
        }
        for (i in 0 until n) {
            val cell = cells.getOrNull(i)
            when {
                cell == null -> drawArt(i, Art.FREE)
                cell.capture == null -> drawArt(i, Art.PREPARING)
                else -> {
                    fill(i, 0)
                    // A still screen sends nothing new: its last picture, while it is held.
                    cell.capture?.again()?.let { blit(buffer, i, it) }
                }
            }
        }
    }

    /** The picture of one screen into its cell, centred, cut to the cell. */
    private fun blit(buffer: ByteBuffer, index: Int, f: CapturedFrame) {
        val w = min(f.width, cellW)
        val h = min(f.height, cellH)
        if (w <= 0 || h <= 0) return
        val x0 = index * cellW + (cellW - w) / 2
        val y0 = (cellH - h) / 2
        val row = w * 4
        val swap = f.pixelFormat == PIXEL_RGB0 || f.pixelFormat == PIXEL_RGBA
        if (swap && rowScratch.size < row) {
            rowScratch.fill(0)
            rowScratch = ByteArray(row)
        }
        val limit = f.data.capacity()
        for (y in 0 until h) {
            val from = y * f.stride
            if (from + row > limit) break
            val to = ((y0 + y) * width + x0) * 4
            if (swap) {
                f.data.get(from, rowScratch, 0, row)
                var p = 0
                while (p < row) {
                    val r = rowScratch[p]
                    rowScratch[p] = rowScratch[p + 2]
                    rowScratch[p + 2] = r
                    p += 4
                }
                buffer.put(to, rowScratch, 0, row)
            } else {
                buffer.put(to, f.data, from, row)
            }
        }
    }

    private fun fill(index: Int, rgb: Int) {
        val out = ints ?: return
        val line = IntArray(cellW) { rgb }
        for (y in 0 until cellH) out.put(y * width + index * cellW, line, 0, cellW)
    }

    private fun drawArt(index: Int, kind: Art) {
        val out = ints ?: return
        val pixels = art.background(cellW, cellH, kind)
        for (y in 0 until cellH) out.put(y * width + index * cellW, pixels, y * cellW, cellW)
        if (kind == Art.PREPARING) drawSpinner(index, 0f)
    }

    private fun drawSpinner(index: Int, turn: Float) {
        val out = ints ?: return
        val sprite = art.spinner(cellW, cellH, turn)
        val s = art.spriteSide(cellH)
        val x0 = index * cellW + (cellW - s) / 2
        val y0 = art.spriteTop(cellH)
        for (y in 0 until s) out.put((y0 + y) * width + x0, sprite, y * s, s)
    }

    private fun wipe() {
        val b = picture ?: return
        val zero = ByteArray(64 * 1024)
        var at = 0
        val cap = b.capacity()
        while (at < cap) {
            val n = min(zero.size, cap - at)
            b.put(at, zero, 0, n)
            at += n
        }
    }

    private companion object {
        const val POLL_MS = 4L
        const val ANIMATION_NS = 66_000_000L
        const val TURN_MS = 2_400L
        val PIXEL_BGR0: Int = org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR0
        val PIXEL_RGB0: Int = org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_RGB0
        val PIXEL_RGBA: Int = org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_RGBA
    }
}

/**
 * The drawings of the cells without a picture, in the style of the app: a
 * dark tonal background, the turning cookie of the connecting state, one
 * line of text. Drawn with Java2D into memory (never on a screen), in
 * 0x00RRGGBB, which is BGR0 in little endian.
 */
private class MosaicArt {
    private var key = ""
    private var preparing = IntArray(0)
    private var free = IntArray(0)
    private var spriteImage: BufferedImage? = null
    private var spriteBack = IntArray(0)

    fun spriteSide(cellH: Int): Int = (cellH * 0.26).toInt().coerceAtLeast(32) and 1.inv()

    fun spriteTop(cellH: Int): Int = (cellH * 0.30).toInt()

    fun background(w: Int, h: Int, kind: Art): IntArray {
        ensure(w, h)
        return if (kind == Art.FREE) free else preparing
    }

    /** The square around the cookie, turned by [turn] degrees, over the background. */
    fun spinner(w: Int, h: Int, turn: Float): IntArray {
        ensure(w, h)
        val s = spriteSide(h)
        val img = spriteImage ?: BufferedImage(s, s, BufferedImage.TYPE_INT_RGB).also { spriteImage = it }
        val px = (img.raster.dataBuffer as DataBufferInt).data
        System.arraycopy(spriteBack, 0, px, 0, min(px.size, spriteBack.size))
        val g = img.createGraphics()
        try {
            smooth(g)
            val r = s * 0.42
            g.translate(s / 2.0, s / 2.0)
            g.rotate(turn * PI / 180.0)
            g.paint = GradientPaint((-r).toFloat(), (-r).toFloat(), ACCENT_LIGHT, r.toFloat(), r.toFloat(), ACCENT)
            g.fill(cookie(r))
            g.rotate(-turn * PI / 180.0)
            // A screen with a plus: a new screen being made.
            val sw = r * 0.95
            val sh = sw * 0.62
            g.color = INK
            g.stroke = BasicStroke((r * 0.085).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(RoundRectangle2D.Double(-sw / 2, -sh / 2 - r * 0.06, sw, sh, r * 0.16, r * 0.16))
            g.drawLine(0, (sh / 2 - r * 0.06).toInt(), 0, (sh / 2 + r * 0.12).toInt())
            g.drawLine((-sw * 0.22).toInt(), (sh / 2 + r * 0.14).toInt(), (sw * 0.22).toInt(), (sh / 2 + r * 0.14).toInt())
            val p = r * 0.2
            g.drawLine((-p).toInt(), (-r * 0.06).toInt(), p.toInt(), (-r * 0.06).toInt())
            g.drawLine(0, (-r * 0.06 - p).toInt(), 0, (-r * 0.06 + p).toInt())
        } finally {
            g.dispose()
        }
        return px
    }

    private fun ensure(w: Int, h: Int) {
        val k = "${w}x$h"
        if (k == key) return
        key = k
        preparing = draw(w, h, Art.PREPARING)
        free = draw(w, h, Art.FREE)
        spriteImage = null
        val s = spriteSide(h)
        val x0 = (w - s) / 2
        val y0 = spriteTop(h)
        spriteBack = IntArray(s * s)
        for (y in 0 until s) System.arraycopy(preparing, (y0 + y) * w + x0, spriteBack, y * s, s)
    }

    private fun draw(w: Int, h: Int, kind: Art): IntArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        try {
            smooth(g)
            g.paint = GradientPaint(0f, 0f, BACK_TOP, 0f, h.toFloat(), BACK_BOTTOM)
            g.fillRect(0, 0, w, h)
            if (kind == Art.FREE) {
                val bw = w * 0.34
                val bh = bw * 9 / 16
                g.color = LINE
                g.stroke = BasicStroke((h * 0.004).toFloat().coerceAtLeast(2f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, floatArrayOf((h * 0.02).toFloat(), (h * 0.016).toFloat()), 0f)
                g.draw(RoundRectangle2D.Double((w - bw) / 2, (h - bh) / 2, bw, bh, h * 0.04, h * 0.04))
                text(g, w, (h * 0.5 + h * 0.012).toInt(), "Free", (h * 0.028).toInt(), DIM, Font.PLAIN)
            } else {
                val base = spriteTop(h) + spriteSide(h) + (h * 0.07).toInt()
                text(g, w, base, "Getting your screen ready", (h * 0.040).toInt(), TEXT, Font.BOLD)
                text(g, w, base + (h * 0.055).toInt(), "This PC is making a new screen for this device", (h * 0.024).toInt(), DIM, Font.PLAIN)
            }
        } finally {
            g.dispose()
        }
        val px = (img.raster.dataBuffer as DataBufferInt).data
        return px.copyOf().also { px.fill(0) }
    }

    private fun text(g: java.awt.Graphics2D, w: Int, baseline: Int, s: String, size: Int, color: Color, style: Int) {
        g.font = Font(Font.SANS_SERIF, style, size.coerceAtLeast(8))
        g.color = color
        val m = g.fontMetrics
        g.drawString(s, (w - m.stringWidth(s)) / 2, baseline)
    }

    private fun smooth(g: java.awt.Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    }

    /** The nine-sided cookie of Material shapes, as a closed path of radius [r]. */
    private fun cookie(r: Double): Path2D.Double {
        val p = Path2D.Double()
        val steps = 180
        for (i in 0..steps) {
            val a = 2 * PI * i / steps
            val rr = r * (0.91 + 0.09 * cos(9 * a))
            val x = rr * cos(a)
            val y = rr * sin(a)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.closePath()
        return p
    }

    private companion object {
        val BACK_TOP = Color(0x15, 0x1D, 0x1F)
        val BACK_BOTTOM = Color(0x0C, 0x12, 0x13)
        val ACCENT = Color(0x4F, 0xD8, 0xC4)
        val ACCENT_LIGHT = Color(0x9F, 0xF2, 0xE4)
        val INK = Color(0x0C, 0x24, 0x21)
        val TEXT = Color(0xEC, 0xF2, 0xF1)
        val DIM = Color(0x9A, 0xAB, 0xA9)
        val LINE = Color(0x3A, 0x4A, 0x4B)
    }
}
