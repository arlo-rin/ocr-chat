package app.sidereply.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SecretStoreTest {

    @Test
    fun roundTripKeepsTheApiKey() {
        val store = SecretStore(tempKeyFile())
        val encrypted = store.encrypt("sk-test-key")

        assertEquals("sk-test-key", store.decrypt(encrypted))
    }

    @Test
    fun aNewStoreWithTheSameFileStillDecrypts() {
        val file = tempKeyFile()
        val first = SecretStore(file)
        val encrypted = first.encrypt("sk-stable")

        assertEquals("sk-stable", SecretStore(file).decrypt(encrypted))
    }

    @Test
    fun decryptDoesNotCreateAKeyWhenNoneIsStored() {
        val file = tempKeyFile()
        val store = SecretStore(file)

        assertNull(store.decrypt("v2:AAAA"))
        assertTrue(!file.exists())
    }

    @Test
    fun aDifferentKeyCannotReadTheCiphertext() {
        val encrypted = SecretStore(tempKeyFile()).encrypt("sk-one")

        assertNull(SecretStore(tempKeyFile()).decrypt(encrypted))
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val store = SecretStore(tempKeyFile())
        val encrypted = store.encrypt("sk-intact")
        val tampered = encrypted.dropLast(2) + "xx"

        assertNotEquals(encrypted, tampered)
        assertNull(store.decrypt(tampered))
    }

    @Test
    fun legacyPrefixIsNotTreatedAsTheNewFormat() {
        val store = SecretStore(tempKeyFile())
        store.encrypt("ignored")

        assertNull(store.decrypt("v1:not-a-new-ciphertext"))
    }

    private fun tempKeyFile(): File =
        File.createTempFile("api-key-", ".aes").apply { delete() }
}
