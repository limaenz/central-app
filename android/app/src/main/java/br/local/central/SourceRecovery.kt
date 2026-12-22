package br.local.central

/** One bound source per foreground inbox tick. No timer or work while the app is asleep. */
internal class SourceRecovery {
    private data class Attempt(val binding: String, val after: Long, val delay: Long)
    private val attempts = mutableMapOf<Source, Attempt>()

    fun clear() = attempts.clear()

    fun next(page: InboxPage, active: Source?, now: Long): Source? {
        if ("refresh" !in page.capabilities) return null
        for (source in Source.entries) {
            if (active != null && active != source) continue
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
            val delay = minOf(300_000L, (last?.delay ?: 30_000L) * 2)
            attempts[source] = Attempt(binding, now + delay, delay)
            return source
        }
        return null
    }
}
