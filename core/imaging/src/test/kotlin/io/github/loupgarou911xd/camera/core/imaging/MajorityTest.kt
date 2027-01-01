// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Somebody half transparent, as a long exposure shows who walks through it. */
class MajorityTest {
    private val scenes = Scenes()
    private val clean = scenes.shot(noise = 0.0)
    private val here = Disc(300.0, 320.0, RADIUS, strength = 0.5)

    private fun shots(discs: List<Disc?>) = discs.mapIndexed { i, disc -> scenes.shot(seed = 300L + i, disc = disc) }

    private fun merge(
        shots: List<YuvPicture>,
        majority: Boolean = true,
        memory: (Int) -> ShortArray = ::ShortArray,
    ): MergedPicture = runBlocking {
        val merger = Merger(shots[0], Pyramid.of(shots[0]), majority, memory = memory)
        for (shot in shots.drop(1)) merger.add(shot, Pyramid.of(shot))
        merger.finish()
    }

    private fun lumaOf(of: YuvPicture) = { x: Int, y: Int -> (of.y.get(y * of.yStride + x).toInt() and 0xFF).toDouble() }
    private fun lumaOf(of: MergedPicture) = { x: Int, y: Int -> (of.y[y * of.width + x].toInt() and 0xFFFF) / 256.0 }
    private fun redOf(of: MergedPicture) = { x: Int, y: Int -> (of.v[y / 2 * (of.width / 2) + x / 2].toInt() and 0xFFFF) / 256.0 }
    private fun redOf(of: YuvPicture) = { x: Int, y: Int -> (of.v.get(y / 2 * of.uvStride + x / 2 * of.uvPixelStride).toInt() and 0xFF).toDouble() }

    /** The average of 8x8 pixels, which shows something faint far better than single ones. */
    private fun average(left: Int, top: Int, value: (Int, Int) -> Double): Double {
        var sum = 0.0
        for (y in top until top + 8) for (x in left until left + 8) sum += value(x, y)
        return sum / 64
    }

    private fun places(step: Int, where: (Int, Int) -> Boolean = { _, _ -> true }) =
        (0..472 step step).flatMap { y -> (0..632 step step).map { x -> x to y } }.filter { (x, y) -> where(x + 4, y + 4) }

    /** How much further from the clean scene a place is at most than without anybody. */
    private fun trace(discs: List<Disc?>): Double {
        val merged = merge(shots(discs))
        val nobody = merge(shots(discs.map { null }))
        return places(4).maxOf { (x, y) ->
            val truth = average(x, y, lumaOf(clean))
            val redTruth = average(x, y, redOf(clean))
            maxOf(
                abs(average(x, y, lumaOf(merged)) - truth) - abs(average(x, y, lumaOf(nobody)) - truth),
                abs(average(x, y, redOf(merged)) - redTruth) - abs(average(x, y, redOf(nobody)) - redTruth),
            )
        }
    }

    private fun assertLikeBase(discs: List<Disc?>) {
        val merged = merge(shots(discs))
        val truth = scenes.shot(noise = 0.0, disc = discs[0])
        val off = places(8) { x, y -> hypot(x - here.x, y - here.y) < RADIUS + 24 }
            .maxOf { (x, y) -> abs(average(x, y, lumaOf(merged)) - average(x, y, lumaOf(truth))) }
        // The noise of one shot, averaged over 64 pixels and four times over.
        assertTrue("The disc is off by $off", off <= 4 * Scenes.deviation(170.0) / 8)
    }

    @Test
    fun `somebody faint in three of ten shots leaves no trace`() {
        // Apart, touching each other, and one of them coming back later.
        val walks = listOf(
            listOf(here, here.copy(x = 420.0), here.copy(x = 540.0)) + nobody(7),
            listOf(here, here.copy(x = 300.0 + 2 * RADIUS), here.copy(x = 300.0 - 2 * RADIUS)) + nobody(7),
            listOf(here) + nobody(2) + here.copy(x = 330.0) + nobody(3) + here.copy(x = 280.0) + nobody(2),
        )
        for ((i, walk) in walks.withIndex()) trace(walk).let { assertTrue("Walk $i leaves $it levels", it <= 2) }
    }

    @Test
    fun `somebody faint who differs in colour leaves no trace either`() {
        val red = here.copy(brightness = null, tint = 50.0)
        val left = trace(listOf(red, red.copy(x = 420.0), red.copy(x = 540.0)) + nobody(7))
        assertTrue("$left levels are left", left <= 2)
    }

