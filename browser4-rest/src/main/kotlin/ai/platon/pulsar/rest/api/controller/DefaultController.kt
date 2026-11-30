package ai.platon.pulsar.rest.api.controller

import ai.platon.pulsar.skeleton.session.PulsarSession
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.CrossOrigin
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/**
 * Root-level endpoints, including the health check probe.
 */
@RestController
@CrossOrigin
@RequestMapping("/")
class DefaultController(
    val session: PulsarSession
) {
    @GetMapping("health")
    fun health(): Map<String, String> {
        return if (session.context.isActive) {
            mapOf("status" to "healthy")
        } else {
            mapOf("status" to "unhealthy")
        }
    }

    @GetMapping("status")
    fun statusPanel(): ResponseEntity<Unit> {
        // @RestController: a String return value is the response body, NOT a view name, and the
        // "redirect:" prefix is never interpreted. Return a real HTTP redirect here so the browser
        // actually follows it to the static status panel.
        return redirectTo("/status.html")
    }

    /**
     * `/` → the agent console page.
     *
     * The root lands on the agent console so users visiting the server URL
     * directly see the web UI instead of an empty directory listing or 404.
     * Any query string (e.g. `?session=…`) is forwarded.
     */
    @GetMapping
    fun root(request: HttpServletRequest): ResponseEntity<Unit> {
        return redirectTo("/agent.html", request.queryString)
    }

    /**
     * `/agent` → the agent console page.
     *
     * Short route so a terminal user who only saw the `agent` prefix does not
     * have to remember the `.html` suffix. Query string is forwarded.
     */
    @GetMapping("agent")
    fun agentConsole(request: HttpServletRequest): ResponseEntity<Unit> {
        return redirectTo("/agent.html", request.queryString)
    }

    /**
     * `/showcase` → the case study showcase page.
     *
     * Short route so a terminal user does not have to remember the `.html` suffix.
     */
    @GetMapping("showcase")
    fun showcasePage(request: HttpServletRequest): ResponseEntity<Unit> {
        return redirectTo("/showcase.html", request.queryString)
    }

    private fun redirectTo(location: String, query: String? = null): ResponseEntity<Unit> {
        val target = if (query.isNullOrEmpty()) location else "$location?$query"
        return ResponseEntity.status(HttpStatus.FOUND)
            .location(URI.create(target))
            .build()
    }
}
