package com.smarthommy.app.ui

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.ui.integrations.ConfigField.Kind
import com.smarthommy.app.ui.integrations.FormResult
import com.smarthommy.app.ui.integrations.buildConfig
import com.smarthommy.app.ui.integrations.initialValues
import com.smarthommy.app.ui.integrations.parseConfigSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigFormTest {
    // Same shape as the backend's Tuya configJsonSchema.
    private val schema = AppJson.parseToJsonElement(
        """{
          "type": "object",
          "required": ["accessId", "accessSecret", "region"],
          "properties": {
            "accessId": {"type": "string", "title": "Access ID"},
            "accessSecret": {"type": "string", "title": "Access Secret", "format": "password"},
            "region": {"type": "string", "title": "Data center", "enum": ["cn", "us", "eu", "in"], "default": "eu"},
            "realtime": {"type": "boolean", "title": "Instant updates", "default": true},
            "pollIntervalSeconds": {"type": "integer", "title": "Refresh", "minimum": 10, "maximum": 3600, "default": 60},
            "nested": {"type": "object"}
          }
        }""",
    ).jsonObject

    private val fields = parseConfigSchema(schema)

    @Test
    fun `parses supported field types and skips others`() {
        assertEquals(listOf("accessId", "accessSecret", "region", "realtime", "pollIntervalSeconds"), fields.map { it.key })
        assertEquals(listOf(Kind.Text, Kind.Secret, Kind.Choice, Kind.Toggle, Kind.Integer), fields.map { it.kind })
        assertEquals(listOf(true, true, true, false, false), fields.map { it.required })
        assertEquals(listOf("cn", "us", "eu", "in"), fields[2].options)
        assertEquals(10, fields[4].minimum)
    }

    @Test
    fun `starts from defaults, or saved values with secrets blank`() {
        assertEquals(
            mapOf("accessId" to "", "accessSecret" to "", "region" to "eu", "realtime" to "true", "pollIntervalSeconds" to "60"),
            initialValues(fields, null),
        )
        val saved = AppJson.parseToJsonElement(
            """{"accessId":"abc","accessSecret":"••••••••","region":"us","realtime":false,"pollIntervalSeconds":120}""",
        ) as JsonObject
        assertEquals(
            mapOf("accessId" to "abc", "accessSecret" to "", "region" to "us", "realtime" to "false", "pollIntervalSeconds" to "120"),
            initialValues(fields, saved),
        )
    }

    @Test
    fun `builds typed config`() {
        val values = mapOf(
            "accessId" to " abc ", "accessSecret" to " s3cret", "region" to "eu",
            "realtime" to "false", "pollIntervalSeconds" to "30",
        )
        val r = buildConfig(fields, values) as FormResult.Valid
        assertEquals(
            """{"accessId":"abc","accessSecret":" s3cret","region":"eu","realtime":false,"pollIntervalSeconds":30}""",
            r.config.toString(),
        )
    }

    @Test
    fun `reports missing and out-of-range values`() {
        val values = mapOf("accessId" to "", "accessSecret" to "", "region" to "mars", "pollIntervalSeconds" to "5")
        val r = buildConfig(fields, values) as FormResult.Invalid
        assertEquals(
            mapOf("accessId" to "Required", "accessSecret" to "Required", "region" to "Choose an option", "pollIntervalSeconds" to "At least 10"),
            r.errors,
        )
        val optionalBlank = buildConfig(fields, mapOf("accessId" to "a", "accessSecret" to "b", "region" to "cn")) as FormResult.Valid
        assertEquals("""{"accessId":"a","accessSecret":"b","region":"cn"}""", optionalBlank.config.toString())
    }
}
