package com.sammykins.player.plex

/** The installation's first linked viewer keeps the original machine-only download and journal keys. */
data class PlexScope(
    val machine: String,
    val member: String?,
) {
    init {
        require(validMachine(machine) && (member == null || member.matches(memberId)))
    }

    val storageId: String get() = if (member == null) machine else "$machine$SEPARATOR$member"

    companion object {
        private const val SEPARATOR = "_home_"
        private val machineId = Regex("[A-Za-z0-9_-]{1,128}")
        internal val memberId = Regex("[A-Za-z0-9_-]{1,64}")

        // A machine must not impersonate a member key or another provider in the shared stores.
        internal fun validMachine(id: String): Boolean =
            id.matches(machineId) && id != "jellyfin" && !id.startsWith("jellyfin_") &&
                SEPARATOR !in id && !id.endsWith("_home")

        fun read(storageId: String): PlexScope? {
            val machine = storageId.substringBefore(SEPARATOR)
            if (!validMachine(machine)) return null
            if (machine == storageId) return PlexScope(machine, null)
            val member = storageId.substringAfter(SEPARATOR)
            return if (member.matches(memberId)) PlexScope(machine, member) else null
        }
    }
}

/** A rating key alone is meaningful only inside one PMS. */
data class PlexItemId(
    val scope: PlexScope,
    val titleId: String,
) {
    fun belongsTo(server: PlexServer): Boolean =
        scope.machine == server.identifier && scope.storageId == server.storageId
}
