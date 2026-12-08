package rs.russian.portal.voting.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import rs.russian.portal.file.mapper.FileInfoMapper
import rs.russian.portal.file.service.FileService
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.shared.security.currentUserRoles
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.voting.api.VoteRequest
import rs.russian.portal.voting.api.VotingOptionWriteRequest
import rs.russian.portal.voting.api.VotingTopicWriteRequest
import rs.russian.portal.voting.domain.ResultsVisibility
import rs.russian.portal.voting.domain.Vote
import rs.russian.portal.voting.domain.VoteMode
import rs.russian.portal.voting.domain.VotingOption
import rs.russian.portal.voting.domain.VotingTopic
import rs.russian.portal.voting.repository.VoteRepository
import rs.russian.portal.voting.repository.VotingTopicRepository
import java.util.Optional
import java.util.UUID

class VotingServiceTest {
    private val topics = mockk<VotingTopicRepository>()
    private val votes = mockk<VoteRepository>(relaxed = true)
    private val fileService = mockk<FileService>()
    private val fileInfoMapper = mockk<FileInfoMapper>()
    private val service = VotingService(topics, votes, fileService, fileInfoMapper)

    private val topicId = UUID.randomUUID()
    private val optionA = UUID.randomUUID()
    private val optionB = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        mockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
        every { currentUserLogin() } returns "volunteer"
        every { currentUserRoles() } returns setOf(UserGroup.VOLUNTEER)
        every { fileInfoMapper.map(any()) } returns null
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("rs.russian.portal.shared.security.SecurityExtensionsKt")
    }

    @Test
    fun `SINGLE rejects multiple options`() {
        val topic = openTopic(VoteMode.SINGLE, ResultsVisibility.LIVE)
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)

        assertThrows<InvalidRequestException> {
            service.vote(topicId, VoteRequest(listOf(optionA.toString(), optionB.toString())))
        }
    }

    @Test
    fun `SINGLE replaces previous vote`() {
        val topic = openTopic(VoteMode.SINGLE, ResultsVisibility.LIVE)
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)
        every { votes.findByTopicIdAndUsername(topicId, "volunteer") } returns emptyList()
        every { votes.countByTopicGrouped(topicId) } returns emptyList()
        val saved = slot<Vote>()
        every { votes.save(capture(saved)) } answers { saved.captured }

        service.vote(topicId, VoteRequest(listOf(optionA.toString())))

        verify { votes.deleteByTopicIdAndUsername(topicId, "volunteer") }
        assertEquals(optionA, saved.captured.option.id)
    }

    @Test
    fun `MULTI accepts several options`() {
        val topic = openTopic(VoteMode.MULTI, ResultsVisibility.LIVE)
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)
        every { votes.findByTopicIdAndUsername(topicId, "volunteer") } returns emptyList()
        every { votes.countByTopicGrouped(topicId) } returns emptyList()
        every { votes.save(any()) } answers { firstArg() }

        service.vote(topicId, VoteRequest(listOf(optionA.toString(), optionB.toString())))

        verify(exactly = 2) { votes.save(any()) }
    }

    @Test
    fun `AFTER_CLOSE hides counts while open`() {
        val topic = openTopic(VoteMode.SINGLE, ResultsVisibility.AFTER_CLOSE)
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)
        every { votes.findByTopicIdAndUsername(topicId, "volunteer") } returns emptyList()

        val dto = service.getForVolunteer(topicId)

        assertFalse(dto.resultsVisible)
        assertNull(dto.options.first().voteCount)
        verify(exactly = 0) { votes.countByTopicGrouped(any()) }
    }

    @Test
    fun `AFTER_CLOSE shows counts when closed`() {
        val topic = openTopic(VoteMode.SINGLE, ResultsVisibility.AFTER_CLOSE).also { it.active = false }
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)
        every { votes.findByTopicIdAndUsername(topicId, "volunteer") } returns emptyList()
        every { votes.countByTopicGrouped(topicId) } returns listOf(arrayOf(optionA, 3L))

        val dto = service.getForVolunteer(topicId)

        assertTrue(dto.resultsVisible)
        assertEquals(3L, dto.options.first { it.id == optionA.toString() }.voteCount)
    }

    @Test
    fun `LIVE shows counts while open`() {
        val topic = openTopic(VoteMode.SINGLE, ResultsVisibility.LIVE)
        every { topics.findDetailedById(topicId) } returns Optional.of(topic)
        every { votes.findByTopicIdAndUsername(topicId, "volunteer") } returns emptyList()
        every { votes.countByTopicGrouped(topicId) } returns listOf(arrayOf(optionA, 1L), arrayOf(optionB, 2L))

        val dto = service.getForVolunteer(topicId)

        assertTrue(dto.resultsVisible)
        assertEquals(3L, dto.totalVotes)
    }

    @Test
    fun `admin create requires manager role`() {
        every { currentUserRoles() } returns setOf(UserGroup.VOLUNTEER)

        assertThrows<rs.russian.portal.shared.exception.NotAuthorizedException> {
            service.create(
                VotingTopicWriteRequest(
                    title = "Merch",
                    options = listOf(VotingOptionWriteRequest(title = "A")),
                ),
            )
        }
    }

    @Test
    fun `admin create persists topic`() {
        every { currentUserRoles() } returns setOf(UserGroup.ADMIN_VOLUNTEER)
        every { currentUserLogin() } returns "moderator"
        every { fileService.findAllByIds(any()) } returns mutableSetOf()
        val saved = slot<VotingTopic>()
        every { topics.save(capture(saved)) } answers { saved.captured }
        every { votes.countByTopicGrouped(any()) } returns emptyList()

        val dto = service.create(
            VotingTopicWriteRequest(
                title = "Merch 2026",
                voteMode = "MULTI",
                resultsVisibility = "LIVE",
                options = listOf(
                    VotingOptionWriteRequest(title = "Hoodie", sortOrder = 0),
                    VotingOptionWriteRequest(title = "Tee", sortOrder = 1),
                ),
            ),
        )

        assertEquals("Merch 2026", dto.title)
        assertEquals("MULTI", dto.voteMode)
        assertEquals(2, saved.captured.options.size)
    }

    private fun openTopic(mode: VoteMode, visibility: ResultsVisibility): VotingTopic {
        val topic = VotingTopic(
            id = topicId,
            title = "Merch",
            active = true,
            voteMode = mode,
            resultsVisibility = visibility,
        )
        topic.options.addAll(
            listOf(
                VotingOption(id = optionA, topic = topic, title = "A", sortOrder = 0),
                VotingOption(id = optionB, topic = topic, title = "B", sortOrder = 1),
            ),
        )
        return topic
    }
}
