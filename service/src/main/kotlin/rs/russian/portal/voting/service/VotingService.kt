package rs.russian.portal.voting.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import rs.russian.portal.file.mapper.FileInfoMapper
import rs.russian.portal.file.service.FileService
import rs.russian.portal.shared.exception.InvalidRequestException
import rs.russian.portal.shared.exception.NotAuthorizedException
import rs.russian.portal.shared.security.currentUserLogin
import rs.russian.portal.shared.security.currentUserRoles
import rs.russian.portal.user.domain.enums.UserGroup
import rs.russian.portal.voting.api.VoteRequest
import rs.russian.portal.voting.api.VotingImageDto
import rs.russian.portal.voting.api.VotingOptionDto
import rs.russian.portal.voting.api.VotingOptionWriteRequest
import rs.russian.portal.voting.api.VotingTopicDto
import rs.russian.portal.voting.api.VotingTopicWriteRequest
import rs.russian.portal.voting.domain.ResultsVisibility
import rs.russian.portal.voting.domain.Vote
import rs.russian.portal.voting.domain.VoteMode
import rs.russian.portal.voting.domain.VotingOption
import rs.russian.portal.voting.domain.VotingTopic
import rs.russian.portal.voting.repository.VoteRepository
import rs.russian.portal.voting.repository.VotingTopicRepository
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

