package com.rosan.ruto.dot

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Hash every ARGB pixel in the standard capture before JPEG quantization.
 * Bounded stripes keep the temporary working set independent of screen height.
 */
internal object DotPixelDigest {
    fun compute(width: Int, height: Int, read: (IntArray, Int, Int) -> Unit): ByteArray {
        require(width in 1..1280 && height in 1..1280)
        val rows = minOf(height, 8192 / width)
        val pixels = IntArray(width * rows)
        val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.nativeOrder())
        val words = bytes.asIntBuffer()
        val cursor: java.nio.Buffer = words  // Use the base method on older Android releases.
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            for (y in 0 until height step rows) {
                val count = minOf(rows, height - y)
                read(pixels, y, count)
                cursor.rewind()
                words.put(pixels, 0, width * count)
                digest.update(bytes.array(), 0, width * count * 4)
            }
            return digest.digest()
        } finally {
            pixels.fill(0)
            bytes.array().fill(0)
        }
    }
}
