package com.sparouting.runtime.evaluation

/**
 * Turns a request saved through `AccessDecision.Denied(saveRequest = true)` back into a URL.
 * [RouteRequestEvaluator.resolveSavedRequest] is the implementation; adapters expose it
 * through this type so applications do not need the evaluator itself.
 */
fun interface SavedRequestResolver {
  /** Returns the URL of a registered route, or null when [value] does not name one with valid parameters. */
  fun resolve(value: String?): String?
}
