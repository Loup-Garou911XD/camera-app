// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/** Brightness without padding. */
class Luma(val width: Int, val height: Int, val data: ByteArray)

/** A picture's brightness at full size and in ever smaller copies, each half as wide and high. */
class Pyramid(val levels: List<Luma>) {
    companion object {
        private const val MOST_LEVELS = 5
        private const val SMALLEST = 12

        /** [unused] is a pyramid of the same size whose memory may be overwritten. */
        suspend fun of(picture: YuvPicture, unused: Pyramid? = null): Pyramid {
            val spare = unused?.levels?.takeIf { it[0].width == picture.width && it[0].height == picture.height }
            val full = spare?.get(0) ?: Luma(picture.width, picture.height, ByteArray(picture.width * picture.height))
            inRows(full.height) { rows ->
                for (y in rows) {
                    picture.y.copyRow(y, picture.yStride, 1, full.width, full.data, y * full.width, NOTHING)
                }
            }
            return of(full, spare)
        }

        /** The full size is [luma] itself, not a copy. */
        suspend fun of(luma: Luma): Pyramid = of(luma, null as List<Luma>?)

        private suspend fun of(full: Luma, spare: List<Luma>?): Pyramid {
            val levels = mutableListOf(full)
            while (levels.size < MOST_LEVELS && minOf(levels.last().width, levels.last().height) / 2 >= SMALLEST) {
                levels += half(levels.last(), spare?.get(levels.size)?.data)
            }
            return Pyramid(levels)
        }

        private suspend fun half(from: Luma, spare: ByteArray?): Luma {
            val width = from.width / 2
            val height = from.height / 2
            val into = spare ?: ByteArray(width * height)
            val data = from.data
            inRows(height) { rows ->
                for (y in rows) {
                    var top = y * 2 * from.width
                    var bottom = top + from.width
                    val start = y * width
                    for (x in start until start + width) {
                        val sum = (data[top].toInt() and 0xFF) + (data[top + 1].toInt() and 0xFF) +
                            (data[bottom].toInt() and 0xFF) + (data[bottom + 1].toInt() and 0xFF)
                        into[x] = ((sum + 2) shr 2).toByte()
                        top += 2
                        bottom += 2
                    }
                }
            }
            return Luma(width, height, into)
        }

        private val NOTHING = ByteArray(0)
    }
}
