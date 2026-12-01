// Copyright (C) 2026 The Gist authors. Part of Gist, under the GNU General Public License,
// version 3 or later; it's built together with Syncthing (Mozilla Public License 2.0, which
// allows that). See shared/syncthing/README.md.
//
// Package gistsync runs Syncthing inside Gist, for automatic connections, on Android and on
// the iPhone. Both apps link it as a library (gomobile: an .aar on Android, an xcframework on
// iOS; CI copies this package into Syncthing's own source, at the release in
// android/syncthing.version, so it builds with that release's dependencies) and call these
// functions directly. Syncthing's web GUI and REST API are off: nothing listens on the phone
// for Gist to talk to, so there's no port, key or HTTP between the app and Syncthing. Only
// Syncthing's connections to other devices (its sync protocol, discovery and relays) remain.
//
// The calls are the ones the apps used to make over the REST API, with the same meaning;
// lists and maps come back as JSON text (gomobile passes strings, not collections). There's
// one Syncthing per process. Usage and crash reports are off.
//
// Start is modelled on cmd/syncthing's `serve` and Sushitrain's SushitrainCore
// (github.com/pixelspark/sushitrain, MPL 2.0).
package gistsync

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"sync"
	"time"

	"github.com/thejerf/suture/v4"

	"github.com/syncthing/syncthing/internal/db"
	"github.com/syncthing/syncthing/internal/slogutil"
	"github.com/syncthing/syncthing/lib/build"
	"github.com/syncthing/syncthing/lib/config"
	"github.com/syncthing/syncthing/lib/events"
	"github.com/syncthing/syncthing/lib/locations"
	"github.com/syncthing/syncthing/lib/protocol"
	"github.com/syncthing/syncthing/lib/svcutil"
	"github.com/syncthing/syncthing/lib/syncthing"
)

var (
	mu       sync.Mutex
	app      *syncthing.App
	cfg      config.Wrapper
	observed *db.ObservedDB
	cancel   context.CancelFunc
	early    <-chan error // the early services (config, events), done once they've stopped
	myID     string
	homeDir  string
	started  time.Time
)

// ErrNotRunning is returned by the calls below while Syncthing isn't running.
var ErrNotRunning = errors.New("gistsync: Syncthing isn't running")

// Version is the Syncthing release this was built from, e.g. "v2.1.7".
func Version() string { return build.Version }

// Running is whether Syncthing is running here.
func Running() bool {
	mu.Lock()
	defer mu.Unlock()
	return app != nil
}

// Home is the folder the running Syncthing uses, or "" when it isn't running.
func Home() string {
	mu.Lock()
	defer mu.Unlock()
	return homeDir
}

// DeviceID is this device's Syncthing ID (what another device adds to reach it), once
// started; "" before.
func DeviceID() string {
	mu.Lock()
	defer mu.Unlock()
	return myID
}

