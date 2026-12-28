package br.local.central

/** One bound source per inbox tick while the connection service is running. */
internal class SourceRecovery {
    private data class Attempt(val binding: String, val after: Long, val delay: Long)
    private val attempts = mutableMapOf<Source, Attempt>()

    fun clear() = attempts.clear()

    fun next(page: InboxPage, active: Source?, now: Long): Source? {
        if ("refresh" !in page.capabilities) return null
        val ordered = if (active == null) Source.entries else Source.entries.sortedBy { it != active }
        for (source in ordered) {
            val binding = page.sourceDetails[source]?.binding ?: continue
            val state = page.sources[source]
            if (state == "ready" || state == "signed_out") {
                // Keep the cooldown across rapid freeze/wake cycles.
                if (state == "signed_out" || (attempts[source]?.after ?: 0L) <= now) attempts.remove(source)
                continue
            }
            if (state != "stale" && state != "unavailable" && state != "frozen" && state != "discarded") continue
            val last = attempts[source]?.takeIf { it.binding == binding }
            if (last != null && now < last.after) continue
            val delay = minOf(120_000L, (last?.delay ?: 5_000L) * 2)
            attempts[source] = Attempt(binding, now + delay, delay)
            return source
        }
        return null
    }
}
