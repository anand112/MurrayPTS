package mn.murray.pts.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PartCountKeyTest {

    @Test
    fun `part keys trim surrounding whitespace and ignore case`() {
        assertEquals("AB-123", PartCountKey.of("  ab-123  "))
        assertEquals("M3 X 12", PartCountKey.of("M3 x 12"))
    }

    @Test
    fun `a blank part number cannot become a key`() {
        assertThrows(IllegalArgumentException::class.java) { PartCountKey.of("  ") }
    }
}