@Service
class VotingService(
    private val topics: VotingTopicRepository,
    private val votes: VoteRepository,
    private val fileService: FileService,
    private val fileInfoMapper: FileInfoMapper,
) {

    @Transactional(readOnly = true)
    fun listForVolunteer(): List<VotingTopicDto> {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        return topics.findAllByOrderBySortOrderAscCreatedAtDesc().map { toDto(it, login, adminView = false) }
    }

    @Transactional(readOnly = true)
    fun getForVolunteer(id: UUID): VotingTopicDto {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        val topic = topics.findDetailedById(id).orElseThrow { InvalidRequestException("Topic not found") }
        return toDto(topic, login, adminView = false)
    }

    @Transactional
    fun vote(id: UUID, request: VoteRequest): VotingTopicDto {
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        val topic = topics.findDetailedById(id).orElseThrow { InvalidRequestException("Topic not found") }
        if (!topic.isOpen()) {
            throw InvalidRequestException("Voting is closed")
        }
        val optionIds = request.optionIds.mapNotNull { parseUuid(it) }.distinct()
        if (optionIds.isEmpty()) {
            throw InvalidRequestException("Select at least one option")
        }
        when (topic.voteMode) {
            VoteMode.SINGLE -> if (optionIds.size != 1) {
                throw InvalidRequestException("Select exactly one option")
            }
            VoteMode.MULTI -> { /* any non-empty set */ }
        }
        val activeOptions = topic.options.filter { it.active }.associateBy { it.id }
        val selected = optionIds.map { oid ->
            activeOptions[oid] ?: throw InvalidRequestException("Option not found: $oid")
        }
        votes.deleteByTopicIdAndUsername(topic.id, login)
        selected.forEach { option ->
            votes.save(
                Vote(
                    topic = topic,
                    option = option,
                    username = login,
                ),
            )
        }
        return toDto(topics.findDetailedById(topic.id).orElse(topic), login, adminView = false)
    }

    @Transactional(readOnly = true)
    fun listAdmin(): List<VotingTopicDto> {
        assertCanManage()
        return topics.findAllByOrderBySortOrderAscCreatedAtDesc().map { toDto(it, null, adminView = true) }
    }

    @Transactional(readOnly = true)
    fun getAdmin(id: UUID): VotingTopicDto {
        assertCanManage()
        val topic = topics.findDetailedById(id).orElseThrow { InvalidRequestException("Topic not found") }
        return toDto(topic, null, adminView = true)
    }

    @Transactional(readOnly = true)
    fun results(id: UUID): VotingTopicDto = getAdmin(id)

    @Transactional
    fun create(request: VotingTopicWriteRequest): VotingTopicDto {
        assertCanManage()
        val login = currentUserLogin() ?: throw NotAuthorizedException()
        val topic = VotingTopic(
            title = request.title.trim().take(200),
            description = request.description?.trim()?.takeIf { it.isNotEmpty() }?.take(4000),
            active = request.active,
            voteMode = parseVoteMode(request.voteMode),
            resultsVisibility = parseResultsVisibility(request.resultsVisibility),
            startsAt = parseDateTime(request.startsAt),
            endsAt = parseDateTime(request.endsAt),
            sortOrder = request.sortOrder,
            createdBy = login,
        )
        applyOptions(topic, request.options)
        return toDto(topics.save(topic), null, adminView = true)
    }

    @Transactional
    fun update(id: UUID, request: VotingTopicWriteRequest): VotingTopicDto {
        assertCanManage()
        val topic = topics.findDetailedById(id).orElseThrow { InvalidRequestException("Topic not found") }
        topic.title = request.title.trim().take(200)
        topic.description = request.description?.trim()?.takeIf { it.isNotEmpty() }?.take(4000)
        topic.active = request.active
        topic.voteMode = parseVoteMode(request.voteMode)
        topic.resultsVisibility = parseResultsVisibility(request.resultsVisibility)
        topic.startsAt = parseDateTime(request.startsAt)
        topic.endsAt = parseDateTime(request.endsAt)
        topic.sortOrder = request.sortOrder
        applyOptions(topic, request.options)
        return toDto(topics.save(topic), null, adminView = true)
    }

    @Transactional
    fun close(id: UUID): VotingTopicDto {
        assertCanManage()
        val topic = topics.findDetailedById(id).orElseThrow { InvalidRequestException("Topic not found") }
        topic.active = false
        topic.endsAt = LocalDateTime.now()
        return toDto(topics.save(topic), null, adminView = true)
    }

    @Transactional
    fun delete(id: UUID) {
        assertCanManage()
        if (!topics.existsById(id)) throw InvalidRequestException("Topic not found")
        topics.deleteById(id)
    }

    private fun applyOptions(topic: VotingTopic, requests: List<VotingOptionWriteRequest>) {
        if (requests.isEmpty()) {
            topic.options.clear()
            return
        }
        val existingById = topic.options.associateBy { it.id }.toMutableMap()
        val next = mutableListOf<VotingOption>()
        requests.forEachIndexed { index, req ->
            val title = req.title.trim().take(200)
            if (title.isEmpty()) throw InvalidRequestException("Option title is required")
            val optionId = req.id?.let { parseUuid(it) }
            val option = if (optionId != null && existingById.containsKey(optionId)) {
                existingById.remove(optionId)!!
            } else {
                VotingOption(topic = topic, title = title)
            }
            option.title = title
            option.description = req.description?.trim()?.takeIf { it.isNotEmpty() }?.take(2000)
            option.sortOrder = if (req.sortOrder != 0) req.sortOrder else index
            option.active = req.active
            option.topic = topic
            option.images.clear()
            option.images.addAll(resolveFiles(req.fileIds))
            next.add(option)
        }
        topic.options.clear()
        topic.options.addAll(next)
    }

    private fun resolveFiles(fileIds: List<String>): List<rs.russian.portal.file.domain.FileInfo> {
        if (fileIds.isEmpty()) return emptyList()
        val unique = fileIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val found = fileService.findAllByIds(unique.toSet()).associateBy { it.id }
        return unique.map { id ->
            found[id] ?: throw InvalidRequestException("File not found: $id")
        }
    }

    private fun toDto(topic: VotingTopic, login: String?, adminView: Boolean): VotingTopicDto {
        val now = LocalDateTime.now()
        val open = topic.isOpen(now)
        val countsVisible = adminView || canSeeResults(topic, now)
        val counts = if (countsVisible) loadCounts(topic.id) else emptyMap()
        val myVotes = if (login != null) {
            votes.findByTopicIdAndUsername(topic.id, login).map { it.option.id.toString() }
        } else {
            emptyList()
        }
        val options = topic.options
            .sortedBy { it.sortOrder }
            .filter { adminView || it.active }
            .map { option ->
                VotingOptionDto(
                    id = option.id.toString(),
                    title = option.title,
                    description = option.description,
                    sortOrder = option.sortOrder,
                    active = option.active,
                    images = option.images.mapNotNull { file ->
                        val dto = fileInfoMapper.map(file) ?: return@mapNotNull null
                        VotingImageDto(
                            id = dto.id,
                            name = dto.name,
                            link = dto.link,
                        )
                    },
                    voteCount = if (countsVisible) counts[option.id] ?: 0L else null,
                )
            }
        val total = if (countsVisible) counts.values.sum() else null
        return VotingTopicDto(
            id = topic.id.toString(),
            title = topic.title,
            description = topic.description,
            active = topic.active,
            open = open,
            voteMode = topic.voteMode.name,
            resultsVisibility = topic.resultsVisibility.name,
            startsAt = topic.startsAt?.format(ISO),
            endsAt = topic.endsAt?.format(ISO),
            sortOrder = topic.sortOrder,
            options = options,
            myOptionIds = myVotes,
            totalVotes = total,
            resultsVisible = countsVisible,
        )
    }

    private fun canSeeResults(topic: VotingTopic, now: LocalDateTime): Boolean =
        when (topic.resultsVisibility) {
            ResultsVisibility.LIVE -> true
            ResultsVisibility.AFTER_CLOSE -> topic.isClosed(now)
        }

    private fun loadCounts(topicId: UUID): Map<UUID, Long> {
        val rows = votes.countByTopicGrouped(topicId)
        return rows.associate { row ->
            val optionId = row[0] as UUID
            val cnt = (row[1] as Number).toLong()
            optionId to cnt
        }
    }

    private fun assertCanManage() {
        val roles = currentUserRoles() ?: throw NotAuthorizedException()
        if (roles.none { it in MANAGERS }) throw NotAuthorizedException()
    }

    private fun parseVoteMode(raw: String?): VoteMode =
        try {
            VoteMode.valueOf((raw ?: "SINGLE").trim().uppercase())
        } catch (_: Exception) {
            throw InvalidRequestException("Invalid voteMode")
        }

    private fun parseResultsVisibility(raw: String?): ResultsVisibility =
        try {
            ResultsVisibility.valueOf((raw ?: "AFTER_CLOSE").trim().uppercase())
        } catch (_: Exception) {
            throw InvalidRequestException("Invalid resultsVisibility")
        }

    private fun parseDateTime(raw: String?): LocalDateTime? {
        if (raw.isNullOrBlank()) return null
        return try {
            LocalDateTime.parse(raw.trim(), ISO)
        } catch (_: Exception) {
            try {
                LocalDateTime.parse(raw.trim())
            } catch (_: Exception) {
                throw InvalidRequestException("Invalid datetime: $raw")
            }
        }
    }

    private fun parseUuid(raw: String): UUID? =
        try {
            UUID.fromString(raw.trim())
        } catch (_: Exception) {
            null
        }

    companion object {
        private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME
        private val MANAGERS = setOf(
            UserGroup.ADMIN,
            UserGroup.ADMIN_SSO,
            UserGroup.ADMIN_VOLUNTEER,
            UserGroup.MAIN_VOLUNTEER,
        )
    }
}
