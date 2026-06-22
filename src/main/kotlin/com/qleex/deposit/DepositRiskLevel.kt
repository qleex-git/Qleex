package com.qleex.deposit

/**
 * Feature #1 «Депозит по риску» — client RELIABILITY risk for the deposit engine.
 *
 * Deliberately SEPARATE from [com.qleex.clientnotes.enums.ClientRiskLevel]: that one is LAPSE risk
 * («won't return» → win-back action), this one is FLAKE risk («will no-show / late-cancel» → take a
 * deposit). Opposite product actions, so they must not be conflated.
 *
 * LOW = trusted/proven → no deposit · MEDIUM = some flake history or cold-start → moderate deposit ·
 * HIGH = repeated flaking → higher deposit.
 */
enum class DepositRiskLevel { LOW, MEDIUM, HIGH }
