package vault.medialibrary.library

/** Current state reported for one movie on one linked account. */
enum class WatchStatus(val stored: String) {
    NONE("none"),
    PLAN_TO_WATCH("plan_to_watch"),
    WATCHED("watched"),
    DROPPED("dropped"),
    ;

    companion object {
        fun fromStored(value: String): WatchStatus = entries.single { it.stored == value }
    }
}
