package rs.russian.portal.voting.api

data class VotingImageDto(
    val id: String,
    val name: String,
    val link: String,
)

data class VotingOptionDto(
    val id: String,
    val title: String,
    val description: String?,
    val sortOrder: Int,
    val active: Boolean,
    val images: List<VotingImageDto>,
    val voteCount: Long? = null,
)

data class VotingTopicDto(
    val id: String,
    val title: String,
    val description: String?,
    val active: Boolean,
    val open: Boolean,
    val voteMode: String,
    val resultsVisibility: String,
    val startsAt: String?,
    val endsAt: String?,
    val sortOrder: Int,
    val options: List<VotingOptionDto>,
    val myOptionIds: List<String> = emptyList(),
    val totalVotes: Long? = null,
    val resultsVisible: Boolean = false,
)

data class VotingTopicWriteRequest(
    val title: String,
    val description: String? = null,
    val active: Boolean = true,
    val voteMode: String = "SINGLE",
    val resultsVisibility: String = "AFTER_CLOSE",
    val startsAt: String? = null,
    val endsAt: String? = null,
    val sortOrder: Int = 0,
    val options: List<VotingOptionWriteRequest> = emptyList(),
)

data class VotingOptionWriteRequest(
    val id: String? = null,
    val title: String,
    val description: String? = null,
    val sortOrder: Int = 0,
    val active: Boolean = true,
    val fileIds: List<String> = emptyList(),
)

data class VoteRequest(
    val optionIds: List<String>,
)
