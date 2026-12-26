package rs.russian.portal.report.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import rs.russian.portal.report.domain.enums.ReportStatus
import rs.russian.portal.shared.ai.LlmClient
import rs.russian.portal.shared.ai.LlmGenerationRequest
import rs.russian.portal.shared.ai.domain.AiProfile
import rs.russian.portal.shared.ai.domain.AiProfileCode
import rs.russian.portal.shared.ai.service.AiProfileService
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportReviewServiceTest {
    private val now = OffsetDateTime.parse("2026-12-27T12:00:00+01:00")
    private val service = ReportReviewService(mockk())

    private fun report(
        id: String,
        user: String = "maria",
        status: ReportStatus = ReportStatus.ACCEPTED,
        daysAgo: Long = 1,
        link: String? = "https://example.com/1",
        project: String? = "PORTAL",
        description: String = "Описание работы номер $id, достаточно длинное для сравнения",
    ) = ReviewReport(
        id = id,
        username = user,
        fullName = "Мария Смирнова",
        status = status,
        submittedAt = now.minusDays(daysAgo),
        program = "Программа",
        project = "Проект",
        projectCode = project,
        tasks = listOf(ReviewTask(LocalDate.of(2026, 12, 20), "Задача $id", description, 600, link, 0)),
    )

    @Test
    fun `finds waiting, unfixed, unproven, wrong link and repeated reports`() {
        val same = "Проверила тексты, исправила ошибки, согласовала с автором."
        val kinds = service.findings(
            listOf(
                report("ok"),
                report("waiting", status = ReportStatus.CREATED, daysAgo = 9),
                report("fresh", status = ReportStatus.CREATED, daysAgo = 2),
                report("rejected", status = ReportStatus.REJECTED, daysAgo = 20),
                report("noproof", link = null),
                report("cloud", project = "GUIDEBOOK", link = "https://files.russian.rs/s/1"),
                report("guide", project = "GUIDEBOOK", link = "https://russian.rs/guides/x"),
                report("first", description = same, daysAgo = 10),
                report("second", description = same.uppercase(), daysAgo = 3),
                report("other", user = "olga", description = same),
            ),
            now,
        ).map { it.kind to it.reportId }
        assertEquals(
            setOf(
                "WAITING" to "waiting",
                "NOT_FIXED" to "rejected",
                "NO_PROOF" to "noproof",
                "WRONG_LINK" to "cloud",
                "REPEATED" to "second",
            ),
            kinds.toSet(),
        )
        assertEquals(5, kinds.size)
    }

    @Test
    fun `sends codes instead of names and restores them in the answer`() {
        val profiles = mockk<AiProfileService>()
        val llm = mockk<LlmClient>()
        val request = slot<LlmGenerationRequest>()
        every { profiles.getActiveProfile(AiProfileCode.REPORT_REVIEWER) } returns
            AiProfile(code = AiProfileCode.REPORT_REVIEWER, systemPrompt = "", targetLanguage = "")
        every { llm.generateText(capture(request)) } returns "Работа идёт у [В1], неизвестный [В9]."
        val data = ReviewData(listOf(report("1")), 1, emptyList())

        val answer = ReportReviewSummaryService(profiles, llm).summarize(data)

        assertEquals("Работа идёт у Мария Смирнова, неизвестный [В9].", answer)
        assertFalse(request.captured.userPrompt.contains("Смирнова"))
        assertFalse(request.captured.userPrompt.contains("maria"))
        assertTrue(request.captured.systemPrompt.isNotBlank())
    }

    @Test
    fun `summary is null when AI fails`() {
        val llm = mockk<LlmClient>()
        every { llm.generateText(any()) } throws IllegalStateException("down")
        val profiles = mockk<AiProfileService>(relaxed = true)
        assertNull(ReportReviewSummaryService(profiles, llm).summarize(ReviewData(listOf(report("1")), 1, emptyList())))
    }
}
