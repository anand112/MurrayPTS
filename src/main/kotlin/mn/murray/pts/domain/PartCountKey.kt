package mn.murray.pts.domain

import java.util.Locale

object PartCountKey {
    fun of(partNo: String): String {
        val trimmed = partNo.trim()
        require(trimmed.isNotEmpty()) { "Part number must not be blank" }
        return trimmed.uppercase(Locale.ROOT)
    }
}
