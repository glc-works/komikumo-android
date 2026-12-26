package mihon.feature

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mihon.feature.chapter.ChapterNumberNormalizer
import mihon.feature.search.TagNormalizer
import mihon.sync.model.CanonicalMetadataMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * Runs the fixtures shared with komikumo-core and the web client. The files are an unchanged copy, see
 * `sync/src/test/resources/vectors/README.md` before editing one.
 */
class SharedVectorsTest {

    @Test
    fun `tag canonicalization`() = cases("tag-canonicalization").forEach { case ->
        val raw = case.getValue("input").jsonPrimitive.content
        val expected = expected(case) as? JsonObject
        val tag = TagNormalizer.canonicalize(raw)
        assertEquals(expected?.text("id"), tag?.id, raw)
        assertEquals(expected?.text("displayName"), tag?.displayName, raw)
        // The sync module has its own copy of these rules for the ids it sends.
        assertEquals(expected?.text("id"), CanonicalMetadataMapper.canonicalizeTags(listOf(raw))?.single(), raw)
    }

    @Test
    fun `chapter number`() = cases("chapter-number").forEach { case ->
        val input = case.getValue("input").jsonObject
        val name = checkNotNull(input.text("name"))
        val expected = expected(case).jsonObject
        val parsed = ChapterNumberNormalizer.parse(name, input.getValue("sourceNumber").jsonPrimitive.doubleOrNull)
        assertEquals(expected.getValue("volume").jsonPrimitive.intOrNull, parsed.volume, name)
        assertEquals(expected.getValue("number").jsonPrimitive.doubleOrNull, parsed.number, name)
        assertEquals(expected.getValue("isExtra").jsonPrimitive.boolean, parsed.isExtra, name)
    }

    private fun expected(case: JsonObject): JsonElement {
        val values = case["expectedBy"]?.jsonObject ?: return case.getValue("expected")
        assertNotEquals(1, values.values.toSet().size, "the values no longer differ, use expected")
        return values.getValue("kotlin")
    }

    private fun cases(domain: String): List<JsonObject> {
        val text = checkNotNull(javaClass.getResource("/vectors/$domain.json")).readText()
        return Json.parseToJsonElement(text).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.text(key: String): String? = getValue(key).jsonPrimitive.contentOrNull
}
