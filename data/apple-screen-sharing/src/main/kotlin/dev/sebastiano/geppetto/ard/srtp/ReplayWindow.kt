// SPDX-License-Identifier: Apache-2.0
// Implements the sliding replay list of RFC 3711, 3.3.2.
package dev.sebastiano.geppetto.ard.srtp

/**
 * Which packet indices of one stream were already received, for the last [size] indices.
 *
 * An index above [highest] is new. An index [size] or more below it is too old to tell, so it is
 * refused as a replay. Any other index is new unless its bit is set. Not thread-safe; the session
 * serialises access.
 */
internal class ReplayWindow(val size: Int) {
    init {
        require(size > 0) { "a replay window holds at least one packet" }
    }

    /** One bit per index, by `index mod capacity`. The capacity is at least [size]. */
    private val bits = LongArray((size + 63) / 64)
    private val capacity = bits.size * 64

    /** The highest index accepted so far, or -1 before the first. */
    var highest: Long = -1
        private set

    /** True if [index] has not been accepted yet and is still inside the window. */
    fun isFresh(index: Long): Boolean {
        if (index < 0) return false
        if (highest < 0) return true
        val delta = index - highest
        if (delta > 0) return true
        if (-delta >= size) return false
        return !isSet(index)
    }

    /** Records [index] as received. Call only after the packet authenticated. */
    fun accept(index: Long) {
        if (highest < 0) {
            highest = index
        } else if (index > highest) {
            val distance = index - highest
            if (distance >= capacity) {
                bits.fill(0)
            } else {
                var cleared = highest + 1
                while (cleared <= index) {
                    clear(cleared)
                    cleared++
                }
            }
            highest = index
        }
        set(index)
    }

    private fun position(index: Long): Int = (index % capacity).toInt()

    private fun isSet(index: Long): Boolean {
        val bit = position(index)
        return (bits[bit ushr 6] and (1L shl (bit and 63))) != 0L
    }

    private fun set(index: Long) {
        val bit = position(index)
        bits[bit ushr 6] = bits[bit ushr 6] or (1L shl (bit and 63))
    }

    private fun clear(index: Long) {
        val bit = position(index)
        bits[bit ushr 6] = bits[bit ushr 6] and (1L shl (bit and 63)).inv()
    }
}
