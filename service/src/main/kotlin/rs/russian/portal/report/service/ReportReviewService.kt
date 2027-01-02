package rs.russian.portal.report.service

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import rs.russian.generated.model.ReportFilter
import rs.russian.portal.program.service.ProgramCuratorService
import rs.russian.portal.report.api.ReportReviewFinding
import rs.russian.portal.report.domain.Report
import rs.russian.portal.report.domain.enums.ReportStatus
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

data class ReviewTask(
    val date: LocalDate,
    val name: String,
    val description: String,
    val minutes: Int,
    val link: String?,
    val files: Int,
    /** Нужна ссылка на материал в системе, а стоит другая. */
    val wrongLink: Boolean = false,
)

data class ReviewReport(
    val id: String,
    val username: String,
    val fullName: String,
    val status: ReportStatus,
    val submittedAt: OffsetDateTime,
    val program: String?,
    val project: String?,
    val tasks: List<ReviewTask>,
)

data class ReviewData(
    val reports: List<ReviewReport>,
    val total: Long,
    val findings: List<ReportReviewFinding>,
)

/** Собирает отчёты по фильтру списка и находит то, что видно без ИИ: зависшие, без подтверждения, повторы. */
@Service
class ReportReviewService(
    private val reportService: ReportService,
    private val programCuratorService: ProgramCuratorService,
) {

    @Transactional(readOnly = true)
    fun collect(filter: ReportFilter): ReviewData {
        val page = reportService.getReports(
            filter,
            PageRequest.of(0, MAX_REPORTS, Sort.by(Sort.Direction.DESC, "createTime")),
        )
        val freeLinkCustomers = programCuratorService.customersOnlyOf(MaterialLinkPolicy.FREE_LINK_PROGRAMS)
        // Фильтр по неделе соединяет отчёт с задачами, поэтому один отчёт может прийти несколько раз
        val reports = page.content.distinctBy { it.id }.map { toReview(it, freeLinkCustomers) }
        return ReviewData(reports, page.totalElements, findings(reports, OffsetDateTime.now()))
    }

    internal fun findings(reports: List<ReviewReport>, now: OffsetDateTime): List<ReportReviewFinding> {
        val found = mutableListOf<ReportReviewFinding>()
        fun add(kind: String, report: ReviewReport, detail: String) {
            found += ReportReviewFinding(kind, report.id, report.username, report.fullName, detail)
        }
        reports.forEach { report ->
            val days = Duration.between(report.submittedAt, now).toDays()
            if (report.status == ReportStatus.CREATED && days > WAIT_DAYS) add("WAITING", report, days.toString())
            if (report.status == ReportStatus.REJECTED && days > WAIT_DAYS) add("NOT_FIXED", report, days.toString())
            report.tasks.filter { it.link.isNullOrBlank() && it.files == 0 }.forEach { add("NO_PROOF", report, it.name) }
            report.tasks.filter { it.wrongLink }.forEach { add("WRONG_LINK", report, it.name) }
        }
        // Одинаковое описание в разных отчётах одного человека: прогресса между неделями не видно
        reports.groupBy { it.username }.values.forEach { own ->
            own.sortedBy { it.submittedAt }
                .flatMap { report -> report.tasks.map { task -> normalize(task.description) to (report to task) } }
                .filter { (text, _) -> text.length >= MIN_REPEAT_LENGTH }
                .groupBy({ it.first }, { it.second })
                .values
                .filter { same -> same.map { it.first.id }.distinct().size > 1 }
                .forEach { same -> same.last().let { (report, task) -> add("REPEATED", report, task.name) } }
        }
        return found
    }

    private fun normalize(text: String): String = text.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private fun toReview(report: Report, freeLinkCustomers: Set<String>) = ReviewReport(
        id = report.id.toString(),
        username = report.account.username,
        fullName = report.account.fullName,
        status = report.status,
        submittedAt = report.submittedAt,
        program = report.program?.nameRu,
        project = report.project?.nameRu,
        tasks = report.tasks.sortedBy { it.date }.map { task ->
            ReviewTask(
                task.date, task.name, task.description, task.timeSpent, task.result, task.files.size,
                wrongLink = MaterialLinkPolicy.isWrongLink(
                    report.project?.code, task.result, task.customer?.username, freeLinkCustomers,
                ),
            )
        },
    )

    companion object {
        const val MAX_REPORTS = 300
        private const val WAIT_DAYS = 7
        private const val MIN_REPEAT_LENGTH = 40
    }
}
