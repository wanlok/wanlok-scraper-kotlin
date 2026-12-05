package com.wanlok.scraper.data

/**
 * The `skip_page_1` field of a task. True (the default) is for a site whose first page is page 1,
 * so the task URL stands for it. False is for a site that numbers from 0, where `page=1` is the
 * second page and has to be read too.
 */
object SkipPage1 {
    /**
     * Reads the value sent for `skip_page_1`. Left out (null) means true. Anything but a JSON
     * boolean throws [IllegalArgumentException] with a message that can be sent back to the caller.
     */
    fun fromJson(value: Any?): Boolean = when (value) {
        null -> true
        is Boolean -> value
        else -> throw IllegalArgumentException("skip_page_1 must be true or false")
    }
}
