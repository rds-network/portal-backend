package rs.russian.portal.report.api

/** Замечание, найденное правилами, а не ИИ: его можно проверить, открыв отчёт. */
data class ReportReviewFinding(
    val kind: String,
    val reportId: String,
    val username: String,
    val fullName: String,
    val detail: String,
)

data class ReportReviewResponse(
    /** Сколько отчётов разобрано и сколько всего подходит под фильтр. */
    val reviewed: Int,
    val total: Long,
    val people: Int,
    val minutes: Int,
    val findings: List<ReportReviewFinding>,
    /** Обзор от ИИ; null — ИИ не ответил, замечания при этом остаются. */
    val summary: String?,
)
