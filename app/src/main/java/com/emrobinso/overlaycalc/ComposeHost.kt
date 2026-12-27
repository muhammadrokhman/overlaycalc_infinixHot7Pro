package com.emrobinso.overlaycalc

import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

private class HostOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** Dasar panel Compose di jendela overlay (tanpa Activity, jadi tanpa Dialog). */
abstract class ComposePanel(
    protected val ctx: Context,
    protected val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) : Panel {
    private val owner = HostOwner()
    private var input: EditText? = null
    private val compose by lazy {
        ComposeView(ctx).apply {
            setContent {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(p.opBg), onPrimary = Color(p.opFg),
                        secondaryContainer = Color(p.funcBg), onSecondaryContainer = Color(p.funcFg),
                        background = Color(p.bg), onBackground = Color(p.display),
                        surface = Color(p.bg), onSurface = Color(p.display),
                        onSurfaceVariant = Color(p.displaySub), surfaceContainer = Color(p.barBg)
                    )
                ) { Body() }
            }
        }
    }

    override val view: View get() = compose

    @Composable
    protected abstract fun Body()

    fun installOwners(windowRoot: View) {
        windowRoot.setViewTreeLifecycleOwner(owner)
        windowRoot.setViewTreeSavedStateRegistryOwner(owner)
    }

    override fun endInput() {
        val e = input ?: return
        input = null
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(e.windowToken, 0)
        e.clearFocus()
        setWindowFocusable(false)
    }

    override fun dispose() {
        endInput()
        compose.disposeComposition()
        owner.destroy()
    }

    private fun beginInput(e: EditText) {
        input = e
        setWindowFocusable(true)
        e.postDelayed({
            if (input === e) {
                e.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    /** Kolom isian memakai EditText asli supaya keyboard bekerja di overlay. */
    @Composable
    protected fun Field(
        value: String,
        hint: String,
        onChange: (String) -> Unit,
        modifier: Modifier = Modifier.fillMaxWidth(),
        lines: Int = 1,
        number: Boolean = false,
        secret: Boolean = false,
        ref: ((EditText) -> Unit)? = null
    ) {
        val change by rememberUpdatedState(onChange)
        AndroidView(
            modifier = modifier,
            factory = { c ->
                EditText(c).apply {
                    setTextColor(p.digitFg)
                    setHintTextColor(p.displaySub)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setBackgroundColor(p.digitBg)
                    val pad = (6 * c.resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                    inputType = when {
                        number -> InputType.TYPE_CLASS_NUMBER
                        secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        else -> InputType.TYPE_CLASS_TEXT
                    }
                    if (lines > 1) {
                        minLines = lines
                        maxLines = lines + 3
                    }
                    setText(value)
                    setOnTouchListener { _, ev ->
                        if (ev.action == MotionEvent.ACTION_DOWN) beginInput(this)
                        false
                    }
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            change(s.toString())
                        }
                    })
                }
            },
            update = { e ->
                e.hint = hint
                if (e.text.toString() != value) {
                    e.setText(value)
                    e.setSelection(value.length)
                }
                ref?.invoke(e)
            }
        )
    }

    /** Field dengan tombol ✕ (kosongkan) dan 📋 (tempel dari clipboard). */
    @Composable
    protected fun ActionField(
        value: String,
        hint: String,
        onChange: (String) -> Unit,
        lines: Int = 1,
        ref: ((EditText) -> Unit)? = null,
        onEmptyClipboard: () -> Unit = {}
    ) {
        val box = remember { arrayOfNulls<EditText>(1) }
        val buttons: @Composable () -> Unit = {
            Chip("✕") {
                box[0]?.text?.clear()
                onChange("")
            }
            Chip("📋") { box[0]?.let { paste(it, onEmptyClipboard) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(value, hint, onChange, Modifier.weight(1f), lines, ref = {
                box[0] = it
                ref?.invoke(it)
            })
            if (lines > 1) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { buttons() } else buttons()
        }
    }

    /** Android 10+ hanya mengizinkan baca clipboard saat jendela fokus, jadi tunggu fokusnya dulu. */
    private fun paste(e: EditText, onEmpty: () -> Unit, tries: Int = 10) {
        if (tries == 10) beginInput(e)
        if (input !== e) return
        if (!e.hasWindowFocus() && tries > 0) {
            e.postDelayed({ paste(e, onEmpty, tries - 1) }, 100)
            return
        }
        val text = try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        } catch (ex: Exception) {
            null
        }
        if (text.isNullOrEmpty()) {
            onEmpty()
            return
        }
        val a = e.selectionStart.coerceAtLeast(0)
        val b = e.selectionEnd.coerceAtLeast(0)
        e.text.replace(minOf(a, b), maxOf(a, b), text)
    }

    @Composable
    protected fun Chip(label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        Text(
            label,
            color = Color(if (on) p.opFg else p.funcFg).copy(alpha = if (enabled) 1f else 0.35f),
            fontSize = 12.sp,
            maxLines = 1,
            modifier = Modifier
                .background(Color(if (on) p.opBg else p.funcBg), RoundedCornerShape(9.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 6.dp)
        )
    }

    @Composable
    protected fun Note(text: String) {
        Text(text, fontSize = 11.sp, color = Color(p.displaySub))
    }

    @Composable
    protected fun Head(text: String) {
        Text(text, fontSize = 13.sp, color = Color(p.display))
    }

    @Composable
    protected fun Confirm(message: String, onNo: () -> Unit, onYes: () -> Unit) {
        Box(
            Modifier.fillMaxSize().background(Color(0xCC000000)).clickable { },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.padding(16.dp).background(Color(p.barBg), RoundedCornerShape(12.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(message, fontSize = 13.sp, color = Color(p.barFg))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Batal", onClick = onNo)
                    Chip("Ya", true, onClick = onYes)
                }
            }
        }
    }
}
