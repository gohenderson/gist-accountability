// Package androidpidfd keeps Go's os package from trying pidfd system calls on Android, where
// Android 11 and older kill the app for them.
//
// Before starting a process, os checks once whether pidfds work by calling pidfd_open on
// itself. Android's seccomp policy before Android 12 doesn't allow pidfd_open and answers with
// SIGSYS. Go catches that signal in a program (golang.org/issue/69065), but not in a library
// loaded by an app (gomobile's c-shared libgojni.so): there Go installs no SIGSYS handler, so
// the signal reaches Android's, which ends the process. Syncthing starts a process from an
// init function on Android (lib/syncthing/time_android.go runs getprop for the time zone), so
// loading the library crashed Gist on Android 10 and 11 as soon as anything called Go.
//
// This package's init answers the check with "unsupported" on Android, so os falls back to
// plain process IDs, as it does on kernels without pidfds. It must run before Syncthing's init:
// Go initializes packages in import-path order once their imports are ready, and
// "gist.dev/…" sorts before "github.com/…", so importing it from gistcore is enough. It reaches
// os's unexported check by linkname, which needs -ldflags=-checklinkname=0 (Gist's Syncthing
// build already passes it). It is only built for Linux and Android; elsewhere it is empty.
package androidpidfd
