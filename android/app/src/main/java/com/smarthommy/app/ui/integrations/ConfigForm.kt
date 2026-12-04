package com.smarthommy.app.ui.integrations

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * A form built from an integration's JSON Schema (the subset the backend uses:
 * string / password / enum / boolean / integer with title, default, min, max, required).
 */
data class ConfigField(
    val key: String,
    val title: String,
    val kind: Kind,
    val required: Boolean,
    val options: List<String> = emptyList(),
    val minimum: Int? = null,
    val maximum: Int? = null,
    val default: String? = null,
) {
    enum class Kind { Text, Secret, Choice, Toggle, Integer }
}

fun parseConfigSchema(schema: JsonObject): List<ConfigField> {
    val required = schema["required"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty().toSet()
    val props = schema["properties"] as? JsonObject ?: return emptyList()
    return props.mapNotNull { (key, value) ->
        val p = value as? JsonObject ?: return@mapNotNull null
        val type = p["type"]?.jsonPrimitive?.contentOrNull
        val enum = (p["enum"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
        val kind = when {
            enum != null -> ConfigField.Kind.Choice
            type == "boolean" -> ConfigField.Kind.Toggle
            type == "integer" || type == "number" -> ConfigField.Kind.Integer
            type == "string" && p["format"]?.jsonPrimitive?.contentOrNull == "password" -> ConfigField.Kind.Secret
            type == "string" -> ConfigField.Kind.Text
            else -> return@mapNotNull null
        }
        ConfigField(
            key = key,
            title = p["title"]?.jsonPrimitive?.contentOrNull ?: key,
            kind = kind,
            required = key in required,
            options = enum.orEmpty(),
            minimum = p["minimum"]?.jsonPrimitive?.intOrNull,
            maximum = p["maximum"]?.jsonPrimitive?.intOrNull,
            default = (p["default"] as? JsonPrimitive)?.contentOrNull,
        )
    }
}

/** Starting values: the saved config (secrets are masked by the server, so left blank), else defaults. */
fun initialValues(fields: List<ConfigField>, saved: JsonObject?): Map<String, String> = fields.associate { f ->
    val savedValue = (saved?.get(f.key) as? JsonPrimitive)?.contentOrNull
    f.key to when {
        f.kind == ConfigField.Kind.Secret -> ""
        savedValue != null -> savedValue
        else -> f.default ?: if (f.kind == ConfigField.Kind.Choice) f.options.firstOrNull().orEmpty() else ""
    }
}

sealed interface FormResult {
    data class Valid(val config: JsonObject) : FormResult
    data class Invalid(val errors: Map<String, String>) : FormResult
}

fun buildConfig(fields: List<ConfigField>, values: Map<String, String>): FormResult {
    val errors = mutableMapOf<String, String>()
    val config = buildJsonObject {
        for (f in fields) {
            val raw = values[f.key].orEmpty().let { if (f.kind == ConfigField.Kind.Secret) it else it.trim() }
            if (raw.isEmpty()) {
                if (f.required) errors[f.key] = "Required"
                continue
            }
            val element: JsonElement = when (f.kind) {
                ConfigField.Kind.Toggle -> JsonPrimitive(raw.toBooleanStrictOrNull() ?: false)
                ConfigField.Kind.Integer -> {
                    val n = raw.toIntOrNull()
                    when {
                        n == null -> { errors[f.key] = "Enter a whole number"; continue }
                        f.minimum != null && n < f.minimum -> { errors[f.key] = "At least ${f.minimum}"; continue }
                        f.maximum != null && n > f.maximum -> { errors[f.key] = "At most ${f.maximum}"; continue }
                        else -> JsonPrimitive(n)
                    }
                }
                ConfigField.Kind.Choice -> {
                    if (raw !in f.options) { errors[f.key] = "Choose an option"; continue }
                    JsonPrimitive(raw)
                }
                else -> JsonPrimitive(raw)
            }
            put(f.key, element)
        }
    }
    return if (errors.isEmpty()) FormResult.Valid(config) else FormResult.Invalid(errors)
}
