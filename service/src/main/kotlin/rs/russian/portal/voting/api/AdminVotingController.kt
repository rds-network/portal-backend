package rs.russian.portal.voting.api

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import rs.russian.portal.shared.security.Authorized
import rs.russian.portal.user.domain.enums.UserGroup.ADMIN
import rs.russian.portal.user.domain.enums.UserGroup.ADMIN_SSO
import rs.russian.portal.user.domain.enums.UserGroup.ADMIN_VOLUNTEER
import rs.russian.portal.user.domain.enums.UserGroup.MAIN_VOLUNTEER
import rs.russian.portal.voting.service.VotingService
import java.util.UUID

@RestController
@RequestMapping("/admin/voting")
class AdminVotingController(
    private val votingService: VotingService,
) {
    @GetMapping
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun list(): ResponseEntity<List<VotingTopicDto>> =
        ResponseEntity.ok(votingService.listAdmin())

    @GetMapping("/{id}")
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun get(@PathVariable id: UUID): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.getAdmin(id))

    @GetMapping("/{id}/results")
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun results(@PathVariable id: UUID): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.results(id))

    @PostMapping
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun create(@RequestBody request: VotingTopicWriteRequest): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.create(request))

    @PatchMapping("/{id}")
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: VotingTopicWriteRequest,
    ): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.update(id, request))

    @PostMapping("/{id}/close")
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun close(@PathVariable id: UUID): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.close(id))

    @DeleteMapping("/{id}")
    @Authorized(allowed = [ADMIN, ADMIN_SSO, ADMIN_VOLUNTEER, MAIN_VOLUNTEER])
    fun delete(@PathVariable id: UUID): ResponseEntity<Void> {
        votingService.delete(id)
        return ResponseEntity.noContent().build()
    }
}
