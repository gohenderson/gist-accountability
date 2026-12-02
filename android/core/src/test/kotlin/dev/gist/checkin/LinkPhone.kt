package dev.gist.checkin

import java.io.File
import java.nio.file.Files

/**
 * What connections and your devices ask of the phone, in memory and recorded: alarms set,
 * comments shown, the profile's picture, answers taken from elsewhere, groups left. Media
 * files are in [media], a folder of its own.
 */
class FakeHost(private val name: String = "Phone") : Host {
    override val alarms = BackupTest.FakeAlarms()
    val media: File = Files.createTempDirectory("gist-media").toFile()
    val shown = mutableListOf<Comment>()
    var picture: ByteArray? = null
    var pictureAt = 0L
    val answered = mutableListOf<Pending>()
    val left = mutableListOf<String>()

    override fun showComments(news: List<Comment>) {
        shown += news
    }
    override fun sharedPicture(): ByteArray? = picture
    override fun pictureChangedAt() = pictureAt
    override fun takePicture(jpeg: ByteArray?, at: Long): Boolean {
        if (at <= pictureAt) return false
        picture = jpeg?.takeIf { it.isNotEmpty() }
        pictureAt = at
        return true
    }
    override fun deviceName() = name
    override fun model() = "Pixel"
    override fun mediaDir() = media
    override fun answeredElsewhere(done: List<Pending>) {
        answered += done
    }
    override fun leftDevices(group: String) {
        left += group
    }

    /** Check-in [id]'s media file [name] (photo-0.jpg, video.mp4, voice.m4a). */
    fun file(id: String, name: String) = File(File(media, id).apply { mkdirs() }, name)

    /** Its photos' contents, in order. */
    fun photos(id: String) = File(media, id).listFiles().orEmpty().filter { it.name.startsWith("photo-") }
        .sortedBy { it.name }.map { String(it.readBytes()) }
}

/**
 * One phone with connections and your devices, on a desktop SQLite, its sync folders plain
 * folders. The clock starts at the real time, as invite proofs are checked against it.
 */
class LinkPhone(name: String = "Alex") {
    val clock = TestClock(System.currentTimeMillis())
    val db = GistDb(JdbcSql.open())
    val host = FakeHost()
    val store = Store(db, "", clock)
    val links = Connections(db, "", { FileFolder(File(it)) }, host, clock)
    val devices get() = Devices(db, "", { FileFolder(File(it)) }, host, clock)
    val comments get() = Comments(db, "", { links.myName.ifEmpty { host.deviceName() } }, clock)

    init {
        links.myName = name
    }

    /** An everyday check-in at noon. */
    fun daily(id: String, name: String = id) =
        Checkin(id = id, name = name, times = listOf(AlarmTime(12, 0)), enabled = true)
}