// Start runs Syncthing with its keys, settings and database in home (as `syncthing serve
// --home=… --no-upgrade` does), using tmp for temporary files, and returns once it has
// started. Its GUI and REST API stay off. Starting again with the same home while it runs
// does nothing; with another home, it's an error (there's one Syncthing per process).
func Start(home, tmp string) error {
	mu.Lock()
	defer mu.Unlock()
	if app != nil {
		if filepath.Clean(home) == homeDir {
			return nil
		}
		return fmt.Errorf("gistsync: Syncthing is already running for %s", homeDir)
	}
	if home == "" {
		return errors.New("gistsync: a home folder is needed")
	}
	home = filepath.Clean(home)

	// Nothing upgrades itself, there's no "Default Folder" (Gist adds what it shares), and no
	// GUI address from the environment.
	os.Setenv("STNOUPGRADE", "1")
	os.Setenv("STNODEFAULTFOLDER", "1")
	os.Unsetenv("STGUIADDRESS")
	os.Unsetenv("STGUIAPIKEY")
	if tmp != "" {
		// Go's default on Android, /data/local/tmp, isn't the app's.
		os.Setenv("TMPDIR", tmp)
	}
	for _, d := range []locations.BaseDirEnum{locations.ConfigBaseDir, locations.DataBaseDir, locations.UserHomeBaseDir} {
		if err := locations.SetBaseDir(d, home); err != nil {
			return err
		}
	}
	if err := syncthing.EnsureDir(home, 0o700); err != nil {
		return err
	}

	cert, err := syncthing.LoadOrGenerateCertificate(locations.Get(locations.CertFile), locations.Get(locations.KeyFile))
	if err != nil {
		return fmt.Errorf("gistsync: certificate: %w", err)
	}

	ctx, stop := context.WithCancel(context.Background())
	sup := suture.New("early", svcutil.SpecWithDebugLogger())
	earlyDone := sup.ServeBackground(ctx)
	evLogger := events.NewLogger()
	sup.Add(evLogger)

	w, err := syncthing.LoadConfigAtStartup(locations.Get(locations.ConfigFile), cert, evLogger, false, false)
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: config: %w", err)
	}
	sup.Add(w)

	// No GUI or REST API, and nothing reported about you: usage reports declined (so it doesn't
	// ask), no crash reports, no release checks.
	waiter, err := w.Modify(func(c *config.Configuration) {
		c.GUI.Enabled = false
		c.Options.URAccepted = -1
		c.Options.URURL = ""
		c.Options.CREnabled = false
		c.Options.CRURL = ""
		c.Options.ReleasesURL = ""
	})
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: config: %w", err)
	}
	waiter.Wait()
	if err := w.Save(); err != nil {
		stop()
		return fmt.Errorf("gistsync: config: %w", err)
	}

	retention := 10920 * time.Hour // Syncthing's own default
	if err := syncthing.TryMigrateDatabase(ctx, retention); err != nil {
		stop()
		return fmt.Errorf("gistsync: database: %w", err)
	}
	sdb, err := syncthing.OpenDatabase(locations.Get(locations.Database), retention)
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: database: %w", err)
	}

	a, err := syncthing.New(w, sdb, evLogger, cert, syncthing.Options{NoUpgrade: true, DBMaintenanceInterval: 8 * time.Hour})
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: %w", err)
	}
	if err := a.Start(); err != nil {
		stop()
		return fmt.Errorf("gistsync: start: %w", err)
	}
	app = a
	cfg = w
	observed = db.NewObservedDB(sdb)
	cancel = stop
	early = earlyDone
	myID = protocol.NewDeviceID(cert.Certificate[0]).String()
	homeDir = home
	started = time.Now()
	return nil
}

// Stop shuts Syncthing down and waits for it (Gist starts it again when it's needed).
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if app == nil {
		return
	}
	app.Stop(svcutil.ExitSuccess)
	app.Wait()
	cancel()
	// The configuration saves itself once more as it stops: wait, so nothing is written to
	// home after Stop.
	<-early
	app, cfg, observed, cancel, early = nil, nil, nil, nil, nil
	myID, homeDir = "", ""
}

// running returns the running app and its configuration, or ErrNotRunning.
func running() (*syncthing.App, config.Wrapper, error) {
	mu.Lock()
	defer mu.Unlock()
	if app == nil {
		return nil, nil, ErrNotRunning
	}
	return app, cfg, nil
}

// modify changes the configuration and saves it, as the REST API's config calls do.
func modify(fn config.ModifyFunction) error {
	_, c, err := running()
	if err != nil {
		return err
	}
	w, err := c.Modify(fn)
	if err != nil {
		return err
	}
	w.Wait()
	return c.Save()
}

func deviceID(s string) (protocol.DeviceID, error) {
	id, err := protocol.DeviceIDFromString(s)
	if err != nil {
		return id, fmt.Errorf("gistsync: device ID %q: %w", s, err)
	}
	return id, nil
}

func jsonText(v any) (string, error) {
	b, err := json.Marshal(v)
	return string(b), err
}

func stringList(text string) ([]string, error) {
	var out []string
	if text == "" {
		return out, nil
	}
	if err := json.Unmarshal([]byte(text), &out); err != nil {
		return nil, fmt.Errorf("gistsync: expected a JSON list of strings: %w", err)
	}
	return out, nil
}

// Status is Syncthing's memory and uptime, as JSON: {"sys": bytes from the system,
// "alloc": bytes in use, "goroutines": n, "uptime": seconds} (the fields /rest/system/status
// had, for Diagnostics).
func Status() (string, error) {
	if _, _, err := running(); err != nil {
		return "", err
	}
	var m runtime.MemStats
	runtime.ReadMemStats(&m)
	mu.Lock()
	up := int64(time.Since(started).Seconds())
	mu.Unlock()
	return jsonText(map[string]any{
		"sys":        m.Sys,
		"alloc":      m.Alloc,
		"goroutines": runtime.NumGoroutine(),
		"uptime":     up,
	})
}

