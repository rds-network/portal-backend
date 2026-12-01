package rs.russian.portal.application.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import org.thymeleaf.TemplateEngine
import org.thymeleaf.context.Context
import rs.russian.portal.accountstatus.domain.enums.AccountStatusEventSource
import rs.russian.portal.accountstatus.service.AccountStatusService
import rs.russian.portal.application.domain.Application
import rs.russian.generated.model.ContractDto
import rs.russian.portal.application.domain.ApplicationStatus
import rs.russian.portal.application.domain.ApplicationType
import rs.russian.portal.application.event.ApplicationCreatedEvent
import rs.russian.portal.application.event.ApplicationUpdateEvent
import rs.russian.portal.application.mapper.ApplicationMapper
import rs.russian.portal.mail.service.EmailService
import rs.russian.portal.user.mapper.ContractMapper
import rs.russian.portal.user.service.AccountService
import java.util.*

@Component
class ApplicationEventListener(
    private val emailService: EmailService,
    private val accountService: AccountService,
    private val accountStatusService: AccountStatusService,
    private val contractMapper: ContractMapper,
    private val templateEngine: TemplateEngine,
    private val applicationMapper: ApplicationMapper,
    private val applicationService: ApplicationService,
) {

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(fallbackExecution = true)
    fun handleApplicationCreate(event: ApplicationCreatedEvent) {
        val application = applicationService.get(event.id)
        val message = templateEngine.process(
            "application_received",
            Context().also { it.setVariables(mapOf("id" to application.id)) })
        emailService.sendCommonEmail(
            application.email,
            "Ваша анкета получена",
            message,
            "Русская Диаспора <apply@russian.rs>"
        )
        if (application.type == ApplicationType.NEW) {
            notifyApproverOfJoin(application)
        }
    }

    private fun notifyApproverOfJoin(application: Application) {
        val approver = accountStatusService.resolveApprover() ?: return
        val email = approver.email.trim()
        if (email.isEmpty()) return
        val link = "https://portal.russian.rs/application/${application.id}"
        val city = application.city?.takeIf { it.isNotBlank() }?.let { ", ${escapeHtml(it)}" }.orEmpty()
        val phone = application.phone?.takeIf { it.isNotBlank() }?.let { "<br/>${escapeHtml(it)}" }.orEmpty()
        val text = """
            <p>Новая заявка на вступление.</p>
            <p><b>${escapeHtml(application.name)}</b>$city<br/>${escapeHtml(application.email)}$phone</p>
            <p><a href="$link">Открыть заявку</a></p>
        """.trimIndent()
        emailService.sendCommonEmail(
            "${approver.fullName} <$email>",
            "Новая заявка на вступление: ${application.name}",
            text,
            "Русская Диаспора <apply@russian.rs>"
        )
    }

    private fun escapeHtml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(fallbackExecution = true)
    fun handleApplicationStatusChange(event: ApplicationUpdateEvent) {
        val application = applicationService.get(event.id)
        if (application.status == ApplicationStatus.DONE) {
            if (application.type == ApplicationType.NEW) {
                if (accountService.findAccountByEmail(application.email) == null) {
                    val account = accountService.create(application.email, application.name)
                    accountService.updateContracts(
                        account.id!!,
                        setOf(
                            ContractDto(
                                id = UUID.randomUUID(),
                                startDate = application.contractFrom!!,
                                endDate = application.contractUntil!!,
                                type = application.contractType!!
                            )
                        )
                    )
                    accountService.updateInfo(account.id!!, applicationMapper.mapToInfo(application, account))
                    updateProgramAndProject(application, account.id!!)
                }
            }
            if (application.type == ApplicationType.PROLONGATION) {
                val account = accountService.findAccountByEmail(application.email)
                if (account == null) {
                    // The account this prolongation targeted no longer resolves by email — it was
                    // depersonalized (email replaced by a sentinel) while the application sat pending.
                    // Nothing to re-activate; skip rather than NPE on the removed identity.
                    log.warn(
                        "Prolongation application {} references a missing/depersonalized account, skipping",
                        application.id,
                    )
                    return
                }
                accountStatusService.applyImmediate(
                    accountId = account.id!!,
                    activeTo = true,
                    source = AccountStatusEventSource.DIRECT,
                    actorUsername = null,
                    reason = "application prolongation",
                    notifyApprover = true,
                )
                val contracts = contractMapper.map(account.contracts)
                contracts.add(
                    ContractDto(
                        id = UUID.randomUUID(),
                        startDate = application.contractFrom!!,
                        endDate = application.contractUntil!!,
                        type = application.contractType!!
                    )
                )
                accountService.updateContracts(account.id!!, contracts)
                updateProgramAndProject(application, account.id!!)
            }
        }
    }

    private fun updateProgramAndProject(
        application: Application,
        accountId: Int
    ) {
        when {
            application.project != null ->
                accountService.assignProjectFromApplication(accountId, application.project!!.code)
            application.program != null ->
                accountService.replacePrimaryProgram(accountId, application.program!!.code)
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(ApplicationEventListener::class.java)
    }
}
