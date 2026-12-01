package rs.russian.portal.user.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import rs.russian.portal.user.domain.ProgramTransfer
import java.util.UUID

@Repository
interface ProgramTransferRepository : JpaRepository<ProgramTransfer, UUID> {

    fun findAllByAccountIdOrderByChangedAtDesc(accountId: Int): List<ProgramTransfer>
}
