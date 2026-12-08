package ai.platon.pulsar.images.config

import ai.platon.pulsar.agentic.model.ToolSpec
import ai.platon.pulsar.agentic.tools.builtin.AbstractToolExecutor
import ai.platon.pulsar.core.api.WebDriver
import ai.platon.pulsar.core.api.WebPage
import ai.platon.pulsar.skeleton.event.WebPageWebDriverEventHandler
import kotlin.reflect.KClass

/**
 * Wiring-time stand-ins for the image plugin's beans.
 *
 * `ImageDetector` / `ImageDownloader` / `OkHttpClient` cost ~200 ms to build
 * (class loading, TLS setup, config reads), and [ImageAutoConfiguration] used to
 * build them inside `getToolExecutors()` / `configureBrowseHandlers()` — i.e.
 * during plugin wiring, before `ApplicationReady`, so every cold start paid for
 * a tool most commands never use.
 *
 * Both wrappers keep the mount points working immediately (the executor is
 * registered, the browse handler is in the chain) and resolve the real bean on
 * first use only. Resolution is once, and a failure surfaces on the call that
 * needs images instead of being swallowed as a wiring warning.
 */
class LazyImageToolExecutor(
    delegateProvider: () -> AbstractToolExecutor,
) : AbstractToolExecutor() {

    private val delegate: AbstractToolExecutor by lazy(delegateProvider)

    /** Must match [ai.platon.pulsar.images.tools.ImageToolExecutor.domain]. */
    override val domain = "image"

    override val receiverClass: KClass<*> = WebDriver::class

    override fun getToolSpecs(): Map<String, ToolSpec> = delegate.getToolSpecs()

    override fun help(): String = delegate.help()

    override fun help(method: String): String = delegate.help(method)

    override suspend fun callFunctionOn(
        domain: String,
        functionName: String,
        args: Map<String, Any?>,
        receiver: Any,
    ): Any? = delegate.callFunctionOn(domain, functionName, args, receiver)
}

/**
 * Deferred [ImageBrowseEventHandler] wrapper; see [LazyImageToolExecutor].
 */
class LazyImageBrowseEventHandler(
    delegateProvider: () -> WebPageWebDriverEventHandler,
) : WebPageWebDriverEventHandler() {

    private val delegate: WebPageWebDriverEventHandler by lazy(delegateProvider)

    override suspend fun invoke(page: WebPage, driver: WebDriver): Any? {
        return delegate.invoke(page, driver)
    }
}
