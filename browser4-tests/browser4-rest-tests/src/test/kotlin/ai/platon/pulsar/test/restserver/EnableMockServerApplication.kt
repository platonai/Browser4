package ai.platon.pulsar.test.restserver

import ai.platon.pulsar.boot.autoconfigure.test.PulsarTestContextInitializer
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.test.context.ContextConfiguration

/**
 * Test-only Spring Boot application that serves the mock-site controllers on the test server.
 *
 * Kept **outside** `ai.platon.pulsar.rest` on purpose: it is a `@SpringBootApplication`, hence a
 * component-scan candidate, and living under the production package meant every REST test
 * context picked it up and inherited its scan of `ai.platon.pulsar.test.server`. That registered
 * `MockSiteController`, whose `GET /` then collided with `DefaultController#root()`
 * ("Ambiguous mapping"). Tests that need the mock site name this class explicitly:
 * `@SpringBootTest(classes = [EnableMockServerApplication::class])`.
 */
@SpringBootApplication(
    scanBasePackages = [
        "ai.platon.pulsar.boot.autoconfigure",
        "ai.platon.pulsar.test.server"
    ]
)
@ContextConfiguration(initializers = [PulsarTestContextInitializer::class])
class EnableMockServerApplication
