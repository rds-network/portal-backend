package rs.russian.portal.report.service

import rs.russian.generated.model.TaskDto
import rs.russian.portal.shared.exception.InvalidRequestException

/**
 * В проектах, где результат — материал в нашей системе (гайды, законы, «Углавном», Академия), в отчёте принимается
 * только ссылка на этот материал. Писать можно где угодно, но облако, Google Docs и прочее тут не засчитываются.
 * В остальных проектах ссылка может быть любой: диск диаспоры, Miro, GitHub, Figma, пост в соцсети.
 * Ссылка необязательна: у кураторской работы материала может не быть, это видит модератор при приёмке.
 *
 * Та же проверка на фронтенде — src/shared/report/material.ts.
 */
object MaterialLinkPolicy {
    /** ARTICLES — «Углавном»; TRAINING, COURSE_UPLOAD и LANGUAGE_COURSES — Академия. */
    private val MATERIAL_PROJECTS =
        setOf("GUIDEBOOK", "LAWS", "ARTICLES", "TRAINING", "COURSE_UPLOAD", "LANGUAGE_COURSES")

    /** Программы, где материала в системе не бывает: работа для их кураторов проверяется по любым ссылкам. */
    val FREE_LINK_PROGRAMS = setOf("IT", "DESIGN", "URBANISM")

    private val MATERIAL_LINKS = listOf(
        """^https?://(www\.)?russian\.rs/(guides|blog|laws)/[^/?#\s]+/?([?#]\S*)?$""",
        """^https?://(www\.)?russian\.rs/obuchenie(/\S*|[?#]\S*)?$""",
        """^https?://(www\.)?uglavnom\.rs/[^?#\s]+([?#]\S*)?$""",
        """^https?://academy\.russian\.rs/[^?#\s]+([?#]\S*)?$""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    fun isMaterialProject(projectCode: String?): Boolean = projectCode?.uppercase() in MATERIAL_PROJECTS

    fun isMaterialLink(link: String): Boolean = link.trim().let { trimmed -> MATERIAL_LINKS.any { it.matches(trimmed) } }

    /** [freeLinkCustomers] — логины в нижнем регистре, см. ProgramCuratorService.customersOnlyOf. */
    fun isWrongLink(projectCode: String?, link: String?, customer: String?, freeLinkCustomers: Set<String>): Boolean =
        isMaterialProject(projectCode) &&
            !link.isNullOrBlank() &&
            customer?.lowercase() !in freeLinkCustomers &&
            !isMaterialLink(link)

    fun requireMaterialLinks(projectCode: String?, tasks: List<TaskDto>, freeLinkCustomers: () -> Set<String>) {
        if (!isMaterialProject(projectCode)) return
        val free = freeLinkCustomers()
        val wrong = tasks.firstOrNull { isWrongLink(projectCode, it.result, it.customer, free) } ?: return
        throw InvalidRequestException(
            "Задача «${wrong.name}»: в гайдах, законах, «Углавном» и Академии принимается только ссылка на материал " +
                "в нашей системе (russian.rs, uglavnom.rs или academy.russian.rs). " +
                "Внесите работу в карточку материала и вставьте ссылку оттуда."
        )
    }
}
