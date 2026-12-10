package com.wanlok.scraper.server

import android.content.Context
import com.wanlok.scraper.data.DataSelector
import com.wanlok.scraper.data.LogRepository
import com.wanlok.scraper.data.LogStatus
import com.wanlok.scraper.data.PageSelector
import com.wanlok.scraper.data.Scheduled
import com.wanlok.scraper.data.SkipPage1
import com.wanlok.scraper.data.SnapshotRepository
import com.wanlok.scraper.data.Task
import com.wanlok.scraper.data.TaskRepository
import com.wanlok.scraper.work.PageScraper
import com.wanlok.scraper.work.ScrapeException
import com.wanlok.scraper.work.TaskRunner
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder

private const val DEFAULT_SNAPSHOTS = 100
private const val MAX_SNAPSHOTS = 1000

/** The task API used by the desktop page. Everything is JSON. */
fun Route.taskRoutes(context: Context) {
    // Runs the task in the body now and answers with the snapshot it produced. The body is a task, as
    // for POST /api/tasks. With an "id" the snapshot is saved under that saved task (404 if there is
    // none, 409 if it is already running). Without one nothing is saved. It waits for the run, which
    // takes as long as the pages take. Progress is in the Home log.
    post("/api/run") {
        val input = call.receiveTaskInput() ?: return@post
        val id = input.id
        if (id != null) {
            TaskRepository.load(context)
            if (TaskRepository.tasks.value.none { it.id == id }) {
                return@post call.respondError("No task with that id", HttpStatusCode.NotFound)
            }
        }
        val task = Task(
            id.orEmpty(), input.name, input.url, input.pageSelector, input.skipPage1,
            input.dataSelector, input.scheduled
        )
        val snapshot = if (id == null) {
            TaskRunner.runUnsaved(context, task)
        } else {
            TaskRunner.runSaved(context, task) ?: return@post call.respondError(
                "A run is already in progress for this task", HttpStatusCode.Conflict
            )
        }
        call.respondText(
            SnapshotRepository.toJson(snapshot).toString(),
            ContentType.Application.Json
        )
    }

    // Works out the URLs of all the pages of a list from its pagination links. Handy for testing a
    // page_selector. Body: { "url": "...", "page_selector": { ".pagination a": "page" } }, with an
    // optional "skip_page_1".
    post("/api/pages") {
        val body = try {
            JSONObject(call.receiveText())
        } catch (e: JSONException) {
            return@post call.respondError("The body must be JSON")
        }
        val url = body.optString("url").trim()
        if (!isHttpUrl(url)) {
            return@post call.respondError("url must be an http:// or https:// address")
        }
        val pageSelector = try {
            PageSelector.fromJson(body.opt("page_selector"))
        } catch (e: IllegalArgumentException) {
            return@post call.respondError(e.message ?: "page_selector is not valid")
        }
        val skipPage1 = try {
            body.skipPage1()
        } catch (e: IllegalArgumentException) {
            return@post call.respondError(e.message ?: "skip_page_1 is not valid")
        }

        // Logged like a run. There is no task name here, so the URL says which call it is.
        LogRepository.append(context, LogStatus.TASK_RUNNING, url)
        try {
            val pages = PageScraper.pageUrls(context, url, pageSelector, skipPage1)
            val count = if (pages.size == 1) "1 page" else "${pages.size} pages"
            LogRepository.append(context, LogStatus.TASK_PAGES_FOUND, "$url: $count")
            call.respondText(
                JSONObject().put("pages", JSONArray(pages)).toString(),
                ContentType.Application.Json
            )
        } catch (e: ScrapeException) {
            val reason = e.message ?: "could not read the page"
            LogRepository.append(context, LogStatus.TASK_FAILED, "$url: $reason")
            call.respondError(reason, HttpStatusCode.UnprocessableEntity)
        }
    }

    route("/api/tasks") {
        get {
            TaskRepository.load(context)
            call.respondText(
                TaskRepository.toJson(TaskRepository.tasks.value),
                ContentType.Application.Json
            )
        }

        // One task with its snapshots, newest first. ?limit= sets how many snapshots. "running" says
        // whether the task is being run now, so a page can keep its Run button off until it is done.
        get("{id}") {
            TaskRepository.load(context)
            val id = call.parameters["id"].orEmpty()
            val task = TaskRepository.tasks.value.firstOrNull { it.id == id }
                ?: return@get call.respondError("No task with that id", HttpStatusCode.NotFound)
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()
                ?.coerceIn(1, MAX_SNAPSHOTS) ?: DEFAULT_SNAPSHOTS

            val snapshots = JSONArray()
            SnapshotRepository.latest(context, task.id, limit).forEach {
                snapshots.put(SnapshotRepository.toJson(it))
            }
            call.respondText(
                TaskRepository.toJson(task)
                    .put("running", TaskRunner.isRunning(task.id))
                    .put("snapshots", snapshots)
                    .toString(),
                ContentType.Application.Json
            )
        }

        // The task as a file: { name, url, page_selector?, data_selector, scheduled }, with no id and
        // no snapshots. A browser saves it as <name>.json. POST /api/tasks takes the same body, which
        // is how a file is imported.
        get("{id}/export") {
            TaskRepository.load(context)
            val id = call.parameters["id"].orEmpty()
            val task = TaskRepository.tasks.value.firstOrNull { it.id == id }
                ?: return@get call.respondError("No task with that id", HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.ContentDisposition, attachment(task.name))
            call.respondText(
                TaskRepository.toExportJson(task).toString(2),
                ContentType.Application.Json
            )
        }

        post {
            val input = call.receiveTaskInput() ?: return@post
            val task = TaskRepository.add(
                context, input.name, input.url, input.pageSelector, input.skipPage1,
                input.dataSelector, input.scheduled
            )
            call.respondText(
                TaskRepository.toJson(task).toString(),
                ContentType.Application.Json,
                HttpStatusCode.Created
            )
        }

        put("{id}") {
            val input = call.receiveTaskInput() ?: return@put
            val id = call.parameters["id"].orEmpty()
            val task = TaskRepository.update(
                context, id, input.name, input.url, input.pageSelector, input.skipPage1,
                input.dataSelector, input.scheduled
            )
            if (task != null) {
                call.respondText(
                    TaskRepository.toJson(task).toString(),
                    ContentType.Application.Json
                )
            } else {
                call.respondError("No task with that id", HttpStatusCode.NotFound)
            }
        }

        delete("{id}") {
            val id = call.parameters["id"].orEmpty()
            if (TaskRepository.remove(context, id)) {
                SnapshotRepository.delete(context, id)
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respondError("No task with that id", HttpStatusCode.NotFound)
            }
        }
    }
}

