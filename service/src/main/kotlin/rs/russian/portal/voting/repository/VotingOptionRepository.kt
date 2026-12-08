package rs.russian.portal.voting.repository

import org.springframework.data.jpa.repository.JpaRepository
import rs.russian.portal.voting.domain.VotingOption
import java.util.UUID

interface VotingOptionRepository : JpaRepository<VotingOption, UUID>
