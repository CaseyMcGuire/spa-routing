package com.sparouting.contract

/** Whether navigation may proceed after an application-level or route-level access check. */
sealed interface AccessDecision {
  data object Allowed : AccessDecision

  /** Denies the requested navigation and supplies an alternative destination. */
  data class Denied @JvmOverloads constructor(
    val destination: RouteTarget,
    /**
     * Asks the runtime to carry the refused request on the destination URL, so the application
     * can later send the visitor back to it. The runtime only carries and validates the value.
     */
    val saveRequest: Boolean = false
  ) : AccessDecision
}
