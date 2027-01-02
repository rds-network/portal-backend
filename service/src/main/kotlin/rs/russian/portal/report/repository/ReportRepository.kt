package rs.russian.portal.report.repository

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import rs.russian.portal.report.domain.Report
import rs.russian.portal.report.domain.Report.Companion.GRAPH_FULL
import rs.russian.portal.report.domain.enums.ReportStatus
import rs.russian.portal.report.repository.projections.ProgramStatProjection
import java.time.OffsetDateTime
import java.util.*

@Repository
interface ReportRepository : JpaRepository<Report, UUID> {

    @EntityGraph(value = GRAPH_FULL)
    override fun findById(id: UUID): Optional<Report>

    @EntityGraph(value = GRAPH_FULL)
    fun findAllByIdIn(values: Collection<UUID>, sort: Sort): List<Report>

    fun findAll(specification: Specification<Report>, pageable: Pageable): Page<Report>

    fun findTopByAccountUsernameAndStatusOrderByCreateTimeDesc(
        username: String,
        status: ReportStatus,
    ): Report?

    @EntityGraph(value = GRAPH_FULL)
    fun findTopByAccountUsernameAndStatusAndIsAutoTrueAndProgramCodeIgnoreCaseOrderByCreateTimeDesc(
        username: String,
        status: ReportStatus,
        programCode: String,
    ): Report?

    @EntityGraph(value = GRAPH_FULL)
    fun findTopByAccountUsernameAndStatusAndIsAutoTrueOrderByCreateTimeDesc(
        username: String,
        status: ReportStatus,
    ): Report?

    @Query(
        """
        SELECT
            g.code AS groupCode,
            COUNT(DISTINCT r.account.username) AS count,
            COALESCE(SUM(t.timeSpent), 0) / 60.0 AS totalTimeSpent
        FROM Report r
        LEFT JOIN r.tasks t
        LEFT JOIN r.account.info.project.statisticGroups g
        WHERE r.createTime BETWEEN :start AND :end
        GROUP BY g.code
        """
    )
    fun fetchProgramStatsByGroup(
        @Param("start") start: OffsetDateTime,
        @Param("end") end: OffsetDateTime
    ): List<ProgramStatProjection>

    /**
     * :controller — логин текущего пользователя в нижнем регистре: принудительный контролёр видит отчёты
     * подопечного, даже если заказчик в задачах почему-то не он.
     * :authors — чьи отчёты показать независимо от заказчика (руководителю — отчёты кураторов).
     */
    @Query(
        value = """
        SELECT r.id FROM Report r
        WHERE (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
            )
            OR LOWER(r.account.reportControllerUsername) = :controller
            OR LOWER(r.account.username) IN :authors
        )
          AND (:status IS NULL OR r.status = :status)
        ORDER BY r.createTime DESC
        """,
        countQuery = """
        SELECT COUNT(r.id) FROM Report r
        WHERE (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
            )
            OR LOWER(r.account.reportControllerUsername) = :controller
            OR LOWER(r.account.username) IN :authors
        )
          AND (:status IS NULL OR r.status = :status)
        """
    )
    fun findIdsByCustomers(
        @Param("logins") logins: Collection<String>,
        @Param("controller") controller: String,
        @Param("authors") authors: Collection<String>,
        @Param("status") status: ReportStatus?,
        pageable: Pageable,
    ): Page<UUID>

    @Query(
        """
        SELECT r.id FROM Report r
        WHERE LOWER(r.account.username) IN :authors
          AND (:status IS NULL OR r.status = :status)
        ORDER BY r.createTime DESC
        """
    )
    fun findIdsByAuthors(
        @Param("authors") authors: Collection<String>,
        @Param("status") status: ReportStatus?,
        pageable: Pageable,
    ): Page<UUID>