// RecentLog is the end of Syncthing's log (at most lines lines), for saying what went wrong.
func RecentLog(lines int) string {
	recent := slogutil.GlobalRecorder.Since(time.Time{})
	if lines > 0 && len(recent) > lines {
		recent = recent[len(recent)-lines:]
	}
	var b bytes.Buffer
	for i := range recent {
		recent[i].WriteTo(&b, slogutil.DefaultLineFormat)
	}
	return b.String()
}

// SetOptions changes the options named in changes, a JSON object with the same keys as
// /rest/config/options (e.g. {"listenAddresses": ["tcp://127.0.0.1:22001"]}), keeping the
// others.
func SetOptions(changes string) error {
	var patch map[string]json.RawMessage
	if err := json.Unmarshal([]byte(changes), &patch); err != nil {
		return fmt.Errorf("gistsync: options: %w", err)
	}
	return modify(func(c *config.Configuration) {
		cur, err := json.Marshal(c.Options)
		if err != nil {
			return
		}
		var all map[string]json.RawMessage
		if json.Unmarshal(cur, &all) != nil {
			return
		}
		for k, v := range patch {
			all[k] = v
		}
		merged, err := json.Marshal(all)
		if err != nil {
			return
		}
		opts := c.Options
		if json.Unmarshal(merged, &opts) == nil {
			c.Options = opts
		}
	})
}

// SetName names this device (what other devices see while it waits to be accepted).
func SetName(name string) error {
	_, c, err := running()
	if err != nil {
		return err
	}
	me := c.MyID()
	return modify(func(conf *config.Configuration) {
		for i := range conf.Devices {
			if conf.Devices[i].DeviceID == me {
				conf.Devices[i].Name = name
			}
		}
	})
}

// Devices is the devices it knows, as JSON: {"<device ID>": "<name>", …} (this one included).
func Devices() (string, error) {
	_, c, err := running()
	if err != nil {
		return "", err
	}
	out := map[string]string{}
	for id, d := range c.Devices() {
		out[id.String()] = d.Name
	}
	return jsonText(out)
}

// AddDevice adds (or replaces) device id, called name, reached at addresses (a JSON list;
// "dynamic" means found by discovery; empty means ["dynamic"]). It doesn't accept folders
// the device offers by itself.
func AddDevice(id, name, addresses string) error {
	dev, err := deviceID(id)
	if err != nil {
		return err
	}
	addrs, err := stringList(addresses)
	if err != nil {
		return err
	}
	if len(addrs) == 0 {
		addrs = []string{"dynamic"}
	}
	_, c, err := running()
	if err != nil {
		return err
	}
	d := c.DefaultDevice()
	d.DeviceID = dev
	d.Name = name
	d.Addresses = addrs
	d.AutoAcceptFolders = false
	return modify(func(conf *config.Configuration) { conf.SetDevice(d) })
}

// RemoveDevice forgets device id.
func RemoveDevice(id string) error {
	dev, err := deviceID(id)
	if err != nil {
		return err
	}
	_, c, err := running()
	if err != nil {
		return err
	}
	w, err := c.RemoveDevice(dev)
	if err != nil {
		return err
	}
	w.Wait()
	return c.Save()
}

type folderInfo struct {
	Label   string   `json:"label"`
	Path    string   `json:"path"`
	Devices []string `json:"devices"`
}

// Folders is its folders, as JSON: {"<folder ID>": {"label", "path", "devices": [device IDs
// it's shared with, not this one]}, …}.
func Folders() (string, error) {
	_, c, err := running()
	if err != nil {
		return "", err
	}
	me := c.MyID()
	out := map[string]folderInfo{}
	for id, f := range c.Folders() {
		devs := []string{}
		for _, d := range f.Devices {
			if d.DeviceID != me {
				devs = append(devs, d.DeviceID.String())
			}
		}
		sort.Strings(devs)
		out[id] = folderInfo{Label: f.Label, Path: f.Path, Devices: devs}
	}
	return jsonText(out)
}

