package ru.zakon.app

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentImportTest {
    @Test
    fun readsUtf8WithinConfiguredLimit() {
        val input = "Закон".toByteArray(Charsets.UTF_8)
        assertEquals(
            "Закон",
            String(readLimitedBytes(ByteArrayInputStream(input), input.size), Charsets.UTF_8)
        )
    }

    @Test
    fun rejectsInputLargerThanConfiguredLimit() {
        val error = runCatching {
            readLimitedBytes(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5)), 4)
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun acceptsInputExactlyAtLimit() {
        assertEquals(
            "1234",
            String(readLimitedBytes(ByteArrayInputStream("1234".toByteArray()), 4), Charsets.UTF_8)
        )
    }

    @Test
    fun detectsGzipAndPlainPackStreams() {
        val plain = "{\"version\":1}".toByteArray(Charsets.UTF_8)
        val gz = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(plain) }
        }.toByteArray()

        assertEquals("{\"version\":1}", maybeGunzip(plain.inputStream()).readBytes().toString(Charsets.UTF_8))
        assertEquals("{\"version\":1}", maybeGunzip(gz.inputStream()).readBytes().toString(Charsets.UTF_8))
    }

    @Test
    fun allowsOnlyHttpsContentFromThisRepository() {
        assertTrue(isAllowedContentUrl(
            "https://raw.githubusercontent.com/valdissor1990-ui/Zakon/main/content/updates/pack.json"
        ))
    }

    @Test
    fun rejectsHttpForeignHostsAndForeignRepositories() {
        assertFalse(isAllowedContentUrl(
            "http://raw.githubusercontent.com/valdissor1990-ui/Zakon/main/content/updates/pack.json"
        ))
        assertFalse(isAllowedContentUrl(
            "https://example.com/valdissor1990-ui/Zakon/main/content/updates/pack.json"
        ))
        assertFalse(isAllowedContentUrl(
            "https://raw.githubusercontent.com/attacker/Other/main/pack.json"
        ))
    }

    @Test
    fun rejectsDotSegmentsInAllowedUrls() {
        assertFalse(isAllowedContentUrl(
            "https://raw.githubusercontent.com/valdissor1990-ui/Zakon/../../attacker/Other/main/pack.json"
        ))
        assertFalse(isAllowedContentUrl(
            "https://raw.githubusercontent.com/valdissor1990-ui/Zakon/%2e%2e/attacker/Other/main/pack.json"
        ))
        assertFalse(isAllowedContentUrl(
            "https://github.com/valdissor1990-ui/Zakon/releases/download/content-1/../other/file.sqlite"
        ))
    }
}
