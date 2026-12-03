package easyconnect

import (
	"encoding/hex"
	"encoding/json"
	"os"
	"testing"

	"gist.dev/core/links"
)

type codeVector struct {
	Kind, FingerprintHex, TokenHex string
	DeviceID                       string `json:"deviceId"`
	FolderID                       string `json:"folderId"`
	Name                           *string
}

func (c codeVector) code(t *testing.T) Code {
	fp, err1 := hex.DecodeString(c.FingerprintHex)
	tok, err2 := hex.DecodeString(c.TokenHex)
	if err1 != nil || err2 != nil {
		t.Fatal("bad hex")
	}
	out := Code{Invite: links.Invite{Kind: c.Kind[0], Fingerprint: fp, Token: tok}, DeviceID: c.DeviceID, FolderID: c.FolderID}
	if c.Name != nil {
		out.Name = *c.Name
	}
	return out
}

func same(a, b Code) bool {
	return a.Invite.Code() == b.Invite.Code() && a.DeviceID == b.DeviceID && a.FolderID == b.FolderID && a.Name == b.Name
}

func TestCodesVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/codes.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Qr []struct {
			Code codeVector
			Qr   string
		}
		ParseCode []struct {
			Text string
			Code *codeVector
		}
		DeviceID []struct {
			Raw string
			ID  *string
		} `json:"deviceId"`
		Tag      []struct{ TokenHex, Tag string }
		FolderID []struct {
			ID       string `json:"id"`
			FolderID string `json:"folderId"`
		} `json:"folderId"`
		LinkFolderID []struct {
			ID       string `json:"id"`
			FolderID string `json:"folderId"`
		} `json:"linkFolderId"`
		SetupID []struct {
			Tag     string
			SetupID string `json:"setupId"`
		} `json:"setupId"`
		DevicesLabel []struct{ Profile, Label string }
	}
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	if len(v.Qr) == 0 || len(v.ParseCode) == 0 || len(v.DeviceID) == 0 {
		t.Fatal("no vectors")
	}
	for _, c := range v.Qr {
		if got := c.Code.code(t).QR(); got != c.Qr {
			t.Errorf("QR = %s, want %s", got, c.Qr)
		}
	}
	for _, c := range v.ParseCode {
		got, ok := ParseCode(c.Text)
		if c.Code == nil {
			if ok {
				t.Errorf("ParseCode(%q) = %+v, want none", c.Text, got)
			}
		} else if !ok || !same(got, c.Code.code(t)) {
			t.Errorf("ParseCode(%q) = %+v %v, want %+v", c.Text, got, ok, c.Code.code(t))
		}
	}
	for _, c := range v.DeviceID {
		got, ok := DeviceID(c.Raw)
		if c.ID == nil {
			if ok {
				t.Errorf("DeviceID(%q) = %s, want none", c.Raw, got)
			}
		} else if !ok || got != *c.ID {
			t.Errorf("DeviceID(%q) = %s %v", c.Raw, got, ok)
		}
	}
	for _, c := range v.Tag {
		tok, _ := hex.DecodeString(c.TokenHex)
		if Tag(tok) != c.Tag {
			t.Errorf("Tag = %s, want %s", Tag(tok), c.Tag)
		}
	}
	for _, c := range v.FolderID {
		if FolderID(c.ID) != c.FolderID {
			t.Errorf("FolderID(%q) = %s", c.ID, FolderID(c.ID))
		}
	}
	for _, c := range v.LinkFolderID {
		if LinkFolderID(c.ID) != c.FolderID {
			t.Errorf("LinkFolderID(%q) = %s", c.ID, LinkFolderID(c.ID))
		}
	}
	for _, c := range v.SetupID {
		if SetupID(c.Tag) != c.SetupID {
			t.Errorf("SetupID(%q) = %s", c.Tag, SetupID(c.Tag))
		}
	}
	for _, c := range v.DevicesLabel {
		if DevicesLabel(c.Profile) != c.Label {
			t.Error("DevicesLabel")
		}
	}
}

// The shared sync file's automatic connection names (shared/sync/files/vectors.json).
func TestSyncFile(t *testing.T) {
	b, err := os.ReadFile("../../sync/files/vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Devices struct {
			Group  string
			Invite struct{ TokenHex string }
		}
		Link string
		Easy struct {
			Tag, PersonQr, DevicesQr, PersonName string
			SetupID                              string `json:"setupId"`
			DevicesFolderID                      string `json:"devicesFolderId"`
			LinkFolderID                         string `json:"linkFolderId"`
		}
	}
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	tok, _ := hex.DecodeString(v.Devices.Invite.TokenHex)
	if Tag(tok) != v.Easy.Tag || SetupID(Tag(tok)) != v.Easy.SetupID {
		t.Error("tag")
	}
	if FolderID(v.Devices.Group) != v.Easy.DevicesFolderID || LinkFolderID(v.Link) != v.Easy.LinkFolderID {
		t.Error("folder ids")
	}
	p, ok := ParseCode(v.Easy.PersonQr)
	if !ok || p.Name != v.Easy.PersonName || p.QR() != v.Easy.PersonQr {
		t.Errorf("person code %+v", p)
	}
	if d, ok := ParseCode(v.Easy.DevicesQr); !ok || d.QR() != v.Easy.DevicesQr || d.Name != "" {
		t.Errorf("devices code %+v", d)
	}
}
