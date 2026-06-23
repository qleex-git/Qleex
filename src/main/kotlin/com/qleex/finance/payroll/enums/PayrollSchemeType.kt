package com.qleex.finance.payroll.enums

/**
 * How a salon staff member's earnings are computed (stored as TEXT + CHECK). The two beauty-salon
 * staples ship first; profit-share (% after per-staff COGS) waits on staff-keyed material consumption.
 */
enum class PayrollSchemeType {
    /** Commission: a percentage (basis points) of the realized service revenue the staff generated. */
    PERCENT_OF_REVENUE,

    /** Flat salary for the statement period (revenue-independent). */
    SALARY,
}
