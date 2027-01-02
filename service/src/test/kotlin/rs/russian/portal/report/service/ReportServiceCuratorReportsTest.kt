package rs.russian.portal.report.service

import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.security.core.context.SecurityContextHolder
import rs.russian.portal.config.DefaultUserFilter
import rs.russian.portal.program.domain.ProgramCurator
import rs.russian.portal.program.repository.ProgramCuratorRepository
import rs.russian.portal.program.service.ProgramCuratorService
import rs.russian.portal.report.domain.Report
import rs.russian.portal.report.domain.Task
import rs.russian.portal.report.domain.enums.ReportStatus
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.security.PrivilegedOps
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.testconfig.AbstractIntegrationTest
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.user.service.AccountService
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Руководитель видит отчёты кураторов, даже когда заказчик — другой человек. */
class ReportServiceCuratorReportsTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var reportService: ReportService

    @Autowired
    lateinit var accountService: AccountService

    @Autowired
    lateinit var programCuratorService: ProgramCuratorService

    @Autowired
    lateinit var programCuratorRepository: ProgramCuratorRepository

    @Autowired
    lateinit var defaultUserFilter: DefaultUserFilter

    private val page = PageRequest.of(0, 100)

    @BeforeEach
    fun setUp() {
        SecurityContextHolder.getContext().authentication = defaultUserFilter.getDefaultOAuth2Token()
        mockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
    }

    @Test
    fun `leader sees reports of curators whoever accepts them`() {
        val city = account(78201, "cr_city", "URBANISM")
        val it = account(78202, "cr_it", "IT")
        val volunteer = account(78203, "cr_volunteer", null)
        val pending = report(city, it, ReportStatus.CREATED)
        val accepted = report(city, it, ReportStatus.ACCEPTED)
        val ordinary = report(volunteer, it, ReportStatus.CREATED)

        every { currentUserLogin() } returns PrivilegedOps.approverUsername
        val queue = reportService.getReportsForCustomer(ReportStatus.CREATED, page).content.map { it.id }
        assertTrue(pending in queue)
        assertFalse(accepted in queue)
        assertFalse(ordinary in queue)
        assertEquals(queue.size.toLong(), reportService.pendingCountForCustomer())
        val all = reportService.getReportsForCustomer(null, page).content.map { it.id }
        assertTrue(all.containsAll(listOf(pending, accepted)))
        val curators = reportService.getReportsForCustomer(null, page, curatorsOnly = true).content.map { it.id }
        assertTrue(curators.containsAll(listOf(pending, accepted)))
        assertFalse(ordinary in curators)

        every { currentUserLogin() } returns city.username
        assertFalse(pending in reportService.getReportsForCustomer(null, page).content.map { it.id })
        assertFalse(reportService.seesCuratorReports())
        assertThrows<NotAuthorizedException> { reportService.getReportsForCustomer(null, page, curatorsOnly = true) }
    }

    @Test
    fun `customer with a material program is not free of material links`() {
        account(78204, "cr_both", "URBANISM")
        programCuratorRepository.save(ProgramCurator(programCode = "INFORMATION", username = "cr_both"))
        account(78201, "cr_city", "URBANISM")

        val free = programCuratorService.customersOnlyOf(MaterialLinkPolicy.FREE_LINK_PROGRAMS)
        assertTrue("cr_city" in free)
        assertFalse("cr_both" in free)
    }

    private fun account(id: Int, login: String, program: String?): Account {
        val account = accountService.findAccountByLogin(login) ?: accountService.save(
            Account(
                id = id,
                username = login,
                email = "$login@example.com",
                fullName = login,
                groups = setOf(UserGroup.VOLUNTEER),
            )
        )
        if (program != null && !programCuratorRepository.existsByProgramCodeAndUsernameIgnoreCase(program, login)) {
            programCuratorRepository.save(ProgramCurator(programCode = program, username = login))
        }
        return account
    }

    private fun report(author: Account, customer: Account, status: ReportStatus): UUID {
        val report = Report(account = author, status = status)
        report.tasks.add(
            Task(
                date = LocalDate.now(),
                name = "Работа куратора",
                description = "Описание",
                timeSpent = 60,
                customer = customer,
                report = report,
            )
        )
        return reportService.save(report).id!!
    }
}
