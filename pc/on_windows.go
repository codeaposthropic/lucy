package main

import (
	_ "embed"
	"os"
	"os/exec"
	"path/filepath"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

//go:embed icons/lucy.ico
var trayIcon []byte

const canStartWithPC = true
const runKey = `Software\Microsoft\Windows\CurrentVersion\Run`

// show opens Lucy in a window of her own, without the bars of a browser. Edge comes with Windows.
func show(address string) {
	for _, base := range []string{os.Getenv("ProgramFiles(x86)"), os.Getenv("ProgramFiles"), os.Getenv("LocalAppData")} {
		for _, exe := range []string{`Microsoft\Edge\Application\msedge.exe`, `Google\Chrome\Application\chrome.exe`} {
			if path := filepath.Join(base, exe); base != "" {
				if _, err := os.Stat(path); err == nil && exec.Command(path, "--app="+address, "--window-size=1360,860").Start() == nil {
					return
				}
			}
		}
	}
	verb, _ := windows.UTF16PtrFromString("open")
	file, _ := windows.UTF16PtrFromString(address)
	windows.ShellExecute(0, verb, file, nil, nil, windows.SW_SHOWNORMAL)
}

func startsWithPC() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	_, _, err = k.GetStringValue("Lucy")
	return err == nil
}

func startWithPC(on bool) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !on {
		if err := k.DeleteValue("Lucy"); err != registry.ErrNotExist {
			return err
		}
		return nil
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	return k.SetStringValue("Lucy", `"`+exe+`" -quiet`)
}

func drives() []string {
	mask, err := windows.GetLogicalDrives()
	out := []string{}
	for i := 0; err == nil && i < 26; i++ {
		if mask&(1<<i) != 0 {
			out = append(out, string(rune('A'+i))+`:\`)
		}
	}
	return out
}
