package rs.russian.portal.user.mapper

import org.mapstruct.Mapper
import rs.russian.generated.model.ProgramTransferDto
import rs.russian.portal.user.domain.ProgramTransfer

@Mapper
abstract class ProgramTransferMapper {

    abstract fun map(transfer: ProgramTransfer): ProgramTransferDto

    fun mapList(transfers: List<ProgramTransfer>): List<ProgramTransferDto> =
        transfers.map { map(it) }
}
