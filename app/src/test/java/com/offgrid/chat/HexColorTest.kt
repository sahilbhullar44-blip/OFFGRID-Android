package com.offgrid.chat

import com.offgrid.chat.ui.parseHex
import com.offgrid.chat.ui.wheelPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HexColorTest {
    @Test
    fun readsSixHexDigitsWithOrWithoutHash() {
        assertEquals(0x1E90FF, parseHex("#1E90FF"))
        assertEquals(0x1E90FF, parseHex("1e90ff"))
        assertNull(parseHex("#1E9"))
        assertNull(parseHex("#GG0000"))
        assertNull(parseHex("-12345"))
    }

    @Test
    fun wheelAngleIsHueAndDistanceIsStrength() {
        assertEquals(0f, wheelPick(10f, 0f, 10f).first, 0.01f)
        assertEquals(90f, wheelPick(0f, 10f, 10f).first, 0.01f)
        assertEquals(270f, wheelPick(0f, -5f, 10f).first, 0.01f)
        assertEquals(0.5f, wheelPick(0f, -5f, 10f).second, 0.01f)
        assertEquals(1f, wheelPick(30f, 40f, 10f).second, 0.01f)
    }
}