    @Test
    fun `somebody in six of ten shots stays`() = assertLikeBase(List(6) { here } + nobody(4))

    @Test
    fun `half and half shows the base`() = assertLikeBase(List(5) { here } + nobody(5))

    @Test
    fun `places that overlap from shot to shot are cleared too`() {
        val left = trace(List(4) { here.copy(x = 300.0 + it * RADIUS / 2) } + nobody(6))
        assertTrue("$left levels are left", left <= 2)
    }

    @Test
    fun `somebody who leaves halfway is there or gone, not both`() {
        val with = scenes.shot(noise = 0.0, disc = here)
        for (stays in 3..7) {
            val merged = merge(shots(List(stays) { here } + nobody(10 - stays)))
            val inside = places(8) { x, y -> abs(hypot(x - here.x, y - here.y) - RADIUS) > 12 }
            val off = inside.maxOf { (x, y) ->
                val shown = average(x, y, lumaOf(merged))
                minOf(abs(shown - average(x, y, lumaOf(clean))), abs(shown - average(x, y, lumaOf(with))))
            }
            // With the base alone, a block keeps the noise of one shot.
            assertTrue("$stays shots: $off levels from both", off <= if (stays < 5) 2.0 else 4 * Scenes.deviation(170.0) / 8)
            val gone = inside.filter { (x, y) -> hypot(x + 4 - here.x, y + 4 - here.y) < RADIUS }.count { (x, y) ->
                val shown = average(x, y, lumaOf(merged))
                abs(shown - average(x, y, lumaOf(clean))) < abs(shown - average(x, y, lumaOf(with)))
            }
            val all = inside.count { (x, y) -> hypot(x + 4 - here.x, y + 4 - here.y) < RADIUS }
            assertEquals("$stays shots", if (stays < 5) all else 0, gone)
        }
    }

    @Test
    fun `no seam where groups meet`() {
        // Within the dark sky, which is even. The soft edge has blocks that differ just enough and some that do not.
        val soft = Disc(112.0, 96.0, 70.0, brightness = 60.0, strength = 0.5, soft = 50.0)
        assertNoSeam(listOf(soft, soft.copy(x = 130.0), null, soft.copy(y = 80.0)) + nobody(6))
        // Somebody in six shots on the left and in four on the right, so that the base is shown next to the group.
        val large = soft.copy(soft = 0.0)
        assertNoSeam(List(4) { large } + List(2) { large.copy(x = 60.0) } + nobody(4))
    }

    /** In the dark sky. */
    private fun assertNoSeam(discs: List<Disc?>) {
        val shown = lumaOf(merge(shots(discs)))
        var across = 0.0
        var elsewhere = 0.0
        // The edge of somebody who stays is no seam, so only the middle of the disc counts.
        for (top in 64..120 step 8) for (x in 72..152) {
            val step = abs((top until top + 8).sumOf { shown(x, it) - shown(x - 1, it) } / 8)
            if (x % 8 == 0) across = maxOf(across, step) else elsewhere = maxOf(elsewhere, step)
        }
        assertTrue("$across across borders, $elsewhere elsewhere", across <= elsewhere + 2)
    }

    /** The last blocks are cut off at the right and at the bottom. */
    @Test
    fun `somebody in the corner is cleared in a picture of any size`() {
        val odd = Scenes(646, 484)
        val corner = Disc(640.0, 478.0, RADIUS, strength = 0.5)
        val walk = listOf(corner, corner.copy(x = 540.0)) + nobody(8)
        val merged = lumaOf(merge(walk.mapIndexed { i, disc -> odd.shot(seed = 300L + i, disc = disc) }))
        val nobody = lumaOf(merge(List(10) { odd.shot(seed = 300L + it) }))
        val left = (400..476 step 4).maxOf { y -> (480..638 step 2).maxOf { x -> abs(average(x, y, merged) - average(x, y, nobody)) } }
        assertTrue("$left levels are left", left <= 2)
    }

