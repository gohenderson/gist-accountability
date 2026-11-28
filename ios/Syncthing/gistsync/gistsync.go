// Copyright (C) 2026 The Gist authors. Part of Gist, under the GNU General Public License,
// version 3 or later; it's built together with Syncthing (Mozilla Public License 2.0, which
// allows that). See ios/SYNCTHING.md.
//
// Package gistsync runs Syncthing inside the Gist iPhone app, for automatic connections.
//
// iOS doesn't let an app start a program of its own, so instead of running Syncthing's
// program as Gist for Android does, the iPhone app links Syncthing as a library (this
// package, built into Gistsync.xcframework with gomobile; CI copies it into Syncthing's own
// source, at the release in android/syncthing.version, so it builds with that release's
// dependencies). It starts the same way `syncthing serve` does (cmd/syncthing/main.go), and
// Gist talks to it the same way as on Android: only through its REST API on 127.0.0.1, with
// a key made new for each run. Usage and crash reports are off.
//
// Modelled on Sushitrain's SushitrainCore (github.com/pixelspark/sushitrain, MPL 2.0).
package gistsync

import (
	"context"
	"errors"
	"fmt"
	"os"
	"sync"
	"time"

	"github.com/thejerf/suture/v4"

	"github.com/syncthing/syncthing/lib/build"
	"github.com/syncthing/syncthing/lib/config"
	"github.com/syncthing/syncthing/lib/events"
	"github.com/syncthing/syncthing/lib/locations"
	"github.com/syncthing/syncthing/lib/protocol"
	"github.com/syncthing/syncthing/lib/svcutil"
	"github.com/syncthing/syncthing/lib/syncthing"
)

var (
	mu     sync.Mutex
	app    *syncthing.App
	cancel context.CancelFunc
	myID   string
)

// Version is the Syncthing release this was built from, e.g. "v2.1.7".
func Version() string { return build.Version }

// Running is whether Syncthing is running here.
func Running() bool {
	mu.Lock()
	defer mu.Unlock()
	return app != nil
}

// DeviceID is this device's Syncthing ID (what another device adds to reach it), once
// started; "" before.
func DeviceID() string {
	mu.Lock()
	defer mu.Unlock()
	return myID
}

// Start runs Syncthing with its keys, settings and database in home, and its API on
// 127.0.0.1:port with apiKey (as `syncthing serve --home=… --gui-address=… --gui-apikey=…
// --no-upgrade` does). It returns once the API answers. Starting again while it runs does
// nothing.
func Start(home string, apiKey string, port int) error {
	mu.Lock()
	defer mu.Unlock()
	if app != nil {
		return nil
	}
	if home == "" || apiKey == "" || port <= 0 || port > 65535 {
		return errors.New("gistsync: a home folder, an API key and a port are needed")
	}

	// The API only on this device, with this run's key; nothing upgrades itself, and there's
	// no "Default Folder": Gist adds what it shares.
	os.Setenv("STGUIADDRESS", fmt.Sprintf("http://127.0.0.1:%d", port))
	os.Setenv("STGUIAPIKEY", apiKey)
	os.Setenv("STNOUPGRADE", "1")
	os.Setenv("STNODEFAULTFOLDER", "1")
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
	early := suture.New("early", svcutil.SpecWithDebugLogger())
	early.ServeBackground(ctx)
	evLogger := events.NewLogger()
	early.Add(evLogger)

	cfg, err := syncthing.LoadConfigAtStartup(locations.Get(locations.ConfigFile), cert, evLogger, false, false)
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: config: %w", err)
	}
	early.Add(cfg)

	// The API on (GUI enabled; its address and key come from the environment above), and
	// nothing reported about you: usage reports declined, so it doesn't ask, and no crash
	// reports.
	w, err := cfg.Modify(func(c *config.Configuration) {
		c.GUI.Enabled = true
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
	w.Wait()
	if err := cfg.Save(); err != nil {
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

	a, err := syncthing.New(cfg, sdb, evLogger, cert, syncthing.Options{NoUpgrade: true, DBMaintenanceInterval: 8 * time.Hour})
	if err != nil {
		stop()
		return fmt.Errorf("gistsync: %w", err)
	}
	if err := a.Start(); err != nil {
		stop()
		return fmt.Errorf("gistsync: start: %w", err)
	}
	app = a
	cancel = stop
	myID = protocol.NewDeviceID(cert.Certificate[0]).String()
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
	app = nil
	cancel = nil
}
