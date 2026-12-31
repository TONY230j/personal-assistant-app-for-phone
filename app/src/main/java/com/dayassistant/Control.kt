package com.dayassistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.*

/** Does steps inside other apps, only after you give a command. A bar with a Stop button shows the whole time. */
class Control : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var bar: LinearLayout? = null
    private var answer: CompletableDeferred<Boolean>? = null
    private class Seen(val pkg: String, val items: List<Item>, val nodes: List<AccessibilityNodeInfo>)
    private class Halt(message: String) : Exception(message)

    override fun onServiceConnected() { on = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) = Unit // nothing is watched; the screen is read only during a command
    override fun onInterrupt() = Unit
    override fun onUnbind(i: Intent?): Boolean { on = null; job?.cancel(); hide(); return super.onUnbind(i) }
    override fun onDestroy() { on = null; scope.cancel(); super.onDestroy() }

    fun start(goal: String, app: String, pkg: String) {
        job?.cancel()
        job = scope.launch {
            val said = try { withTimeout(180_000) { drive(goal, app, pkg) } }
                catch (e: TimeoutCancellationException) { "Stopped after 3 minutes." } catch (e: Halt) { e.message!! }
                catch (e: CancellationException) { withContext(NonCancellable) { hide() }; throw e } catch (e: Exception) { "Stopped: ${e.message ?: "something went wrong"}" }
            last = said; Sync.status.value = said
            show(said, "Close" to { hide() }); delay(8000); hide()
        }
    }

    private suspend fun drive(goal: String, app: String, first: String): String {
        val done = mutableListOf("opened $app"); val before = mutableListOf<String>(); val allowed = mutableSetOf(first)
        var scrolls = 0
        show("Working: $goal", "Stop" to ::stop)
        delay(1500)
        repeat(20) {
            val s = look(allowed) ?: throw Halt("I cannot read this screen.")
            if (Guide.blocked(s.pkg, label(s.pkg))) throw Halt("I do not work inside bank, payment or password apps.")
            if (s.pkg !in allowed) { if (!ask("This opened ${label(s.pkg)}. Continue there?")) throw Halt("Stopped."); allowed += s.pkg; return@repeat }
            val move = Guide.next(goal, done, s.items) ?: withContext(Dispatchers.IO) { Brain.use(applicationContext) { it.pilot(Guide.prompt(goal, done, s.items)) } }.let { Guide.read(it, s.items) }
                ?: Move.Scroll // an answer that does not fit the screen is never acted on
            if (move is Move.Finish) return move.say
            val sig = "$move|${s.items}"
            if (before.count { it == sig } >= 1) throw Halt("I got stuck, because the screen did not change. Done so far: ${done.joinToString(", ")}.")
            before += sig
            // The screen may have changed while the AI was thinking.
            val now = look(allowed); if (now == null || now.items != s.items) { before -= sig; return@repeat }
            when (move) {
                is Move.Tap -> { val i = now.items[move.at]
                    if (Guide.risky(i) && !ask("Tap \"${i.label.ifBlank { i.code.ifBlank { "a button with no name" } }.take(60)}\"?")) throw Halt("Stopped. I did not tap it.")
                    val same = look(allowed)?.let { l -> l.items.getOrNull(move.at) == i && l.pkg == now.pkg } == true
                    if (!same) return@repeat
                    tap(look(allowed)!!.nodes[move.at]); done += "tapped \"${i.label.ifBlank { i.code }}\""; scrolls = 0 }
                is Move.Type -> { if (Guide.secret(now.items[move.at].label + " " + now.items[move.at].code)) throw Halt("This asks for a password or code. Please type it yourself.")
                    val n = now.nodes[move.at]; n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, move.text) })) throw Halt("I could not type here.")
                    done += "typed \"${move.text}\"" }
                Move.Enter -> { val f = now.items.indexOfFirst { it.kind == "field" && it.state.isNotEmpty() }
                    if (f < 0) return@repeat
                    val i = now.items[f]
                    // Enter searches in a search box, but it could send in a chat.
                    if (!Regex("search|find|query|url|address", RegexOption.IGNORE_CASE).containsMatchIn(i.label + i.code) && !ask("Press Enter? It could send \"${i.state.take(60)}\".")) throw Halt("Stopped before Enter.")
                    look(allowed)?.nodes?.getOrNull(f)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id); done += "pressed enter" }
                Move.Scroll -> { if (++scrolls > 5) throw Halt("I scrolled but could not find it.")
                    val l = list(rootInActiveWindow); if (l?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) != true) throw Halt("I could not find \"$goal\" on this screen.")
                    done += "scrolled down" }
                Move.Back -> { performGlobalAction(GLOBAL_ACTION_BACK); done += "went back" }
                is Move.Finish -> Unit
            }
            show("${done.last()}\nGoal: $goal", "Stop" to ::stop)
            delay(1300)
        }
        throw Halt("I stopped after 20 steps. Done: ${done.takeLast(3).joinToString(", ")}.")
    }

    private fun stop() { job?.cancel(); last = "You stopped it."; Sync.status.value = last }

    private suspend fun look(allowed: Set<String>): Seen? {
        repeat(6) {
            val root = rootInActiveWindow
            if (root != null && root.packageName != packageName && root.packageName != "com.android.systemui") {
                val pkg = root.packageName.toString()
                if (pkg !in allowed || Guide.blocked(pkg)) return Seen(pkg, emptyList(), emptyList()) // not read before you agree
                val items = ArrayList<Item>(); val nodes = ArrayList<AccessibilityNodeInfo>(); walk(root, items, nodes, 0)
                if (items.isNotEmpty()) return Seen(pkg, items, nodes)
            }
            delay(700)
        }
        return null
    }

    private fun walk(n: AccessibilityNodeInfo, items: MutableList<Item>, nodes: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || items.size >= 45 || !n.isVisibleToUser) return
        val code = n.viewIdResourceName?.substringAfter(":id/").orEmpty()
        val own = (n.contentDescription ?: n.text)?.toString()?.replace('\n', ' ')?.replace('"', '\'')?.trim().orEmpty()
        fun add(i: Item) { items += i; nodes += n }
        when {
            n.isPassword -> throw Halt("This screen asks for a password. Please do it yourself.")
            n.isEditable -> { add(Item((n.hintText ?: n.contentDescription ?: "").toString().take(60), "field", if (n.isShowingHintText) "" else n.text?.toString().orEmpty().take(80), code)); return }
            n.isCheckable && (n.isClickable || own.isNotEmpty()) -> { add(Item(own.ifEmpty { inside(n) }.ifEmpty { beside(n) }.take(80), "switch", if (n.isChecked) "on" else "off", code)); return }
            n.isClickable -> {
                val sw = find(n) { it.isCheckable }
                val big = Rect().also { n.getBoundsInScreen(it) }.height() > resources.displayMetrics.heightPixels * 0.6
                if (!big) { add(Item(own.ifEmpty { inside(n) }.take(80), if (sw != null) "switch" else "button", sw?.let { if (it.isChecked) "on" else "off" }.orEmpty(), code)) 
                    if (own.isNotEmpty() || find(n) { it !== n && it.isClickable } == null) return }
            }
            own.isNotEmpty() -> add(Item(own.take(80), "text", "", code))
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, items, nodes, depth + 1) }
    }
    private fun inside(n: AccessibilityNodeInfo): String { val out = ArrayList<String>()
        fun go(x: AccessibilityNodeInfo, d: Int) { if (d > 8 || out.size > 4) return; (x.contentDescription ?: x.text)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it.replace('\n', ' ').replace('"', '\'') }; for (i in 0 until x.childCount) x.getChild(i)?.let { go(it, d + 1) } }
        for (i in 0 until n.childCount) n.getChild(i)?.let { go(it, 0) }; return out.distinct().joinToString(", ") }
    private fun beside(n: AccessibilityNodeInfo) = n.parent?.let(::inside).orEmpty()
    private fun find(n: AccessibilityNodeInfo, d: Int = 0, ok: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (ok(n)) return n; if (d > 12) return null
        for (i in 0 until n.childCount) n.getChild(i)?.let { find(it, d + 1, ok) }?.let { return it }; return null
    }
    private fun list(root: AccessibilityNodeInfo?) = root?.let { r -> find(r) { it.isScrollable && Rect().also(it::getBoundsInScreen).let { b -> b.height() > resources.displayMetrics.heightPixels / 3 } } }

    private fun tap(n: AccessibilityNodeInfo) {
        if (generateSequence(n) { it.parent }.take(4).firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        val r = Rect().also(n::getBoundsInScreen)
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }, 0, 60)).build(), null, null)
    }
    private fun label(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private suspend fun ask(q: String): Boolean {
        val a = CompletableDeferred<Boolean>().also { answer = it }
        show(q, "No" to { a.complete(false) }, "Yes" to { a.complete(true) })
        return (withTimeoutOrNull(60_000) { a.await() } ?: false).also { answer = null; if (it) show("Working...", "Stop" to ::stop); delay(400) }
    }

    private fun show(text: String, vararg buttons: Pair<String, () -> Unit>) {
        hide(); val d = resources.displayMetrics.density; fun dp(x: Int) = (x * d).toInt()
        val v = LinearLayout(this).apply {
            setBackgroundColor(Color.rgb(15, 60, 52)); setPadding(dp(16), dp(10), dp(8), dp(10)); gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { this.text = text; setTextColor(Color.WHITE); textSize = 14f; maxLines = 4 }, LinearLayout.LayoutParams(0, -2, 1f))
            buttons.forEach { (t, f) -> addView(Button(context).apply { this.text = t; filterTouchesWhenObscured = true; setOnClickListener { f() } }) }
        }
        val p = WindowManager.LayoutParams(-1, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM; y = dp(56) }
        getSystemService(WindowManager::class.java).addView(v, p); bar = v
    }
    private fun hide() { bar?.let { b -> runCatching { getSystemService(WindowManager::class.java).removeView(b) } }; bar = null }

    companion object {
        @Volatile var on: Control? = null
        var last = ""
        fun allowed(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').any { android.content.ComponentName.unflattenFromString(it) == android.content.ComponentName(c, Control::class.java) }
    }
}
