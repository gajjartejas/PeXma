package com.gajjartejas.expenses

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.ui.components.COLLAPSED_TITLE_TAG
import com.gajjartejas.expenses.core.ui.theme.ThemeMode
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Opens every screen at the phone's own size, scrolls it from top to bottom and measures every element: text that is cut
 * off or overlaps other text, elements past the edge of the screen or behind the system bars, and targets too small to
 * tap. Pictures show only this app's window. The test build has its own data, so it is safe on a phone that holds a real ledger.
 */
class LayoutAuditTest : LedgerUiTest() {
    private val density get() = rule.activity.resources.displayMetrics.density
    private val findings = LinkedHashSet<String>()

    private data class Element(val node: SemanticsNode, val box: Rect, val visible: Rect, val text: String)

    private fun Rect.inDp() = "x ${(left / density).roundToInt()}–${(right / density).roundToInt()}, y ${(top / density).roundToInt()}–${(bottom / density).roundToInt()}"

    private fun flatten(root: SemanticsNode): List<SemanticsNode> = listOf(root) + root.children.flatMap(::flatten)
    /** True when characters are missing. hasVisualOverflow is no help here: it reports rounding of a fraction of a pixel. */
    private fun TextLayoutResult.losesText(width: Int, height: Int): Boolean {
        val shown = getLineEnd(lineCount - 1, visibleEnd = true)
        return shown < layoutInput.text.text.trimEnd().length || (0 until lineCount).any { getLineRight(it) - getLineLeft(it) > width + 2 } || getLineBottom(lineCount - 1) > height + 2
    }
    private fun SemanticsNode.ancestors() = generateSequence(parent) { it.parent }
    private fun SemanticsNode.words(): String {
        config.getOrNull(SemanticsProperties.EditableText)?.text?.takeIf { it.isNotEmpty() }?.let { return it }
        return config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: ""
    }

    /** Measures one window: the screen itself, or an open menu or dialog. */
    private fun inspect(screen: String, root: SemanticsNode, atEnd: Boolean, isWindow: Boolean) = rule.runOnUiThread {
        val width = root.size.width.toFloat()
        val insets = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.systemBars())
        // A list keeps rows it has scrolled away for reuse. They are measured but not placed.
        val elements = flatten(root).filter { it.layoutInfo.isPlaced }.map { node ->
            val at = node.positionInRoot
            Element(node, Rect(at.x, at.y, at.x + node.size.width, at.y + node.size.height), node.boundsInRoot, node.words())
        }.filter { it.visible.width > 1 && it.visible.height > 1 }
        fun report(kind: String, element: Element, more: String = "") {
            findings += "$screen | $kind | “${element.text.take(60)}”${if (more.isEmpty()) "" else " $more"}"
        }

