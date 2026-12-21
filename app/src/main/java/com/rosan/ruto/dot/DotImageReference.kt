package com.rosan.ruto.dot

import java.security.MessageDigest
import java.util.UUID

/** An explicit, read-only comparison. No query preserves the original image-only reply. */
internal class DotImageQuery(val preview: Boolean = false, val ifImageId: String? = null) {
    companion object {
        private val id = Regex("image_[0-9a-f]{32}")

        fun parse(size: Any?, ifImageId: Any?): DotImageQuery? {
            if (size != null && size != "standard" && size != "preview") return null
            if (ifImageId != null && (ifImageId !is String || !id.matches(ifImageId))) return null
            return DotImageQuery(size == "preview", ifImageId)
        }
    }
}

/**
 * Compares the exact JPEG representation, not source pixels or application state.
 * Keep one digest, never the frame. Only a random, non-actionable label goes on the wire.
 */
internal class DotImageReference private constructor(
    private val seen: DotObservation,
    private val preview: Boolean,
    private val digest: ByteArray,
    private val created: Long
) {
    val id = "image_" + UUID.randomUUID().toString().replace("-", "")

    companion object {
        fun compare(
            previous: DotImageReference?, query: DotImageQuery, seen: DotObservation, jpeg: ByteArray, now: Long
        ): DotImageReference {
            val digest = MessageDigest.getInstance("SHA-256").digest(jpeg)
            if (previous != null && query.ifImageId == previous.id &&
                now - previous.created in 0L until 30_000L && previous.preview == query.preview &&
                previous.seen.screen === seen.screen && previous.seen == seen &&
                previous.digest.contentEquals(digest)) {
                // A conditional read never extends the lifetime of its reference.
                return previous
            }
            return DotImageReference(seen, query.preview, digest, now)
        }
    }
}
