package com.sparouting.runtime.evaluation

import com.sparouting.contract.AccessDecision
import com.sparouting.contract.Route
import com.sparouting.contract.RouteAccessContext
import com.sparouting.contract.RouteAccessHandler
import com.sparouting.contract.RouteManifest
import com.sparouting.contract.RouteParameter
import com.sparouting.contract.RouteRequest
import com.sparouting.contract.RouteTarget
import com.sparouting.runtime.testsupport.TestSinglePageApplicationConfig
import com.sparouting.runtime.testsupport.applicationAccessHandler
import com.sparouting.runtime.testsupport.routeAccessHandlers
import com.sparouting.runtime.testsupport.testEvaluator
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SavedRequestTest {
  private val login = RouteTarget(applicationId = "auth", routeId = "Login")
  private val authConfig = TestSinglePageApplicationConfig(
    id = "auth",
    routes = listOf(RouteManifest("/login", "Login"))
  )
  private val routes = listOf(
    RouteManifest(
      path = "/admin/posts/{postId}/edit",
      id = "EditPost",
      queryString = listOf(RouteParameter("tab"), RouteParameter("tag").optional().repeated()),
      hasAccessHandler = true
    ),
    RouteManifest("/{slug}", "Page", hasAccessHandler = true)
  )
  private val refused = RouteRequest(
    applicationId = "admin",
    routeId = "EditPost",
    pathParameters = mapOf("postId" to "42"),
    queryString = mapOf("tab" to listOf("history & more"), "tag" to listOf("a", "b"), "utm" to listOf("x")),
    headers = mapOf("Cookie" to listOf("secret"))
  )
  private val refusedUrl = "/admin/posts/42/edit?tab=history+%26+more&tag=a&tag=b&utm=x"

  @Test
  fun `application and route denials save the refused request the same way`() {
    val denial = AccessDecision.Denied(destination = login, saveRequest = true)
    val byApplication = evaluator(application = { denial })
    val byRoute = evaluator(route = { denial })

    val destinations = listOf(byApplication, byRoute).map { evaluator ->
      val result = evaluator.evaluate(refused) as RouteResult.Denied
      assertEquals(refusedUrl, evaluator.resolveSavedRequest(savedRequestValue(result.destination)))
      result.destination
    }

    assertEquals(destinations[0], destinations[1])
    assertEquals(false, destinations[0].contains("secret"))
  }

  @Test
  fun `a denial does not save the request unless asked`() {
    val result = evaluator(application = { AccessDecision.Denied(destination = login) }).evaluate(refused)

    assertEquals(RouteResult.Denied(destination = "/login"), result)
  }

  @Test
  fun `the destination keeps its own query string alongside the saved request`() {
    val target = login.copy(queryString = mapOf("reason" to listOf("expired")))
    val evaluator = evaluator(application = { AccessDecision.Denied(target, saveRequest = true) })

    val destination = (evaluator.evaluate(refused) as RouteResult.Denied).destination

    assertEquals(true, destination.startsWith("/login?reason=expired&returnTo="))
    assertEquals(refusedUrl, evaluator.resolveSavedRequest(savedRequestValue(destination)))
  }

  @Test
  fun `a destination that already sets the returnTo parameter is rejected`() {
    val target = login.copy(queryString = mapOf("returnTo" to listOf("/elsewhere")))
    val evaluator = evaluator(application = { AccessDecision.Denied(target, saveRequest = true) })

    assertFailsWith<IllegalArgumentException> { evaluator.evaluate(refused) }
  }

  @Test
  fun `tampered values resolve to nothing`() {
    val evaluator = evaluator()
    val tampered = listOf(
      null,
      "",
      "garbage",
      "https://evil.example/",
      "//evil.example",
      "/admin/posts/42/edit?tab=history",
      "applicationId=admin&routeId=EditPost&parameters.postId=42&queryString.tab=x&next=https://evil.example",
      "applicationId=admin&applicationId=auth&routeId=Login",
      "applicationId=admin&routeId=EditPost&parameters.postId=42&parameters.postId=43&queryString.tab=x",
      "applicationId=admin&routeId=EditPost&parameters.postId=%ZZ&queryString.tab=x",
      "routeId=EditPost&parameters.postId=42&queryString.tab=x"
    )

    for (value in tampered) {
      assertNull(evaluator.resolveSavedRequest(value), "Expected no URL for $value")
    }
  }

  @Test
  fun `tampered path values cannot leave the registered route`() {
    val evaluator = evaluator()

    assertEquals(
      "/%2F%2Fevil.example%2F%3Fa%23b%5C%20c",
      evaluator.resolveSavedRequest("applicationId=admin&routeId=Page&parameters.slug=%2F%2Fevil.example%2F%3Fa%23b%5C+c")
    )
    for (slug in listOf("", ".", "..")) {
      assertNull(evaluator.resolveSavedRequest("applicationId=admin&routeId=Page&parameters.slug=$slug"))
    }
  }

  @Test
  fun `unknown applications and routes resolve to nothing`() {
    val evaluator = evaluator()

    assertNull(evaluator.resolveSavedRequest("applicationId=missing&routeId=EditPost&parameters.postId=42&queryString.tab=x"))
    assertNull(evaluator.resolveSavedRequest("applicationId=admin&routeId=Missing"))
  }

  @Test
  fun `invalid path and query parameters resolve to nothing`() {
    val evaluator = evaluator()
    val invalid = listOf(
      "applicationId=admin&routeId=EditPost&queryString.tab=x",
      "applicationId=admin&routeId=EditPost&parameters.postId=42&parameters.other=1&queryString.tab=x",
      "applicationId=admin&routeId=EditPost&parameters.postId=42",
      "applicationId=admin&routeId=EditPost&parameters.postId=42&queryString.tab=x&queryString.tab=y"
    )

    for (value in invalid) {
      assertNull(evaluator.resolveSavedRequest(value), "Expected no URL for $value")
    }
  }

  @Test
  fun `resolving a saved request does not run access handlers`() {
    val evaluator = evaluator(application = { error("Access must not be evaluated") })

    assertEquals(
      "/admin/posts/42/edit?tab=x",
      evaluator.resolveSavedRequest("applicationId=admin&routeId=EditPost&parameters.postId=42&queryString.tab=x")
    )
  }

  private fun savedRequestValue(destination: String): String {
    val value = destination.substringAfter("${RouteRequestEvaluator.SAVED_REQUEST_PARAMETER}=").substringBefore('&')
    return URLDecoder.decode(value, StandardCharsets.UTF_8)
  }

  private fun evaluator(
    application: (RouteRequest) -> AccessDecision = { AccessDecision.Allowed },
    route: (RouteAccessContext) -> AccessDecision = { AccessDecision.Allowed }
  ): RouteRequestEvaluator {
    val handlers = routes.map { manifest ->
      object : RouteAccessHandler<RouteAccessContext>(Route("admin", manifest.id)) {
        override fun createRequest(context: RouteAccessContext): RouteAccessContext = context
        override fun evaluate(request: RouteAccessContext): AccessDecision = route(request)
      }
    }
    val config = TestSinglePageApplicationConfig(
      id = "admin",
      routes = routes,
      applicationAccessHandler = applicationAccessHandler(application),
      routeAccessHandlers = routeAccessHandlers(*handlers.toTypedArray())
    )
    return testEvaluator(listOf(config, authConfig))
  }
}
