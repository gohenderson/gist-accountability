import CryptoKit
import Foundation

// The formats of making a connection, as Android has them (ConnectPreview.kt, Handshake.kt,
// EasyConnect.kt): what a code says, the preview the side that showed it sends before anything
// is saved, and the answer. Checked against shared/sync (SyncVectorsTests) so both apps agree.

/// What a side showing a connection code says about itself, for the side scanning it to check:
/// its owner's name, its device's, and (your own devices) a few check-ins and tasks.
public struct ConnectPreview: Equatable {
    public var name: String?
    public var device: String?
    public var sample: [String]
    public var count: Int

    /// How many names go in the sample, and how long each can be.
    public static let sampleSize = 3
    public static let nameMax = 40

    public init(name: String? = nil, device: String? = nil, sample: [String] = [], count: Int = 0) {
        self.name = name
        self.device = device
        self.sample = sample
        self.count = count
    }

    /// Base64url (no padding) of {"n", "d", "s", "c"}.
    public func encode() -> String {
        var o = JSONObject()
        if let name { o = o.with("n", .string(name)) }
        if let device { o = o.with("d", .string(device)) }
        if !sample.isEmpty { o = o.with("s", .array(sample.map { .string($0) })).with("c", .int(count)) }
        return Base64URL.encode(JSONText.data(o))
    }

    public static func decode(_ text: String) -> ConnectPreview? {
        guard let data = Base64URL.decode(text), let o = JSONText.object(data) else { return nil }
        func clean(_ key: String) -> String? {
            let s = String(o.string(key).trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
            return s.isEmpty ? nil : s
        }
        let sample = (o.array("s") ?? []).prefix(sampleSize).compactMap { $0.stringValue.map { String($0.prefix(nameMax)) } }
        return ConnectPreview(name: clean("n"), device: clean("d"), sample: Array(sample), count: max(0, o.int("c", 0)))
    }
}

/// Before a connection is made: the preview and the answer (see Android's Handshake.kt).
public enum Handshake {
    /// Automatic: the preview, in the setup folder.
    public static let offer = "offer.json"
    /// Manual: the preview, encrypted with the code, in the connection's folder.
    public static let preview = "invite-preview.gist"
    /// Manual: "not this one", proved with the code, in the connection's folder.
    public static let declined = "invite-declined.gist"

    /// Automatic: the scanning device's answer file.
    public static func answerFile(_ deviceId: String) -> String {
        "answer-" + String(deviceId.filter { $0.isLetter || $0.isNumber }.prefix(7)).lowercased() + ".json"
    }

    static func key(_ token: Data, _ what: String) -> Data {
        LinkCrypto.hmac(key: token, Data("gist-invite-\(what)".utf8))
    }

    /// [preview], encrypted for whoever has the code with [token]: base64 of nonce, text, tag.
    public static func seal(token: Data, _ preview: ConnectPreview, nonce: AES.GCM.Nonce = AES.GCM.Nonce()) -> Data {
        let box = try! AES.GCM.seal(Data(preview.encode().utf8), using: SymmetricKey(data: key(token, "preview")), nonce: nonce)
        return box.combined!.base64EncodedData()
    }

    /// The preview [sealed] with [token], or nil (another code's, changed, or not one).
    public static func open(token: Data, _ sealed: Data) -> ConnectPreview? {
        guard let raw = Data(base64Encoded: sealed), let box = try? AES.GCM.SealedBox(combined: raw),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: key(token, "preview"))) else { return nil }
        return ConnectPreview.decode(String(decoding: plain, as: UTF8.self))
    }

    /// The "not this one" mark for the code with [token]: only someone who has the code can make it.
    public static func declineMark(_ token: Data) -> Data { key(token, "declined").base64EncodedData() }

    public static func putPreview(_ folder: LinkFolder, token: Data, _ p: ConnectPreview) throws {
        try folder.write(preview, seal(token: token, p))
    }

    public static func preview(_ folder: LinkFolder, token: Data) -> ConnectPreview? {
        folder.read(preview).flatMap { open(token: token, $0) }
    }

    public static func decline(_ folder: LinkFolder, token: Data) throws { try folder.write(declined, declineMark(token)) }

    public static func declined(_ folder: LinkFolder, token: Data) -> Bool {
        guard let d = folder.read(declined) else { return false }
        let a = Array(d), b = Array(declineMark(token))
        return a.count == b.count && zip(a, b).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }

    public static func clear(_ folder: LinkFolder) {
        folder.delete(preview)
        folder.delete(declined)
    }
}

