import CryptoKit
import XCTest
@testable import GistCore

/// The shared sync test files (shared/sync, made by make_vectors.py), the same ones the
/// Android app's SyncVectorsTest checks: keys, encryption, invite codes and a folder written
/// as Android writes it, so an iPhone and an Android phone sync with each other.
final class SyncVectorsTests: XCTestCase {
    static let shared: URL = {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { url.deleteLastPathComponent() }
        return url.appendingPathComponent("shared/sync/files")
    }()

    private var v: JSONObject!

    override func setUpWithError() throws {
        v = try XCTUnwrap(JSONText.object(try Data(contentsOf: Self.shared.appendingPathComponent("vectors.json"))))
    }

    private func hex(_ s: String) -> Data {
        var d = Data()
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            d.append(UInt8(s[i..<j], radix: 16)!)
            i = j
        }
        return d
    }

    private func s(_ path: String) -> String {
        let parts = path.split(separator: ".").map(String.init)
        var o: JSONObject = v
        for p in parts.dropLast() { o = o.object(p)! }
        return o.string(parts.last!)
    }

    func testKeysAgreeAndShowTheSameCode() throws {
        let k1 = try XCTUnwrap(LinkCrypto.sharedKey(myPrivate: s("a.private"), theirPublic: s("b.public"), linkId: s("link")))
        let k2 = try XCTUnwrap(LinkCrypto.sharedKey(myPrivate: s("b.private"), theirPublic: s("a.public"), linkId: s("link")))
        XCTAssertEqual(k1, hex(s("sharedKeyHex")))
        XCTAssertEqual(k1, k2)
        XCTAssertEqual(LinkCrypto.code(s("a.public"), s("b.public")), s("code"))
        XCTAssertEqual(LinkCrypto.publicKey(of: s("a.private")), s("a.public"))
    }

    func testSealsTheSameBytes() throws {
        let key = hex(s("sharedKeyHex"))
        let nonce = try AES.GCM.Nonce(data: hex(s("seal.nonceHex")))
        let sealed = LinkCrypto.seal(key: key, label: s("seal.label"), plain: Data(s("seal.plain").utf8), nonce: nonce)
        XCTAssertEqual(sealed.base64EncodedString(), s("seal.sealedBase64"))
        let opened = LinkCrypto.open(key: key, label: s("seal.label"), sealed: try XCTUnwrap(Data(base64Encoded: s("seal.sealedBase64"))))
        XCTAssertEqual(opened.map { String(decoding: $0, as: UTF8.self) }, s("seal.plain"))
        XCTAssertNil(LinkCrypto.open(key: key, label: "elsewhere", sealed: sealed), "moved to another path")
    }

    func testInviteCodesAndProofs() throws {
        let inv = LinkInvite(kind: "c", fingerprint: hex(s("invite.fingerprintHex")), token: hex(s("invite.tokenHex")))
        XCTAssertEqual(inv.code, s("invite.code"))
        XCTAssertEqual(inv.qr, s("invite.qr"))
        XCTAssertEqual(LinkInvite.parse(s("invite.code").lowercased()), inv)
        XCTAssertEqual(LinkInvite.parse(s("invite.qr")), inv)
        XCTAssertEqual(LinkInvites.fingerprint(s("a.public")), hex(s("invite.fingerprintHex")))
        let joinedAt = try XCTUnwrap(v.object("proof")?.int("joinedAt"))
        XCTAssertEqual(LinkInvites.proof(token: inv.token, scope: s("proof.scope"), side: s("proof.side"),
                                         publicKey: s("proof.publicKey"), joinedAt: joinedAt), s("proof.proof"))
    }

    func testReadsAFolderAndroidWrote() throws {
        let f = FileFolder(Self.shared.appendingPathComponent("folder"))
        XCTAssertEqual(LinkProtocol.linkId(f), s("link"))
        let b = try XCTUnwrap(LinkProtocol.hello(f, "sideb"))
        XCTAssertEqual(b.name, "Jess")
        XCTAssertEqual(b.proof, s("proof.proof"))
        let token = hex(s("invite.tokenHex"))
        XCTAssertTrue(LinkInvites.proves(b, token: token, scope: s("link"), expires: Int.max))
        XCTAssertFalse(LinkInvites.proves(b, token: token, scope: s("link"), expires: 0), "too late")
        XCTAssertEqual(LinkProtocol.sides(f, mySide: "sideb"), ["sidea"])
        XCTAssertEqual(LinkProtocol.readUpTo(f, reader: "sideb", side: "sidea"), 1)

        let key = hex(s("sharedKeyHex"))
        let (seq, items) = LinkProtocol.receive(f, linkId: s("link"), side: "sidea", key: key, seq: 0, have: [:])
        XCTAssertEqual(seq, 2)
        let expected = try XCTUnwrap(v.object("folder")?.object("items"))
        XCTAssertEqual(Set(items.keys), Set(expected.keys))
        for (id, json) in items { XCTAssertEqual(try JSONText.parse(json), expected[id]) }
        // From change 1 on, too.
        let after1 = try XCTUnwrap(v.object("folder")?.object("afterChange1"))
        var have: [String: String] = [:]
        for (id, j) in after1.pairs { have[id] = JSONText.string(j) }
        let (seq2, items2) = LinkProtocol.receive(f, linkId: s("link"), side: "sidea", key: key, seq: 1, have: have)
        XCTAssertEqual(seq2, 2)
        XCTAssertEqual(Set(items2.keys), ["walk"])
    }

    // MARK: your devices

    func testReadsAMyDevicesFolderAndroidWrote() throws {
        let f = FileFolder(Self.shared.appendingPathComponent("devices"))
        let group = s("devices.group")
        XCTAssertEqual(JSONText.object(f.read(Devices.marker))?.string("group"), group)
        // B joined with A's invite (kind d), proving the token for the group.
        let inv = LinkInvite(kind: "d", fingerprint: hex(s("devices.invite.fingerprintHex")), token: hex(s("devices.invite.tokenHex")))
        XCTAssertEqual(inv.code, s("devices.invite.code"))
        XCTAssertEqual(inv.qr, s("devices.invite.qr"))
        XCTAssertEqual(LinkInvites.fingerprint(s("a.public")), inv.fingerprint)
        let b = try XCTUnwrap(LinkProtocol.hello(f, "sideb"))
        XCTAssertEqual(b.proof, s("devices.proof"))
        XCTAssertTrue(LinkInvites.proves(b, token: inv.token, scope: group, expires: Int.max))
        // A let B in: the group key, sealed for B.
        let pair = try XCTUnwrap(LinkCrypto.sharedKey(myPrivate: s("b.private"), theirPublic: s("a.public"), linkId: group))
        let name = "from-sidea/key-sideb.gist"
        let body = try XCTUnwrap(LinkCrypto.open(key: pair, label: "\(group)/\(name)", sealed: try XCTUnwrap(f.read(name))))
        let o = try XCTUnwrap(JSONText.object(body))
        XCTAssertEqual(Data(base64Encoded: o.string("key")), hex(s("devices.groupKeyHex")))
        XCTAssertEqual(o.int("epoch", -1), 0)
        // What A published, with the group key.
        let (seq, items) = LinkProtocol.receive(f, linkId: group, side: "sidea", key: hex(s("devices.groupKeyHex")), seq: 0, have: [:])
        XCTAssertEqual(seq, 1)
        let expected = try XCTUnwrap(v.object("devices")?.object("items"))
        XCTAssertEqual(Set(items.keys), Set(expected.keys))
        for (id, json) in items { XCTAssertEqual(try JSONText.parse(json), expected[id]) }
        // A's preview for whoever has the code, in the folder.
        let p = try XCTUnwrap(Handshake.preview(f, token: inv.token))
        XCTAssertEqual(p.device, s("preview.device"))
        XCTAssertNil(Handshake.preview(f, token: hex(s("invite.tokenHex"))), "another code's")
    }

    // MARK: making a connection

    func testAutomaticCodes() throws {
        let d = try XCTUnwrap(EasyCode.parse(s("easy.devicesQr")))
        XCTAssertEqual(d.invite.code, s("devices.invite.code"))
        XCTAssertEqual(d.deviceId, s("easy.deviceId"))
        XCTAssertEqual(d.folderId, s("easy.devicesFolderId"))
        XCTAssertNil(d.name)
        XCTAssertEqual(d.qr, s("easy.devicesQr"))
        XCTAssertEqual(EasyCode.parse(s("easy.devicesQr").lowercased().replacingOccurrences(of: "gistec1:", with: "GISTEC1:"))?.invite, d.invite)
        let c = try XCTUnwrap(EasyCode.parse(s("easy.personQr")))
        XCTAssertEqual(c.invite.kind, "c")
        XCTAssertEqual(c.name, s("easy.personName"))
        XCTAssertEqual(c.folderId, s("easy.linkFolderId"))
        XCTAssertEqual(c.qr, s("easy.personQr"))
        XCTAssertNil(EasyCode.parse(s("invite.qr")), "a manual code")
        XCTAssertEqual(EasyIds.tag(hex(s("devices.invite.tokenHex"))), s("easy.tag"))
        XCTAssertEqual(EasyIds.setupId(s("easy.tag")), s("easy.setupId"))
        XCTAssertEqual(EasyIds.folderId(s("devices.group")), s("easy.devicesFolderId"))
        XCTAssertEqual(EasyIds.linkFolderId(s("link")), s("easy.linkFolderId"))
        XCTAssertEqual(Handshake.answerFile(s("easy.deviceId")), s("easy.answerFile"))
    }

    func testPreviewsAndAnswers() throws {
        let token = hex(s("preview.tokenHex"))
        let p = try XCTUnwrap(ConnectPreview.decode(s("preview.encoded")))
        let sample = (v.object("preview")?.array("sample") ?? []).compactMap { $0.stringValue }
        XCTAssertEqual(p, ConnectPreview(name: s("preview.name"), device: s("preview.device"), sample: sample,
                                         count: v.object("preview")?.int("count", -1) ?? -1))
        XCTAssertEqual(ConnectPreview.decode(p.encode()), p)
        XCTAssertEqual(Handshake.open(token: token, Data(s("preview.sealed").utf8)), p)
        XCTAssertNil(Handshake.open(token: LinkInvites.newToken(), Data(s("preview.sealed").utf8)))
        XCTAssertEqual(Handshake.open(token: token, Handshake.seal(token: token, p)), p)
        let nonce = try AES.GCM.Nonce(data: Data(repeating: 9, count: 12))
        XCTAssertEqual(Handshake.open(token: token, Handshake.seal(token: token, p, nonce: nonce)), p)
        XCTAssertEqual(String(decoding: Handshake.declineMark(token), as: UTF8.self), s("preview.declined"))
        // A "no" in a folder: only the code's own mark counts.
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("decline-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let f = FileFolder(dir)
        XCTAssertFalse(Handshake.declined(f, token: token))
        try Handshake.decline(f, token: token)
        XCTAssertTrue(Handshake.declined(f, token: token))
        XCTAssertFalse(Handshake.declined(f, token: LinkInvites.newToken()))
        Handshake.clear(f)
        XCTAssertFalse(Handshake.declined(f, token: token))
    }
}
