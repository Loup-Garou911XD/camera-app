// SPDX-License-Identifier: GPL-3.0-or-later
package android.media

import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import java.nio.ByteBuffer

/** A camera picture without a camera. It lives here because only this package may create images. */
class TestImage(private val picture: YuvPicture = NOTHING) : Image() {
    override fun close() = Unit

    override fun getFormat() = 0

    override fun getWidth() = picture.width

    override fun getHeight() = picture.height

    override fun getTimestamp() = 0L

    override fun getPlanes(): Array<Plane> = picture.run {
        arrayOf(TestPlane(y, yStride, 1), TestPlane(u, uvStride, uvPixelStride), TestPlane(v, uvStride, uvPixelStride))
    }

    private class TestPlane(private val data: ByteBuffer, private val stride: Int, private val step: Int) : Plane() {
        override fun getBuffer() = data

        override fun getRowStride() = stride

        override fun getPixelStride() = step
    }

    private companion object {
        val NOTHING = ByteBuffer.allocate(0).let { YuvPicture(0, 0, it, 0, it, it, 0, 1) }
    }
}
