package com.anonymousx97.rei.service.overlay

import android.graphics.Color
import com.anonymousx97.rei.service.OverlayHAlign
import com.anonymousx97.rei.service.OverlayVAlign
import com.anonymousx97.rei.service.PromptStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OverlaySpecParserTest {

    @Test
    fun parse_customTreeEdgesColorsAndActions() {
        val raw = """
            {
              "id": "gif_tray",
              "duration_ms": 0,
              "persist": true,
              "touchable": true,
              "anchor": {"v": "bottom", "h": "center", "dx": 4, "dy": -8, "width": 0.9, "max_height_dp": 320},
              "style": {"bg": "#EE112233", "radius": [20, 20, 8, 8], "padding": [12, 8]},
              "root": {
                "type": "scroll",
                "axis": "horizontal",
                "children": [
                  {
                    "type": "row",
                    "id": "strip",
                    "select_mode": "single",
                    "gap": 8,
                    "children": [
                      {
                        "type": "image",
                        "id": "g1",
                        "mem_id": "m1",
                        "width": 96,
                        "height": 96,
                        "selectable": true,
                        "on_tap": {"action": "commit_media", "mem_id": "m1", "mime_type": "image/gif", "dismiss": false}
                      },
                      {
                        "type": "button",
                        "id": "ok",
                        "text": "Apply",
                        "style": "filled",
                        "on_tap": {"action": "py", "id": "ok"}
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val spec = OverlaySpecParser.parse(raw)
        assertNotNull(spec)
        spec!!
        assertEquals("gif_tray", spec.id)
        assertEquals(0L, spec.durationMs)
        assertTrue(spec.persist)
        assertEquals(OverlayVAlign.BOTTOM, spec.placement.vAlign)
        assertEquals(OverlayHAlign.CENTER, spec.placement.hAlign)
        assertEquals(DimSpec.Fraction(0.9f), spec.widthSpec)
        assertEquals(CornerRadii(20f, 20f, 8f, 8f), spec.root.style.radius)
        assertEquals(BoxEdges(12, 8, 12, 8), spec.root.style.padding)

        val memIds = mutableSetOf<String>()
        OverlaySpecParser.collectMemIds(spec.root, memIds)
        assertEquals(setOf("m1"), memIds)

        val row = spec.root.children.first()
        assertEquals("single", row.selectMode)
        val mediaAction = row.children[0].onTap as TapAction.CommitMedia
        assertEquals("m1", mediaAction.memId)
        assertFalse(mediaAction.dismiss)
        val pyAction = row.children[1].onTap as TapAction.PythonCallback
        assertEquals("ok", pyAction.actionId)
    }

    @Test
    fun parse_presetsAndValidation() {
        assertNull(OverlaySpecParser.parse("""{"id":"","preset":"pill"}"""))
        assertNull(OverlaySpecParser.parse("""{"id":"x"}"""))

        val picker = OverlaySpecParser.parse(
            """{"id":"p","preset":"picker_grid","title":"Pick","columns":3,"select_mode":"multi","items":[{"type":"text","id":"i1","text":"A","selectable":true}],"buttons":[{"type":"button","text":"Close","on_tap":"dismiss"}]}"""
        )
        assertNotNull(picker)
        assertEquals("column", picker!!.root.type)
        assertEquals(0L, picker.durationMs)
        assertFalse(picker.persist)
        val scroll = picker.root.children[1]
        assertEquals("scroll", scroll.type)
        assertEquals("vertical", scroll.axis)
        assertEquals("grid", scroll.children[0].type)
        assertEquals(TapAction.Dismiss, picker.root.children[2].children[0].onTap)

        val pal = PromptStyle.palette(dark = true)
        assertEquals(pal.primary, OverlaySpecParser.resolveColor("primary", pal, Color.RED))
        assertEquals(Color.parseColor("#FF00AA55"), OverlaySpecParser.resolveColor("#FF00AA55", pal, Color.RED))
        assertEquals(Color.RED, OverlaySpecParser.resolveColor("not-a-color", pal, Color.RED))
    }
}
