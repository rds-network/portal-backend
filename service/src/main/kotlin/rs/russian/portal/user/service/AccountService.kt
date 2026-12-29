package rs.russian.portal.user.service

import io.authentik.model.User
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityNotFoundException
import java.util.*
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.domain.Specification
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import rs.russian.generated.model.*
import rs.russian.portal.file.service.FileService
import rs.russian.portal.program.domain.Program
import rs.russian.portal.program.repository.ProgramRepository
import rs.russian.portal.program.repository.ProjectRepository
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.jpa.convert
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.user.EkomapaVolunteerCode
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.domain.ResidencePermit
import rs.russian.portal.user.domain.UserInfo
import rs.russian.portal.user.domain.UserSecondaryProgram
import rs.russian.portal.user.domain.enums.DepersonalizationStatus
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.user.domain.specification.dissolutionQueued
import rs.russian.portal.user.domain.specification.hasActiveHeatMapContract
import rs.russian.portal.user.domain.specification.hasHeatMapContractOverlapping
import rs.russian.portal.user.domain.specification.hasReportWithTaskInRange
import rs.russian.portal.user.domain.specification.notDissolutionQueued
import rs.russian.portal.user.domain.specification.programEqualPrimaryOrSecondary
import rs.russian.portal.user.domain.specification.searchSpecification
import rs.russian.portal.user.mapper.ContractMapper
import rs.russian.portal.user.mapper.ResidencePermitMapper
import rs.russian.portal.user.mapper.UserMapper
import rs.russian.portal.user.repository.AccountRepository
import rs.russian.portal.user.repository.UserSecondaryProgramRepository
import rs.russian.portal.user.service.authentik.AuthentikService
import java.time.LocalDate

