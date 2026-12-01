package rs.russian.portal.user.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import rs.russian.generated.model.ProgramTransferRequest
import rs.russian.portal.program.domain.Program
import rs.russian.portal.program.repository.ProgramRepository
import rs.russian.portal.program.service.ProgramCuratorService
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.domain.ProgramTransfer
import rs.russian.portal.user.domain.UserInfo
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.user.repository.ProgramTransferRepository

class ProgramTransferServiceTest {
    private val accountService = mockk<AccountService>()
    private val programRepository = mockk<ProgramRepository>()
    private val programCuratorService = mockk<ProgramCuratorService>()
    private val programTransferRepository = mockk<ProgramTransferRepository>(relaxed = true)
    private val service = ProgramTransferService(
        accountService,
        programRepository,
        programCuratorService,
        programTransferRepository,
    )

    @BeforeEach
    fun setupSecurity() {
        mockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
        every { currentUserLogin() } returns "manager"
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
    }

    @Test
    fun `manager transfer writes history and applies primary`() {
        val volunteer = account(10, "vol").withProgram("IT")
        val manager = account(1, "manager", setOf(UserGroup.ADMIN_VOLUNTEER))
        val urbanism = program("URBANISM")
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns manager
        every { programRepository.findByCode("URBANISM") } returns urbanism
        every { programTransferRepository.save(any()) } answers { firstArg() }
        every {
            accountService.applyPrimaryProgram(volunteer, urbanism, "IT", false)
        } answers { account(10, "vol").withProgram("URBANISM") }

        service.transfer(10, request("URBANISM", reason = "move"))

        verify {
            programTransferRepository.save(
                match<ProgramTransfer> {
                    it.accountId == 10 &&
                        it.fromProgramCode == "IT" &&
                        it.toProgramCode == "URBANISM" &&
                        it.changedBy == "manager" &&
                        it.reason == "move" &&
                        !it.keepSecondary
                }
            )
        }
        verify { accountService.applyPrimaryProgram(volunteer, urbanism, "IT", false) }
    }

    @Test
    fun `curator of current program can transfer`() {
        val volunteer = account(10, "vol").withProgram("IT")
        val curator = account(2, "curator", setOf(UserGroup.VOLUNTEER))
        val media = program("MEDIA")
        every { currentUserLogin() } returns "curator"
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns curator
        every { programCuratorService.programCodesOf(any()) } returns listOf("IT")
        every { programRepository.findByCode("MEDIA") } returns media
        every { programTransferRepository.save(any()) } answers { firstArg() }
        every {
            accountService.applyPrimaryProgram(any(), any(), any(), any())
        } answers { account(10, "vol").withProgram("MEDIA") }

        service.transfer(10, request("MEDIA", keepSecondary = true))

        verify { accountService.applyPrimaryProgram(volunteer, media, "IT", true) }
    }

    @Test
    fun `curator of other program is denied`() {
        val volunteer = account(10, "vol").withProgram("IT")
        val curator = account(2, "curator", setOf(UserGroup.VOLUNTEER))
        every { currentUserLogin() } returns "curator"
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns curator
        every { programCuratorService.programCodesOf(any()) } returns listOf("MEDIA")

        assertThrows<NotAuthorizedException> {
            service.transfer(10, request("MEDIA"))
        }
    }

    @Test
    fun `same program is rejected`() {
        val volunteer = account(10, "vol").withProgram("IT")
        val manager = account(1, "manager", setOf(UserGroup.ADMIN))
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns manager
        every { programRepository.findByCode("IT") } returns program("IT")

        assertThrows<InvalidRequestException> {
            service.transfer(10, request("IT"))
        }
    }

    @Test
    fun `first assignment must use setProgram`() {
        val volunteer = account(10, "vol")
        val manager = account(1, "manager", setOf(UserGroup.ADMIN))
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns manager
        every { programRepository.findByCode("IT") } returns program("IT")

        val ex = assertThrows<InvalidRequestException> {
            service.transfer(10, request("IT"))
        }
        assertTrue(ex.message!!.contains("setProgram"))
    }

    @Test
    fun `list history allowed for volunteer self`() {
        val volunteer = account(10, "vol").withProgram("IT")
        every { accountService.getAccount(10) } returns volunteer
        every { accountService.getCurrentAccount() } returns volunteer
        every { programTransferRepository.findAllByAccountIdOrderByChangedAtDesc(10) } returns emptyList()

        assertEquals(emptyList<ProgramTransfer>(), service.list(10))
    }

    private fun request(
        toProgramCode: String,
        reason: String? = null,
        keepSecondary: Boolean? = null,
    ) = ProgramTransferRequest(toProgramCode = toProgramCode).apply {
        this.reason = reason
        this.keepSecondary = keepSecondary
    }

    private fun account(id: Int, username: String, groups: Set<UserGroup> = setOf(UserGroup.VOLUNTEER)) =
        Account(
            id = id,
            username = username,
            email = "$username@example.com",
            fullName = username,
            groups = groups,
        )

    private fun Account.withProgram(code: String) = also {
        it.info = UserInfo(id = it.username, account = it, program = program(code))
    }

    private fun program(code: String) = Program(code = code, nameRu = code, nameEn = code, nameSr = code)
}
