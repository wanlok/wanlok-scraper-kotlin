package com.wanlok.scraper.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * The saved tasks. Kept in memory for the UI and saved to tasks.json so they survive restarts.
 * Whatever adds tasks later (the Add form, a web server) goes through [add].
 */
object TaskRepository {
    private const val FILE_NAME = "tasks.json"

    private val _tasks = MutableStateFlow<List<Task>>(emptyList())
    val tasks: StateFlow<List<Task>> = _tasks.asStateFlow()

    private var file: File? = null

    @Synchronized
    fun load(context: Context) {
        if (file != null) return
        val tasksFile = File(context.applicationContext.filesDir, FILE_NAME)
        file = tasksFile
        if (tasksFile.exists()) {
            _tasks.value = parse(tasksFile.readText())
        }
    }

    @Synchronized
    fun add(
        context: Context,
        name: String,
        url: String,
        pageSelector: PageSelector?,
        skipPage1: Boolean,
        dataSelector: DataSelector,
        scheduled: Boolean
    ): Task {
        load(context)
        val task = Task(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            url = url.trim(),
            pageSelector = pageSelector,
            skipPage1 = skipPage1,
            dataSelector = dataSelector,
            scheduled = scheduled
        )
        val updated = _tasks.value + task
        _tasks.value = updated
        file?.writeText(toJson(updated))
        return task
    }

    /** Replaces the task with this [id], keeping the id. Returns null if there is no such task. */
    @Synchronized
    fun update(
        context: Context,
        id: String,
        name: String,
        url: String,
        pageSelector: PageSelector?,
        skipPage1: Boolean,
        dataSelector: DataSelector,
        scheduled: Boolean
    ): Task? {
        load(context)
        val current = _tasks.value
        if (current.none { it.id == id }) return null
        val task = Task(
            id = id,
            name = name.trim(),
            url = url.trim(),
            pageSelector = pageSelector,
            skipPage1 = skipPage1,
            dataSelector = dataSelector,
            scheduled = scheduled
        )
        val updated = current.map { if (it.id == id) task else it }
        _tasks.value = updated
        file?.writeText(toJson(updated))
        return task
    }

    @Synchronized
    fun remove(context: Context, id: String): Boolean {
        load(context)
        val updated = _tasks.value.filterNot { it.id == id }
        if (updated.size == _tasks.value.size) return false
        _tasks.value = updated
        file?.writeText(toJson(updated))
        return true
    }

    fun toJson(task: Task): JSONObject = JSONObject()
        .put("id", task.id)
        .put("name", task.name)
        .put("url", task.url)
        .apply { task.pageSelector?.let { put("page_selector", it.toJson()) } }
        .put("skip_page_1", task.skipPage1)
        .put("data_selector", task.dataSelector.toJson())
        .put("scheduled", task.scheduled)

    /**
     * A task as a file to share: what it does, without the id (the phone that imports it gives it
     * a new one) or its snapshots. It is the body that POST /api/tasks takes.
     */
    fun toExportJson(task: Task): JSONObject = toJson(task).apply { remove("id") }

    fun toJson(tasks: List<Task>): String {
        val array = JSONArray()
        tasks.forEach { array.put(toJson(it)) }
        return array.toString()
    }

    private fun parse(text: String): List<Task> = try {
        val array = JSONArray(text)
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            Task(
                id = item.getString("id"),
                name = item.getString("name"),
                url = item.getString("url"),
                pageSelector = if (item.has("page_selector")) {
                    PageSelector.fromJson(item.opt("page_selector"))
                } else {
                    null
                },
                skipPage1 = item.getBoolean("skip_page_1"),
                dataSelector = DataSelector.fromJson(item.opt("data_selector")),
                scheduled = item.getBoolean("scheduled")
            )
        }
    } catch (e: JSONException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        // A data selector that isn't valid.
        emptyList()
    }
}
