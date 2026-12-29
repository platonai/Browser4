package ai.platon.pulsar.test.server.fixture

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody

/**
 * Serves a page whose HTML volume is chosen by the caller (`?kb=`), so a measurement can
 * plot a per-page cost (capture, settle, capture-driven feature computation) against
 * document size without depending on a real site.
 *
 * The body is deterministic: a fixed header that carries `#productTitle` for the parser and
 * quality gates, then constant-length rows repeated until the requested volume is reached.
 * Nothing external is referenced, so the load event depends on the document alone, and the
 * same URL always produces the same bytes (reproducible between engines and runs).
 */
@Controller
class SizeFixtureController {

    companion object {
        /** Upper bound per request: 4 MiB is far above any fixture we measure. */
        const val MAX_KB = 4096

        private const val ROW = """<div class="row"><span class="k">sku</span><span class="v">SKU-000000</span></div>"""
    }

    @GetMapping("/generated/size", produces = [MediaType.TEXT_HTML_VALUE])
    @ResponseBody
    fun page(@RequestParam(name = "kb", defaultValue = "100") kb: Int): ResponseEntity<String> {
        val requested = kb.coerceIn(1, MAX_KB)
        val target = requested * 1024
        val head = """<!doctype html><html lang="en"><head><meta charset="UTF-8">""" +
                """<title>Size fixture ${requested}KB</title></head><body>""" +
                """<h1 id="productTitle">size-${requested}kb</h1>"""
        val tail = """</body></html>"""

        val body = StringBuilder(target + ROW.length + head.length + tail.length)
        body.append(head)
        while (body.length + tail.length + ROW.length <= target) {
            body.append(ROW)
        }
        body.append(tail)

        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(body.toString())
    }
}