@Service
class AccountService(
    private val userMapper: UserMapper,
    private val programRepository: ProgramRepository,
    private val residencePermitMapper: ResidencePermitMapper,
    private val projectRepository: ProjectRepository,
    private val fileService: FileService,
    private val contractMapper: ContractMapper,
    private val accountRepository: AccountRepository,
    private val secondaryProgramRepository: UserSecondaryProgramRepository,
    private val authentikUserService: AuthentikService,
    private val entityManager: EntityManager,
    private val sessionService: SessionService,
) {

    @Transactional(readOnly = true)
    fun getAccount(id: Int): Account = accountRepository.findById(id).orElseThrow()

    @Transactional(readOnly = true)
    fun getAccountByLogin(login: String): Account = accountRepository.findByUsername(login)
        .orElseThrow { EntityNotFoundException("Account with login $login not found") }

    @Transactional(readOnly = true)
    fun findAccountByLogin(login: String?): Account? {
        if (login.isNullOrBlank()) return null
        return accountRepository.findByUsername(login).orElse(null)
    }

    @Transactional(readOnly = true)
    fun findAccountByEmail(email: String?): Account? {
        if (email.isNullOrBlank()) return null
        return accountRepository.findByEmail(email).orElse(null)
    }

    /**
     * Привязка EVO (ekomapa users.id) к аккаунту портала.
     * Вызывается Экомапой после Authentik-логина / backfill.
     * Ищем по username (без учёта регистра), email из [username] или отдельному [email].
     */
    @Transactional
    fun linkEkomapaUserId(username: String, ekomapaUserId: Int, email: String? = null): Account {
        if (ekomapaUserId <= 0) throw InvalidRequestException("ekomapaUserId must be positive")
        val login = username.trim()
        val emailNorm = email?.trim()?.takeIf { it.isNotEmpty() }
        if (login.isEmpty() && emailNorm.isNullOrBlank()) {
            throw InvalidRequestException("user or email is required")
        }

        // 1) username/email 2) уже привязанный EVO (синк прошёл, а ekomapa шлёт неверный local-part)
        val account = resolveAccountForEkomapaLink(login, emailNorm)
            ?: accountRepository.findByEkomapaUserId(ekomapaUserId).orElse(null)
            ?: throw InvalidRequestException(
                "Account not found for user='$login' email='${emailNorm ?: ""}' ekomapaUserId=$ekomapaUserId. " +
                    "Portal login from Ekomapa must match an existing volunteer account, " +
                    "or EVO must already be linked on the portal.",
            )

        accountRepository.findByEkomapaUserId(ekomapaUserId).ifPresent { other ->
            if (other.id != account.id) {
                other.ekomapaUserId = null
                accountRepository.save(other)
            }
        }

        account.ekomapaUserId = ekomapaUserId
        return save(account)
    }

    /**
     * Резолв аккаунта для External API (отчёты, линк EVO): username / email / EVO-{id}.
     */
    @Transactional(readOnly = true)
    fun resolveAccountForExternalApi(user: String, email: String? = null): Account {
        val login = user.trim()
        val emailNorm = email?.trim()?.takeIf { it.isNotEmpty() }
        return resolveAccountForEkomapaLink(login, emailNorm)
            ?: throw EntityNotFoundException(
                "Account not found for user='$login' email='${emailNorm ?: ""}'",
            )
    }

    private fun resolveAccountForEkomapaLink(login: String, email: String?): Account? {
        if (login.isNotEmpty()) {
            findAccountByLogin(login)?.let { return it }
            findAccountByEmail(login)?.let { return it }
            accountRepository.findAllByUsernameLowerIn(listOf(login.lowercase())).firstOrNull()?.let { return it }
            EkomapaVolunteerCode.parseIdFromSearch(login)?.let { ekomapaId ->
                accountRepository.findByEkomapaUserId(ekomapaId).orElse(null)?.let { return it }
            }
        }
        if (!email.isNullOrBlank()) {
            findAccountByEmail(email)?.let { return it }
            // email local-part as username
            val local = email.substringBefore("@").lowercase().trim()
            if (local.isNotEmpty()) {
                findAccountByLogin(local)?.let { return it }
                accountRepository.findAllByUsernameLowerIn(listOf(local)).firstOrNull()?.let { return it }
            }
        }
        return null
    }

    @Transactional(readOnly = true)
    fun getCurrentAccount(): Account = getAccountByLogin(currentUserLogin() ?: throw NotAuthorizedException())

    @Transactional
    fun save(account: Account): Account {
        val saved = accountRepository.saveAndFlush(account)
        if (!saved.active) sessionService.invalidate(saved.username)
        return saved
    }

    @Transactional
    fun create(request: UserCreateRequest): Account {
        val ssoUser = authentikUserService.createUser(request.username, request.fullName, request.email)
        var account = userMapper.map(ssoUser)
        account.info = UserInfo.default(account)
        account.contracts = mutableSetOf(userMapper.map(request.contract, account))
        account = accountRepository.saveAndFlush(account)
        return account
    }

    @Transactional
    fun create(email: String, fullName: String): Account {
        val username = email.split("@")[0].lowercase()
        val ssoUser = authentikUserService.createUser(username, fullName, email)
        var account = userMapper.map(ssoUser)
        account.info = UserInfo.default(account)
        account = accountRepository.saveAndFlush(account)
        return account
    }

    @Transactional
    fun createOrUpdateAccount(oidcUser: OidcUser) {
        val email = oidcUser.userInfo.email
        val ssoUser = email?.takeIf { it.isNotBlank() }?.let(authentikUserService::getUser)
        if (ssoUser?.isActive != true || ssoUser.username != oidcUser.userInfo.nickName) {
            throw OAuth2AuthenticationException(OAuth2Error("access_denied"))
        }
        val id = ssoUser.pk
        accountRepository.findById(id).ifPresentOrElse({
            if (!it.active || isDepersonalized(it)) {
                throw OAuth2AuthenticationException(OAuth2Error("access_denied"))
            }
            userMapper.update(oidcUser.userInfo, it)
            it.info = it.info ?: UserInfo.default(it)
            accountRepository.saveAndFlush(it)
        }, {
            val account = userMapper.map(oidcUser.userInfo)
            account.id = id
            account.info = UserInfo.default(account)
            accountRepository.saveAndFlush(account)
        })
    }

    @Transactional
    fun createOrUpdateAccount(ssoUser: User): Account {
        accountRepository.findById(ssoUser.pk).ifPresentOrElse({
            if (isDepersonalized(it)) return@ifPresentOrElse
            userMapper.update(ssoUser, it)
            it.info = it.info ?: UserInfo.default(it)
            accountRepository.saveAndFlush(it)
        }, {
            val account = userMapper.map(ssoUser)
            account.info = UserInfo.default(account)
            accountRepository.saveAndFlush(account)
        })
        return getAccount(ssoUser.pk)
    }

    /**
     * Depersonalization scrubs the local account but not the Authentik record. If that record is later
     * re-enabled, an SSO sync or OIDC login would otherwise re-run [UserMapper.update] and overwrite the
     * sentinels with the real email/name/groups still held in Authentik — resurrecting the erased identity
     * in place. A DEPERSONALIZED account is terminal, so we never let SSO write back over it.
     */
    private fun isDepersonalized(account: Account): Boolean {
        if (account.depersonalizationStatus == DepersonalizationStatus.DEPERSONALIZED) {
            log.warn("Skipping SSO write-back for depersonalized account {}", account.username)
            return true
        }
        return false
    }

    @Transactional(readOnly = true)
    fun search(query: String, pageRequest: PageRequest, filter: UserSearchFilter?): Page<Account> {
        // Fast path: EVO-32 → exact ekomapa_user_id (works even if LIKE OR-branch is odd).
        // Reload via findAllByIdIn so GRAPH_FULL is attached (bare find → LazyInitializationException in controller).
        EkomapaVolunteerCode.parseIdFromSearch(query)?.let { evoId ->
            accountRepository.findByEkomapaUserId(evoId).orElse(null)?.let { linked ->
                if (matchesSearchFilter(linked, filter)) {
                    val pageable = convert(pageRequest)
                    val id = linked.id ?: return@let
                    val full = accountRepository.findAllByIdIn(listOf(id), pageable.sort)
                    return PageImpl(full, pageable, full.size.toLong().coerceAtLeast(1))
                }
            }
        }
        val specification = searchSpecification(query, filter)
        return findAllFull(specification, convert(pageRequest))
    }

    @Transactional(readOnly = true)
    fun searchWithActiveRegularContract(
        query: String,
        pageRequest: PageRequest,
        filter: UserSearchFilter?,
        year: Int = LocalDate.now().year,
        /** true = договор действует сегодня; false = пересечение с выбранным годом (+ поиск по отчётам). */
        activeContractToday: Boolean = true,
        excludeDissolutionQueued: Boolean = true,
        /** Primary OR secondary program (chat roster semantics). Ignored for blank «no program». */
        includeSecondaryPrograms: Boolean = false,
        /** Только очередь на расторжение; важнее excludeDissolutionQueued. */
        onlyDissolutionQueued: Boolean = false,
    ): Page<Account> {
        val yearStart = LocalDate.of(year, 1, 1)
        val yearEnd = LocalDate.of(year, 12, 31)
        var eligibility = if (activeContractToday) {
            hasActiveHeatMapContract(LocalDate.now())
        } else {
            var yearEligibility = hasHeatMapContractOverlapping(yearStart, yearEnd)
            if (query.isNotBlank()) {
                yearEligibility = yearEligibility.or(hasReportWithTaskInRange(yearStart, yearEnd))
            }
            yearEligibility
        }
        if (onlyDissolutionQueued) {
            eligibility = eligibility.and(dissolutionQueued())
        } else if (excludeDissolutionQueued) {
            eligibility = eligibility.and(notDissolutionQueued())
        }
        val membershipProgram = filter?.program?.takeIf { includeSecondaryPrograms && it.isNotBlank() }
        val searchFilter = if (membershipProgram != null) {
            UserSearchFilter(
                onlyInactive = filter.onlyInactive,
                onlyActive = filter.onlyActive,
                project = filter.project,
                reportBlocked = filter.reportBlocked,
            )
        } else {
            filter
        }
        var specification = searchSpecification(query, searchFilter).and(eligibility)
        if (membershipProgram != null) {
            specification = specification.and(programEqualPrimaryOrSecondary(membershipProgram))
        }
        return findAllFull(specification, convert(pageRequest))
    }

    @Transactional(readOnly = true)
    fun resolve(usernames: List<String>): List<Account> {
        return accountRepository.findAllByUsernameIn(usernames)
    }

    @Transactional
    fun setAvatar(id: Int, fileId: String): Account {
        val account = getAccount(id)
        val file = fileService.getFile(fileId)
        account.info?.avatar = file
        return account
    }

    @Transactional
    fun switchActiveState(id: Int, isActive: Boolean): Account {
        val account = getAccount(id)
        if (account.active == isActive) {
            if (!isActive) sessionService.invalidate(account.username)
            return account
        }
        account.active = isActive
        if (isActive) {
            resetPendingDepersonalization(account)
        }
        authentikUserService.switchActiveState(account, isActive)
        if (!isActive) sessionService.invalidate(account.username)
        return account
    }

    @Transactional
    fun updateContracts(id: Int, contractList: Set<ContractDto>): Account {
        val account = getAccount(id)
        account.contracts.clear()
        account.contracts.addAll(contractList.map { contractMapper.map(it, account) })
        resetPendingDepersonalization(account)
        return account
    }

    /**
     * A returning volunteer (reactivated or given a new contract) is no longer pending depersonalization, so
     * the retention clock restarts from NONE and the warning is re-sent when it next comes due. A WARNED
     * account is always inactive, so this never fights the scheduler; a DEPERSONALIZED account is terminal
     * and is left untouched.
     */
    private fun resetPendingDepersonalization(account: Account) {
        if (account.depersonalizationStatus == DepersonalizationStatus.WARNED) {
            account.depersonalizationStatus = DepersonalizationStatus.NONE
        }
    }

    @Transactional
    fun updateResidencePermits(id: Int, permits: List<ResidencePermitDto>): Account {
        val account = getAccount(id)

        // Validate dates
        permits.forEach { permit ->
            if (permit.validUntil <= permit.issuingDate) {
                throw InvalidRequestException("Valid until date must be after issuing date")
            }
        }

        val existingPermitsMap: Map<String, ResidencePermit> = account.residencePermits
            .filter { it.id != null }
            .associateBy { it.id.toString() }
        val updatedPermits = permits.map { dto ->
            val existingEntity = existingPermitsMap[dto.id.toString()]
            if (existingEntity != null) {
                residencePermitMapper.update(dto, existingEntity)
                existingEntity
            } else {
                residencePermitMapper.toEntity(dto, account)
            }
        }.toMutableSet()
        account.residencePermits.clear()
        account.residencePermits.addAll(updatedPermits)
        return accountRepository.save(account)
    }

    @Transactional
    fun updateInfo(accountId: Int, newInfo: UserInfo) {
        val account = getAccount(accountId)
        newInfo.id = account.username
        newInfo.account = account
        newInfo.version = account.info?.version
        account.info = newInfo
        accountRepository.save(account)
    }

    @Transactional
    fun partialUpdateInfo(id: Int, userInfoUpdateRequest: UserInfoUpdateRequest): Account {
        val account = getAccount(id)
        val userInfo = account.info ?: UserInfo.default(account)
        userMapper.updateInfo(userInfo, userInfoUpdateRequest)
        account.info = userInfo
        return account
    }

    /**
     * Первичное назначение программы. Если программа уже есть — [ProgramTransferService.transfer].
     * Повтор с тем же кодом — no-op.
     */
    @Transactional
    fun setProgram(id: Int, code: String): Account {
        val account = getAccount(id)
        val userInfo = account.info ?: UserInfo.default(account)
        val existing = userInfo.program?.code
        if (existing != null) {
            if (existing.equals(code, ignoreCase = true)) {
                return account
            }
            throw InvalidRequestException("Program already set; use program-transfer to change it")
        }

        val program = programRepository.findByCode(code)
            ?: throw InvalidRequestException("Program with code: $code not found!")

        return applyPrimaryProgram(account, program, previousProgramCode = null, keepPreviousAsSecondary = false)
    }

    /**
     * Смена основной программы без записи в историю (онбординг заявки / тесты).
     * Ручные переводы кураторов и менеджеров — через [ProgramTransferService].
     */
    @Transactional
    fun replacePrimaryProgram(id: Int, code: String): Account {
        val account = getAccount(id)
        val program = programRepository.findByCode(code)
            ?: throw InvalidRequestException("Program with code: $code not found!")
        val previous = account.info?.program?.code
        if (previous != null && previous.equals(program.code, ignoreCase = true)) {
            return account
        }
        return applyPrimaryProgram(
            account = account,
            program = program,
            previousProgramCode = previous,
            keepPreviousAsSecondary = false,
        )
    }

    /**
     * Общий путь смены основной программы: project mismatch clear, secondary cleanup, optional keep previous.
     */
    @Transactional
    fun applyPrimaryProgram(
        account: Account,
        program: Program,
        previousProgramCode: String?,
        keepPreviousAsSecondary: Boolean,
    ): Account {
        val accountId = account.id ?: throw InvalidRequestException("Account id is required")
        val userInfo = account.info ?: UserInfo.default(account)

        userInfo.program = program
        userInfo.project?.let { project ->
            if (project.program.code != program.code) {
                userInfo.project = null
            }
        }

        // Основная программа не может одновременно числиться дополнительной.
        secondaryProgramRepository.deleteByAccountIdAndProgramCodeIgnoreCase(accountId, program.code)

        if (keepPreviousAsSecondary &&
            !previousProgramCode.isNullOrBlank() &&
            !previousProgramCode.equals(program.code, ignoreCase = true)
        ) {
            val already = secondaryProgramRepository.findAllByAccountIdOrderByProgramCodeAsc(accountId)
                .any { it.programCode.equals(previousProgramCode, ignoreCase = true) }
            if (!already) {
                secondaryProgramRepository.save(
                    UserSecondaryProgram(accountId = accountId, programCode = previousProgramCode)
                )
            }
        }

        account.info = userInfo
        return account
    }

    /**
     * Проект всегда принадлежит программе, поэтому сброс программы уносит и проект — иначе у волонтера
     * остался бы проект без программы.
     */
    @Transactional
    fun clearProgram(id: Int): Account {
        assertManager()
        val account = getAccount(id)
        val userInfo = account.info ?: UserInfo.default(account)

        userInfo.program = null
        userInfo.project = null

        account.info = userInfo
        return account
    }

    @Transactional
    fun clearProject(id: Int): Account {
        val account = getAccount(id)
        val userInfo = account.info ?: UserInfo.default(account)

        userInfo.project = null

        account.info = userInfo
        return account
    }

    @Transactional
    fun setProject(id: Int, code: String): Account {
        val account = getAccount(id)
        val userInfo = account.info ?: UserInfo.default(account)

        val project = projectRepository.findByCode(code)
            ?: throw InvalidRequestException("Project with code: $code not found!")

        val currentProgram = userInfo.program
        if (currentProgram != null &&
            !currentProgram.code.equals(project.program.code, ignoreCase = true)
        ) {
            throw InvalidRequestException(
                "Project belongs to ${project.program.code}; transfer program first"
            )
        }

        if (currentProgram == null) {
            // Онбординг: проект задаёт и программу.
            applyPrimaryProgram(
                account = account,
                program = project.program,
                previousProgramCode = null,
                keepPreviousAsSecondary = false,
            )
        }
        val info = account.info ?: UserInfo.default(account)
        info.project = project
        account.info = info
        return account
    }

    /**
     * Онбординг заявок: выставить проект и при необходимости сменить программу без истории перевода.
     */
    @Transactional
    fun assignProjectFromApplication(id: Int, code: String): Account {
        val account = getAccount(id)
        val project = projectRepository.findByCode(code)
            ?: throw InvalidRequestException("Project with code: $code not found!")
        val previous = account.info?.program?.code
        if (previous == null || !previous.equals(project.program.code, ignoreCase = true)) {
            applyPrimaryProgram(
                account = account,
                program = project.program,
                previousProgramCode = previous,
                keepPreviousAsSecondary = false,
            )
        }
        val info = account.info ?: UserInfo.default(account)
        info.project = project
        account.info = info
        return account
    }

    private fun assertManager() {
        val current = getCurrentAccount()
        if (current.groups.none { it in PROGRAM_MANAGERS }) {
            throw NotAuthorizedException()
        }
    }

    @Transactional
    fun deleteResidencePermit(accountId: Int, permitId: UUID): Account {
        val account = getAccount(accountId)
        account.residencePermits.removeIf { it.id == permitId }
        return accountRepository.save(account)
    }

    /**
     * Получить список пользователей с использованием EntityGraph
     * Решает проблему, при которой невозможно одновременная работа Pageable и EntityGraph:
     * HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory
     * entityManager.detach(...) - необходим потому что findAll загружает "легковесные" объекты и
     * сохраняет их в контекст, а findAllByIdIn уже загрузит полные объекты, однако если не очистить
     * контекст, то они не будут перезаписаны в контексте, что повлечет дополнительные SQL запросы
     */
    private fun findAllFull(specification: Specification<Account>, pageable: Pageable): Page<Account> {
        val accounts = accountRepository.findAll(specification, pageable)
        accounts.forEach { account -> entityManager.detach(account) }
        val accountsFull = accountRepository.findAllByIdIn(accounts.mapNotNull { it.id }, pageable.sort)
        return PageImpl(accountsFull, accounts.pageable, accounts.totalElements)
    }

    /** Minimal filter check for EVO exact-match short path (active / reportBlocked / program / project). */
    private fun matchesSearchFilter(account: Account, filter: UserSearchFilter?): Boolean {
        if (filter == null) return true
        filter.onlyActive?.let { if (it && !account.active) return false }
        filter.onlyInactive?.let { if (it && account.active) return false }
        filter.reportBlocked?.let { if (it && !account.reportBlocked) return false }
        filter.program?.let { code ->
            val programCode = account.info?.program?.code
            if (code.isBlank()) {
                if (programCode != null) return false
            } else if (!code.equals(programCode, ignoreCase = true)) {
                return false
            }
        }
        filter.project?.let { code ->
            val projectCode = account.info?.project?.code
            if (code.isBlank()) {
                if (projectCode != null) return false
            } else if (!code.equals(projectCode, ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    companion object {
        private val log = LoggerFactory.getLogger(AccountService::class.java)
        private val PROGRAM_MANAGERS = setOf(
            UserGroup.ADMIN,
            UserGroup.ADMIN_VOLUNTEER,
            UserGroup.ADMIN_SSO,
            UserGroup.MAIN_VOLUNTEER,
        )
    }
}
