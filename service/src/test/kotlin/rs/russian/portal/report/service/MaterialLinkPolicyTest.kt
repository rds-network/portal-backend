package rs.russian.portal.report.service

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import rs.russian.generated.model.TaskDto
import rs.russian.portal.shared.exception.InvalidRequestException
import java.time.LocalDate
import java.util.UUID

class MaterialLinkPolicyTest {
    private fun task(result: String?) = TaskDto(
        id = UUID.randomUUID(),
        date = LocalDate.now(),
        name = "Гайд по наследству",
        description = "Редактура",
        timeSpent = 60,
        result = result,
    )

    @Test
    fun `accepts only material links of russian rs`() {
        listOf(
            "https://russian.rs/guides/onlayn-servisy?ugl_pv=eyJpZCI6MX0.abc_-",
            "https://russian.rs/blog/statya/",
            "https://www.russian.rs/laws/zakon-o-radu",
            " https://russian.rs/guides/%D0%B3%D0%B0%D0%B9%D0%B4 ",
        ).forEach { assertTrue(MaterialLinkPolicy.isMaterialLink(it), it) }
        listOf(
            "https://files.russian.rs/s/6swXjHmE6NreMtc",
            "https://docs.google.com/document/d/1",
            "https://russian.rs/",
            "https://russian.rs/guides/",
            "https://russian.rs.example.com/guides/x",
            "https://example.com/?u=https://russian.rs/guides/x",
        ).forEach { assertFalse(MaterialLinkPolicy.isMaterialLink(it), it) }
    }

    @Test
    fun `guides project rejects cloud link and allows empty one`() {
        assertThrows<InvalidRequestException> {
            MaterialLinkPolicy.requireMaterialLinks("GUIDEBOOK", listOf(task("https://files.russian.rs/s/1")))
        }
        assertDoesNotThrow { MaterialLinkPolicy.requireMaterialLinks("GUIDEBOOK", listOf(task(null), task(""))) }
    }

    @Test
    fun `other projects are not restricted`() {
        assertDoesNotThrow {
            MaterialLinkPolicy.requireMaterialLinks("DATA_COLLECTION", listOf(task("https://files.russian.rs/s/1")))
            MaterialLinkPolicy.requireMaterialLinks(null, listOf(task("https://files.russian.rs/s/1")))
        }
    }
}
