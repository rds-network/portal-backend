package rs.russian.portal.voting.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import rs.russian.portal.voting.domain.Vote
import java.util.UUID

interface VoteRepository : JpaRepository<Vote, UUID> {
    fun findByTopicIdAndUsername(topicId: UUID, username: String): List<Vote>

    fun countByTopicIdAndOptionId(topicId: UUID, optionId: UUID): Long

    @Query(
        """
        select v.option.id as optionId, count(v) as cnt
        from Vote v
        where v.topic.id = :topicId
        group by v.option.id
        """,
    )
    fun countByTopicGrouped(@Param("topicId") topicId: UUID): List<Array<Any>>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from Vote v where v.topic.id = :topicId and v.username = :username")
    fun deleteByTopicIdAndUsername(@Param("topicId") topicId: UUID, @Param("username") username: String)
}