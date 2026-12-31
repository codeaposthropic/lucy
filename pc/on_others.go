//go:build !windows

package main

import (
	_ "embed"
	"errors"
	"os/exec"
	"runtime"
)

//go:embed ui/icon-192.png
var trayIcon []byte

const canStartWithPC = false

func show(address string) {
	opener := "xdg-open"
	if runtime.GOOS == "darwin" {
		opener = "open"
	}
	exec.Command(opener, address).Start()
}

func startsWithPC() bool        { return false }
func startWithPC(on bool) error { return errors.New("Only on Windows for now.") }
func drives() []string          { return []string{"/"} }
