package io.github.akaisin.musickioku

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** Streaming 2 ms lookahead sample-peak limiter, inspired by desktop limiter.rs.
 * Emits no leading silence; callers must drain at EOS. Stereo-linked gain and
 * a monotonic peak queue give bounded O(1) amortized work per frame. */
class LookaheadDsp(sampleRate: Int) {
    private val rate = sampleRate.coerceIn(1, 384000)
    val delayFrames = maxOf(2, rate * 2 / 1000)
    private val capacity = delayFrames + 1
    private val l = DoubleArray(capacity)
    private val r = DoubleArray(capacity)
    private val peaks = DoubleArray(capacity + 1)
    private val peakIds = LongArray(capacity + 1)
    private var head = 0
    private var tail = 0
    private var first = 0L
    private var next = 0L
    private var gain = 1.0
    private val release = 1.0 - exp(-1.0 / (0.1 * rate))
    private var config = DspConfig(limiter = true)
    private var leftGain = 1.0
    private var rightGain = 1.0
    val pendingFrames: Int get() = (next - first).toInt()
    var left: Int = 0
        private set
    var right: Int = 0
        private set

    fun configure(value: DspConfig) {
        val safe = value.copy(limiter = true).safe()
        if (safe == config) return
        config = safe
        val preamp = 10.0.pow(safe.preampDb / 20.0)
        leftGain = preamp * (1.0 - safe.balance.coerceAtLeast(0f))
        rightGain = preamp * (1.0 + safe.balance.coerceAtMost(0f))
    }
    private fun inc(i: Int) = (i + 1) % peaks.size
    private fun dec(i: Int) = (i + peaks.size - 1) % peaks.size

    /** Returns true if one frame is ready to read. */
    fun push(leftSample: Int, rightSample: Int): Boolean {
        check(pendingFrames < capacity)
        val i = (next % capacity).toInt()
        val a = leftSample * leftGain
        val b = rightSample * rightGain
        l[i] = a; r[i] = b
        val peak = maxOf(abs(a), abs(b))
        while (tail != head && peaks[dec(tail)] <= peak) tail = dec(tail)
        peaks[tail] = peak
        peakIds[tail] = next
        tail = inc(tail)
        next++
        return if (pendingFrames > delayFrames) pop() else false
    }

    /** Drain one queued frame, using remaining future samples for peak prediction. */
    fun pop(): Boolean {
        if (pendingFrames == 0) return false
        val peak = if (head == tail) 0.0 else peaks[head]
        val target = if (peak > StereoDsp.CEILING) StereoDsp.CEILING / peak else 1.0
        gain = if (target < gain) target else minOf(target, gain + (1.0 - gain) * release)
        val i = (first % capacity).toInt()
        left = (l[i] * gain).roundToInt().coerceIn(-32768,32767)
        right = (r[i] * gain).roundToInt().coerceIn(-32768,32767)
        if (head != tail && peakIds[head] == first) head = inc(head)
        first++
        return true
    }

    fun reset() {
        first=0;next=0;head=0;tail=0;gain=1.0;left=0;right=0
    }
}
