package rs.russian.portal.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import rs.russian.generated.model.ProgramTransferRequest
import rs.russian.portal.program.repository.ProgramRepository
import rs.russian.portal.program.service.ProgramCuratorService
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.domain.ProgramTransfer
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.user.repository.ProgramTransferRepository
import java.time.OffsetDateTime

/**
 * Регламентированный перевод основной программы с историей.
 * Живёт отдельно от [AccountService], чтобы не зациклить зависимости с [ProgramCuratorService].
 */
@Service
class ProgramTransferService(
    private val accountService: AccountService,
    private val programRepository: ProgramRepository,
    private val programCuratorService: ProgramCuratorService,
    private val programTransferRepository: ProgramTransferRepository,
) {

    @Transactional
    fun transfer(accountId: Int, request: ProgramTransferRequest): Account {
        val actorLogin = currentUserLogin() ?: throw NotAuthorizedException()
        val target = accountService.getAccount(accountId)
        val actor = accountService.getCurrentAccount()
        assertCanTransfer(actor, target)

        val toCode = request.toProgramCode.trim()
        if (toCode.isEmpty()) {
            throw InvalidRequestException("toProgramCode is required")
        }
        val toProgram = programRepository.findByCode(toCode)
            ?: throw InvalidRequestException("Program with code: $toCode not found!")

        val fromCode = target.info?.program?.code
        if (fromCode != null && fromCode.equals(toProgram.code, ignoreCase = true)) {
            throw InvalidRequestException("Volunteer is already on program ${toProgram.code}")
        }
        if (fromCode == null) {
            throw InvalidRequestException("Use setProgram for the first program assignment")
        }

        val keepSecondary = request.keepSecondary == true
        programTransferRepository.save(
            ProgramTransfer(
                accountId = accountId,
                fromProgramCode = fromCode,
                toProgramCode = toProgram.code,
                changedBy = actorLogin,
                changedAt = OffsetDateTime.now(),
                reason = request.reason?.trim()?.takeIf { it.isNotEmpty() },
                keepSecondary = keepSecondary,
            )
        )

        return accountService.applyPrimaryProgram(
            account = target,
            program = toProgram,
            previousProgramCode = fromCode,
            keepPreviousAsSecondary = keepSecondary,
        )
    }

    @Transactional(readOnly = true)
    fun list(accountId: Int): List<ProgramTransfer> {
        val actor = accountService.getCurrentAccount()
        val target = accountService.getAccount(accountId)
        assertCanViewHistory(actor, target)
        return programTransferRepository.findAllByAccountIdOrderByChangedAtDesc(accountId)
    }

    private fun assertCanTransfer(current: Account, target: Account) {
        if (current.groups.any { it in MANAGERS }) return
        val programCode = target.info?.program?.code
        if (!programCode.isNullOrBlank() &&
            programCuratorService.programCodesOf(current.username)
                .any { it.equals(programCode, ignoreCase = true) }
        ) {
            return
        }
        throw NotAuthorizedException()
    }

    private fun assertCanViewHistory(current: Account, target: Account) {
        if (current.groups.any { it in MANAGERS }) return
        if (current.id == target.id) return
        val programCode = target.info?.program?.code
        if (!programCode.isNullOrBlank() &&
            programCuratorService.programCodesOf(current.username)
                .any { it.equals(programCode, ignoreCase = true) }
        ) {
            return
        }
        throw NotAuthorizedException()
    }

    companion object {
        private val MANAGERS = setOf(
            UserGroup.ADMIN,
            UserGroup.ADMIN_VOLUNTEER,
            UserGroup.ADMIN_SSO,
            UserGroup.MAIN_VOLUNTEER,
        )
    }
}