private data class TaskInput(
    val id: String?,
    val name: String,
    val url: String,
    val pageSelector: PageSelector?,
    val skipPage1: Boolean,
    val dataSelector: DataSelector,
    val scheduled: Boolean
)

/** skip_page_1 is optional and means true when left out (or null). */
private fun JSONObject.skipPage1(): Boolean =
    SkipPage1.fromJson(if (isNull("skip_page_1")) null else opt("skip_page_1"))

/** Reads and validates a task from the request body. Responds 400 and returns null if invalid. */
private suspend fun ApplicationCall.receiveTaskInput(): TaskInput? {
    val body = try {
        JSONObject(receiveText())
    } catch (e: JSONException) {
        respondError("The body must be JSON")
        return null
    }
    val name = body.optString("name")
    val url = body.optString("url")
    val error = when {
        name.isBlank() -> "name is required"
        !isHttpUrl(url) -> "url must be an http:// or https:// address"
        else -> null
    }
    if (error != null) {
        respondError(error)
        return null
    }
    // The page selector is optional. Without it only the task's own page is read.
    val pageSelector = if (body.isNull("page_selector")) {
        null
    } else {
        try {
            PageSelector.fromJson(body.opt("page_selector"))
        } catch (e: IllegalArgumentException) {
            respondError(e.message ?: "page_selector is not valid")
            return null
        }
    }
    val skipPage1 = try {
        body.skipPage1()
    } catch (e: IllegalArgumentException) {
        respondError(e.message ?: "skip_page_1 is not valid")
        return null
    }
    val dataSelector = try {
        DataSelector.fromJson(body.opt("data_selector"))
    } catch (e: IllegalArgumentException) {
        respondError(e.message ?: "data_selector is not valid")
        return null
    }
    // scheduled is optional and means true when left out (or null).
    val scheduled = try {
        Scheduled.fromJson(if (body.isNull("scheduled")) null else body.opt("scheduled"))
    } catch (e: IllegalArgumentException) {
        respondError(e.message ?: "scheduled is not valid")
        return null
    }
    // The id is only used by POST /api/run, to say which saved task the snapshot belongs to.
    val id = if (body.isNull("id")) null else body.optString("id")
    return TaskInput(id, name, url, pageSelector, skipPage1, dataSelector, scheduled)
}

/**
 * A Content-Disposition value that saves the response as <name>.json. The plain filename keeps to
 * letters, digits, spaces, dots, dashes and underscores, since a header is ASCII, and the
 * filename* form carries the real name for browsers that read it.
 */
private fun attachment(name: String): String {
    val plain = name.replace(Regex("[^A-Za-z0-9 ._-]"), "_").trim().ifEmpty { "task" }
    val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    return "attachment; filename=\"$plain.json\"; filename*=UTF-8''$encoded.json"
}

private fun isHttpUrl(url: String): Boolean = try {
    val uri = URI(url.trim())
    (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()
} catch (e: URISyntaxException) {
    false
}

private suspend fun ApplicationCall.respondError(
    message: String,
    status: HttpStatusCode = HttpStatusCode.BadRequest
) {
    respondText(
        JSONObject().put("error", message).toString(),
        ContentType.Application.Json,
        status
    )
}