    /**
     * Очередь «На приёмке»: CREATED и ещё нет моего ACCEPTED по роли заказчика (или контролёра).
     * При нескольких заказчиках отчёт остаётся у других, пока они не примут свою часть.
     */
    @Query(
        value = """
        SELECT r.id FROM Report r
        WHERE r.status = rs.russian.portal.report.domain.enums.ReportStatus.CREATED
          AND (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
                  AND NOT EXISTS (
                    SELECT 1 FROM ReportCustomerDecision d
                    WHERE d.report = r
                      AND LOWER(d.customerUsername) = LOWER(t.customer.username)
                      AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
                  )
            )
            OR (
              LOWER(r.account.reportControllerUsername) = :controller
              AND NOT EXISTS (
                SELECT 1 FROM ReportCustomerDecision d
                WHERE d.report = r
                  AND LOWER(d.customerUsername) = :controller
                  AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
              )
            )
            OR LOWER(r.account.username) IN :authors
          )
        ORDER BY r.createTime DESC
        """,
        countQuery = """
        SELECT COUNT(r.id) FROM Report r
        WHERE r.status = rs.russian.portal.report.domain.enums.ReportStatus.CREATED
          AND (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
                  AND NOT EXISTS (
                    SELECT 1 FROM ReportCustomerDecision d
                    WHERE d.report = r
                      AND LOWER(d.customerUsername) = LOWER(t.customer.username)
                      AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
                  )
            )
            OR (
              LOWER(r.account.reportControllerUsername) = :controller
              AND NOT EXISTS (
                SELECT 1 FROM ReportCustomerDecision d
                WHERE d.report = r
                  AND LOWER(d.customerUsername) = :controller
                  AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
              )
            )
            OR LOWER(r.account.username) IN :authors
          )
        """
    )
    fun findIdsByCustomersPending(
        @Param("logins") logins: Collection<String>,
        @Param("controller") controller: String,
        @Param("authors") authors: Collection<String>,
        pageable: Pageable,
    ): Page<UUID>

    @Query(
        """
        SELECT COUNT(r.id) FROM Report r
        WHERE (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
            )
            OR LOWER(r.account.reportControllerUsername) = :controller
            OR LOWER(r.account.username) IN :authors
        )
          AND (:status IS NULL OR r.status = :status)
        """
    )
    fun countByCustomers(
        @Param("logins") logins: Collection<String>,
        @Param("controller") controller: String,
        @Param("authors") authors: Collection<String>,
        @Param("status") status: ReportStatus?,
    ): Long

    @Query(
        """
        SELECT COUNT(r.id) FROM Report r
        WHERE r.status = rs.russian.portal.report.domain.enums.ReportStatus.CREATED
          AND (
            EXISTS (
                SELECT 1 FROM Task t
                WHERE t.report = r AND LOWER(t.customer.username) IN :logins
                  AND NOT EXISTS (
                    SELECT 1 FROM ReportCustomerDecision d
                    WHERE d.report = r
                      AND LOWER(d.customerUsername) = LOWER(t.customer.username)
                      AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
                  )
            )
            OR (
              LOWER(r.account.reportControllerUsername) = :controller
              AND NOT EXISTS (
                SELECT 1 FROM ReportCustomerDecision d
                WHERE d.report = r
                  AND LOWER(d.customerUsername) = :controller
                  AND d.status = rs.russian.portal.report.domain.enums.ReportStatus.ACCEPTED
              )
            )
            OR LOWER(r.account.username) IN :authors
          )
        """
    )
    fun countByCustomersPending(
        @Param("logins") logins: Collection<String>,
        @Param("controller") controller: String,
        @Param("authors") authors: Collection<String>,
    ): Long

    fun countByAccountUsernameIgnoreCaseAndStatus(username: String, status: ReportStatus): Long

    @Query(
        """
        SELECT COUNT(r) FROM Report r
        WHERE LOWER(r.account.username) = LOWER(:username)
          AND r.status = :status
          AND r.acceptedAt IS NOT NULL
          AND r.acceptedAt >= :from AND r.acceptedAt < :until
        """
    )
    fun countAcceptedInRange(
        @Param("username") username: String,
        @Param("status") status: ReportStatus,
        @Param("from") from: java.time.OffsetDateTime,
        @Param("until") until: java.time.OffsetDateTime,
    ): Long

    @Query(
        """
        SELECT COALESCE(SUM(t.timeSpent), 0) FROM Report r
        JOIN r.tasks t
        WHERE LOWER(r.account.username) = LOWER(:username)
          AND r.status = :status
          AND r.acceptedAt IS NOT NULL
          AND r.acceptedAt >= :from AND r.acceptedAt < :until
        """
    )
    fun sumAcceptedMinutesInRange(
        @Param("username") username: String,
        @Param("status") status: ReportStatus,
        @Param("from") from: java.time.OffsetDateTime,
        @Param("until") until: java.time.OffsetDateTime,
    ): Long
}
