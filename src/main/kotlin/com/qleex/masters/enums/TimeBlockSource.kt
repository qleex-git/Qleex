package com.qleex.masters.enums

/** Origin of a [com.qleex.masters.entity.MasterTimeBlock] (T2.2). */
enum class TimeBlockSource {
    /** Created by the master in-app (the only kind before calendar sync). */
    MANUAL,

    /** Imported from an external calendar (CalDAV pull); owned by the sync — safe to delete/replace. */
    EXTERNAL_SYNC,
}
