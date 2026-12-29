package rs.russian.portal.inbox.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rs.russian.portal.inbox.api.DissolutionQueueDto
import rs.russian.portal.inbox.repository.DeactivatedActiveContractJdbc
import rs.russian.portal.inbox.repository.DissolutionQueueJdbc
import rs.russian.portal.inbox.repository.ReportOverdueJdbc
import rs.russian.portal.inbox.repository.ReportOverdueNoticeRepository
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.service.AccountService
import rs.russian.portal.user.service.DissolutionQueueService
import java.time.OffsetDateTime

class DissolutionQueueListTest {
    private val reportOverdueJdbc = mockk<ReportOverdueJdbc>(relaxed = true)
    private val deactivatedActiveContractJdbc = mockk<DeactivatedActiveContractJdbc>(relaxed = true)
    private val dissolutionQueueJdbc = mockk<DissolutionQueueJdbc>()
    private val noticeRepository = mockk<ReportOverdueNoticeRepository>(relaxed = true)
    private val inboxService = mockk<InboxService>(relaxed = true)
    private val accountService = mockk<AccountService>(relaxed = true)
    private val dissolutionQueueService = mockk<DissolutionQueueService>(relaxed = true)

    private val service = ReportOverdueService(
        reportOverdueJdbc,
        deactivatedActiveContractJdbc,
        dissolutionQueueJdbc,
        noticeRepository,
        inboxService,
        accountService,
        dissolutionQueueService,
    )

    @Test
    fun `listDissolutionQueue returns queued accounts from jdbc`() {
        val queued = DissolutionQueueDto(
            accountId = 10,
            username = "volunteer",
            fullName = "Volunteer",
            active = true,
            dissolutionQueuedAt = OffsetDateTime.parse("2026-09-27T10:00:00Z"),
            dissolutionQueuedBy = "moderator",
        )
        every { dissolutionQueueJdbc.findQueued() } returns listOf(queued)

        val result = service.listDissolutionQueue()

        assertEquals(1, result.size)
        assertEquals(10, result[0].accountId)
        assertTrue(result[0].active)
        assertEquals("moderator", result[0].dissolutionQueuedBy)
    }

    @Test
    fun `auto enqueue skips accounts dequeued by hand`() {
        val fresh = account(1, "fresh")
        val dequeued = account(2, "dequeued").apply { dissolutionDequeuedAt = OffsetDateTime.now() }
        every { reportOverdueJdbc.findUsernamesWithAbsences(any(), any()) } returns listOf("fresh", "dequeued")
        every { accountService.findAccountByLogin("fresh") } returns fresh
        every { accountService.findAccountByLogin("dequeued") } returns dequeued
        every { dissolutionQueueService.enqueueAccount(any(), any(), any()) } answers { firstArg() }

        assertEquals(1, service.enqueueForRepeatedAbsences())

        verify(exactly = 1) { dissolutionQueueService.enqueueAccount(fresh, "system", any()) }
        verify(exactly = 0) { dissolutionQueueService.enqueueAccount(dequeued, any(), any()) }
    }

    private fun account(id: Int, username: String) = Account(
        id = id,
        username = username,
        email = "$username@example.com",
        fullName = username,
    )
}
