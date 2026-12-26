package rs.russian.portal.report.api

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import rs.russian.generated.model.ReportFilter
import rs.russian.portal.report.service.ReportReviewService
import rs.russian.portal.report.service.ReportReviewSummaryService
import rs.russian.portal.shared.security.Authorized
import rs.russian.portal.user.domain.enums.UserGroup.ADMIN_VOLUNTEER

/** Обзор отчётов по фильтру списка: замечания по правилам и короткий вывод ИИ. Не входит в openapi-контракт. */
@RestController
class ReportReviewController(
    private val reviewService: ReportReviewService,
    private val summaryService: ReportReviewSummaryService,
) {

    @Authorized(allowed = [ADMIN_VOLUNTEER])
    @PostMapping("/reports/review")
    fun review(@RequestBody filter: ReportFilter): ResponseEntity<ReportReviewResponse> {
        val data = reviewService.collect(filter)
        return ResponseEntity.ok(
            ReportReviewResponse(
                reviewed = data.reports.size,
                total = maxOf(data.total, data.reports.size.toLong()),
                people = data.reports.map { it.username }.distinct().size,
                minutes = data.reports.sumOf { report -> report.tasks.sumOf { it.minutes } },
                findings = data.findings,
                summary = if (data.reports.isEmpty()) null else summaryService.summarize(data),
            )
        )
    }
}
