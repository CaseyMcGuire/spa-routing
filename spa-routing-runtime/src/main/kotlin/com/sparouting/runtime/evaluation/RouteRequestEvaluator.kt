package com.sparouting.runtime.evaluation

import com.sparouting.contract.AccessDecision
import com.sparouting.contract.RouteAccessContext
import com.sparouting.contract.RouteManifest
import com.sparouting.contract.RouteRequest
import com.sparouting.contract.RouteTarget
import com.sparouting.contract.SinglePageApplicationConfig
import com.sparouting.runtime.config.SinglePageApplicationRouteRegistration
import com.sparouting.runtime.config.SinglePageApplicationRouteRegistry
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Validates requests, evaluates access, and resolves denial destinations for pages and client navigation.
 * Builds and validates registrations from [configs] once during construction.
 * HTTP response mapping belongs to the framework adapter.
 */
class RouteRequestEvaluator(
  configs: List<SinglePageApplicationConfig>,
  private val failureHandler: RouteFailureHandler
) {
  private val routeRegistry = SinglePageApplicationRouteRegistry(configs)

  /** Validate and evaluate a target route using headers from the page or navigation-check request. */
  fun evaluate(request: RouteRequest): RouteResult {
    val match = routeRegistry.findByApplicationAndRouteId(
      applicationId = request.applicationId,
      routeId = request.routeId
    ) ?: return failureHandler.unknownRoute(request).let { failure ->
      RouteResult.UnknownRoute(destination = resolveDestination(failure, request))
    }

    if (
      !match.route.hasValidParameterValues(request.pathParameters) ||
      !match.route.hasValidQueryStringValues(request.queryString)
    ) {
      val failure = failureHandler.invalidRequest(request)
      return RouteResult.InvalidRequest(destination = resolveDestination(failure, request))
    }

    return when (val decision = evaluateAccess(match, request)) {
      AccessDecision.Allowed -> RouteResult.Allowed
      is AccessDecision.Denied -> RouteResult.Denied(
        destination = resolveDestination(decision, request)
      )
    }
  }

  /**
   * Turns a request saved through [AccessDecision.Denied.saveRequest] back into a URL.
   *
   * [value] is untrusted: it has travelled through the browser. Returns null unless it names a
   * registered route with valid path and declared query values, so the result is always the
   * site-relative URL of a registered route. Access is not checked here; it is checked as usual
   * when the visitor requests the returned URL.
   */
  fun resolveSavedRequest(value: String?): String? {
    val target = parseSavedRequest(value ?: return null) ?: return null
    val route = routeRegistry.findByApplicationAndRouteId(target.applicationId, target.routeId)?.route
      ?: return null

    if (
      !route.hasValidParameterValues(target.parameters) ||
      !route.hasValidQueryStringValues(target.queryString) ||
      // Empty and dot segments would let the browser resolve the URL to a different path or host.
      target.parameters.values.any { it.isEmpty() || it == "." || it == ".." }
    ) {
      return null
    }

    return route.resolveUrl(target)
  }

  private fun evaluateAccess(
    registration: SinglePageApplicationRouteRegistration,
    request: RouteRequest
  ): AccessDecision {
    val applicationDecision = registration.applicationAccessHandler.evaluate(request)
    if (applicationDecision != AccessDecision.Allowed) {
      return applicationDecision
    }

    val handler = registration.routeAccessHandler ?: return AccessDecision.Allowed
    return handler.evaluateRequest(
      RouteAccessContext(
        method = "GET",
        path = registration.route.resolvePath(request.pathParameters),
        pathParameters = request.pathParameters,
        queryString = request.queryString,
        headers = request.headers
      )
    )
  }

  private fun resolveDestination(denial: AccessDecision.Denied, request: RouteRequest): String {
    val target = if (denial.saveRequest) denial.destination.withSavedRequest(request) else denial.destination
    val match = routeRegistry.findByApplicationAndRouteId(target.applicationId, target.routeId)
      ?: throw IllegalStateException("Unknown SPA route target: ${target.applicationId}:${target.routeId}")

    require(match.route.hasValidParameterValues(target.parameters)) {
      "Invalid parameters for SPA route target ${target.applicationId}:${target.routeId}"
    }

    return match.route.resolveUrl(target)
  }

  private fun RouteTarget.withSavedRequest(request: RouteRequest): RouteTarget {
    require(SAVED_REQUEST_PARAMETER !in queryString) {
      "SPA route target $applicationId:$routeId already sets the $SAVED_REQUEST_PARAMETER query parameter"
    }
    return copy(queryString = queryString + (SAVED_REQUEST_PARAMETER to listOf(request.toSavedRequest())))
  }

  private fun RouteManifest.resolveUrl(target: RouteTarget): String {
    val path = resolvePath(target.parameters.mapValues { (_, value) -> encodePathSegment(value) })
    val query = resolveQueryString(target.queryString)
    return if (query.isEmpty()) path else "$path?$query"
  }

  /** Keeps a path value inside its own segment; matches the generated client's encodeURIComponent. */
  private fun encodePathSegment(value: String): String {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
  }

  companion object {
    /** Query parameter that carries the refused request on a denial destination. */
    const val SAVED_REQUEST_PARAMETER = "returnTo"
  }
}
