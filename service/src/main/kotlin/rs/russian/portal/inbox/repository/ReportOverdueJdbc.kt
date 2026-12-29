package rs.russian.portal.inbox.repository

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import rs.russian.portal.inbox.api.OverdueWeekDto
import rs.russian.portal.inbox.api.ReportOverdueDto
import rs.russian.portal.inbox.domain.InboxThread
import java.time.LocalDate

@Repository
class ReportOverdueJdbc(
    private val jdbc: JdbcTemplate,
    private val mapper: ObjectMapper,
) {

    /**
     * Обычный договор, не ассоциированный, 6+ закрытых недель без отчёта и без отпуска на всю неделю.
     * Без тех, у кого норма за закрытые недели года уже отработана, и без снятых с очереди вручную.
     */
    fun findUsernamesWithAbsences(minAbsences: Int = 6, today: LocalDate = LocalDate.now()): List<String> =
        jdbc.query(ABSENCE_SQL, { rs, _ -> rs.getString("username") }, java.sql.Date.valueOf(today), minAbsences)

    fun findOverdue(): List<ReportOverdueDto> =
        jdbc.query(SQL) { rs, _ ->
            val weeks = rs.getInt("weeks_missed")
            val hoursShort = rs.getInt("hours_short")
            ReportOverdueDto(
                username = rs.getString("username"),
                fullName = rs.getString("full_name"),
                program = rs.getString("program"),
                weeksMissed = weeks,
                hoursShort = hoursShort,
                hoursWorked = rs.getInt("hours_worked"),
                hoursRequired = rs.getInt("hours_required"),
                contractEnd = rs.getDate("contract_end")?.toLocalDate(),
                recentWeeks = parseWeeks(rs.getString("weeks_json")),
                level = when {
                    weeks >= 3 -> InboxThread.KIND_OVERDUE_3
                    weeks >= 2 -> InboxThread.KIND_OVERDUE_2
                    weeks >= 1 -> InboxThread.KIND_OVERDUE_1
                    else -> InboxThread.KIND_OVERDUE_HOURS
                },
                lastReportWeek = rs.getDate("last_report_week")?.toLocalDate(),
                accountId = rs.getInt("account_id"),
                dissolutionQueuedAt = rs.getObject("dissolution_queued_at", java.time.OffsetDateTime::class.java),
                dissolutionQueuedBy = rs.getString("dissolution_queued_by"),
            )
        }

    private fun parseWeeks(raw: String?): List<OverdueWeekDto> {
        if (raw.isNullOrBlank()) return emptyList()
        return mapper.readValue(raw, WEEKS_TYPE)
    }

    companion object {
        private val WEEKS_TYPE = object : TypeReference<List<OverdueWeekDto>>() {}

        private const val SQL = """
        WITH bounds AS (
          SELECT
            date_trunc('year', CURRENT_DATE)::date AS year_start,
            CURRENT_DATE AS today,
            date_trunc('week', CURRENT_DATE)::date AS this_monday,
            (date_trunc('week', CURRENT_DATE)::date - 7) AS last_monday
        ),
        contracted AS (
          SELECT
            a.id AS account_id,
            a.username,
            a.full_name,
            a.dissolution_queued_at,
            a.dissolution_queued_by,
            ui.program_code AS program,
            (
              SELECT MAX(ct.end_date)
              FROM contract ct
              WHERE ct.username = a.username
                AND ct.type = 'REGULAR'
            ) AS contract_end
          FROM account a
          LEFT JOIN user_info ui ON ui.username = a.username
          CROSS JOIN bounds b
          WHERE a.active = true
            AND EXISTS (
              SELECT 1 FROM contract c
              WHERE c.username = a.username
                AND c.type = 'REGULAR'
                AND c.start_date <= (b.last_monday + 6)
                AND c.end_date >= b.last_monday
            )
        ),
        weeks AS (
          SELECT
            gs::date AS week_start,
            LEAST((gs::date + 6), b.today)::date AS week_end
          FROM bounds b,
               generate_series(
                 date_trunc('week', b.year_start),
                 b.this_monday,
                 interval '1 week'
               ) gs
        ),
        week_hours AS (
          SELECT
            c.username,
            w.week_start,
            w.week_end,
            COALESCE((
              SELECT SUM(t.time_spent)
              FROM report r
              JOIN task t ON t.report_id = r.id
              WHERE r.user_login = c.username
                AND r.deleted = FALSE
                AND r.status = 'ACCEPTED'
                AND date_trunc('week', t.date)::date = w.week_start
            ), 0) AS minutes_worked,
            COALESCE((
              SELECT COUNT(DISTINCT gs.d)::int
              FROM leave_request lr
              CROSS JOIN LATERAL generate_series(
                GREATEST(lr.start_date, w.week_start),
                LEAST(lr.end_date, w.week_end),
                interval '1 day'
              ) AS gs(d)
              WHERE lr.username = c.username
                AND lr.status = 'ACCEPTED'
                AND lr.start_date <= w.week_end
                AND lr.end_date >= w.week_start
            ), 0) AS leave_days,
            GREATEST(0, (
                SELECT COALESCE(SUM(
                  GREATEST(0, (LEAST(w.week_end, ct.end_date) - GREATEST(w.week_start, ct.start_date)) + 1)
                ), 0)
                FROM contract ct
                WHERE ct.username = c.username
                  AND ct.type = 'REGULAR'
                  AND ct.start_date <= w.week_end
                  AND ct.end_date >= w.week_start
            )) AS contract_days
          FROM contracted c
          CROSS JOIN weeks w
        ),
        snapshot AS (
          SELECT
            wh.username,
            ROUND(SUM(wh.minutes_worked) / 60.0)::int AS hours_worked,
            SUM(ROUND((wh.contract_days::numeric / 7.0) * 10.0))::int AS hours_required
          FROM week_hours wh
          CROSS JOIN bounds b
          WHERE wh.week_start >= (b.last_monday - interval '4 weeks')
            AND wh.week_start <= b.last_monday
          GROUP BY wh.username
        ),
        period AS (
          SELECT
            username,
            SUM(ROUND(minutes_worked / 60.0, 2))::int AS hours_worked,
            SUM(ROUND((contract_days::numeric / 7.0) * 10.0))::int AS hours_required
          FROM week_hours
          GROUP BY username
        ),
        cells AS (
          SELECT
            username,
            json_agg(
              json_build_object(
                'weekStart', to_char(week_start, 'YYYY-MM-DD'),
                'hoursWorked', ROUND((minutes_worked / 60.0)::numeric, 1),
                'weekEnd', to_char(week_end, 'YYYY-MM-DD'),
                'hoursRequired', ROUND((contract_days::numeric / 7.0) * 10.0)::int,
                'leaveDays', leave_days
              ) ORDER BY week_start
            ) AS weeks_json
          FROM week_hours
          GROUP BY username
        ),
        week_report AS (
          SELECT r.user_login AS username, date_trunc('week', t.date)::date AS week_start
          FROM report r
          JOIN task t ON t.report_id = r.id
          WHERE r.deleted = FALSE AND r.status = 'ACCEPTED'
          GROUP BY r.user_login, date_trunc('week', t.date)::date
        ),
        week_satisfied AS (
          SELECT wh.username, wh.week_start
          FROM week_hours wh
          WHERE wh.contract_days = 0
             OR (wh.contract_days > 0 AND wh.leave_days >= wh.contract_days)
          UNION
          SELECT wr.username, wr.week_start
          FROM week_report wr
        ),
        streak AS (
          SELECT
            c.username,
            CASE
              WHEN EXISTS (
                SELECT 1 FROM week_satisfied ws, bounds b
                WHERE ws.username = c.username AND ws.week_start = b.last_monday
              ) THEN 0
              WHEN EXISTS (
                SELECT 1 FROM week_satisfied ws, bounds b
                WHERE ws.username = c.username AND ws.week_start = (b.last_monday - 7)
              ) THEN 1
              WHEN EXISTS (
                SELECT 1 FROM week_satisfied ws, bounds b
                WHERE ws.username = c.username AND ws.week_start = (b.last_monday - 14)
              ) THEN 2
              ELSE 3
            END AS weeks_missed
          FROM contracted c
        ),
        last_accepted AS (
          SELECT r.user_login AS username, MAX(date_trunc('week', t.date)::date) AS last_report_week
          FROM report r
          JOIN task t ON t.report_id = r.id
          WHERE r.deleted = FALSE AND r.status = 'ACCEPTED'
          GROUP BY r.user_login
        )
        SELECT
          c.account_id,
          c.username,
          c.full_name,
          c.program,
          c.contract_end,
          c.dissolution_queued_at,
          c.dissolution_queued_by,
          s.weeks_missed,
          GREATEST(COALESCE(p.hours_required, 0) - COALESCE(p.hours_worked, 0), 0) AS hours_short,
          COALESCE(p.hours_worked, 0) AS hours_worked,
          COALESCE(p.hours_required, 0) AS hours_required,
          cells.weeks_json,
          la.last_report_week
        FROM contracted c
        JOIN streak s ON s.username = c.username
        LEFT JOIN snapshot t ON t.username = c.username
        LEFT JOIN period p ON p.username = c.username
        LEFT JOIN cells ON cells.username = c.username
        LEFT JOIN last_accepted la ON la.username = c.username
        WHERE (COALESCE(t.hours_required, 0) - COALESCE(t.hours_worked, 0)) > 0
          AND (
            s.weeks_missed >= 1
            OR (COALESCE(t.hours_required, 0) - COALESCE(t.hours_worked, 0)) >= 20
          )
        ORDER BY s.weeks_missed DESC, hours_short DESC, c.full_name
        """

        private const val ABSENCE_SQL = """
        WITH bounds AS (
          SELECT
            date_trunc('year', p.today)::date AS year_start,
            p.today,
            date_trunc('week', p.today)::date AS this_monday
          FROM (SELECT CAST(? AS date) AS today) p
        ),
        people AS (
          SELECT a.username
          FROM account a
          CROSS JOIN bounds b
          WHERE a.active = true
            AND a.dissolution_queued_at IS NULL
            AND a.dissolution_dequeued_at IS NULL
            AND EXISTS (
              SELECT 1 FROM contract c
              WHERE c.username = a.username
                AND c.type = 'REGULAR'
                AND c.start_date <= b.today
                AND c.end_date >= b.year_start
            )
            AND NOT EXISTS (
              SELECT 1 FROM contract ca
              WHERE ca.username = a.username
                AND ca.type = 'ASSOCIATED'
                AND ca.start_date <= b.today
                AND ca.end_date >= b.today
            )
        ),
        weeks AS (
          SELECT gs::date AS week_start, (gs::date + 6) AS week_end
          FROM bounds b,
               generate_series(
                 date_trunc('week', b.year_start),
                 b.this_monday - interval '1 week',
                 interval '1 week'
               ) gs
        ),
        scored AS (
          SELECT
            p.username,
            (
              SELECT COALESCE(SUM(
                GREATEST(0, (LEAST(w.week_end, ct.end_date) - GREATEST(w.week_start, ct.start_date)) + 1)
              ), 0)
              FROM contract ct
              WHERE ct.username = p.username
                AND ct.type = 'REGULAR'
                AND ct.start_date <= w.week_end
                AND ct.end_date >= w.week_start
            ) AS contract_days,
            COALESCE((
              SELECT COUNT(DISTINCT gs.d)::int
              FROM leave_request lr
              CROSS JOIN LATERAL generate_series(
                GREATEST(lr.start_date, w.week_start),
                LEAST(lr.end_date, w.week_end),
                interval '1 day'
              ) AS gs(d)
              WHERE lr.username = p.username
                AND lr.status = 'ACCEPTED'
                AND lr.start_date <= w.week_end
                AND lr.end_date >= w.week_start
            ), 0) AS leave_days,
            COALESCE((
              SELECT SUM(t.time_spent)
              FROM report r
              JOIN task t ON t.report_id = r.id
              WHERE r.user_login = p.username
                AND r.deleted = FALSE
                AND r.status = 'ACCEPTED'
                AND date_trunc('week', t.date)::date = w.week_start
            ), 0) AS minutes_worked
          FROM people p
          CROSS JOIN weeks w
        ),
        -- Норма считается как на тепловой карте: 10 ч за неделю, только дни этого года.
        norm AS (
          SELECT
            p.username,
            SUM((
              SELECT ROUND(COALESCE(SUM(
                GREATEST(0, (LEAST(w.week_end, ct.end_date) - GREATEST(w.week_start, b.year_start, ct.start_date)) + 1)
              ), 0)::numeric / 7.0 * 10.0)
              FROM contract ct
              WHERE ct.username = p.username
                AND ct.type = 'REGULAR'
                AND ct.start_date <= w.week_end
                AND ct.end_date >= w.week_start
            )) AS hours_required
          FROM people p
          CROSS JOIN weeks w
          CROSS JOIN bounds b
          GROUP BY p.username
        ),
        -- Часы текущей недели тоже идут в зачёт: ими могли закрыть долг.
        worked AS (
          SELECT r.user_login AS username, SUM(t.time_spent) / 60.0 AS hours_worked
          FROM report r
          JOIN task t ON t.report_id = r.id
          CROSS JOIN bounds b
          WHERE r.deleted = FALSE
            AND r.status = 'ACCEPTED'
            AND t.date BETWEEN b.year_start AND b.today
          GROUP BY r.user_login
        )
        SELECT username
        FROM scored
        WHERE contract_days > 0
          AND leave_days < contract_days
          AND minutes_worked = 0
          AND NOT EXISTS (
            SELECT 1
            FROM norm n
            JOIN worked wk ON wk.username = n.username
            WHERE n.username = scored.username
              AND wk.hours_worked >= n.hours_required
          )
        GROUP BY username
        HAVING COUNT(*) >= ?
        """
    }
}
