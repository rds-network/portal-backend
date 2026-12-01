package rs.russian.portal.user.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import rs.russian.portal.shared.jpa.JpaEntity
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID

@Entity
@Table(name = "program_transfer")
class ProgramTransfer(
    @Id
    override var id: UUID? = UUID.randomUUID(),
    override var version: LocalDateTime? = null,

    @Column(name = "account_id", nullable = false)
    var accountId: Int,

    @Column(name = "from_program_code")
    var fromProgramCode: String? = null,

    @Column(name = "to_program_code", nullable = false)
    var toProgramCode: String,

    @Column(name = "changed_by", nullable = false)
    var changedBy: String,

    @Column(name = "changed_at", nullable = false)
    var changedAt: OffsetDateTime = OffsetDateTime.now(),

    @Column(name = "reason")
    var reason: String? = null,

    @Column(name = "keep_secondary", nullable = false)
    var keepSecondary: Boolean = false,
) : JpaEntity<UUID>() {

    override fun equalityProperties() = setOf(ProgramTransfer::id)
}
