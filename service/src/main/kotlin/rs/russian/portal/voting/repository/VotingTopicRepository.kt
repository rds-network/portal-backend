package rs.russian.portal.voting.repository

import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import rs.russian.portal.voting.domain.VotingTopic
import java.util.Optional
import java.util.UUID

interface VotingTopicRepository : JpaRepository<VotingTopic, UUID> {
    @EntityGraph(attributePaths = ["options"])
    fun findAllByOrderBySortOrderAscCreatedAtDesc(): List<VotingTopic>

    @EntityGraph(attributePaths = ["options"])
    @Query("select t from VotingTopic t where t.id = :id")
    fun findDetailedById(@Param("id") id: UUID): Optional<VotingTopic>
}
