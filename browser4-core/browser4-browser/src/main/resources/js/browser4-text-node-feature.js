/**
 * Browser4 runtime patch: text-node visual-information (tvN) calculation.
 *
 * The pinned base library predates the text-node box fix: its `tail()` read the
 * child text nodes' `__pulsar_nodeExt` after the children had already deleted it,
 * so every `tvN` was dropped. This patch is inserted into the injected isolated
 * world runtime by `Browser4RuntimePatch` (inside the runtime IIFE, so it shares
 * the base runtime's lexical scope) until a base release carrying the fix is
 * available.
 *
 * Contract:
 * - every text element gets its `tvN` computed and saved; the default budget is
 *   0 (unlimited)
 * - the tvN budget and `tvt` truncation feature stays configurable
 * - `TEXT_NODE_RECT=range` measures the text node's own Range line-box union
 *   and falls back to the parent box when no line box exists
 */
(function() {
    "use strict";

    if (!__pulsar_utils__ || !__pulsar_NodeFeatureCalculator) {
        throw new Error("Browser4 text-node feature patch requires the injected runtime");
    }
    if (__pulsar_utils__.__browser4_text_node_feature_patched__) {
        return;
    }

    // 1. Range measurement helper from the base fix.
    if (typeof __pulsar_utils__.getTextNodeDocumentRect !== "function") {
        __pulsar_utils__.getTextNodeDocumentRect = function(node) {
            if (!node || node.nodeType !== Node.TEXT_NODE) {
                return null;
            }

            // Align with getTextNodeClientRect(): whitespace-only text produces no box.
            if (this.getTextContent(node).length === 0) {
                return false;
            }

            let left = Infinity, top = Infinity, right = -Infinity, bottom = -Infinity;
            try {
                const range = document.createRange();
                range.selectNodeContents(node);
                const rects = range.getClientRects();
                for (let i = 0; i < rects.length; ++i) {
                    const r = rects[i];
                    if (r.width > 0 && r.height > 0) {
                        left = Math.min(left, r.left);
                        top = Math.min(top, r.top);
                        right = Math.max(right, r.right);
                        bottom = Math.max(bottom, r.bottom);
                    }
                }
            } catch (e) {
                // An incomplete Range implementation must not break the whole capture.
                return false;
            }

            if (right <= left || bottom <= top) {
                return false;
            }

            const scrollX = window.scrollX || window.pageXOffset || 0;
            const scrollY = window.scrollY || window.pageYOffset || 0;

            return new DOMRect(left + scrollX, top + scrollY, right - left, bottom - top);
        };
    }

    // 2. Runtime config defaults missing from the pinned base loader.
    var config = __pulsar_utils__.getConfig();
    if (config) {
        if (config.ATTR_TEXT_NODE_VI_TRUNCATED === undefined) {
            config.ATTR_TEXT_NODE_VI_TRUNCATED = "tvt";
        }
        if (config.TEXT_NODE_RECT === undefined) {
            config.TEXT_NODE_RECT = "parent";
        }
        if (config.TEXT_NODE_RECT_MAX_PER_ELEMENT === undefined) {
            config.TEXT_NODE_RECT_MAX_PER_ELEMENT = 0;
        }
        if (config.TEXT_NODE_RECT_MAX_TOTAL === undefined) {
            config.TEXT_NODE_RECT_MAX_TOTAL = 0;
        }
        if (config.TEXT_NODE_RECT_SKIP_WHITESPACE === undefined) {
            config.TEXT_NODE_RECT_SKIP_WHITESPACE = true;
        }
    }

    function readTextNodeRectBudget(value, defaultValue) {
        let budget = Number(value);
        return Number.isFinite(budget) && budget >= 0 ? Math.floor(budget) : defaultValue;
    }

    function preservesWhitespace(parent) {
        let parentExt = parent.__pulsar_nodeExt;
        let whiteSpace = parentExt && parentExt.styles ? parentExt.styles["white-space"] : null;
        if (!whiteSpace) {
            whiteSpace = window.getComputedStyle(parent).getPropertyValue("white-space");
        }
        return whiteSpace === "pre" || whiteSpace === "pre-wrap"
            || whiteSpace === "pre-line" || whiteSpace === "break-spaces";
    }

    function isFiniteCoordinate(value) {
        return typeof value === "number" && Number.isFinite(value);
    }

    function getDocumentBounds() {
        const docEl = document.documentElement;
        const body = document.body;
        const width = Math.max(
            docEl ? docEl.scrollWidth || 0 : 0,
            docEl ? docEl.clientWidth || 0 : 0,
            body ? body.scrollWidth || 0 : 0,
            window.innerWidth || 0
        );
        const height = Math.max(
            docEl ? docEl.scrollHeight || 0 : 0,
            docEl ? docEl.clientHeight || 0 : 0,
            body ? body.scrollHeight || 0 : 0,
            window.innerHeight || 0
        );
        return {width: width, height: height};
    }

    /**
     * Reject non-finite / non-positive boxes, clip to the document bounds, and
     * reject boxes that collapse to zero after clipping or rounding.
     */
    function sanitizeTextNodeRect(rect) {
        if (!rect
                || !isFiniteCoordinate(rect.left)
                || !isFiniteCoordinate(rect.top)
                || !isFiniteCoordinate(rect.width)
                || !isFiniteCoordinate(rect.height)) {
            return null;
        }

        let left = rect.left;
        let top = rect.top;
        let width = rect.width;
        let height = rect.height;
        if (width <= 0 || height <= 0) {
            return null;
        }

        const bounds = getDocumentBounds();
        if (bounds.width > 0 && bounds.height > 0) {
            const right = Math.min(left + width, bounds.width);
            const bottom = Math.min(top + height, bounds.height);
            left = Math.max(left, 0);
            top = Math.max(top, 0);
            width = right - left;
            height = bottom - top;
        }

        if (!(width > 0) || !(height > 0)) {
            return null;
        }
        if (Math.round(width) <= 0 || Math.round(height) <= 0) {
            return null;
        }

        return {left: left, top: top, width: width, height: height};
    }

    // 3. Text-node box calculation on the existing calculator prototype.
    __pulsar_NodeFeatureCalculator.prototype.grantTextNodeRect = function(node, config) {
        let parent = node.parentElement;
        if (!parent) {
            return false;
        }

        // Non-HTML elements are serialized through outerHTML and never carry tvN.
        if (parent.namespaceURI && parent.namespaceURI !== "http://www.w3.org/1999/xhtml") {
            return false;
        }

        // Collapsible whitespace would only repeat the parent box: skip it before it
        // can consume the budget. Preformatted whitespace still has layout.
        if (config.TEXT_NODE_RECT_SKIP_WHITESPACE !== false
                && __pulsar_utils__.getTextContent(node).length === 0
                && !preservesWhitespace(parent)) {
            return false;
        }

        let maxPerElement = readTextNodeRectBudget(config.TEXT_NODE_RECT_MAX_PER_ELEMENT, 0);
        let maxTotal = readTextNodeRectBudget(config.TEXT_NODE_RECT_MAX_TOTAL, 0);

        let counts = this._textNodeRectCounts;
        let budget = counts.get(parent);
        if (!budget) {
            budget = {count: 0};
            counts.set(parent, budget);
        }

        if ((maxPerElement > 0 && budget.count >= maxPerElement)
                || (maxTotal > 0 && this._textNodeRectTotal >= maxTotal)) {
            this.recordDroppedTextNodeRect(parent);
            return false;
        }

        ++budget.count;
        ++this._textNodeRectTotal;
        return true;
    };

    __pulsar_NodeFeatureCalculator.prototype.storeTextNodeRect = function(node, nodeExt, config) {
        let parent = node.parentElement;
        if (!parent) {
            return;
        }

        let rect = nodeExt.rect;
        if ((config.TEXT_NODE_RECT || "parent") === "range") {
            let rangeRect = __pulsar_utils__.getTextNodeDocumentRect(node);
            if (rangeRect) {
                rect = rangeRect;
            }
        }

        // Reject invalid / out-of-document boxes before formatting the tvN value.
        rect = sanitizeTextNodeRect(rect);
        if (!rect) {
            return;
        }

        // 'tv' is short for 'text node vision information'
        let tv = __pulsar_utils__.formatDOMRect(rect);
        if (!tv) {
            return;
        }

        let index = Array.prototype.indexOf.call(parent.childNodes, node);
        if (index < 0) {
            return;
        }

        let parentViData = __pulsar_utils__._viDataMap.get(parent) || {};
        // Each text child contributes one entry; keep the siblings already recorded.
        let rects = parentViData.textNodeRects ? parentViData.textNodeRects.slice() : [];
        rects[index] = tv;
        _storeViData(parent, {textNodeRects: rects});
    };

    __pulsar_NodeFeatureCalculator.prototype.recordDroppedTextNodeRect = function(parent) {
        let parentViData = __pulsar_utils__._viDataMap.get(parent) || {};
        let dropped = (parentViData.textNodeRectsDropped || 0) + 1;
        _storeViData(parent, {textNodeRectsDropped: dropped});
    };

    __pulsar_NodeFeatureCalculator.prototype.head = function(node, depth) {
        if (NodeOps.isIFrame(node)) {
            return;
        }

        if (!this._textNodeRectCounts) {
            this._textNodeRectCounts = new WeakMap();
        }
        if (typeof this._textNodeRectTotal !== "number") {
            this._textNodeRectTotal = 0;
        }

        ++this.sequence;

        node.__pulsar_nodeExt = new __pulsar_NodeExt(node, this.config);

        this.calcSelfIndicator(node, depth);

        if (NodeOps.isText(node)) {
            // Budget is granted in document order (head pass); the box is measured
            // later in the reverse tail pass only when a slot was granted.
            node.__pulsar_tvGranted = this.grantTextNodeRect(node, this.config);
        }
    };

    __pulsar_NodeFeatureCalculator.prototype.tail = function(node, depth) {
        if (NodeOps.isIFrame(node)) {
            return;
        }

        let config = this.config;
        let nodeExt = node.__pulsar_nodeExt;
        if (!nodeExt) {
            return;
        }

        if (NodeOps.isText(node)) {
            if (node.__pulsar_tvGranted) {
                this.storeTextNodeRect(node, nodeExt, config);
            }
            delete node.__pulsar_tvGranted;
        } else if (NodeOps.isElement(node)) {
            var viProps = {};

            if (config.ATTR_ELEMENT_NODE_DATA) {
                let data = nodeExt.formatDOMRect() + "|" + nodeExt.sequence + "|" + nodeExt.formatStyles();
                viProps.elementData = data;
            }

            viProps.vi = nodeExt.formatDOMRect();

            _storeViData(node, viProps);
        }

        if (this.debug > 0) {
            this.addDebugInfo(node);
        }

        delete node.__pulsar_nodeExt;
    };

    // 4. Serializer from the base fix, including the `tvt` truncation attribute.
    __pulsar_utils__.serializeAnnotatedHTML = function(root, metaLinks) {
        const utils = this;
        const viMap = this._viDataMap;
        const config = this.getConfig();
        const VOID = new Set([
            'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input',
            'link', 'meta', 'param', 'source', 'track', 'wbr'
        ]);

        function escAttr(s) {
            return String(s).replace(/[&"<>]/g, function(c) {
                return ({'&': '&amp;', '"': '&quot;', '<': '&lt;', '>': '&gt;'})[c];
            });
        }
        function escText(s) {
            return String(s).replace(/[&<>]/g, function(c) {
                return ({'&': '&amp;', '<': '&lt;', '>': '&gt;'})[c];
            });
        }

        var html = '';

        function serializeNode(node) {
            if (node.nodeType === Node.TEXT_NODE) {
                html += escText(node.textContent);
                return;
            }
            if (node.nodeType === Node.COMMENT_NODE) {
                html += '<!--' + node.textContent + '-->';
                return;
            }
            if (node.nodeType !== Node.ELEMENT_NODE) return;

            // For non-HTML namespaced elements (SVG, MathML, etc.), fall back to
            // native outerHTML which handles namespaces and case-sensitive tag names
            // correctly. vi data is never computed for these elements.
            if (node.namespaceURI && node.namespaceURI !== 'http://www.w3.org/1999/xhtml') {
                html += node.outerHTML;
                return;
            }

            var tag = node.tagName.toLowerCase();
            html += '<' + tag;

            // Emit existing attributes
            var attrs = node.attributes;
            var hasDataError = false;
            for (var i = 0; i < attrs.length; i++) {
                var attr = attrs[i];
                if (attr.name === 'data-error') {
                    hasDataError = true;
                }
                html += ' ' + attr.name + '="' + escAttr(attr.value) + '"';
            }

            // The annotation flag is serialization-only: compute() keeps it in memory,
            // so the live body never carries it.
            if (tag === 'body' && utils._computeDone && !hasDataError) {
                html += ' data-error="0"';
            }

            // Inject the vi/lz data from the WeakMap (no DOM mutation).
            var data = viMap ? viMap.get(node) : null;
            if (data) {
                if (data.lz) {
                    html += ' lz="' + escAttr(data.lz) + '"';
                }
                if (data.vi) {
                    html += ' ' + config.ATTR_ELEMENT_NODE_VI + '="' + data.vi + '"';
                }
                if (data.elementData) {
                    html += ' ' + config.ATTR_ELEMENT_NODE_DATA + '="' + data.elementData + '"';
                }
                if (data.hidden) {
                    html += ' ' + data.hidden.attrName + '="1"';
                }
                if (data.overflowHidden) {
                    html += ' ' + config.ATTR_OVERFLOW_HIDDEN + '="1"';
                }
                if (data.textNodeRects) {
                    for (var j = 0; j < data.textNodeRects.length; j++) {
                        var tv = data.textNodeRects[j];
                        if (tv) {
                            html += ' ' + config.ATTR_TEXT_NODE_VI + j + '="' + tv + '"';
                        }
                    }
                }
                if (data.textNodeRectsDropped) {
                    // How many text-node boxes the budget dropped; lets consumers
                    // distinguish truncation from zero-size/whitespace omissions.
                    html += ' ' + (config.ATTR_TEXT_NODE_VI_TRUNCATED || 'tvt')
                        + '="' + data.textNodeRectsDropped + '"';
                }
            }

            // Void elements have no children and no closing tag
            if (VOID.has(tag)) {
                html += '>';
                return;
            }

            html += '>';
            for (var child = node.firstChild; child; child = child.nextSibling) {
                serializeNode(child);
            }

            // Inject the annotation payload as serialization-only nodes.
            if (tag === 'body' && utils._computeDone) {
                if (utils._captureDataJson && !document.getElementById(config.SCRIPT_SECTION_ID)) {
                    html += '<script id="' + escAttr(config.SCRIPT_SECTION_ID) + '" type="text/javascript">'
                        + escText("\n;let __pulsar__Data = " + utils._captureDataJson + ";\n")
                        + '</script>';
                }
                var meta = utils._captureMeta;
                if (meta && !document.getElementById(config.META_INFORMATION_ID)) {
                    html += '<input type="hidden" id="' + escAttr(config.META_INFORMATION_ID) + '"'
                        + ' domain="' + escAttr(meta.domain) + '"'
                        + ' view-port="' + escAttr(meta['view-port']) + '"'
                        + ' date-time="' + escAttr(meta['date-time']) + '"'
                        + ' timestamp="' + escAttr(meta.timestamp) + '"'
                        + ' box-space="document"'
                        + '>';
                }
            }

            // Inject capture meta links into <head> during serialization.
            if (tag === 'head' && metaLinks) {
                var rels = Object.keys(metaLinks);
                for (var li = 0; li < rels.length; li++) {
                    var rel = rels[li];
                    var href = metaLinks[rel];
                    html += '<link rel="' + escAttr(rel) + '" href="' + escAttr(href) + '" />';
                }
            }

            html += '</' + tag + '>';
        }

        serializeNode(root || document.documentElement);
        return html;
    };

    __pulsar_utils__.__browser4_text_node_feature_patched__ = true;
})();