        elements.forEach { element ->
            val node = element.node
            val sideways = node.ancestors().any { SemanticsProperties.HorizontalScrollAxisRange in it.config }
            // Text that did not fit.
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { read ->
                val results = mutableListOf<TextLayoutResult>()
                if (read(results)) results.firstOrNull()?.let { layout ->
                    val editable = SemanticsProperties.EditableText in node.config
                    if (editable && node.config.getOrNull(SemanticsProperties.EditableText)?.text?.isNotEmpty() == true && layout.lineCount == 1) {
                        val icon = if (node.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList || node.children.any { it.config.getOrNull(SemanticsProperties.ContentDescription) != null }) 32 else 0
                        val room = node.size.width - (32 + icon) * density
                        if (layout.getLineRight(0) > room + 1) report("FIELD CUT OFF", element, "needs ${(layout.getLineRight(0) / density).roundToInt()}, has ${(room / density).roundToInt()}")
                    } else if (!editable && layout.losesText(node.size.width, node.size.height) && node.config.getOrNull(SemanticsProperties.TestTag) != COLLAPSED_TITLE_TAG) {
                        report("TEXT CUT OFF", element, "in ${(node.size.width / density).roundToInt()} wide, ${layout.lineCount} lines")
                    }
                    // A word broken in the middle reads badly, for example an amount split over two lines.
                    if (!editable) for (line in 0 until layout.lineCount - 1) {
                        val end = layout.getLineEnd(line)
                        val words = layout.layoutInput.text.text
                        if (end in 1 until words.length && words[end - 1].isLetterOrDigit() && words[end].isLetterOrDigit()) report("WORD BROKEN", element, "at “${words.substring(0, end).takeLast(12)}|${words.substring(end).take(8)}”")
                    }
                }
            }
            if (element.text.isNotEmpty() && !sideways) {
                if (element.box.left < -1 || element.box.right > width + 1) report("PAST THE EDGE", element, element.box.inDp())
                if (element.box.width - element.visible.width > 2) report("CLIPPED SIDEWAYS", element, element.box.inDp())
            }
            // Clipped by something other than the page's own scrolling.
            val page = node.ancestors().firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }?.boundsInRoot
            if (element.text.isNotEmpty() && element.box.height - element.visible.height > 2 && (page == null || element.box.top >= page.top && element.box.bottom <= page.bottom)) {
                report("CLIPPED IN HEIGHT", element, element.box.inDp())
            }
            if (SemanticsActions.OnClick in node.config && SemanticsProperties.Disabled !in node.config) {
                val name = (listOf(node) + flatten(node)).firstNotNullOfOrNull { it.words().ifEmpty { null } } ?: node.config.getOrNull(SemanticsActions.OnClick)?.label
                if (name == null) report("NO NAME FOR SCREEN READERS", element, element.box.inDp())
                val touch = node.touchBoundsInRoot
                val whole = page == null || touch.top > page.top + 1 && touch.bottom < page.bottom - 1
                if (whole && !sideways && (touch.height < 47 * density || touch.width < 47 * density)) {
                    report("SMALL TARGET", element, "${(touch.width / density).roundToInt()}×${(touch.height / density).roundToInt()}")
                }
            }
        }
        val texts = elements.filter { it.text.isNotEmpty() && SemanticsActions.GetTextLayoutResult in it.node.config && it.node.children.isEmpty() }
        if (isWindow && insets != null) {
            val bottomEdge = root.size.height - insets.bottom
            texts.forEach { if (it.visible.top < insets.top - 2 && it.visible.bottom > 2) report("UNDER THE STATUS BAR", it, it.box.inDp()) }
            if (atEnd) texts.forEach { if (it.visible.bottom > bottomEdge + 2) report("UNDER THE NAVIGATION BAR", it, it.box.inDp()) }
        }
        // In the middle of a scroll the floating button covers something by design. At the end nothing may be covered.
        val whole = texts.filter { it.box.height - it.visible.height < 2 && it.box.width - it.visible.width < 2 }
        if (atEnd) whole.forEachIndexed { i, a ->
            whole.drop(i + 1).forEach { b ->
                val shared = a.visible.intersect(b.visible)
                if (shared.width > 3 * density && shared.height > 5 * density) report("OVERLAPS", a, "and “${b.text.take(40)}” at ${shared.inDp()}")
            }
        }
    }

    private fun roots() = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()

    private fun picture(name: String, last: Boolean = false) {
        val dir = File(container.appContext.getExternalFilesDir(null), "audit").apply { mkdirs() }
        val nodes = rule.onAllNodes(isRoot())
        val bitmap = (if (last) nodes.onLast() else nodes.onFirst()).captureToImage().asAndroidBitmap()
        val half = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), bitmap.width / 2, bitmap.height / 2, true)
        File(dir, "$name.jpg").outputStream().use { half.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }

    /** The page's own scroller, ignoring small lists inside it. */
    private fun scroller(): SemanticsNode? = flatten(roots().first())
        .filter { SemanticsProperties.VerticalScrollAxisRange in it.config && SemanticsActions.ScrollBy in it.config }
        .maxByOrNull { it.size.width.toLong() * it.size.height }

    private fun audit(name: String, pictures: Boolean) {
        for (step in 0 until 14) {
            rule.waitForIdle()
            val range = scroller()?.config?.get(SemanticsProperties.VerticalScrollAxisRange)
            val atEnd = range == null || rule.runOnUiThread { range.value() >= range.maxValue() - 1f }
            inspect(name, roots().first(), atEnd, isWindow = true)
            if (pictures) picture("$name-${step + 1}")
            if (atEnd) return
            val page = scroller() ?: return
            rule.runOnUiThread { page.config[SemanticsActions.ScrollBy].action!!(0f, page.boundsInRoot.height * 0.8f) }
        }
    }

    /** Opens each dropdown and overflow menu on the screen and measures what appears. */
    private fun auditMenus(name: String) {
        val opens = SemanticsMatcher("opens a menu") {
            it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList || it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() == "More actions"
        }
        val count = rule.onAllNodes(opens).fetchSemanticsNodes().size
        for (index in 0 until count) {
            tap(opens, index)
            runCatching { rule.waitUntil(2_000) { roots().size > 1 } }.onFailure { return@auditMenus }
            rule.waitForIdle()
            inspect("$name menu ${index + 1}", roots().last(), atEnd = true, isWindow = false)
            picture("$name-menu${index + 1}", last = true)
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            rule.waitUntil(4_000) { roots().size == 1 }
        }
    }

    private fun walk(prefix: String, routes: List<Pair<String, Any>> = routes(), pictures: Boolean = true, menus: Boolean = false) {
        rule.runOnUiThread { rule.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        routes.forEach { (name, route) ->
            runCatching {
                go(route)
                audit("$prefix$name", pictures)
            }.onFailure { findings += "$prefix$name | FAILED | ${it.message?.lineSequence()?.firstOrNull()}" }
            if (menus) runCatching {
                go(route)
                auditMenus("$prefix$name")
            }.onFailure { findings += "$prefix$name | MENU FAILED | ${it.message?.lineSequence()?.firstOrNull()}" }
        }
        File(container.appContext.getExternalFilesDir(null), "audit").apply { mkdirs() }.resolve("${prefix}findings.txt").writeText(findings.joinToString("\n"))
        assertEquals("Layout problems:\n" + findings.joinToString("\n"), 0, findings.size)
    }

    private val ownTextSize get() = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale

    @Test fun everyScreenFitsThisPhone() { launch(ThemeMode.DARK, fontScale = ownTextSize); walk("dark-") }
    @Test fun everyMenuFitsThisPhone() { launch(ThemeMode.LIGHT, fontScale = ownTextSize); walk("menu-", pictures = false, menus = true) }

    /** Names and amounts at the long end of what people really enter, with larger text. */
    @Test fun longNamesAndLargeAmountsFit() {
        launch(ThemeMode.LIGHT, fontScale = maxOf(ownTextSize, 1.3f))
        val routes = routes() // Found by the names that are about to change.
        LongExample.apply(container)
        rule.waitUntil(8_000) { snapshot.sources.any { it.name.startsWith("HDFC Regalia") } }
        walk("long-", routes)
    }
}
