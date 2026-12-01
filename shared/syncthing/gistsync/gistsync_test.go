// Copyright (C) 2026 The Gist authors. GPL v3 or later (see gistsync.go).

package gistsync

// The bridge's tests, run by CI on Linux (the "Syncthing for Android" job) inside Syncthing's
// source at the release both apps build:
//
//	GISTSYNC_PEER=<a stock syncthing binary> go test ./gistsync
//
// One Syncthing runs in this process through the bridge (there's one per process); the other
// device is Syncthing's own program, set up through its REST API as any other device would
// be. Without GISTSYNC_PEER, the two-device test is skipped.

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func freePort(t *testing.T) int {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

// localOnly: a fixed listen address on this machine, and no discovery, relays or NAT.
func localOnly(port int) string {
	b, _ := json.Marshal(map[string]any{
		"listenAddresses":       []string{fmt.Sprintf("tcp://127.0.0.1:%d", port)},
		"globalAnnounceEnabled": false,
		"localAnnounceEnabled":  false,
		"relaysEnabled":         false,
		"natEnabled":            false,
		"reconnectionIntervalS": 5,
	})
	return string(b)
}

func eventually(t *testing.T, what string, timeout time.Duration, ok func() bool) {
	t.Helper()
	end := time.Now().Add(timeout)
	for time.Now().Before(end) {
		if ok() {
			return
		}
		time.Sleep(250 * time.Millisecond)
	}
	t.Fatalf("%s: not within %s\n--- log ---\n%s", what, timeout, RecentLog(40))
}

func must(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func get(t *testing.T, text string, err error, v any) {
	t.Helper()
	must(t, err)
	if err := json.Unmarshal([]byte(text), v); err != nil {
		t.Fatalf("%q: %v", text, err)
	}
}

// listeningPorts is the TCP ports this process listens on (from /proc: Linux only).
func listeningPorts(t *testing.T) map[int]bool {
	t.Helper()
	inodes := map[string]bool{}
	fds, err := os.ReadDir("/proc/self/fd")
	if err != nil {
		t.Skip("no /proc here")
	}
	for _, fd := range fds {
		link, err := os.Readlink(filepath.Join("/proc/self/fd", fd.Name()))
		if err == nil && strings.HasPrefix(link, "socket:[") {
			inodes[strings.TrimSuffix(strings.TrimPrefix(link, "socket:["), "]")] = true
		}
	}
	ports := map[int]bool{}
	for _, f := range []string{"/proc/self/net/tcp", "/proc/self/net/tcp6"} {
		file, err := os.Open(f)
		if err != nil {
			continue
		}
		s := bufio.NewScanner(file)
		s.Scan() // header
		for s.Scan() {
			fields := strings.Fields(s.Text())
			// local_address rem_address st … inode
			if len(fields) < 10 || fields[3] != "0A" || !inodes[fields[9]] {
				continue
			}
			hexPort := fields[1][strings.LastIndex(fields[1], ":")+1:]
			if p, err := strconv.ParseInt(hexPort, 16, 32); err == nil {
				ports[int(p)] = true
			}
		}
		file.Close()
	}
	return ports
}

func TestNotRunning(t *testing.T) {
	if Running() {
		t.Fatal("running before Start")
	}
	if _, err := Devices(); err != ErrNotRunning {
		t.Fatalf("Devices before Start: %v", err)
	}
	if err := Scan("x"); err != ErrNotRunning {
		t.Fatalf("Scan before Start: %v", err)
	}
	if DeviceID() != "" {
		t.Fatal("a device ID before Start")
	}
}

func TestStartsWithoutAnAPIAndKeepsItsIdentity(t *testing.T) {
	home := t.TempDir()
	must(t, Start(home, os.TempDir()))
	defer Stop()
	if !Running() || Home() != filepath.Clean(home) {
		t.Fatalf("running %v at %q", Running(), Home())
	}
	id := DeviceID()
	if len(id) != 63 {
		t.Fatalf("device ID %q", id)
	}
	if Version() == "" {
		t.Fatal("no version") // "v2.1.7" when built with the release's -ldflags; "unknown-dev" in tests
	}

	// No GUI or REST API: the only thing it listens on is its own sync port.
	port := freePort(t)
	must(t, SetOptions(localOnly(port)))
	eventually(t, "listening on the sync port", 20*time.Second, func() bool { return listeningPorts(t)[port] })
	time.Sleep(2 * time.Second)
	for p := range listeningPorts(t) {
		if p != port {
			t.Errorf("listening on %d too (only the sync port %d expected)", p, port)
		}
	}
	if cfg.GUI().Enabled {
		t.Error("the GUI is enabled")
	}
	if o := cfg.Options(); o.URAccepted != -1 || o.CREnabled {
		t.Errorf("reports: usage %d, crash %v", o.URAccepted, o.CREnabled)
	}

	var st map[string]float64
	text, err := Status()
	get(t, text, err, &st)
	if st["alloc"] <= 0 || st["goroutines"] <= 0 {
		t.Errorf("status %v", st)
	}

	var folders map[string]any
	text, err = Folders()
	get(t, text, err, &folders)
	if len(folders) != 0 {
		t.Errorf("folders before Gist adds any: %v", folders)
	}

	// Starting again with the same home does nothing; with another, it's refused.
	must(t, Start(home, ""))
	if err := Start(t.TempDir(), ""); err == nil {
		t.Error("a second home was accepted while running")
	}

	Stop()
	if Running() || DeviceID() != "" {
		t.Fatal("still running after Stop")
	}
	must(t, Start(home, ""))
	if DeviceID() != id {
		t.Fatalf("a new identity after a restart: %s, was %s", DeviceID(), id)
	}
}

func TestConfiguration(t *testing.T) {
	must(t, Start(t.TempDir(), os.TempDir()))
	defer Stop()
	must(t, SetOptions(localOnly(freePort(t))))
	me := DeviceID()
	must(t, SetName("Alex's phone"))

	// A made-up device ID (valid, with check characters).
	other := "AIR6LPZ-7K4PTTV-UXQSMUU-CPQ5YWH-OEDFIIQ-JUG777G-2YQXXR5-YD6AWQR"
	must(t, AddDevice(other, "gist-ec-abc", ""))
	var devs map[string]string
	text, err := Devices()
	get(t, text, err, &devs)
	if devs[me] != "Alex's phone" || devs[other] != "gist-ec-abc" {
		t.Fatalf("devices %v", devs)
	}
	if err := AddDevice("not-an-id", "x", ""); err == nil {
		t.Error("a bad device ID was accepted")
	}

	dir := t.TempDir()
	must(t, ShareFolder("f1", "Label", dir, "[]"))
	must(t, ShareFolder("f1", "ignored", "/ignored", `["`+other+`"]`))
	must(t, ShareFolder("f1", "", "", `["`+other+`"]`)) // already shared: no duplicate
	var folders map[string]folderInfo
	text, err = Folders()
	get(t, text, err, &folders)
	f := folders["f1"]
	if f.Label != "Label" || f.Path != dir || len(f.Devices) != 1 || f.Devices[0] != other {
		t.Fatalf("folder %+v", f)
	}
	conf, _ := cfg.Folder("f1")
	if !conf.FSWatcherEnabled || conf.RescanIntervalS != 60 || conf.Type.String() != "sendreceive" {
		t.Errorf("folder settings %+v", conf)
	}

	moved := t.TempDir()
	must(t, SetFolderPath("f1", moved))
	var movedFolders map[string]folderInfo
	text, err = Folders()
	get(t, text, err, &movedFolders)
	if movedFolders["f1"].Path != moved {
		t.Errorf("path %q", movedFolders["f1"].Path)
	}
	must(t, Scan("f1"))

	must(t, RemoveFolder("f1"))
	must(t, RemoveDevice(other))
	var after map[string]folderInfo
	text, err = Folders()
	get(t, text, err, &after)
	var afterDevs map[string]string
	text, err = Devices()
	get(t, text, err, &afterDevs)
	if _, still := afterDevs[other]; len(after) != 0 || still {
		t.Errorf("after removing: folders %v, devices %v", after, afterDevs)
	}
}

// peer is Syncthing's own program, set up through its REST API (as another phone would be).
type peer struct {
	cmd  *exec.Cmd
	url  string
	key  string
	home string
}

func startPeer(t *testing.T, bin string) *peer {
	t.Helper()
	b := make([]byte, 16)
	rand.Read(b)
	p := &peer{url: fmt.Sprintf("http://127.0.0.1:%d", freePort(t)), key: hex.EncodeToString(b), home: t.TempDir()}
	p.cmd = exec.Command(bin, "serve", "--home="+p.home, "--gui-address="+p.url, "--gui-apikey="+p.key,
		"--no-browser", "--no-restart", "--no-upgrade", "--log-file="+filepath.Join(p.home, "log.txt"))
	p.cmd.Env = append(os.Environ(), "STNODEFAULTFOLDER=1", "STNOUPGRADE=1")
	must(t, p.cmd.Start())
	t.Cleanup(func() {
		p.call(t, "POST", "/rest/system/shutdown", "", true)
		done := make(chan error, 1)
		go func() { done <- p.cmd.Wait() }()
		select {
		case <-done:
		case <-time.After(15 * time.Second):
			p.cmd.Process.Kill()
		}
	})
	eventually(t, "the peer answering", 60*time.Second, func() bool {
		_, err := p.try("GET", "/rest/system/ping", "")
		return err == nil
	})
	return p
}

func (p *peer) try(method, path, body string) ([]byte, error) {
	req, err := http.NewRequest(method, p.url+path, strings.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-API-Key", p.key)
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	out, _ := io.ReadAll(res.Body)
	if res.StatusCode/100 != 2 {
		return nil, fmt.Errorf("%s %s: %d %s", method, path, res.StatusCode, out)
	}
	return out, nil
}

func (p *peer) call(t *testing.T, method, path, body string, quiet bool) []byte {
	t.Helper()
	out, err := p.try(method, path, body)
	if err != nil && !quiet {
		t.Fatal(err)
	}
	return out
}

func TestTwoDevicesSync(t *testing.T) {
	bin := os.Getenv("GISTSYNC_PEER")
	if bin == "" {
		t.Skip("GISTSYNC_PEER (a stock syncthing program) isn't set")
	}
	p := startPeer(t, bin)
	peerPort := freePort(t)
	p.call(t, "PATCH", "/rest/config/options", localOnly(peerPort), false)
	var status map[string]any
	json.Unmarshal(p.call(t, "GET", "/rest/system/status", "", false), &status)
	peerID, _ := status["myID"].(string)

	must(t, Start(t.TempDir(), os.TempDir()))
	defer Stop()
	myPort := freePort(t)
	must(t, SetOptions(localOnly(myPort)))
	must(t, SetName("Gist"))
	me := DeviceID()

	// The peer knows us and offers a folder before we know it: it shows up as pending, with
	// the name it gives, then its folder does once we add it.
	theirs := t.TempDir()
	p.call(t, "PUT", "/rest/config/devices/"+me, fmt.Sprintf(`{"deviceID":%q,"name":"Gist","addresses":["tcp://127.0.0.1:%d"]}`, me, myPort), false)
	p.call(t, "PATCH", "/rest/config/devices/"+peerID, `{"name":"gist-ec-tag"}`, false)
	p.call(t, "PUT", "/rest/config/folders/f1", fmt.Sprintf(`{"id":"f1","label":"F1","path":%q,"type":"sendreceive","devices":[{"deviceID":%q}],"rescanIntervalS":5}`, theirs, me), false)

	eventually(t, "the peer pending, by its name", 60*time.Second, func() bool {
		var pend map[string]string
		text, err := PendingDevices()
		return err == nil && json.Unmarshal([]byte(text), &pend) == nil && pend[peerID] == "gist-ec-tag"
	})
	must(t, AddDevice(peerID, "gist-ec-tag", fmt.Sprintf(`["tcp://127.0.0.1:%d"]`, peerPort)))
	eventually(t, "connected", 60*time.Second, func() bool {
		var c []string
		text, err := Connected()
		return err == nil && json.Unmarshal([]byte(text), &c) == nil && len(c) == 1 && c[0] == peerID
	})
	eventually(t, "the peer's folder pending", 60*time.Second, func() bool {
		var pend map[string][]string
		text, err := PendingFolders()
		return err == nil && json.Unmarshal([]byte(text), &pend) == nil && len(pend["f1"]) == 1 && pend["f1"][0] == peerID
	})

	// Joining it: a file from each side arrives on the other.
	mine := t.TempDir()
	must(t, ShareFolder("f1", "F1", mine, `["`+peerID+`"]`))
	must(t, os.WriteFile(filepath.Join(theirs, "from-peer.txt"), []byte("hello from the peer"), 0o644))
	p.call(t, "POST", "/rest/db/scan?folder=f1", "", false)
	eventually(t, "the peer's file here", 60*time.Second, func() bool {
		b, err := os.ReadFile(filepath.Join(mine, "from-peer.txt"))
		return err == nil && string(b) == "hello from the peer"
	})
	must(t, os.WriteFile(filepath.Join(mine, "from-gist.txt"), []byte("hello from Gist"), 0o644))
	must(t, Scan("f1"))
	eventually(t, "our file at the peer", 60*time.Second, func() bool {
		b, err := os.ReadFile(filepath.Join(theirs, "from-gist.txt"))
		return err == nil && bytes.Equal(b, []byte("hello from Gist"))
	})
	eventually(t, "the peer complete", 60*time.Second, func() bool {
		text, err := Completion("f1", peerID)
		v, perr := strconv.ParseFloat(text, 64)
		return err == nil && perr == nil && v == 100
	})
	var pend map[string][]string
	text, err := PendingFolders()
	get(t, text, err, &pend)
	if len(pend["f1"]) != 0 {
		t.Errorf("still pending after joining: %v", pend)
	}
	if _, err := Completion("f1", "not-an-id"); err == nil {
		t.Error("a bad device ID was accepted")
	}
}
