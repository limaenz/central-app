package br.local.central

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject

data class ItemMetadata(
    val sender: String? = null,
    val folder: String? = null,
    val section: String? = null,
    val civilTime: LocalDateTime? = null,
    val timeMeaning: String? = null,
    val readState: String? = null,
    val flagged: Boolean? = null,
    val muted: Boolean? = null,
    val hasAttachment: Boolean? = null,
    val importance: String? = null,
    val categories: List<String> = emptyList(),
)

internal enum class Period(val label: Int, val days: Long?) {
    Any(R.string.inbox_period_any, null), Today(R.string.chat_today, 1), Week(R.string.inbox_period_week, 7), Month(R.string.inbox_period_month, 30)
}

data class InboxFilters(
    val query: String = "",
    val source: Source? = null,
    val context: String? = null,
    val sender: String? = null,
    val readState: String? = null,
    val flagged: Boolean? = null,
    val muted: Boolean? = null,
    val hasAttachment: Boolean? = null,
    val importance: String? = null,
    val category: String? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
) {
    val advanced: Boolean get() = copy(query = "", source = null) != InboxFilters()
    /** Uses a filter from the second part of the sheet. */
    val detailed: Boolean get() = readState != null || flagged != null || muted != null || hasAttachment != null ||
        importance != null || category != null

    internal fun within(period: Period, today: LocalDate) =
        copy(from = period.days?.let { today.minusDays(it - 1) }, to = null)

    /** Null when the dates were typed by hand. */
    internal fun period(today: LocalDate): Period? = Period.entries.firstOrNull { within(it, today) == this }

    internal fun asRequest(cursor: String?, zone: ZoneId = ZoneId.systemDefault()) = asJson().apply {
        put("limit", 40)
        put("cursor", cursor)
        put("timeZone", zone.id)
        put("fromInstant", from?.atStartOfDay(zone)?.toInstant()?.toEpochMilli())
        put("toInstant", to?.atStartOfDay(zone)?.toInstant()?.toEpochMilli())
    }

    internal fun asJson() = JSONObject().apply {
        put("query", query.trim().takeIf(String::isNotEmpty))
        put("source", source?.wire)
        put("context", context)
        put("sender", sender)
        put("readState", readState)
        put("flagged", flagged)
        put("muted", muted)
        put("hasAttachment", hasAttachment)
        put("importance", importance)
        put("category", category)
        put("from", from?.toString())
        put("to", to?.toString())
    }

    companion object {
        internal fun parse(json: JSONObject) = InboxFilters(
            query = json.optString("query"), source = Source.entries.find { it.wire == json.optString("source") },
            context = json.stringOrNull("context"), sender = json.stringOrNull("sender"),
            readState = json.stringOrNull("readState"), flagged = json.opt("flagged") as? Boolean,
            muted = json.opt("muted") as? Boolean, hasAttachment = json.opt("hasAttachment") as? Boolean,
            importance = json.stringOrNull("importance"), category = json.stringOrNull("category"),
            from = json.stringOrNull("from")?.let(LocalDate::parse), to = json.stringOrNull("to")?.let(LocalDate::parse),
        )
    }
}

data class InboxFacets(
    val folders: List<String> = emptyList(), val sections: List<String> = emptyList(),
    val senders: List<String> = emptyList(), val categories: List<String> = emptyList(),
    val importances: List<String> = emptyList(),
) {
    companion object {
        internal fun parse(json: JSONObject?) = InboxFacets(
            folders = json?.optJSONArray("folders").strings(), sections = json?.optJSONArray("sections").strings(),
            senders = json?.optJSONArray("senders").strings(), categories = json?.optJSONArray("categories").strings(),
            importances = json?.optJSONArray("importances").strings(),
        )

        internal fun collect(items: List<InboxItem>): InboxFacets {
            val metadata = items.map(InboxItem::metadata)
            return InboxFacets(metadata.mapNotNull(ItemMetadata::folder).distinct().sorted(),
                metadata.mapNotNull(ItemMetadata::section).distinct().sorted(),
                metadata.mapNotNull(ItemMetadata::sender).distinct().sorted(),
                metadata.flatMap(ItemMetadata::categories).distinct().sorted(),
                metadata.mapNotNull(ItemMetadata::importance).distinct().sorted())
        }
    }
}

data class SavedInboxView(val name: String, val filters: InboxFilters)
