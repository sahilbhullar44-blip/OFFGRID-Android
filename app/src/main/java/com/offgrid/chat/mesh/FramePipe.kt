package com.offgrid.chat.mesh

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Whole packets over a stream socket: 2 bytes of length, then the packet. One thread writes (new messages before the
 * backlog) and one reads. A write only returns when the socket has room, so nothing is pushed faster than the other
 * phone takes it. When the socket fails, [onClosed] gets whatever was not sent so it can go another way.
 */
class FramePipe(
    input: InputStream,
    private val output: OutputStream,
    private val closeSocket: () -> Unit,
    private val maxFrame: Int,
    private val maxQueue: Int,
    private val onFrame: (ByteArray) -> Unit,
    private val onClosed: (unsent: List<Pair<ByteArray, Boolean>>) -> Unit,
) {
    private val lock = Object()
    private val urgent = ArrayDeque<ByteArray>()
    private val backlog = ArrayDeque<ByteArray>()
    private var closed = false
    private var sending: Pair<ByteArray, Boolean>? = null

    /** When the write now in progress began, or 0. A very old value means the link is stuck. */
    @Volatile var writingSince = 0L
        private set

    private val source = DataInputStream(input.buffered())
    private val reader = Thread({ readLoop() }, "offgrid-pipe-read")
    private val writer = Thread({ writeLoop() }, "offgrid-pipe-write")

    fun start() {
        reader.start()
        writer.start()
    }

    /** False when the pipe is already closed. */
    fun send(frame: ByteArray, isBacklog: Boolean): Boolean {
        if (frame.isEmpty() || frame.size > maxFrame) return true
        synchronized(lock) {
            if (closed) return false
            val line = if (isBacklog) backlog else urgent
            if (line.size <= maxQueue) line.addLast(frame)
            lock.notifyAll()
        }
        return true
    }

    fun close() {
        val unsent = ArrayList<Pair<ByteArray, Boolean>>()
        synchronized(lock) {
            if (closed) return
            closed = true
            // the one being written may not have arrived; the receiver ignores it if it did
            sending?.let { unsent.add(it) }
            urgent.forEach { unsent.add(it to false) }
            backlog.forEach { unsent.add(it to true) }
            urgent.clear()
            backlog.clear()
            lock.notifyAll()
        }
        try {
            closeSocket()
        } catch (_: Exception) {
        }
        onClosed(unsent)
    }

    private fun writeLoop() {
        try {
            while (true) {
                val next: Pair<ByteArray, Boolean>
                synchronized(lock) {
                    while (!closed && urgent.isEmpty() && backlog.isEmpty()) lock.wait()
                    if (closed) return
                    next = if (urgent.isNotEmpty()) urgent.removeFirst() to false else backlog.removeFirst() to true
                    sending = next
                }
                val frame = next.first
                val out = ByteArray(2 + frame.size)
                out[0] = (frame.size shr 8).toByte()
                out[1] = frame.size.toByte()
                System.arraycopy(frame, 0, out, 2, frame.size)
                writingSince = System.currentTimeMillis()
                output.write(out)
                output.flush()
                writingSince = 0L
                synchronized(lock) { sending = null }
            }
        } catch (_: IOException) {
            close()
        } catch (_: InterruptedException) {
            close()
        }
    }

    private fun readLoop() {
        try {
            while (true) {
                val size = source.readUnsignedShort()
                if (size == 0 || size > maxFrame) break // not our protocol
                val frame = ByteArray(size)
                source.readFully(frame)
                onFrame(frame)
            }
        } catch (_: IOException) {
        }
        close()
    }
}
