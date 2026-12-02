package dev.gist.checkin

import java.io.File

/** What a connection asks of the phone, recorded: alarms set, comments shown. */
class FakeHost(private val name: String = "Phone") : Host {
    override val alarms = BackupTest.FakeAlarms()
    val shown = mutableListOf<Comment>()
    override fun showComments(news: List<Comment>) {
        shown += news
    }
    override fun sharedPicture(): ByteArray? = null
    override fun deviceName() = name
}

/**
 * One phone with connections, on a desktop SQLite, its connection folders plain folders. The
 * clock starts at the real time, as invite proofs are checked against it.
 */
class LinkPhone(name: String = "Alex") {
    val clock = TestClock(System.currentTimeMillis())
    val db = GistDb(JdbcSql.open())
    val host = FakeHost()
    val store = Store(db, "", clock)
    val links = Connections(db, "", { FileFolder(File(it)) }, host, clock)

    init {
        links.myName = name
    }

    /** An everyday check-in at noon. */
    fun daily(id: String, name: String = id) =
        Checkin(id = id, name = name, times = listOf(AlarmTime(12, 0)), enabled = true)
}
