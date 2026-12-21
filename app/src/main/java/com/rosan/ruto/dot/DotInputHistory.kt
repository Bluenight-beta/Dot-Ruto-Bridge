package com.rosan.ruto.dot

import kotlin.random.Random

internal enum class DotInputKind { TAP, DOUBLE_TAP, LONG_PRESS, SWIPE, TEXT, NAVIGATION }
internal enum class DotInputStatus { SUBMITTED_UNVERIFIED, UNKNOWN }
internal data class DotInputReceipt(val sequence: Long, val kind: DotInputKind, val status: DotInputStatus)

/**
 * Per-display dispatch facts only. Never retain arguments, text, coordinates, IDs or images.
 * Masking avoids leaving a readable trail in memory. Both arrays live in this process, so
 * this is obfuscation only. The caller serializes access, including cleanup on share close.
 */
internal class DotInputHistory {
    private val slots = ByteArray(32)
    private val masks = ByteArray(slots.size)
    private var sequence = 0L
    private var turnStart = 0L

    fun append(kind: DotInputKind, status: DotInputStatus) {
        val index = (sequence % slots.size).toInt()
        val code = kind.ordinal * DotInputStatus.entries.size + status.ordinal
        val mask = Random.nextInt(1, 256)
        masks[index] = mask.toByte()
        slots[index] = (code xor mask).toByte()
        sequence++
    }

    fun newTurn() {
        slots.fill(0)
        masks.fill(0)
        turnStart = sequence
    }

    // Decode only the requested entry. Never present a previous operator's input as current.
    fun recent(offset: Int = 0): DotInputReceipt? {
        if (offset !in slots.indices || sequence - offset <= turnStart) return null
        val number = sequence - offset
        val index = ((number - 1) % slots.size).toInt()
        val code = (slots[index].toInt() xor masks[index].toInt()) and 0xff
        val statuses = DotInputStatus.entries
        return DotInputReceipt(number, DotInputKind.entries[code / statuses.size], statuses[code % statuses.size])
    }

    fun clear() {
        sequence = 0
        newTurn()
    }
}
