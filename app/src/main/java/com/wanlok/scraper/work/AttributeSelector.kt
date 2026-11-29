package com.wanlok.scraper.work

/**
 * A CSS selector that may end with `@name`, to read the attribute `name` of the matched element
 * instead of its text. [css] is the selector without that ending, and [attribute] is the name, or
 * null if the selector had none.
 *
 * `@` is not valid in a CSS selector outside quotes and `[...]`, so no selector changes meaning.
 * Only an ending of `@` and a name is taken, so `a[title="x@y"]` is left as it is.
 */
data class AttributeSelector(val css: String, val attribute: String?) {
    companion object {
        private val ENDING = Regex("""^(.*?)\s*@([A-Za-z_][A-Za-z0-9_:-]*)$""")

        fun parse(selector: String): AttributeSelector {
            val match = ENDING.matchEntire(selector.trim()) ?: return AttributeSelector(selector.trim(), null)
            return AttributeSelector(match.groupValues[1], match.groupValues[2])
        }
    }
}
