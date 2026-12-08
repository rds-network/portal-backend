package rs.russian.portal.voting.domain

import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.OneToMany
import jakarta.persistence.OrderBy
import jakarta.persistence.Table
import java.time.LocalDateTime
import java.util.UUID

enum class VoteMode {
    SINGLE,
    MULTI,
}

enum class ResultsVisibility {
    LIVE,
    AFTER_CLOSE,
}

@Entity
@Table(name = "voting_topic")
class VotingTopic(
    @Id
    var id: UUID = UUID.randomUUID(),

    @Column(nullable = false, length = 200)
    var title: String,

    @Column(length = 4000)
    var description: String? = null,

    @Column(nullable = false)
    var active: Boolean = true,

    @Enumerated(EnumType.STRING)
    @Column(name = "vote_mode", nullable = false, length = 20)
    var voteMode: VoteMode = VoteMode.SINGLE,

    @Enumerated(EnumType.STRING)
    @Column(name = "results_visibility", nullable = false, length = 20)
    var resultsVisibility: ResultsVisibility = ResultsVisibility.AFTER_CLOSE,

    @Column(name = "starts_at")
    var startsAt: LocalDateTime? = null,

    @Column(name = "ends_at")
    var endsAt: LocalDateTime? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "created_by")
    var createdBy: String? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @OneToMany(mappedBy = "topic", cascade = [CascadeType.ALL], orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("sortOrder ASC")
    var options: MutableList<VotingOption> = mutableListOf(),
) {
    fun isOpen(now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (!active) return false
        if (startsAt != null && now.isBefore(startsAt)) return false
        if (endsAt != null && now.isAfter(endsAt)) return false
        return true
    }

    fun isClosed(now: LocalDateTime = LocalDateTime.now()): Boolean = !isOpen(now)
}