/// An automatic connection's code: "GISTEC1:<invite>:<Syncthing device ID>:<folder id>", and for
/// a person ":<their name>" (base64url). See Android's EasyConnect.Code.
public struct EasyCode: Equatable {
    public static let prefix = "GISTEC1:"
    public var invite: LinkInvite
    public var deviceId: String
    public var folderId: String
    public var name: String?

    public init(invite: LinkInvite, deviceId: String, folderId: String, name: String? = nil) {
        self.invite = invite
        self.deviceId = deviceId
        self.folderId = folderId
        self.name = name
    }

    public var qr: String {
        Self.prefix + invite.code.replacingOccurrences(of: "-", with: "") + ":" + deviceId.replacingOccurrences(of: "-", with: "")
            + ":" + folderId + (name.map { ":" + Base64URL.encode(Data($0.utf8)) } ?? "")
    }

    public static func parse(_ text: String) -> EasyCode? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard t.uppercased().hasPrefix(prefix) else { return nil }
        let parts = t.dropFirst(prefix.count).split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard (3...4).contains(parts.count), let invite = LinkInvite.parse(parts[0]), let id = deviceId(parts[1]) else { return nil }
        let folder = parts[2]
        guard (1...64).contains(folder.count), folder.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }) else { return nil }
        var name: String?
        if parts.count == 4 {
            guard let d = Base64URL.decode(parts[3]), let s = String(data: d, encoding: .utf8) else { return nil }
            let n = String(s.trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
            name = n.isEmpty ? nil : n
        }
        return EasyCode(invite: invite, deviceId: id, folderId: folder, name: name)
    }

    /// A Syncthing device ID in its usual form (8 groups of 7), from any spacing or case; nil if it isn't one.
    public static func deviceId(_ raw: String) -> String? {
        let s = raw.uppercased().filter { $0.isLetter || $0.isNumber }
        guard s.count == 56, s.allSatisfy({ ("A"..."Z").contains($0) || ("2"..."7").contains($0) }) else { return nil }
        let chars = Array(s)
        return stride(from: 0, to: 56, by: 7).map { String(chars[$0..<$0 + 7]) }.joined(separator: "-")
    }
}

extension EasyCode: Identifiable {
    public var id: String { qr }
}

/// The names automatic connections give things in Syncthing (see Android's EasyConnect).
public enum EasyIds {
    /// The name the scanning device gives its Syncthing, so the other can tell it from anyone else.
    public static func tag(_ token: Data) -> String {
        "gist-ec-" + String(LinkInvites.base32(LinkCrypto.hmac(key: token, Data("gist-easy-connect".utf8))).prefix(12)).lowercased()
    }

    /// The setup folder for the code going by [tag].
    public static func setupId(_ tag: String) -> String { "gist-hs-" + tag.replacingOccurrences(of: "gist-ec-", with: "") }

    /// My devices of group [group].
    public static func folderId(_ group: String) -> String { "gist-devices-" + String(group.filter { $0.isLetter || $0.isNumber }.prefix(40)) }

    /// Connection [link]'s folder.
    public static func linkFolderId(_ link: String) -> String { "gist-link-" + String(link.filter { $0.isLetter || $0.isNumber }.prefix(40)) }
}

/// URL-safe base64 without padding (java.util.Base64.getUrlEncoder().withoutPadding()).
public enum Base64URL {
    public static func encode(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func decode(_ s: String) -> Data? {
        var t = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while t.count % 4 != 0 { t += "=" }
        return Data(base64Encoded: t)
    }
}
