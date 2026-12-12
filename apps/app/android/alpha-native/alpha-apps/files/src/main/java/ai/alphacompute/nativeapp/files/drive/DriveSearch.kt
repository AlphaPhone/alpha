package ai.alphacompute.nativeapp.files.drive

import java.time.ZonedDateTime

internal enum class DriveType(val title: String, val mime: String? = null) {
    ANY("Any type"), FOLDERS("Folders", FOLDER),
    DOCS("Docs", "application/vnd.google-apps.document"),
    SHEETS("Sheets", "application/vnd.google-apps.spreadsheet"),
    SLIDES("Slides", "application/vnd.google-apps.presentation"),
    PDF("PDFs", "application/pdf"), IMAGE("Images", "image/"), VIDEO("Videos", "video/"), AUDIO("Audio", "audio/");

    val local get() = mime?.endsWith('/') == true
}

internal enum class DrivePeriod(val title: String) {
    ANY("Any time"), TODAY("Today"), WEEK("Last 7 days"), MONTH("Last 30 days"), YEAR("This year"), LAST_YEAR("Last year"),
}

private val emailPattern = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")

internal data class DriveFilters(
    val type: DriveType = DriveType.ANY,
    val owner: String = "",
    val period: DrivePeriod = DrivePeriod.ANY,
) {
    val active get() = type != DriveType.ANY || owner.isNotEmpty() || period != DrivePeriod.ANY
    val valid get() = owner.isEmpty() || (owner.length <= 254 && owner.none(Char::isISOControl) && emailPattern.matches(owner))

    /** Pin time windows at submission so later pages keep the same query, even across midnight. */
    fun query(now: ZonedDateTime): Map<String, String> = buildMap {
        require(valid)
        if (owner.isNotEmpty()) put("ownerEmail", owner)
        if (type.local) put("excludeFolders", "true") else type.mime?.let { put("mimeType", it) }
        val today = now.toLocalDate()
        val year = today.withDayOfYear(1)
        val from = when (period) {
            DrivePeriod.ANY -> return@buildMap
            DrivePeriod.TODAY -> today.atStartOfDay(now.zone)
            DrivePeriod.WEEK -> now.minusDays(7)
            DrivePeriod.MONTH -> now.minusDays(30)
            DrivePeriod.YEAR -> year.atStartOfDay(now.zone)
            DrivePeriod.LAST_YEAR -> year.minusYears(1).atStartOfDay(now.zone)
        }
        put("modifiedAfter", from.toInstant().minusMillis(1).toString())
        if (period == DrivePeriod.LAST_YEAR) put("modifiedBefore", year.atStartOfDay(now.zone).toInstant().toString())
    }
}
