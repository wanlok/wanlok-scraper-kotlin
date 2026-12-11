package com.wanlok.scraper.data

import org.json.JSONObject

/**
 * How to find the pages of a list that is spread over several pages. In JSON (the `page_selector`
 * property) it is a CSS selector for the pagination links:
 *
 *     "page_selector": ".pagination a"
 *
 * The query parameter that holds the page number is worked out from the links it matches.
 */
data class PageSelector(val selector: String) {
    /** The JSON value, a string. */
    fun toJson(): String = selector

    companion object {
        /**
         * Reads the JSON value of `page_selector`. Throws [IllegalArgumentException] with a message
         * for the API user if it is not valid.
         */
        fun fromJson(value: Any?): PageSelector {
            if (value == null || value == JSONObject.NULL) {
                throw IllegalArgumentException("page_selector is required")
            }
            val selector = (value as? String)?.trim()
            require(!selector.isNullOrEmpty()) {
                "page_selector must be a CSS selector, like \".pagination a\""
            }
            return PageSelector(selector)
        }
    }
}
