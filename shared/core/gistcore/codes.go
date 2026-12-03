package gistcore

import (
	"encoding/json"
	"errors"

	"gist.dev/core/easyconnect"
	"gist.dev/core/gistfolder"
	"gist.dev/core/ids"
	"gist.dev/core/links"
)

// Automatic connection codes and names (package easyconnect), Gist folder names (gistfolder)
// and new ids (ids).

// easyCodeJSON is an automatic connection code as it crosses: {"kind", "fingerprint",
// "token" (bytes in base64), "deviceId", "folderId", "name" (null for none)}.
type easyCodeJSON struct {
	Kind        string  `json:"kind"`
	Fingerprint []byte  `json:"fingerprint"`
	Token       []byte  `json:"token"`
	DeviceID    string  `json:"deviceId"`
	FolderID    string  `json:"folderId"`
	Name        *string `json:"name"`
}

// EasyCodeQR is an automatic connection code's QR text, from the code as JSON.
func EasyCodeQR(code string) (qr string, err error) {
	defer guard(&err)
	var j easyCodeJSON
	if err := json.Unmarshal([]byte(code), &j); err != nil || len(j.Kind) != 1 {
		return "", errors.New("invalid: not a code")
	}
	c := easyconnect.Code{Invite: links.Invite{Kind: j.Kind[0], Fingerprint: j.Fingerprint, Token: j.Token},
		DeviceID: j.DeviceID, FolderID: j.FolderID}
	if j.Name != nil {
		c.Name = *j.Name
	}
	return c.QR(), nil
}

// ParseEasyCode reads a scanned automatic connection code as JSON, or "" when it isn't one.
func ParseEasyCode(text string) (code string, err error) {
	defer guard(&err)
	c, ok := easyconnect.ParseCode(text)
	if !ok {
		return "", nil
	}
	j := easyCodeJSON{string(rune(c.Invite.Kind)), c.Invite.Fingerprint, c.Invite.Token, c.DeviceID, c.FolderID, nil}
	if c.Name != "" {
		j.Name = &c.Name
	}
	return toJSON(j)
}

// DeviceID is a Syncthing device ID in its usual form, or "" when it isn't one.
func DeviceID(raw string) string {
	id, _ := easyconnect.DeviceID(raw)
	return id
}

// EasyTag is the Syncthing name a device scanning the invite with token gives itself.
func EasyTag(token []byte) string { return easyconnect.Tag(token) }

// DevicesFolderID is the Syncthing folder id for My devices of group groupID.
func DevicesFolderID(groupID string) string { return easyconnect.FolderID(groupID) }

// LinkFolderID is the Syncthing folder id for connection linkID's folder.
func LinkFolderID(linkID string) string { return easyconnect.LinkFolderID(linkID) }

// SetupID is the setup folder's Syncthing id for the code going by tag.
func SetupID(tag string) string { return easyconnect.SetupID(tag) }

// DevicesLabel is the label Syncthing shows for My devices of profile profileName.
func DevicesLabel(profileName string) string { return easyconnect.DevicesLabel(profileName) }

// FolderCode is length letters and digits from profile id (at most 32).
func FolderCode(id string, length int) string { return gistfolder.Code(id, length) }

// SafeName is a name as a folder name.
func SafeName(name string) string { return gistfolder.SafeName(name) }

// FolderName is a profile's folder name; taken is the other profiles' folder names (JSON list).
func FolderName(id, profileName, taken string) (name string, err error) {
	defer guard(&err)
	var t []string
	if err := json.Unmarshal([]byte(taken), &t); err != nil {
		return "", errors.New("invalid: taken isn't a list of names")
	}
	return gistfolder.FolderName(id, profileName, t), nil
}

// NewID is a new id for a check-in, step, question or the like.
func NewID() (id string, err error) {
	defer guard(&err)
	return ids.New()
}
