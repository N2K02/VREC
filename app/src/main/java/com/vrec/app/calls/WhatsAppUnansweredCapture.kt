package com.vrec.app.calls

/** In-memory fail-open policy. Restarting or losing observation never authorizes deletion. */
internal class WhatsAppUnansweredCapture {
    enum class State { PRE_ANSWER, DISCONNECTING, CANCELED, OTHER }
    enum class Import { KEEP, WAIT_FOR_TERMINAL, DISCARD }

    private data class Observation(
        val packageName: String, val createdAt: Long, val firstObservedAt: Long,
        var file: String? = null, var dialing: Boolean = true,
    )
    private val observations = mutableMapOf<String, Observation>()
    private val canceled = linkedMapOf<String, Long>()

    @Synchronized fun observe(
        id: String, packageName: String?, createdAt: Long, outgoing: Boolean,
        state: State, hasConnected: Boolean, exclusive: Boolean, nowWall: Long, nowElapsed: Long,
    ): Boolean {
        if (!exclusive) observations.clear()
        if (!exclusive || !isWhatsApp(packageName) || !outgoing || hasConnected ||
            createdAt <= 0L || createdAt > nowWall) {
            observations.remove(id)
            return false
        }
        val old = observations[id]
        if (old != null && (old.packageName != packageName || old.createdAt != createdAt)) {
            observations.remove(id)
            return false
        }
        return when (state) {
            State.PRE_ANSWER -> {
                if (old == null) observations[id] = Observation(checkNotNull(packageName), createdAt, nowWall)
                observations[id]?.let { it.dialing && it.file == null } == true
            }
            State.DISCONNECTING -> {
                old?.dialing = false
                false
            }
            State.CANCELED -> {
                old?.file?.let { file ->
                    canceled[file] = nowElapsed
                    while (canceled.size > 32) canceled.remove(canceled.keys.first())
                }
                observations.remove(id)
                false
            }
            State.OTHER -> {
                observations.remove(id)
                false
            }
        }
    }

    /** The candidate must be a live authenticated filename for this exact package/attempt. */
    @Synchronized fun bind(
        id: String, file: String, filePackage: String?, startedAt: Long, now: Long,
    ): Boolean {
        val attempt = observations[id] ?: return false
        if (!attempt.dialing || attempt.file != null || attempt.packageName != filePackage ||
            startedAt <= attempt.firstObservedAt || startedAt > now) return false
        attempt.file = file
        return true
    }

    @Synchronized fun importDecision(file: String, nowElapsed: Long): Import {
        canceled.entries.removeAll { (_, ended) -> nowElapsed - ended !in 0L..600_000L }
        return when {
            file in canceled -> Import.DISCARD
            observations.values.any { it.file == file } -> Import.WAIT_FOR_TERMINAL
            else -> Import.KEEP
        }
    }

    @Synchronized fun forgetObservation(id: String) { observations.remove(id) }
    @Synchronized fun dropObservations() { observations.clear() }
    @Synchronized fun forgetFile(file: String) {
        observations.entries.removeAll { (_, value) -> value.file == file }
        canceled.remove(file)
    }

    companion object {
        fun isWhatsApp(packageName: String?): Boolean =
            packageName == "com.whatsapp" || packageName == "com.whatsapp.w4b"
    }
}

/** Same process as Telecom and the authenticated shell importer. No names or numbers stored. */
internal val whatsappUnansweredCapture = WhatsAppUnansweredCapture()
