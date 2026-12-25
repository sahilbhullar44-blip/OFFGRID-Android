package com.offgrid.chat

import com.offgrid.chat.ui.parseHex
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
}
