package ai.platon.pulsar.rest.api.controller

import ai.platon.pulsar.agentic.context.AgenticContext
import ai.platon.pulsar.common.config.AppConstants
import com.codahale.metrics.SharedMetricRegistries
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The CDP transport counts undecodable events in its own Codahale registry, which
 * [MetricsSystem.reg] — the registry behind `/api/doctor/metrics` — does not contain. The doctor
 * must merge that registry, otherwise an operator cannot read the dropped-event count at all
 * (issue #664 / I2-C).
 */
class DoctorControllerMetricsTest {

    @Test
    fun `transport counters are visible in the doctor metrics view`() {
        val transport = SharedMetricRegistries.getOrCreate(AppConstants.DEFAULT_METRICS_NAME)
        val name = "c.i.BasicDevTools.test.dropped_events"
        transport.counter(name).inc(3)
        try {
            val controller = DoctorController(mock<AgenticContext>())

            val metrics = controller.metrics("BasicDevTools")
            @Suppress("UNCHECKED_CAST")
            val counters = metrics["counters"] as Map<String, Long>

            assertTrue(counters.containsKey(name), "the transport counter must be listed: ${counters.keys}")
            assertEquals(3L, counters[name])
        } finally {
            transport.remove(name)
        }
    }
}
