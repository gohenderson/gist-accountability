package dev.gist.checkin

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A description, full screen: easier to read and edit than the box on the edit page.
 *
 * - **Editing** ([edit], a check-in of yours): the text fills the page and scrolls (with a
 *   scrollbar), above the keyboard. **Done** keeps the changes; **Cancel** (or Back, after
 *   asking) drops them.
 * - **Reading** ([read]: Show all on a card): the same, but it can't be changed; the text can be
 *   selected and copied.
 */
class DescriptionActivity : BaseActivity() {
    override val hasMenu: Boolean get() = false

    private val checkinId: String? get() = intent.getStringExtra(EXTRA_ID)
    private val editing: Boolean get() = checkinId != null
    private var editor: EditText? = null
    private var original = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store(this)
        val c = checkinId?.let { store.checkin(it) }
        if (editing && c == null) return finish()
        val title = c?.name ?: intent.getStringExtra(EXTRA_TITLE).orEmpty()
        original = c?.description ?: intent.getStringExtra(EXTRA_TEXT).orEmpty()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = row().apply { gravity = Gravity.CENTER_VERTICAL }
        if (editing) bar.addWrapped(textButton("Cancel") { cancel() }.apply { tag = "description-cancel" })
        bar.addWeighted(label(title.ifBlank { "Description" }, 18f, bold = true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = if (editing) Gravity.CENTER else Gravity.START
            tag = "description-title"
        })
        // Reading one of your notes: Edit opens it for editing.
        intent.getStringExtra(EXTRA_EDIT)?.takeIf { !editing }?.let { id ->
            bar.addWrapped(textButton("Edit") {
                startActivity(edit(this, id))
                finish()
            }.apply { tag = "description-edit" })
        }
        bar.addWrapped(textButton(if (editing) "Done" else "Close") { if (editing) done() else finish() }.apply {
            tag = if (editing) "description-done" else "description-close"
        })
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        val text: TextView = if (editing) EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = false
            hint = "Description: what it's about, notes"
            gravity = Gravity.TOP or Gravity.START
            setText(savedInstanceState?.getString(STATE_TEXT) ?: original)
            editor = this
        } else TextView(this).apply {
            text = original
            hint = "Nothing written yet."
            setTextIsSelectable(true)
            setTextColor(colorOf(R.color.on_surface))
            gravity = Gravity.TOP or Gravity.START
            movementMethod = android.text.method.ScrollingMovementMethod()
        }
        text.apply {
            tag = "description-text"
            textSize = 17f
            setLineSpacing(0f, 1.15f)
            // A view made in code has no scrollbar drawable (XML styles give one): give it one
            // first, or changing how the scrollbar shows crashes.
            verticalScrollbarThumbDrawable = android.graphics.drawable.GradientDrawable().apply {
                setColor(colorOf(R.color.on_surface) and 0x00FFFFFF or 0x66000000)
                cornerRadius = dp(2).toFloat()
                setSize(dp(4), dp(48))
            }
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }
        root.addView(text, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        setContentView(root)

        // Edge to edge: clear of the status and navigation bars, and of the keyboard.
        val pad = dp(16)
        root.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + maxOf(bars.bottom, ime.bottom))
                insets
            }
        } else {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        if (editing && savedInstanceState == null) {
            editor?.let { f ->
                f.requestFocus()
                f.setSelection(f.text.length)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { outState.putString(STATE_TEXT, it.text.toString()) }
    }

    private val changed: Boolean get() = editor?.text?.toString()?.trim().orEmpty() != original.trim()

    private fun done() {
        val id = checkinId ?: return finish()
        val text = editor?.text?.toString()?.trim().orEmpty()
        Store(this).updateCheckin(id) { it.copy(description = text) }
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    private fun cancel() {
        setResult(RESULT_CANCELED)
        finish()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!editing || !changed) return super.onBackPressed()
        AlertDialog.Builder(this)
            .setTitle("Keep your changes?")
            .setPositiveButton("Keep") { _, _ -> done() }
            .setNegativeButton("Discard") { _, _ -> cancel() }
            .setNeutralButton("Keep editing", null)
            .show()
    }

    companion object {
        const val EXTRA_ID = "checkinId"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_EDIT = "editId"
        private const val STATE_TEXT = "text"

        /** Edit check-in [id]'s description, full screen (the result has the new text). */
        fun edit(context: Context, id: String) = Intent(context, DescriptionActivity::class.java).putExtra(EXTRA_ID, id)

        /** Read [text] (titled [title]) full screen; with [editId] (one of yours), it can be edited. */
        fun read(context: Context, title: String, text: String, editId: String? = null) =
            Intent(context, DescriptionActivity::class.java)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_EDIT, editId)
    }
}
