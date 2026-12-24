package com.offgrid.chat

import com.offgrid.chat.mesh.FramePipe
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class FramePipeTest {
    private fun pipe(
        input: PipedInputStream, output: OutputStream,
        got: LinkedBlockingQueue<ByteArray> = LinkedBlockingQueue(),
        closed: (List<Pair<ByteArray, Boolean>>) -> Unit = {},
    ) = FramePipe(input, output, {}, 1024, 100, { got.add(it) }, closed)

    @Test
    fun framesArriveWholeAndInOrder() {
        val aOut = PipedOutputStream()
        val bIn = PipedInputStream(aOut, 1 shl 16)
        val got = LinkedBlockingQueue<ByteArray>()
        val a = pipe(PipedInputStream(PipedOutputStream()), aOut)
        val b = pipe(bIn, ByteArrayOutputStream(), got)
        a.send(ByteArray(700) { 1 }, false)
        a.send(byteArrayOf(2, 3), false)
        a.start()
        b.start()
        assertArrayEquals(ByteArray(700) { 1 }, got.poll(5, TimeUnit.SECONDS))
        assertArrayEquals(byteArrayOf(2, 3), got.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun newMessagesGoBeforeTheBacklog() {
        val out = PipedOutputStream()
        val got = LinkedBlockingQueue<ByteArray>()
        val b = pipe(PipedInputStream(out, 1 shl 16), ByteArrayOutputStream(), got)
        val a = pipe(PipedInputStream(PipedOutputStream()), out)
        a.send(byteArrayOf(9), true)
        a.send(byteArrayOf(1), false)
        a.start()
        b.start()
        assertEquals(1, got.poll(5, TimeUnit.SECONDS)!![0].toInt())
        assertEquals(9, got.poll(5, TimeUnit.SECONDS)!![0].toInt())
    }

    @Test
    fun aBrokenSocketHandsBackWhatWasNotSent() {
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("gone")
        }
        val done = CountDownLatch(1)
        var unsent: List<Pair<ByteArray, Boolean>> = emptyList()
        val input = PipedInputStream(PipedOutputStream())
        val a = FramePipe(input, broken, {}, 1024, 100, {}, { list ->
            if (list.isNotEmpty()) unsent = list
            done.countDown()
        })
        a.send(byteArrayOf(1), false)
        a.send(byteArrayOf(2), true)
        a.start()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(2, unsent.size)
        assertFalse(a.send(byteArrayOf(3), false))
    }
}
