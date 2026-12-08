package rs.russian.portal.voting.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.OrderColumn
import jakarta.persistence.Table
import rs.russian.portal.file.domain.FileInfo
import java.util.UUID

@Entity
@Table(name = "voting_option")
class VotingOption(
    @Id
    var id: UUID = UUID.randomUUID(),

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "topic_id", nullable = false)
    var topic: VotingTopic,

    @Column(nullable = false, length = 200)
    var title: String,

    @Column(length = 2000)
    var description: String? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(nullable = false)
    var active: Boolean = true,

    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "voting_option_image",
        joinColumns = [JoinColumn(name = "option_id")],
        inverseJoinColumns = [JoinColumn(name = "file_id")],
    )
    @OrderColumn(name = "sort_order")
    var images: MutableList<FileInfo> = mutableListOf(),
)
