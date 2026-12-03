package gistcore

/**
 * A stand-in for Gist's Go core, compiled only into builds without android/syncthing/gistsync.aar
 * (the Go core is built into the same library as Syncthing, from shared/core/gistcore): the same
 * calls as gomobile's Java for it. The app doesn't use it: GoCoreOnPhone sees this build has no
 * Go and leaves every piece to the Kotlin core.
 */
@Suppress("UNUSED_PARAMETER", "unused")
object Gistcore {
    private fun missing(): Nothing = throw UnsupportedOperationException("This build doesn't include the Go core")

    @JvmStatic fun version(): String = ""
    @JvmStatic fun dayForAlarm(date: String, hour: Long, aboutYesterday: Boolean): String = missing()
    @JvmStatic fun lastDays(n: Long, today: String): String = missing()
    @JvmStatic fun newKeyPair(): String = missing()
    @JvmStatic fun checkKeyPair(public: String, private: String): Unit = missing()
    @JvmStatic fun sharedKey(myPrivate: String, theirPublic: String, linkID: String): ByteArray = missing()
    @JvmStatic fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Long): ByteArray = missing()
    @JvmStatic fun pairCode(keyA: String, keyB: String): String = missing()
    @JvmStatic fun seal(key: ByteArray, label: String, plain: ByteArray): ByteArray = missing()
    @JvmStatic fun open(key: ByteArray, label: String, sealed: ByteArray): ByteArray = missing()
    @JvmStatic fun fingerprint(publicKey: String): ByteArray = missing()
    @JvmStatic fun newToken(): ByteArray = missing()
    @JvmStatic fun joinProof(token: ByteArray, scope: String, side: String, publicKey: String, joinedAt: Long): String = missing()
    @JvmStatic fun base32(b: ByteArray): String = missing()
    @JvmStatic fun unbase32(text: String): ByteArray = missing()
    @JvmStatic fun inviteCode(kind: String, fingerprint: ByteArray, token: ByteArray): String = missing()
    @JvmStatic fun parseInvite(text: String): String = missing()
    @JvmStatic fun answerFile(deviceID: String): String = missing()
    @JvmStatic fun encodePreview(preview: String): String = missing()
    @JvmStatic fun decodePreview(text: String): String = missing()
    @JvmStatic fun sealPreview(token: ByteArray, encoded: String): ByteArray = missing()
    @JvmStatic fun openPreview(token: ByteArray, sealed: ByteArray): String = missing()
    @JvmStatic fun declineMark(token: ByteArray): ByteArray = missing()
    @JvmStatic fun easyCodeQR(code: String): String = missing()
    @JvmStatic fun parseEasyCode(text: String): String = missing()
    @JvmStatic fun deviceID(raw: String): String = missing()
    @JvmStatic fun easyTag(token: ByteArray): String = missing()
    @JvmStatic fun devicesFolderID(groupID: String): String = missing()
    @JvmStatic fun linkFolderID(linkID: String): String = missing()
    @JvmStatic fun setupID(tag: String): String = missing()
    @JvmStatic fun devicesLabel(profileName: String): String = missing()
    @JvmStatic fun folderCode(id: String, length: Long): String = missing()
    @JvmStatic fun safeName(name: String): String = missing()
    @JvmStatic fun folderName(id: String, profileName: String, taken: String): String = missing()
    @JvmStatic fun newID(): String = missing()
}
