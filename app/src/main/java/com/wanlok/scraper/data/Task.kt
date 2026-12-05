package com.wanlok.scraper.data

/**
 * A scraping task: load [url] and read what [dataSelector] describes (CSS selectors, e.g. copied
 * from the browser's DevTools). For a list spread over several pages, the optional [pageSelector]
 * finds the other pages of the list that starts at [url], and each page is read in turn. Without
 * it only [url] is read. A task that is not [scheduled] is skipped by the periodic job, but can still be run by hand.
 * [skipPage1] says how the site numbers its pages, see [SkipPage1].
 */
data class Task(
    val id: String,
    val name: String,
    val url: String,
    val pageSelector: PageSelector?,
    val skipPage1: Boolean,
    val dataSelector: DataSelector,
    val scheduled: Boolean
)