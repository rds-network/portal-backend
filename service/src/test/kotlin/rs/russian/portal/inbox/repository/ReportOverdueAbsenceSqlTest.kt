package rs.russian.portal.inbox.repository

import com.fasterxml.jackson.databind.ObjectMapper
import io.zonky.test.db.AutoConfigureEmbeddedDatabase
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ContextConfiguration
import java.time.LocalDate
import kotlin.test.assertEquals

@JdbcTest(properties = ["spring.liquibase.enabled=false"])
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
@ContextConfiguration(classes = [ReportOverdueAbsenceSqlTest.Config::class])
class ReportOverdueAbsenceSqlTest {

    @TestConfiguration
    class Config

    @Autowired
    lateinit var jdbc: JdbcTemplate

    // Среда: закрыты недели с 29.12.2025 по 01.03.2026, это 9 недель. Норма 86 ч (6 + 8 * 10).
    private val today = LocalDate.of(2026, 3, 4)
    private val mondays = (0L..8L).map { LocalDate.of(2025, 12, 29).plusWeeks(it) }

    @BeforeEach
    fun setup() {
        jdbc.execute(
            """
            CREATE TABLE account (username text, active boolean, dissolution_queued_at timestamptz, dissolution_dequeued_at timestamptz);
            CREATE TABLE contract (username text, type text, start_date date, end_date date);
            CREATE TABLE leave_request (username text, status text, start_date date, end_date date);
            CREATE TABLE report (id text, user_login text, deleted boolean, status text);
            CREATE TABLE task (report_id text, date date, time_spent int);
            """.trimIndent()
        )
    }

    @Test
    fun `queues six gaps with hours short`() {
        volunteer("short")
        work("short", mondays[1], 10)
        work("short", mondays[2], 10)

        assertEquals(listOf("short"), found())
    }

    @Test
    fun `skips when overtime covers the year norm`() {
        volunteer("covered")
        work("covered", mondays[1], 43)
        work("covered", mondays[2], 43)
        volunteer("almost")
        work("almost", mondays[1], 43)
        work("almost", mondays[2], 42)

        assertEquals(listOf("almost"), found())
    }

    @Test
    fun `counts current week hours but not unaccepted reports`() {
        volunteer("current_week")
        work("current_week", mondays[1], 43)
        work("current_week", today, 43)
        volunteer("pending")
        work("pending", mondays[1], 43)
        work("pending", mondays[2], 43, status = "CREATED")

        assertEquals(listOf("pending"), found())
    }

    @Test
    fun `skips accounts dequeued by hand and already queued`() {
        volunteer("dequeued")
        volunteer("queued")
        jdbc.update("UPDATE account SET dissolution_dequeued_at = now() WHERE username = 'dequeued'")
        jdbc.update("UPDATE account SET dissolution_queued_at = now() WHERE username = 'queued'")

        assertEquals(emptyList(), found())
    }

    private fun found() = ReportOverdueJdbc(jdbc, ObjectMapper()).findUsernamesWithAbsences(6, today).sorted()

    private fun volunteer(username: String) {
        jdbc.update("INSERT INTO account (username, active) VALUES (?, true)", username)
        jdbc.update("INSERT INTO contract VALUES (?, 'REGULAR', DATE '2025-01-01', DATE '2027-01-01')", username)
    }

    private fun work(username: String, day: LocalDate, hours: Int, status: String = "ACCEPTED") {
        val id = "$username-$day"
        jdbc.update("INSERT INTO report VALUES (?, ?, false, ?)", id, username, status)
        jdbc.update("INSERT INTO task VALUES (?, ?, ?)", id, java.sql.Date.valueOf(day), hours * 60)
    }
}
