package com.wanlok.scraper.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DataSelectorTest {
    private fun parse(json: String): DataSelector = DataSelector.fromJson(JSONObject(json))

    private fun errorOf(json: String): String {
        try {
            parse(json)
        } catch (e: IllegalArgumentException) {
            return e.message.orEmpty()
        }
        fail("expected an error")
        return ""
    }

    @Test
    fun `a field can be a plain selector`() {
        val selector = parse("""{ "div.card": { "name": "h6", "link": "@href" } }""") as DataSelector.Fields
        assertEquals(FieldSelector.Plain("h6"), selector.fields["name"])
        assertEquals(FieldSelector.Plain("@href"), selector.fields["link"])
    }

    @Test
    fun `a field can browse a link and select on the page it leads to`() {
        val selector = parse(
            """{ "#id a": { "href": "@href", "image": { "/browse": "@href", "/select": "img@src" } } }"""
        ) as DataSelector.Fields
        assertEquals(FieldSelector.Browse("@href", "img@src"), selector.fields["image"])
        assertEquals(FieldSelector.Plain("@href"), selector.fields["href"])
    }

    @Test
    fun `a field named browse or select is still a plain field`() {
        val selector = parse("""{ "li": { "browse": "a", "select": "p" } }""") as DataSelector.Fields
        assertEquals(FieldSelector.Plain("a"), selector.fields["browse"])
        assertEquals(FieldSelector.Plain("p"), selector.fields["select"])
    }

    @Test
    fun `the json is the same after reading it`() {
        val text = """{ "#id a": { "href": "@href", "image": { "/browse": "@href", "/select": "img@src" } } }"""
        val selector = parse(text)
        val again = DataSelector.fromJson(selector.toJson())
        assertEquals(selector, again)
        val image = ((selector.toJson() as JSONObject).getJSONObject("#id a")).getJSONObject("image")
        assertEquals("@href", image.getString("/browse"))
        assertEquals("img@src", image.getString("/select"))
    }

    @Test
    fun `an object field needs exactly browse and select`() {
        assertTrue(errorOf("""{ "li": { "image": { "/browse": "@href" } } }""").contains("exactly the keys"))
        assertTrue(errorOf("""{ "li": { "image": { "/select": "img@src" } } }""").contains("exactly the keys"))
        assertTrue(
            errorOf("""{ "li": { "image": { "/browse": "@href", "/select": "img", "x": "y" } } }""")
                .contains("exactly the keys")
        )
    }

    @Test
    fun `browse and select must be non blank strings`() {
        assertTrue(errorOf("""{ "li": { "image": { "/browse": " ", "/select": "img" } } }""").contains("/browse"))
        assertTrue(errorOf("""{ "li": { "image": { "/browse": "@href", "/select": 5 } } }""").contains("/select"))
    }

    @Test
    fun `select cannot itself be an object`() {
        val error = errorOf(
            """{ "li": { "image": { "/browse": "@href", "/select": { "/browse": "a", "/select": "b" } } } }"""
        )
        assertTrue(error.contains("/select"))
    }

    @Test
    fun `a field that is not a string or an object is an error`() {
        assertTrue(errorOf("""{ "li": { "name": 5 } }""").contains("name"))
        assertTrue(errorOf("""{ "li": { "name": " " } }""").contains("name"))
    }

    @Test
    fun `a string data selector has no browse`() {
        assertEquals(DataSelector.Text("p.name"), DataSelector.fromJson("p.name"))
    }
}