    /** Beyond the edge of a shot there is nothing to compare, which is no reason for a dispute. */
    @Test
    fun `shots that are moved a little start hardly any disputes`() = runBlocking {
        val shots = List(10) { i -> scenes.shot(if (i == 0) Pose() else Pose(3.0 * (i % 3 - 1), 3.0 * (i % 2)), seed = 300L + i) }
        val merger = Merger(shots[0], Pyramid.of(shots[0]), majority = true)
        for (shot in shots.drop(1)) merger.add(shot, Pyramid.of(shot))
        // Of 4,800.
        assertTrue("${merger.disputed} blocks", merger.disputed <= 100)
    }

    /** Each look of somebody slow overlaps the next ones, so the blocks around change their minds at different times. */
    @Test
    fun `somebody slow in four of ten shots leaves no trace`() {
        for (step in listOf(0.15, 0.3)) for (strength in listOf(0.2, 0.5)) {
            val left = trace(List(4) { here.copy(x = 300.0 + it * step * RADIUS, strength = strength) } + nobody(6))
            assertTrue("Steps of $step, strength $strength: $left levels are left", left <= 2)
        }
    }

    @Test
    fun `random walks leave no trace where most shots are clean`() {
        val random = Random(77)
        for ((all, walking) in listOf(8 to 3, 10 to 4, 12 to 5)) repeat(8) { number ->
            val radius = 25.0 + random.nextInt(25)
            val step = radius * (0.1 + random.nextDouble() * 0.5)
            val walker = Disc(220.0, 300.0, radius, strength = 0.15 + random.nextDouble() * 0.5)
            val left = trace(List(walking) { walker.copy(x = walker.x + it * step) } + nobody(all - walking))
            assertTrue("Walk $number, $walking of $all shots: $left levels are left", left <= 2)
        }
    }

    /** Far from the base, and with so little noise that hardly any difference is allowed. */
    @Test
    fun `somebody dark before something bright leaves no trace, nor the other way round`() {
        for (noise in listOf(0.0, 0.15, 0.3)) {
            val scene = List(10) { scenes.shot(seed = 300L + it, noise = noise) }
            for ((wall, person) in listOf(150 to 20, 200 to 40, 230 to 30, 245 to 60, 12 to 230, 40 to 245)) {
                // Passes through the first three of ten shots.
                val merged = lumaOf(merge(scene.mapIndexed { i, shot -> shot.before(wall, person.takeIf { i < 3 }, 290 + i * 60, noise, i) }))
                val nobody = lumaOf(merge(scene.mapIndexed { i, shot -> shot.before(wall, null, 0, noise, i) }))
                val left = places(8).maxOf { (x, y) -> abs(average(x, y, merged) - average(x, y, nobody)) }
                // Up to 2.5 where the edge of the area cuts through a block, which is where the change to the base begins.
                assertTrue("$person before $wall, noise $noise: $left levels are left", left <= 3)
            }
        }
    }

    /** With an even area in the middle, and somebody 90 pixels wide in front of it from [left] on. */
    private fun YuvPicture.before(wall: Int, person: Int?, left: Int, noise: Double, seed: Int): YuvPicture {
        val random = Random(seed + 999L)
        val luma = ByteBuffer.allocate(y.capacity()).put(y.duplicate())
        for (row in 150 until 400) for (x in 250 until 570) {
            val level = (if (person != null && x in left until left + 90) person else wall).toDouble()
            val seen = level + random.nextGaussian() * Scenes.deviation(level) * noise
            luma.put(row * yStride + x, Math.round(seen).toInt().coerceIn(0, 255).toByte())
        }
        return YuvPicture(width, height, luma, yStride, u, v, uvStride, uvPixelStride)
    }

    /** Faint rests stay if a block is judged without what is next to it. */
    @Test
    fun `a crowd in four of ten shots leaves no trace`() {
        val random = Random(9)
        repeat(12) { number ->
            val busy = setOf(0) + (1..9).shuffled(random).take(3)
            val discs = List(10) {
                if (it in busy) Disc(300.0 + random.nextInt(50), 300.0 + random.nextInt(30), 40.0, strength = 0.3 + random.nextDouble() * 0.4) else null
            }
            val left = trace(discs)
            assertTrue("Crowd $number in $busy: $left levels are left", left <= 2)
        }
    }

    /** As by headlights. */
    @Test
    fun `a shot in other light does not keep a ghost alive`() {
        val lit = Scenes(brightness = 1.25)
        for (at in listOf(1, 3)) {
            val shots = shots(listOf(here) + nobody(9)).toMutableList().also { it[at] = lit.shot(seed = 300L + at) }
            val merged = merge(shots)
            val left = ghost(merged, merge(shots(nobody(10)).toMutableList().also { it[at] = shots[at] }))
            assertTrue("Light in shot $at: $left levels are left", left <= 2)
        }
    }