// ShareFolder adds folder id at path (send and receive, watched for changes, rescanned every
// minute) shared with devices (a JSON list of device IDs), or, if it's there already, adds
// devices to the ones it has (its label and path stay).
func ShareFolder(id, label, path, devices string) error {
	if id == "" {
		return errors.New("gistsync: a folder ID is needed")
	}
	list, err := stringList(devices)
	if err != nil {
		return err
	}
	devs := make([]protocol.DeviceID, 0, len(list))
	for _, s := range list {
		d, err := deviceID(s)
		if err != nil {
			return err
		}
		devs = append(devs, d)
	}
	_, c, err := running()
	if err != nil {
		return err
	}
	f, exists := c.Folder(id)
	if !exists {
		f = c.DefaultFolder()
		f.ID = id
		f.Label = label
		f.Path = path
		f.Type = config.FolderTypeSendReceive
		f.FSWatcherEnabled = true
		f.RescanIntervalS = 60
	}
	have := map[protocol.DeviceID]bool{}
	for _, d := range f.Devices {
		have[d.DeviceID] = true
	}
	for _, d := range devs {
		if !have[d] {
			f.Devices = append(f.Devices, config.FolderDeviceConfiguration{DeviceID: d})
			have[d] = true
		}
	}
	return modify(func(conf *config.Configuration) { conf.SetFolder(f) })
}

// SetFolderPath moves folder id to path (the iPhone app's container moves between installs).
func SetFolderPath(id, path string) error {
	_, c, err := running()
	if err != nil {
		return err
	}
	f, ok := c.Folder(id)
	if !ok {
		return fmt.Errorf("gistsync: no folder %s", id)
	}
	f.Path = path
	return modify(func(conf *config.Configuration) { conf.SetFolder(f) })
}

// RemoveFolder stops sharing folder id (its files stay where they are).
func RemoveFolder(id string) error {
	_, c, err := running()
	if err != nil {
		return err
	}
	w, err := c.RemoveFolder(id)
	if err != nil {
		return err
	}
	w.Wait()
	return c.Save()
}

// PendingDevices is the devices that tried to connect and aren't known yet, as JSON:
// {"<device ID>": "<the name they gave>", …}.
func PendingDevices() (string, error) {
	mu.Lock()
	o := observed
	mu.Unlock()
	if o == nil {
		return "", ErrNotRunning
	}
	pending, err := o.PendingDevices()
	if err != nil {
		return "", err
	}
	out := map[string]string{}
	for id, d := range pending {
		out[id.String()] = d.Name
	}
	return jsonText(out)
}

// PendingFolders is the folders known devices offer that aren't shared with them here (yet),
// as JSON: {"<folder ID>": [IDs of the devices offering it], …}.
func PendingFolders() (string, error) {
	a, _, err := running()
	if err != nil {
		return "", err
	}
	pending, err := a.Internals.PendingFolders(protocol.EmptyDeviceID)
	if err != nil {
		return "", err
	}
	out := map[string][]string{}
	for id, f := range pending {
		devs := []string{}
		for d := range f.OfferedBy {
			devs = append(devs, d.String())
		}
		sort.Strings(devs)
		out[id] = devs
	}
	return jsonText(out)
}

// Connected is the devices it's connected to right now, as a JSON list of device IDs.
func Connected() (string, error) {
	a, c, err := running()
	if err != nil {
		return "", err
	}
	out := []string{}
	for id := range c.Devices() {
		if id != c.MyID() && a.Internals.IsConnectedTo(id) {
			out = append(out, id.String())
		}
	}
	sort.Strings(out)
	return jsonText(out)
}

// Completion is how much of folder folder device device has of ours, 0 to 100, as JSON text
// (a number).
func Completion(folder, device string) (string, error) {
	dev, err := deviceID(device)
	if err != nil {
		return "", err
	}
	a, _, err := running()
	if err != nil {
		return "", err
	}
	comp, err := a.Internals.Completion(dev, folder)
	if err != nil {
		return "", err
	}
	return jsonText(comp.CompletionPct)
}

// Scan asks it to look at folder id now (rather than when it next notices a change).
func Scan(id string) error {
	a, _, err := running()
	if err != nil {
		return err
	}
	return a.Internals.ScanFolderSubdirs(id, nil)
}
