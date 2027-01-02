package rs.russian.portal.report.service

import jakarta.persistence.EntityManager
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import rs.russian.generated.model.NoteDto
import rs.russian.generated.model.ReportDto
import rs.russian.generated.model.ReportFilter
import rs.russian.portal.achievements.service.AchievementsService
import rs.russian.portal.file.service.FileService
import rs.russian.portal.note.domain.Note
import rs.russian.portal.note.domain.enums.EntityType
import rs.russian.portal.note.service.NoteService
import rs.russian.portal.report.api.ReportCustomerAcceptanceDto
import rs.russian.portal.report.api.ReportCustomerAcceptancesResponse
import rs.russian.portal.report.domain.Report
import rs.russian.portal.report.domain.ReportCustomerDecision
import rs.russian.portal.report.domain.enums.ReportStatus
import rs.russian.portal.report.domain.specification.from
import rs.russian.portal.report.mapper.ReportMapper
import rs.russian.portal.report.repository.ReportCustomerDecisionRepository
import rs.russian.portal.report.repository.ReportRepository
import rs.russian.portal.shared.ai.domain.AiProfileCode.SERBIAN_TRANSLATOR
import rs.russian.portal.shared.ai.service.TextTranslationService
import rs.russian.portal.inbox.service.InboxService
import rs.russian.portal.program.repository.ProgramRepository
import rs.russian.portal.program.repository.ProjectRepository
import rs.russian.portal.program.service.ProgramCuratorService
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.security.PrivilegedOps
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.user.domain.Account
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.user.service.AccountService
import rs.russian.portal.workassignment.service.WorkAssignmentService
import java.time.OffsetDateTime
import java.util.*