    @Test
    fun `with the base in other light, everything is as without majority`() {
        val shots = listOf(Scenes(brightness = 1.25).shot(seed = 300)) + shots(nobody(10)).drop(1)
        assertSame(merge(shots, majority = false), merge(shots))
    }

    /** Each differs in less than a quarter, all of them together in far more. */
    @Test
    fun `many shots that differ in parts take no more than a quarter and keep no ghost alive`() {
        val places = listOf(120.0 to 90.0, 320.0 to 90.0, 520.0 to 90.0, 220.0 to 110.0, 420.0 to 110.0)
        fun odd(number: Int, walker: Disc?): YuvPicture {
            val shot = scenes.shot(seed = 300L + number, disc = walker)
            val (x, y) = places.getOrNull(number - 1) ?: return shot
            val above = scenes.shot(seed = 300L + number, disc = Disc(x, y, 115.0, strength = 0.4))
            for (row in 0 until 240) for (column in 0 until 640) {
                shot.y.put(row * shot.yStride + column, above.y.get(row * above.yStride + column))
            }
            return shot
        }
        var taken = 0
        // The walker overlaps itself in the first shots, so others ask for room before the background is seen there.
        val merged = merge(List(10) { odd(it, if (it < 3) here.copy(y = 400.0, x = 300.0 + it * 8) else null) }) { size ->
            ShortArray(size).also { taken += size }
        }
        // 64 values of brightness and twice 16 of colour for each block.
        assertTrue("$taken values", taken in 1..640 * 480 / 64 / 4 * 96)
        val left = ghost(merged, merge(shots(nobody(10)), majority = false))
        assertTrue("$left levels are left", left <= 2)
    }

    /** How far two pictures are apart at most. */
    private fun ghost(one: MergedPicture, other: MergedPicture) =
        places(8).maxOf { (x, y) -> abs(average(x, y, lumaOf(one)) - average(x, y, lumaOf(other))) }

    @Test
    fun `without memory for it, the base stays`() {
        val shots = shots(listOf(here, here.copy(x = 420.0), here.copy(x = 540.0)) + nobody(7))
        val lacking = merge(shots) { throw OutOfMemoryError("test") }
        assertSame(merge(shots, majority = false), lacking)
    }

    /** The next shot and the end of the merge need some too, and without it the whole photo would be lost. */
    @Test
    fun `groups do not take the last memory`() {
        // In values of 16 bits: 3 MB for groups, and 4 MB that are to be left.
        var free = 3_500_000
        var held = 0
        fun take(size: Int) = if (size <= free - held) ShortArray(size) else throw OutOfMemoryError("test")
        val rivals = Rivals(
            200_000, 50_000,
            memory = { size -> take(size).also { free -= size } },
            // Held until the next one is asked for.
            spareMemory = { size -> held = 0; take(size).also { held = size } },
        )
        val given = (0 until 50_000).count { rivals.make(it) }
        assertTrue("$free values are left", free >= 2_000_000)
        assertTrue("$given blocks have a group", given in 10_000 until 50_000)
        assertEquals(given, rivals.taken)
    }

    @Test
    fun `without majority nothing changes`() {
        val shots = shots(listOf(here, here.copy(x = 420.0), here.copy(x = 540.0)) + nobody(7))
        val before = runBlocking {
            val merger = Merger(shots[0], Pyramid.of(shots[0]))
            for (shot in shots.drop(1)) merger.add(shot, Pyramid.of(shot))
            merger.finish()
        }
        assertSame(before, merge(shots, majority = false))
        // Found with the merger as it was before the majority came.
        assertEquals(BEFORE, listOf(before.y, before.u, before.v).map { it.contentHashCode() } + before.support.contentHashCode())
    }

    private fun assertSame(one: MergedPicture, other: MergedPicture) {
        assertTrue(one.y.contentEquals(other.y) && one.u.contentEquals(other.u) && one.v.contentEquals(other.v))
        assertTrue(one.support.contentEquals(other.support))
    }

    private fun nobody(shots: Int): List<Disc?> = List(shots) { null }

    private companion object {
        const val RADIUS = 34.0
        val BEFORE = listOf(-138926401, 1313380107, -1842501589, 1796268321)
    }
}
