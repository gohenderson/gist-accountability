package dev.gist.checkin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast

/**
 * The profile you're on (the badge at the top right opens it, and Settings): its picture, its
 * name, and your name as the people you connect with see it; at the bottom, deleting it.
 * Pictures go to your other devices and to the people you're connected with. Profiles are
 * switched and made in the ☰ menu's rail.
 */
class ProfileActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pictureFor = savedInstanceState?.getString(STATE_PICTURE_FOR)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pictureFor?.let { outState.putString(STATE_PICTURE_FOR, it) }
    }

    override fun onPause() {
        super.onPause()
        saveMyName()
    }

    private var myNameField: EditText? = null

    private fun saveMyName() {
        val f = myNameField ?: return
        val links = Connections(this)
        if (f.text.toString().trim() != links.myName) links.myName = f.text.toString()
    }

    private fun render() {
        saveMyName()
        val col = column()
        col.add(header("Profile"))
        col.add(thisProfileCard(), dp(20))
        col.add(deleteButton(), dp(28))
        setContentView(screen(col))
    }

    /** The profile you're on: its picture (tap to change), its name, and your name for people. */
    private fun thisProfileCard() = card().apply {
        tag = "this-profile"
        val id = profileId
        val name = Profiles.name(this@ProfileActivity, id)
        val r = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        r.addWrapped(AvatarView(this@ProfileActivity, id, name, 72).apply {
            tag = "this-profile-picture"
            contentDescription = "$name's picture. Change it"
            isClickable = true
            setOnClickListener { pictureChoices(id) }
        })
        r.addWeighted(column().apply {
            add(label(name, 22f, bold = true).apply { tag = "this-profile-name" })
            add(muted(if (ProfilePicture.has(this@ProfileActivity, id)) "Tap the picture to change it" else "Tap the circle to add a picture", 13f), dp(2))
        }, startMargin = dp(16))
        r.addWrapped(textButton("Rename") { ProfileUi.rename(this@ProfileActivity, id) { render() } }.apply { tag = "this-profile-rename" })
        add(r)
        add(sectionTitle("Your name"), dp(16))
        add(muted("People you connect with see it, with this profile's picture.", 13f), dp(2))
        myNameField = EditText(context).apply {
            setText(Connections(this@ProfileActivity).myName)
            hint = "Your name"
            tag = "my-name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSingleLine = true
            setOnFocusChangeListener { _, has -> if (!has) saveMyName() }
        }
        add(myNameField!!, dp(4))
    }

    /** Deleting this profile (not the first one, which everything falls back to). */
    private fun deleteButton(): android.view.View =
        if (profileId == Profiles.DEFAULT) muted("This is your first profile. It can't be deleted.", 13f).apply { tag = "delete-profile-none" }
        else dangerButton("Delete profile") { ProfileUi.delete(this, profileId) }.apply { tag = "delete-profile" }

    // ---------------------------------------------------------------- profile pictures

    /** The profile whose picture is being chosen. */
    private var pictureFor: String? = null

    /** Choose a picture for profile [id], or remove the one it has. */
    private fun pictureChoices(id: String) {
        if (!ProfilePicture.has(this, id)) return pickPicture(id)
        val options = listOf(
            DialogOption("Choose a picture…", tag = "picture-choose"),
            DialogOption("Remove the picture", "Shows the first letter of the name instead.", "picture-remove"),
        )
        pickDialog("${Profiles.name(this, id)}'s picture", options) { i ->
            if (i == 0) pickPicture(id) else {
                ProfilePicture.remove(this, id)
                render()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pickPicture(id: String) {
        pictureFor = id
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
            REQ_PICTURE
        )
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val id = pictureFor
        val uri = data?.data
        if (requestCode != REQ_PICTURE || resultCode != RESULT_OK || id == null || uri == null) return
        pictureFor = null
        try {
            ProfilePicture.set(this, id, uri)
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't use that picture: ${e.message}", Toast.LENGTH_LONG).show()
        }
        render()
    }


    companion object {
        private const val REQ_PICTURE = 21
        private const val STATE_PICTURE_FOR = "pictureFor"

        fun intent(context: Context) = Intent(context, ProfileActivity::class.java)
    }
}
