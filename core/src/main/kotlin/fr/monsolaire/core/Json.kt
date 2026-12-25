package fr.monsolaire.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

internal val json = Json { ignoreUnknownKeys = true; isLenient = true }

// Lectures tolérantes : un champ absent, null ou d'un autre type donne null, jamais une exception.
internal fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
internal fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray
private fun JsonElement?.prim(key: String): JsonPrimitive? = (this as? JsonObject)?.get(key) as? JsonPrimitive
internal fun JsonElement?.num(key: String): Double? = prim(key)?.doubleOrNull
internal fun JsonElement?.long(key: String): Long? = prim(key)?.longOrNull
internal fun JsonElement?.bool(key: String): Boolean? = prim(key)?.booleanOrNull
internal fun JsonElement?.str(key: String): String? = prim(key)?.takeIf { it.isString }?.content
