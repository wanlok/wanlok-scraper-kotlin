package com.wanlok.scraper.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AttributeSelectorTest {
    @Test
    fun `a selector without an ending has no attribute`() {
        val parsed = AttributeSelector.parse("div.card > a")
        assertEquals("div.card > a", parsed.css)
        assertNull(parsed.attribute)
    }

    @Test
    fun `an ending of at and a name is split off`() {
        val parsed = AttributeSelector.parse("a.link@href")
        assertEquals("a.link", parsed.css)
        assertEquals("href", parsed.attribute)
    }

    @Test
    fun `spaces before the ending are dropped`() {
        val parsed = AttributeSelector.parse("img.photo @data-src")
        assertEquals("img.photo", parsed.css)
        assertEquals("data-src", parsed.attribute)
    }

    @Test
    fun `an at sign inside an attribute selector is left alone`() {
        val parsed = AttributeSelector.parse("a[href\$=\"@x\"]")
        assertEquals("a[href\$=\"@x\"]", parsed.css)
        assertNull(parsed.attribute)
    }

    @Test
    fun `a selector that is only an ending has an empty css`() {
        val parsed = AttributeSelector.parse("@href")
        assertEquals("", parsed.css)
        assertEquals("href", parsed.attribute)
    }
}
