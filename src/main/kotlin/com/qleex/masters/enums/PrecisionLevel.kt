package com.qleex.masters.enums

/**
 * How precise the coordinates of a Location are allowed to be when served
 * to a given viewer. Mirror of `PrecisionLevel` in qleex-web.
 *
 * Write path (master edits profile):
 * - EXACT — user confirmed exact address + pin; the default for salon
 *   masters and studios.
 * - GENERALIZED — default for private INDIVIDUAL masters without salon;
 *   public catalog responses snap coords to a 300m grid. Exact address
 *   becomes visible only to clients with a confirmed booking.
 * - AREA — district / metro only; no precise coords stored or shown.
 * - NONE — address text only, no coordinates.
 *
 * Read path (search projection) enforces this on serialization — see the
 * Phase 5 privacy layer.
 */
enum class PrecisionLevel {
    EXACT,
    GENERALIZED,
    AREA,
    NONE,
}
