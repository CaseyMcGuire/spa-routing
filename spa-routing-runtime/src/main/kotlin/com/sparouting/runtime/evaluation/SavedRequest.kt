package com.sparouting.runtime.evaluation

import com.sparouting.contract.RouteRequest
import com.sparouting.contract.RouteTarget
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private const val APPLICATION_ID = "applicationId"
private const val ROUTE_ID = "routeId"
private const val PATH_PARAMETER_PREFIX = "parameters."
private const val QUERY_STRING_PREFIX = "queryString."

/**
 * Serializes the route identity and values of a refused request, without its headers.
 * Uses the same field names as the navigation-check endpoint's query string.
 */
internal fun RouteRequest.toSavedRequest(): String {
  val fields = buildList {
    add(APPLICATION_ID to applicationId)
    add(ROUTE_ID to routeId)
    pathParameters.forEach { (name, value) -> add(PATH_PARAMETER_PREFIX + name to value) }
    queryString.forEach { (name, values) -> values.forEach { add(QUERY_STRING_PREFIX + name to it) } }
  }
  return fields.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }
}

/**
 * Parses a saved request that has travelled through the browser. Returns null for anything
 * other than the exact format written by [toSavedRequest]; the result is still unvalidated.
 */
internal fun parseSavedRequest(value: String): RouteTarget? {
  var applicationId: String? = null
  var routeId: String? = null
  val pathParameters = linkedMapOf<String, String>()
  val queryString = linkedMapOf<String, MutableList<String>>()

  for (field in value.split('&')) {
    val separator = field.indexOf('=')
    if (separator < 0) return null
    val name = decode(field.substring(0, separator)) ?: return null
    val fieldValue = decode(field.substring(separator + 1)) ?: return null
    when {
      name == APPLICATION_ID -> {
        if (applicationId != null) return null
        applicationId = fieldValue
      }
      name == ROUTE_ID -> {
        if (routeId != null) return null
        routeId = fieldValue
      }
      name.startsWith(PATH_PARAMETER_PREFIX) -> {
        if (pathParameters.put(name.removePrefix(PATH_PARAMETER_PREFIX), fieldValue) != null) return null
      }
      name.startsWith(QUERY_STRING_PREFIX) -> {
        queryString.getOrPut(name.removePrefix(QUERY_STRING_PREFIX)) { mutableListOf() }.add(fieldValue)
      }
      else -> return null
    }
  }

  return RouteTarget(
    applicationId = applicationId ?: return null,
    routeId = routeId ?: return null,
    parameters = pathParameters,
    queryString = queryString
  )
}

private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

private fun decode(value: String): String? {
  return try {
    URLDecoder.decode(value, StandardCharsets.UTF_8)
  } catch (_: IllegalArgumentException) {
    null
  }
}
