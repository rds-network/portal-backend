package rs.russian.portal.report.service

import rs.russian.generated.model.TaskDto
import rs.russian.portal.shared.exception.InvalidRequestException

/**
 * В проекте «Гайды» результатом работы считается только материал, внесённый в систему russian.rs.
 * Писать можно где угодно, но ссылки на облако, Google Docs и прочее в отчёт не принимаются.
 * Ссылка необязательна: у кураторской работы материала может не быть, это видит модератор при приёмке.
 */
object MaterialLinkPolicy {
    const val GUIDES_PROJECT = "GUIDEBOOK"

    private val MATERIAL_LINK =
        Regex("""^https?://(www\.)?russian\.rs/(guides|blog|laws)/[^/?#\s]+/?([?#]\S*)?$""", RegexOption.IGNORE_CASE)

    fun isMaterialLink(link: String): Boolean = MATERIAL_LINK.matches(link.trim())

    fun requireMaterialLinks(projectCode: String?, tasks: List<TaskDto>) {
        if (!GUIDES_PROJECT.equals(projectCode, ignoreCase = true)) return
        val wrong = tasks.firstOrNull { task -> !task.result.isNullOrBlank() && !isMaterialLink(task.result!!) } ?: return
        throw InvalidRequestException(
            "Задача «${wrong.name}»: в проекте «Гайды» принимается только ссылка на материал на russian.rs. " +
                "Внесите текст в карточку материала в бэк-офисе и вставьте ссылку оттуда."
        )
    }
}
