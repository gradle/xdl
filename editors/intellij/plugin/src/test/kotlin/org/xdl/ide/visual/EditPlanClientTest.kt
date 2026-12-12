package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test

/** The JSON of [EditPlanClient]: the encoding of an operation and the decoding of a plan. */
class EditPlanClientTest {

    @Test
    fun `an operation encodes to the spec's JSON, without a literal when there is none`() {
        assertEquals("{\n  \"op\": \"set\",\n  \"node\": \"version\",\n  \"literal\": \"17\"\n}", EditPlanClient.Op("set", "version", "17").toJson())
        assertEquals("{\n  \"op\": \"reset\",\n  \"node\": \"debug\"\n}", EditPlanClient.Op("reset", "debug").toJson())
    }

    @Test
    fun `an operation carries the IDE's line width when given one`() {
        assertEquals("{\n  \"op\": \"addElement\",\n  \"node\": \"tags\",\n  \"lineWidth\": 120\n}", EditPlanClient.Op("addElement", "tags").toJson(lineWidth = 120))
    }

    @Test
    fun `a plan decodes its hash, label, edits and selection`() {
        val plan = EditPlanClient.decode(
            """{"format": 3, "textSha": "ab", "label": "Set Java version", "edits": [{"range": [16, 18], "newText": "17"}], "select": "javaVersion"}""",
        )
        assertEquals(EditPlanClient.Plan("ab", "Set Java version", listOf(PlannedEdits.Edit(16, 18, "17")), "javaVersion"), plan)
    }

    @Test
    fun `structure operations carry their branch or root`() {
        assertEquals("{\n  \"op\": \"switchBranch\",\n  \"node\": \"dep\",\n  \"branch\": \"Coords\"\n}", EditPlanClient.Op("switchBranch", "dep", branch = "Coords").toJson())
        assertEquals("{\n  \"op\": \"switchRoot\",\n  \"node\": \"\",\n  \"root\": \"a.lib\"\n}", EditPlanClient.Op("switchRoot", "", root = "a.lib").toJson())
        assertEquals("{\n  \"op\": \"applyPreset\",\n  \"node\": \"res\",\n  \"preset\": \"big\"\n}", EditPlanClient.Op("applyPreset", "res", preset = "big").toJson())
    }

    @Test
    fun `a root switch's plan lists what it drops`() {
        val plan = EditPlanClient.decode("""{"textSha": "ab", "label": "Switch to library", "edits": [], "dropped": ["mainClass", "run"]}""")
        assertEquals(listOf("mainClass", "run"), plan.dropped)
    }

    @Test
    fun `a branch switch's plan lists what it adds, and a plan without the field adds nothing`() {
        val plan = EditPlanClient.decode("""{"textSha": "ab", "label": "Switch place to Coords", "edits": [], "dropped": ["street"], "added": ["lat", "lon"]}""")
        assertEquals(listOf("lat", "lon"), plan.added)
        assertEquals(emptyList<String>(), EditPlanClient.decode("""{"textSha": "ab", "label": "x", "edits": []}""").added)
    }
}
