package com.qleex.masters.enums

enum class MasterSort {
    DEFAULT,
    RATING,
    POPULAR,
    NEWEST,
    DISTANCE,

    /**
     * Sort by earliest free slot on the requested date. Only meaningful in the
     * availability-aware catalog (`?availableDate=…`); the native search SQL
     * has no slot column, so it falls through to the default candidate ordering
     * there and the real ranking is applied in-memory after slot computation.
     * Without an `availableDate` it degrades to [DEFAULT].
     */
    EARLIEST_AVAILABLE,
}
