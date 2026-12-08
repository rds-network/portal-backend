package rs.russian.portal.voting.api

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import rs.russian.portal.voting.service.VotingService
import java.util.UUID

@RestController
@RequestMapping("/voting")
class VotingController(
    private val votingService: VotingService,
) {
    @GetMapping
    fun list(): ResponseEntity<List<VotingTopicDto>> =
        ResponseEntity.ok(votingService.listForVolunteer())

    @GetMapping("/{id}")
    fun get(@PathVariable id: UUID): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.getForVolunteer(id))

    @PostMapping("/{id}/vote")
    fun vote(
        @PathVariable id: UUID,
        @RequestBody request: VoteRequest,
    ): ResponseEntity<VotingTopicDto> =
        ResponseEntity.ok(votingService.vote(id, request))
}
