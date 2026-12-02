package dev.gist.checkin

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout

/**
 * The comments on a check-in, task or note (one of yours, or one a connection shares): oldest
 * first, then a box to write one. Yours can be edited or deleted. Opening it counts them as seen
 * on this device.
 */
class CommentsActivity : BaseActivity() {
    private val thread: String get() = intent.getStringExtra(EXTRA_THREAD).orEmpty()
    private var box: EditText? = null
    private var scroll: android.widget.ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (thread.isEmpty()) return finish()
        render(savedInstanceState?.getString(STATE_DRAFT))
    }

    override fun onResume() {
        super.onResume()
        render()
        // Bring in what's new (and send what's waiting).
        Connections.syncInBackground(this) { render() }
        Devices.syncInBackground(this) { render() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        box?.let { outState.putString(STATE_DRAFT, it.text.toString()) }
    }

    private fun render(draft: String? = null) {
        val text = draft ?: box?.text?.toString().orEmpty()
        val y = scroll?.scrollY ?: 0
        val comments = Comments(this)
        comments.markSeen(thread)
        Notif.clearComments(this, thread)
        val on = commentTitle(this, thread) ?: intent.getStringExtra(EXTRA_TITLE).orEmpty()

        val col = column()
        col.add(header("Comments", on.ifBlank { null }))
        val list = comments.on(thread)
        if (list.isEmpty()) col.add(muted("No comments yet.").apply { tag = "no-comments" }, dp(16))
        for (c in list) col.add(commentCard(c), dp(12))

        val write = card()
        box = EditText(this).apply {
            hint = "Write a comment"
            setText(text)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            filters = arrayOf<android.text.InputFilter>(android.text.InputFilter.LengthFilter(Comments.MAX_LENGTH))
            tag = "comment-new"
        }
        write.add(box!!)
        val actions = row().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        actions.addWrapped(primaryButton("Send") { send() }.apply { tag = "comment-send" })
        write.add(actions, dp(6))
        col.add(write, dp(16))
        scroll = screen(col).also {
            setContentView(it)
            it.restoreScroll(y)
        }
    }

    private fun commentCard(c: Comment): LinearLayout = card().apply {
        tag = "comment:${c.id}"
        val edited = if (c.updatedAt > c.at) " · edited" else ""
        add(muted("${if (c.mine) "You" else c.authorName.ifBlank { "Someone" }} · ${CheckinText.doneText(c.at)}$edited", 13f)
            .apply { tag = "comment-by:${c.id}" })
        add(label(c.text, 15f).apply {
            setTextIsSelectable(true)
            tag = "comment-text:${c.id}"
        }, dp(4))
        if (c.mine) {
            val actions = row().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            actions.addWrapped(textButton("Edit") { edit(c) }.apply { tag = "comment-edit:${c.id}" })
            actions.addWrapped(textButton("Delete", colorOf(R.color.bad)) { delete(c) }.apply { tag = "comment-delete:${c.id}" }, dp(4))
            add(actions, dp(2))
        }
    }

    private fun send() {
        val text = box?.text?.toString().orEmpty()
        if (Comments(this).add(thread, text) == null) return
        box?.setText("")
        render("")
        scroll?.post { scroll?.fullScroll(android.view.View.FOCUS_DOWN) }
        shareNow()
    }

    private fun edit(c: Comment) {
        val field = EditText(this).apply {
            setText(c.text)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 10
            filters = arrayOf<android.text.InputFilter>(android.text.InputFilter.LengthFilter(Comments.MAX_LENGTH))
            tag = "comment-edit-text"
        }
        AlertDialog.Builder(this)
            .setTitle("Edit comment")
            .setView(dialogBody { add(field) })
            .setPositiveButton("Save") { _, _ ->
                if (Comments(this).edit(c.id, field.text.toString())) {
                    render()
                    shareNow()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete(c: Comment) {
        AlertDialog.Builder(this)
            .setTitle("Delete this comment?")
            .setMessage("It goes for everyone who can see it.")
            .setPositiveButton("Delete") { _, _ ->
                if (Comments(this).delete(c.id)) {
                    render()
                    shareNow()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Sends it on now, to your devices and the people it's shared with. */
    private fun shareNow() {
        Connections.syncInBackground(this) { render() }
        Devices.syncInBackground(this) { render() }
    }

    companion object {
        const val EXTRA_THREAD = "thread"
        const val EXTRA_TITLE = "title"
        private const val STATE_DRAFT = "draft"

        fun intent(context: Context, thread: String, title: String = ""): Intent =
            Intent(context, CommentsActivity::class.java).putExtra(EXTRA_THREAD, thread).putExtra(EXTRA_TITLE, title)
    }
}
