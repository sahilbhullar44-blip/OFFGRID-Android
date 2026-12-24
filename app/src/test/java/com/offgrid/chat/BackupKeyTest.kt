package com.offgrid.chat

import com.offgrid.chat.crypto.Backup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupKeyTest {
    @Test
    fun aFileSealedWithTheStoredKeyOpensWithThePassphrase() {
        val salt = Backup.newSalt()
        val key = Backup.deriveKey("correct horse", salt, 1000)
        val text = Backup.sealWithKey(key, salt, "chats".toByteArray())
        assertArrayEquals("chats".toByteArray(), Backup.open("correct horse", text, 1000))
        assertNull(Backup.open("wrong one", text, 1000))
    }
}
