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
    private fun task(result: String?, customer: String = "editor") = TaskDto(
        id = UUID.randomUUID(),
        date = LocalDate.now(),
        name = "Гайд по наследству",
        description = "Редактура",
        timeSpent = 60,
        result = result,
        customer = customer,
    )

    @Test
    fun `accepts only links to materials in our systems`() {
        listOf(
            "https://russian.rs/guides/onlayn-servisy?ugl_pv=eyJpZCI6MX0.abc_-",
            "https://russian.rs/blog/statya/",
            "https://www.russian.rs/laws/zakon-o-radu",
            " https://russian.rs/guides/%D0%B3%D0%B0%D0%B9%D0%B4 ",
            "https://russian.rs/obuchenie/#deck-rent",
            "https://uglavnom.rs/mesto-gdesvetlo?ugl_pv=eyJpZCI6MX0.abc_-",
            "https://uglavnom.rs/g/213",
            "https://academy.russian.rs/c/serbskii-a1",
        ).forEach { assertTrue(MaterialLinkPolicy.isMaterialLink(it), it) }
        listOf(
            "https://files.russian.rs/s/6swXjHmE6NreMtc",
            "https://docs.google.com/document/d/1",
            "https://russian.rs/",
            "https://russian.rs/guides/",
            "https://uglavnom.rs/",
            "https://academy.russian.rs",
            "https://uglavnom.rs.example.com/x",
            "https://russian.rs.example.com/guides/x",
            "https://example.com/?u=https://russian.rs/guides/x",
        ).forEach { assertFalse(MaterialLinkPolicy.isMaterialLink(it), it) }
    }

    private fun require(project: String?, task: TaskDto) =
        MaterialLinkPolicy.requireMaterialLinks(project, listOf(task)) { setOf("city") }

    @Test
    fun `material projects reject cloud link and allow empty one`() {
        listOf("GUIDEBOOK", "LAWS", "ARTICLES", "TRAINING", "COURSE_UPLOAD", "LANGUAGE_COURSES").forEach { project ->
            assertThrows<InvalidRequestException>(project) { require(project, task("https://files.russian.rs/s/1")) }
            assertDoesNotThrow { require(project, task(null)) }
            assertDoesNotThrow { require(project, task("")) }
        }
    }

    @Test
    fun `other projects are not restricted`() {
        listOf("DATA_COLLECTION", "SMM", "CLEAN_CITY", "PORTAL", "WEB_DESIGN", null).forEach { project ->
            assertDoesNotThrow { require(project, task("https://miro.com/app/board/1")) }
        }
    }

    @Test
    fun `work for a curator of another program may have any link`() {
        assertDoesNotThrow { require("GUIDEBOOK", task("https://files.russian.rs/s/1", customer = "City")) }
    }
}