@Service
class ReportService(
    private val accountService: AccountService,
    private val fileService: FileService,
    private val reportMapper: ReportMapper,
    private val noteService: NoteService,
    private val reportRepository: ReportRepository,
    private val reportCustomerDecisionRepository: ReportCustomerDecisionRepository,
    private val entityManager: EntityManager,
    private val textTranslationService: TextTranslationService,
    private val workAssignmentService: WorkAssignmentService,
    private val inboxService: InboxService,
    private val programCuratorService: ProgramCuratorService,
    private val programRepository: ProgramRepository,
    private val projectRepository: ProjectRepository,
    private val achievementsService: AchievementsService,
) {

    @Transactional(readOnly = true)
    fun getReport(reportId: UUID): Report {
        return reportRepository.findById(reportId).orElseThrow()
    }

    @Transactional
    fun createReport(reportDto: ReportDto): Report {
        val currentAccount = accountService.getCurrentAccount()
        requireReportingAllowed(currentAccount)
        val now = OffsetDateTime.now()
        val report = Report(
            account = currentAccount,
            status = ReportStatus.CREATED,
            createTime = now,
            submittedAt = now,
            program = currentAccount.info?.program,
            project = currentAccount.info?.project
        )
        requireCustomers(reportDto, currentAccount)
        MaterialLinkPolicy.requireMaterialLinks(report.project?.code, reportDto.tasks, ::freeLinkCustomers)
        val tasks = reportDto.tasks.map { taskDto ->
            reportMapper.map(taskDto, report).also { task ->
                task.customer = accountService.findAccountByLogin(taskDto.customer)
                task.files = fileService.findAllByIds(taskDto.files?.map { it.id }?.toMutableSet())
                if (task.nameSr.isNullOrBlank()) {
                    task.nameSr = textTranslationService.translate(task.name, SERBIAN_TRANSLATOR)
                }
                if (task.descriptionSr.isNullOrBlank()) {
                    task.descriptionSr = textTranslationService.translate(task.description, SERBIAN_TRANSLATOR)
                }
            }
        }
        val saved = reportRepository.save(report.also { it.tasks = tasks.toMutableSet() })
        workAssignmentService.markFromReport(saved)
        notifyCustomers(saved)
        return saved
    }

    @Transactional
    fun deleteReport(reportId: UUID) {
        val report = getReport(reportId)
        reportRepository.save(report.also { it.deleted = true })
    }

    @Transactional
    fun updateReport(reportDto: ReportDto): Report {
        val editor = accountService.getCurrentAccount()
        requireReportingAllowed(editor)
        val report = getReport(reportDto.id)
        requireCustomers(reportDto, report.account)
        val existingTasksById = report.tasks.associateBy { it.id }
        val tasks = reportDto.tasks.map { taskDto ->
            val existingTask = taskDto.id?.let(existingTasksById::get)
            reportMapper.map(taskDto, report).also { task ->
                task.customer = accountService.findAccountByLogin(taskDto.customer)
                task.files = fileService.findAllByIds(taskDto.files?.map { it.id }?.toSet())
                if (task.nameSr.isNullOrBlank() || existingTask?.name != task.name) {
                    task.nameSr = textTranslationService.translate(task.name, SERBIAN_TRANSLATOR)
                }
                if (task.descriptionSr.isNullOrBlank() || existingTask?.description != task.description) {
                    task.descriptionSr = textTranslationService.translate(task.description, SERBIAN_TRANSLATOR)
                }
            }
        }
        refreshAssignment(report, reportDto, editor)
        MaterialLinkPolicy.requireMaterialLinks(report.project?.code, reportDto.tasks, ::freeLinkCustomers)
        report.status = ReportStatus.CREATED
        report.submittedAt = OffsetDateTime.now()
        report.acceptedAt = null
        report.tasks.clear()
        val saved = reportRepository.save(report.also { it.tasks.addAll(tasks) })
        saved.id?.let { reportCustomerDecisionRepository.deleteAllByReportId(it) }
        workAssignmentService.markFromReport(saved)
        notifyCustomers(saved)
        return saved
    }

    /**
     * Программа и проект в отчёте — снимок назначения на момент сдачи, поэтому смена программы в профиле
     * старые отчёты не трогает. Статус и приёмку тут не меняем: снимок чинят и у принятого отчёта.
     */
    @Transactional
    fun updateAssignment(reportId: UUID, programCode: String?, projectCode: String?): Report {
        val report = getReport(reportId)
        val editor = accountService.getCurrentAccount()
        if (!canEditAssignment(report, editor)) {
            throw NotAuthorizedException()
        }
        assignProgramAndProject(report, programCode, projectCode)
        return reportRepository.save(report)
    }

    @Transactional(readOnly = true)
    fun getReports(reportFilter: ReportFilter, pageable: Pageable): Page<Report> {
        return findAllFull(from(reportFilter), withAcceptedAtNullsLast(pageable))
    }

    @Transactional(readOnly = true)
    fun getReportsForCustomer(
        status: ReportStatus?,
        pageable: Pageable,
        curatorsOnly: Boolean = false,
    ): Page<Report> {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        val logins = customerLoginsFor(login)
        val authors = supervisedAuthors(login)
        val ids = when {
            curatorsOnly && !isLeader(login) -> throw NotAuthorizedException()
            curatorsOnly -> reportRepository.findIdsByAuthors(authors, status, pageable)
            status == ReportStatus.CREATED ->
                reportRepository.findIdsByCustomersPending(logins, login.lowercase(), authors, pageable)
            else -> reportRepository.findIdsByCustomers(logins, login.lowercase(), authors, status, pageable)
        }
        if (ids.content.isEmpty()) {
            return PageImpl(emptyList(), ids.pageable, ids.totalElements)
        }
        val reports = reportRepository.findAllByIdIn(ids.content, Sort.by(Sort.Direction.DESC, "createTime"))
        return PageImpl(reports, ids.pageable, ids.totalElements)
    }

    @Transactional(readOnly = true)
    fun pendingCountForCustomer(): Long {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        return reportRepository.countByCustomersPending(
            customerLoginsFor(login),
            login.lowercase(),
            supervisedAuthors(login),
        )
    }

    /** Показывать ли текущему пользователю раздел с отчётами кураторов. */
    fun seesCuratorReports(): Boolean = currentUserLogin()?.let(::isLeader) ?: false

    @Transactional
    fun save(report: Report): Report {
        return reportRepository.save(report)
    }

    @Transactional
    fun addNote(reportId: UUID, noteDto: NoteDto): Note {
        val report = getReport(reportId)
        val currentAccount = accountService.getAccountByLogin(currentUserLogin() ?: throw NotAuthorizedException())
        val note = noteService.save(
            Note(
                createdBy = currentAccount.username,
                entityId = reportId,
                entityType = EntityType.REPORT,
                text = noteDto.text
            )
        )
        report.notes.add(note)
        return note
    }

    @Transactional
    fun changeStatus(
        reportId: UUID,
        status: ReportStatus,
        noteText: String? = null,
        curatorGratitude: Boolean = false,
        managerGratitude: Boolean = false,
    ) {
        val report = getReport(reportId)
        val moderator = accountService.getAccountByLogin(currentUserLogin() ?: throw NotAuthorizedException())
        if (!canModerate(report, moderator.username, moderator.groups)) {
            throw NotAuthorizedException()
        }
        if (!noteText.isNullOrEmpty()) {
            val note = noteService.save(
                Note(
                    createdBy = moderator.username,
                    entityId = reportId,
                    entityType = EntityType.REPORT,
                    text = noteText
                )
            )
            report.notes.add(note)
        }
        val previousStatus = report.status
        when (status) {
            ReportStatus.ACCEPTED -> acceptReport(report, moderator, noteText, curatorGratitude, managerGratitude)
            ReportStatus.REJECTED -> finalizeStatus(report, ReportStatus.REJECTED, moderator, noteText)
            ReportStatus.CREATED -> {
                reportCustomerDecisionRepository.deleteAllByReportId(reportId)
                finalizeStatus(report, ReportStatus.CREATED, moderator, noteText)
                if (previousStatus == ReportStatus.ACCEPTED) {
                    notifyAcceptanceCancelled(report, noteText, moderator.username)
                }
            }
        }
    }

    @Transactional(readOnly = true)
    fun customerAcceptances(reportId: UUID): ReportCustomerAcceptancesResponse {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        val report = getReport(reportId)
        val actor = accountService.getAccountByLogin(login)
        val covered = customersCoveredBy(actor.username, actor.groups, report)
        val allCustomers = taskCustomerUsernames(report)
        val decisions = reportCustomerDecisionRepository.findAllByReportId(reportId)
            .associateBy { it.customerUsername.lowercase() }
        val acceptances = allCustomers.map { customer ->
            val decision = decisions[customer.lowercase()]
            val account = accountService.findAccountByLogin(customer)
            ReportCustomerAcceptanceDto(
                customer = customer,
                customerName = account?.fullName,
                status = decision?.status?.name,
                decidedBy = decision?.decidedBy,
                decidedAt = decision?.decidedAt?.toString(),
            )
        }
        val pendingForMe = report.status == ReportStatus.CREATED &&
            canModerate(report, actor.username, actor.groups) &&
            (
                covered.isEmpty() ||
                    covered.any { decisions[it.lowercase()]?.status != ReportStatus.ACCEPTED }
                )
        return ReportCustomerAcceptancesResponse(
            reportId = reportId.toString(),
            multiCustomer = allCustomers.size > 1,
            pendingForMe = pendingForMe,
            acceptances = acceptances,
        )
    }

    private fun acceptReport(
        report: Report,
        moderator: Account,
        noteText: String?,
        curatorGratitude: Boolean,
        managerGratitude: Boolean,
    ) {
        val allCustomers = taskCustomerUsernames(report)
        val covered = customersCoveredBy(moderator.username, moderator.groups, report)
        val usePartial = shouldUsePartialAcceptance(report, allCustomers, covered)
        if (usePartial) {
            covered.forEach { customer ->
                upsertCustomerDecision(report, customer, ReportStatus.ACCEPTED, moderator.username, noteText)
            }
            val decisions = reportCustomerDecisionRepository.findAllByReportId(report.id!!)
            val acceptedCustomers = decisions
                .filter { it.status == ReportStatus.ACCEPTED }
                .map { it.customerUsername.lowercase() }
                .toSet()
            val allAccepted = allCustomers.all { acceptedCustomers.contains(it.lowercase()) }
            if (!allAccepted) {
                // Частичная приёмка: отчёт остаётся CREATED, волонтёра ещё не уведомляем.
                report.moderator = moderator
                return
            }
        } else {
            allCustomers.forEach { customer ->
                upsertCustomerDecision(report, customer, ReportStatus.ACCEPTED, moderator.username, noteText)
            }
        }
        finalizeStatus(report, ReportStatus.ACCEPTED, moderator, noteText)
        notifyReportDecision(report, ReportStatus.ACCEPTED, noteText, moderator.username)
        achievementsService.onFirstAcceptedReport(report.account.username)
        if (noteText.isNullOrBlank()) {
            report.id?.let { achievementsService.onReportAcceptedClean(report.account.username, it) }
        }
        if (curatorGratitude) {
            report.id?.let { achievementsService.onCuratorGratitude(report.account.username, it, moderator.username) }
        }
        if (managerGratitude && canAwardManagerGratitude(moderator.groups)) {
            report.id?.let { achievementsService.onManagerGratitude(report.account.username, it, moderator.username) }
        }
    }

    private fun finalizeStatus(
        report: Report,
        status: ReportStatus,
        moderator: Account,
        noteText: String?,
    ) {
        if (status == ReportStatus.REJECTED) {
            taskCustomerUsernames(report).forEach { customer ->
                upsertCustomerDecision(report, customer, ReportStatus.REJECTED, moderator.username, noteText)
            }
        }
        report.status = status
        report.moderator = moderator
        when (status) {
            ReportStatus.ACCEPTED -> report.acceptedAt = OffsetDateTime.now()
            ReportStatus.CREATED, ReportStatus.REJECTED -> report.acceptedAt = null
        }
        workAssignmentService.markFromReport(report)
        if (status == ReportStatus.REJECTED) {
            notifyReportDecision(report, status, noteText, moderator.username)
        }
    }

    private fun shouldUsePartialAcceptance(
        report: Report,
        allCustomers: List<String>,
        covered: Set<String>,
    ): Boolean {
        if (!report.account.reportControllerUsername.isNullOrBlank()) return false
        if (allCustomers.size <= 1) return false
        if (covered.isEmpty()) return false
        val coveredLower = covered.map { it.lowercase() }.toSet()
        val allLower = allCustomers.map { it.lowercase() }.toSet()
        return !coveredLower.containsAll(allLower)
    }

    private fun taskCustomerUsernames(report: Report): List<String> =
        report.tasks.mapNotNull { it.customer?.username }.distinctBy { it.lowercase() }

    private fun customersCoveredBy(login: String, groups: Set<UserGroup>, report: Report): Set<String> {
        val programCode = report.program?.code
        val controller = report.account.reportControllerUsername?.takeIf { it.isNotBlank() }
        if (controller != null) {
            if (controller.equals(login, ignoreCase = true) ||
                programCuratorService.canAcceptAsDelegate(login, controller, programCode) ||
                groups.any { it in SUPER_ADMINS }
            ) {
                return setOf(controller)
            }
            return emptySet()
        }
        return taskCustomerUsernames(report).filter { customer ->
            customer.equals(login, ignoreCase = true) ||
                programCuratorService.canAcceptAsDelegate(login, customer, programCode)
        }.toSet()
    }

    private fun upsertCustomerDecision(
        report: Report,
        customerUsername: String,
        status: ReportStatus,
        decidedBy: String,
        note: String?,
    ) {
        val reportId = report.id ?: return
        val existing = reportCustomerDecisionRepository.findByReportIdAndCustomerUsernameIgnoreCase(
            reportId,
            customerUsername,
        )
        if (existing != null) {
            existing.status = status
            existing.decidedBy = decidedBy
            existing.decidedAt = OffsetDateTime.now()
            existing.note = note?.trim()?.takeIf { it.isNotEmpty() }
            reportCustomerDecisionRepository.save(existing)
            return
        }
        reportCustomerDecisionRepository.save(
            ReportCustomerDecision(
                report = report,
                customerUsername = customerUsername,
                status = status,
                decidedBy = decidedBy,
                note = note?.trim()?.takeIf { it.isNotEmpty() },
            )
        )
    }

    private fun canAwardManagerGratitude(groups: Set<UserGroup>): Boolean =
        groups.any { it == UserGroup.ADMIN || it == UserGroup.ADMIN_SSO || it == UserGroup.ADMIN_VOLUNTEER || it == UserGroup.MAIN_VOLUNTEER }

    private fun notifyReportDecision(
        report: Report,
        status: ReportStatus,
        noteText: String?,
        createdBy: String,
    ) {
        val reportId = report.id?.toString() ?: return
        val date = report.createTime.toLocalDate()
        val remark = noteText?.trim()?.takeIf { it.isNotEmpty() }
        val subject = when (status) {
            ReportStatus.ACCEPTED -> "Отчёт принят ($date)"
            ReportStatus.REJECTED -> "Отчёт отклонён ($date)"
            else -> return
        }
        val head = when (status) {
            ReportStatus.ACCEPTED -> "Ваш отчёт от $date принят."
            ReportStatus.REJECTED -> "Ваш отчёт от $date отклонён."
            else -> return
        }
        val remarkLine = remark?.let { "\n\nЗамечание модератора: $it" } ?: ""
        val body = "$head$remarkLine\n\n/report/$reportId"
        inboxService.notifyReportDecision(
            username = report.account.username,
            subject = subject,
            body = body,
            createdBy = createdBy,
            needsAck = status == ReportStatus.REJECTED || remark != null,
        )
    }

    private fun notifyAcceptanceCancelled(
        report: Report,
        noteText: String?,
        createdBy: String,
    ) {
        val reportId = report.id?.toString() ?: return
        val date = report.createTime.toLocalDate()
        val remark = noteText?.trim()?.takeIf { it.isNotEmpty() }
        val remarkLine = remark?.let { "\n\nКомментарий: $it" } ?: ""
        inboxService.notifyReportDecision(
            username = report.account.username,
            subject = "Приёмка отчёта отменена ($date)",
            body = "Приёмка вашего отчёта от $date отменена — отчёт снова в работе.$remarkLine\n\n/report/$reportId",
            createdBy = createdBy,
            needsAck = true,
        )
    }

    /** Keep unaccepted reports at the end when sorting by acceptance time. */
    private fun withAcceptedAtNullsLast(pageable: Pageable): Pageable {
        if (pageable.sort.isUnsorted) return pageable
        val orders = pageable.sort.map { order ->
            if (order.property == "acceptedAt") order.nullsLast() else order
        }.toList()
        return PageRequest.of(pageable.pageNumber, pageable.pageSize, Sort.by(orders))
    }

    /**
     * Стоп ставит куратор или модератор, когда волонтер выпал из поля зрения: отчёты не принимаются,
     * пока волонтер не свяжется с тем, кто стоп поставил.
     */
    private fun requireReportingAllowed(account: Account) {
        if (!account.reportBlocked) return
        val blockedBy = account.reportBlockedBy
        val contact = blockedBy
            ?.let { accountService.findAccountByLogin(it)?.fullName ?: it }
            ?: "куратору"
        val reason = account.reportBlockedReason?.takeIf { it.isNotBlank() }
        throw InvalidRequestException(
            "Сдача отчётов приостановлена. Обратитесь к $contact." + (reason?.let { " Причина: $it" } ?: "")
        )
    }

    /**
     * Правка отчёта снова отправляет его на приёмку, поэтому снимок обновляем: модератор задаёт программу
     * явно, автору подставляем его текущее назначение — иначе отчёт уходит на приёмку со старой программой.
     */
    private fun refreshAssignment(report: Report, reportDto: ReportDto, editor: Account) {
        if (canEditAssignment(report, editor)) {
            val programCode = reportDto.program?.takeIf { it.isNotBlank() }
            val projectCode = reportDto.project?.takeIf { it.isNotBlank() }
            if (programCode != null || projectCode != null) {
                assignProgramAndProject(report, programCode, projectCode)
                return
            }
        }
        if (report.account.username.equals(editor.username, ignoreCase = true)) {
            report.program = report.account.info?.program
            report.project = report.account.info?.project
        }
    }

    private fun assignProgramAndProject(report: Report, programCode: String?, projectCode: String?) {
        val program = programCode?.takeIf { it.isNotBlank() }?.let {
            programRepository.findByCode(it) ?: throw InvalidRequestException("Программа '$it' не найдена")
        }
        val project = projectCode?.takeIf { it.isNotBlank() }?.let {
            projectRepository.findByCode(it) ?: throw InvalidRequestException("Проект '$it' не найден")
        }
        // Проект всегда принадлежит программе, поэтому программу берём из проекта, а чужой проект отбрасываем.
        report.program = program ?: project?.program
        report.project = project?.takeIf { it.program.code == report.program?.code }
    }

    /**
     * Снимок программы — не виза на отчёт, поэтому принудительный контроль тут не действует: иначе модератор
     * не смог бы починить программу у уже принятого отчёта.
     */
    private fun canEditAssignment(report: Report, editor: Account): Boolean =
        editor.groups.any { it in MODERATORS } || canModerate(report, editor.username, editor.groups)

    private fun requireCustomers(reportDto: ReportDto, author: Account) {
        if (reportDto.tasks.any { it.customer.isNullOrBlank() }) {
            throw InvalidRequestException("Укажите заказчика задачи")
        }
        val customers = reportDto.tasks.mapNotNull { it.customer }.distinct()
        // Отчёт принимает кто-то другой, поэтому сам себе заказчика не назначишь — даже под принудительным контролем.
        if (customers.any { it.equals(author.username, ignoreCase = true) }) {
            throw InvalidRequestException(
                "Нельзя указать себя заказчиком: заказчиком может быть только куратор программы " +
                    "или его делегат по приёмке"
            )
        }
        val controller = author.reportControllerUsername?.takeIf { it.isNotBlank() }
        if (controller != null) {
            // Контроль назначен вне программы, поэтому обычная проверка «заказчик — куратор» тут не применима.
            if (customers.any { !controller.equals(it, ignoreCase = true) }) {
                val name = accountService.findAccountByLogin(controller)?.fullName ?: controller
                throw InvalidRequestException(
                    "Вы на контроле у $name. Укажите $name заказчиком во всех задачах отчёта."
                )
            }
            return
        }
        customers.forEach { login ->
            accountService.findAccountByLogin(login)
                ?: throw InvalidRequestException("Заказчик '$login' не найден")
            if (programCuratorService.isAllowedCustomer(login)) return@forEach
            throw InvalidRequestException(
                "Заказчиком может быть только куратор программы или его делегат по приёмке"
            )
        }
    }

    private fun notifyCustomers(report: Report) {
        val id = report.id?.toString() ?: return
        val volunteer = report.account.fullName
        val programCode = report.program?.code
        val recipients = linkedSetOf<String>()
        report.tasks.mapNotNull { it.customer?.username }.distinct().forEach { customer ->
            recipients += customer
            programCuratorService.delegateUsernamesOf(customer, programCode).forEach { recipients += it }
        }
        recipients.forEach { login ->
            if (!login.equals(report.account.username, ignoreCase = true)) {
                inboxService.notifyReportCustomer(login, volunteer, id)
            }
        }
        val leader = PrivilegedOps.approverUsername
        if (recipients.none { it.equals(leader, ignoreCase = true) } &&
            !leader.equals(report.account.username, ignoreCase = true) &&
            programCuratorService.isCurator(report.account.username)
        ) {
            inboxService.notifyCuratorReport(leader, volunteer, id)
        }
    }

    private fun freeLinkCustomers(): Set<String> =
        programCuratorService.customersOnlyOf(MaterialLinkPolicy.FREE_LINK_PROGRAMS)

    /** Руководитель — тот же человек, что согласует отпуска. Роли не смотрим: ADMIN_SSO есть не только у него. */
    private fun isLeader(login: String): Boolean = PrivilegedOps.isAllowed(login, null)

    /**
     * Руководитель видит отчёты всех кураторов, кто бы их ни принимал. Остальным — никого:
     * пустой логин вместо пустого списка, чтобы в запросе не было IN ().
     */
    private fun supervisedAuthors(login: String): Set<String> {
        if (!isLeader(login)) return NO_AUTHORS
        return (programCuratorService.curatorUsernames() - login.lowercase()).ifEmpty { NO_AUTHORS }
    }

    /**
     * Принудительный контроль — строгая виза: пока он стоит, ни модератор, ни куратор программы не могут
     * принять отчёт вместо контролёра. [SUPER_ADMINS] оставлены как аварийный доступ.
     */
    private fun canModerate(report: Report, login: String, groups: Set<UserGroup>): Boolean {
        val programCode = report.program?.code
        val controller = report.account.reportControllerUsername?.takeIf { it.isNotBlank() }
        if (controller != null) {
            if (groups.any { it in SUPER_ADMINS }) return true
            return controller.equals(login, ignoreCase = true) ||
                programCuratorService.canAcceptAsDelegate(login, controller, programCode)
        }
        if (groups.any { it in MODERATORS }) return true
        return report.tasks.any { task ->
            val customer = task.customer?.username ?: return@any false
            customer.equals(login, ignoreCase = true) ||
                programCuratorService.canAcceptAsDelegate(login, customer, programCode)
        }
    }

    private fun customerLoginsFor(login: String): List<String> {
        val logins = linkedSetOf(login.lowercase())
        programCuratorService.curatorUsernamesDelegatedTo(login).forEach { logins += it.lowercase() }
        return logins.toList()
    }

    /**
     * Получить список отчетов с использованием EntityGraph
     * Решает проблему, при которой невозможно одновременная работа Pageable и EntityGraph:
     * HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory
     * entityManager.detach(...) - необходим потому что findAll загружает "легковесные" объекты и
     * сохраняет их в контекст, а findAllByIdIn уже загрузит полные объекты, однако если не очистить
     * контекст, то они не будут перезаписаны в контексте, что повлечет дополнительные SQL запросы
     */
    private fun findAllFull(specification: Specification<Report>, pageable: Pageable): Page<Report> {
        val reports = reportRepository.findAll(specification, pageable)
        reports.forEach { report -> entityManager.detach(report) }
        val reportsFull = reportRepository.findAllByIdIn(reports.mapNotNull { it.id }, pageable.sort)
        return PageImpl(reportsFull, reports.pageable, reports.totalElements)
    }

    companion object {
        private val NO_AUTHORS = setOf("")
        private val MODERATORS = setOf(UserGroup.ADMIN, UserGroup.ADMIN_VOLUNTEER, UserGroup.MAIN_VOLUNTEER)
        private val SUPER_ADMINS = setOf(UserGroup.ADMIN, UserGroup.ADMIN_SSO)
    }
}
