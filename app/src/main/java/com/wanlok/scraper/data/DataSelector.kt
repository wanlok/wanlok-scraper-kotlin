package com.wanlok.scraper.data

import org.json.JSONObject

/**
 * What a task reads from its page. In JSON (the `data_selector` property) it is either a string
 * or an object:
 *
 *     "data_selector": "p.name"
 *     "data_selector": { "div.card": { "name": "h6.card-title", "price": ".price" } }
 */
sealed interface DataSelector {
    /** One CSS selector. Each matched element gives one text. */
    data class Text(val selector: String) : DataSelector

    /**
     * Each element matching [container] gives one item. [fields] maps a field name to what is read
     * inside that element.
     */
    data class Fields(val container: String, val fields: Map<String, FieldSelector>) : DataSelector

    /** A short description for the screen. */
    val label: String
        get() = when (this) {
            is Text -> selector
            is Fields -> "$container { ${fields.keys.joinToString(", ")} }"
        }

    /** The JSON value: a String or a JSONObject, the same as it was received. */
    fun toJson(): Any = when (this) {
        is Text -> selector
        is Fields -> JSONObject().put(
            container,
            JSONObject().also { json -> fields.forEach { (name, field) -> json.put(name, field.toJson()) } }
        )
    }

    companion object {
        /**
         * Reads the JSON value of `data_selector`. Throws [IllegalArgumentException] with a message
         * for the API user if it is not valid.
         */
        fun fromJson(value: Any?): DataSelector = when (value) {
            is String -> {
                require(value.isNotBlank()) { "data_selector is required" }
                Text(value.trim())
            }
            is JSONObject -> fieldsFromJson(value)
            else -> throw IllegalArgumentException("data_selector is required")
        }

        private fun fieldsFromJson(json: JSONObject): Fields {
            require(json.length() == 1) {
                "data_selector must be a string, or an object with exactly one container selector"
            }
            val container = json.keys().next()
            require(container.isNotBlank()) { "the container selector must not be blank" }
            val fieldsJson = json.opt(container) as? JSONObject
                ?: throw IllegalArgumentException("the fields of \"$container\" must be an object")
            require(fieldsJson.length() > 0) {
                "\"$container\" has no fields; use the string form for a plain list"
            }

            val fields = LinkedHashMap<String, FieldSelector>()
            for (name in fieldsJson.keys()) {
                require(name.isNotBlank()) { "a field name must not be blank" }
                fields[name] = FieldSelector.fromJson(name, fieldsJson.opt(name))
            }
            return Fields(container.trim(), fields)
        }
    }
}

/**
 * What one field of a [DataSelector.Fields] reads. In JSON it is a string, or an object that
 * opens a link and reads the page it leads to:
 *
 *     "name": "h6.card-title"
 *     "image": { "/browse": "@href", "/select": "img@src" }
 *
 * Both are selectors that may end with `@attribute` (see AttributeSelector in the work package).
 */
sealed interface FieldSelector {
    /** Searched inside the container. Without a CSS part (just `@href`) it is the container itself. */
    data class Plain(val selector: String) : FieldSelector

    /**
     * [browse] gives a URL (searched inside the container, like a [Plain] selector), and [select]
     * is searched on the page at that URL. The field is the first match.
     */
    data class Browse(val browse: String, val select: String) : FieldSelector

    /** The JSON value: a String or a JSONObject, the same as it was received. */
    fun toJson(): Any = when (this) {
        is Plain -> selector
        is Browse -> JSONObject().put(BROWSE, browse).put(SELECT, select)
    }

    companion object {
        const val BROWSE = "/browse"
        const val SELECT = "/select"

        /** Reads the JSON value of field [name]. Throws [IllegalArgumentException] if it is not valid. */
        fun fromJson(name: String, value: Any?): FieldSelector = when (value) {
            is String -> {
                require(value.isNotBlank()) { "the selector of field \"$name\" must not be blank" }
                Plain(value.trim())
            }
            is JSONObject -> browseFromJson(name, value)
            else -> throw IllegalArgumentException(
                "the selector of field \"$name\" must be a string, or an object with $BROWSE and $SELECT"
            )
        }

        private fun browseFromJson(name: String, json: JSONObject): Browse {
            require(json.length() == 2 && json.has(BROWSE) && json.has(SELECT)) {
                "field \"$name\" as an object must have exactly the keys $BROWSE and $SELECT"
            }
            val browse = json.opt(BROWSE) as? String
            val select = json.opt(SELECT) as? String
            require(!browse.isNullOrBlank()) { "$BROWSE of field \"$name\" must be a non-blank string" }
            require(!select.isNullOrBlank()) { "$SELECT of field \"$name\" must be a non-blank string" }
            return Browse(browse.trim(), select.trim())
        }
    }
}