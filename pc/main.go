// Lucy for the PC: plays the music on it, and sends it to Lucy on the phone over the home network.
package main

import (
	"flag"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"time"

	"fyne.io/systray"
)

const windowPort = 47810

func main() {
	quiet := flag.Bool("quiet", false, "start without opening the window")
	plain := flag.Bool("no-tray", false, "run without an icon next to the clock")
	dir := flag.String("data", "", "folder for Lucy's own files")
	port := flag.Int("port", windowPort, "port of the window")
	flag.Parse()

	if *dir == "" {
		base, err := os.UserConfigDir()
		if err != nil {
			log.Fatal(err)
		}
		*dir = filepath.Join(base, "Lucy")
	}
	address := "http://127.0.0.1:" + strconv.Itoa(*port) + "/"
	n, err := net.Listen("tcp", "127.0.0.1:"+strconv.Itoa(*port))
	if err != nil {
		if running(address) { // One Lucy is enough. Show the one that is there.
			if !*quiet {
				show(address)
			}
			return
		}
		if n, err = net.Listen("tcp", "127.0.0.1:0"); err != nil {
			log.Fatal(err)
		}
		address = "http://" + n.Addr().String() + "/"
	}
	os.MkdirAll(*dir, 0o700)
	if f, err := os.Create(filepath.Join(*dir, "lucy.log")); err == nil {
		log.SetOutput(io.MultiWriter(f, os.Stderr))
	}
	l, err := open(*dir)
	if err != nil {
		log.Fatal(err)
	}
	stop := make(chan struct{})
	l.quit = func() {
		l.save()
		if *plain {
			close(stop)
		} else {
			systray.Quit()
		}
	}
	go l.keepSaving()
	go l.keepLooking()
	if len(l.saved.Phones) > 0 {
		l.listen()
	}
	if startsWithPC() {
		startWithPC(true) // Lucy.exe may have been moved.
	}
	go func() { log.Fatal(http.Serve(n, l.windowRoutes())) }()
	log.Print("Lucy ", version, " is at ", address)
	if !*quiet {
		show(address)
	}
	if *plain {
		<-stop
		return
	}
	systray.Run(func() {
		systray.SetIcon(trayIcon)
		systray.SetTooltip("Lucy")
		systray.SetOnTapped(func() { show(address) })
		open := systray.AddMenuItem("Open Lucy", "")
		quit := systray.AddMenuItem("Quit", "Your phone can't get songs from this PC until you start Lucy again")
		go func() {
			for {
				select {
				case <-open.ClickedCh:
					show(address)
				case <-quit.ClickedCh:
					l.quit()
				}
			}
		}()
	}, l.save)
}

func running(address string) bool {
	c := http.Client{Timeout: 3 * time.Second}
	r, err := c.Get(address + "api/hello")
	if err != nil {
		return false
	}
	defer r.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(r.Body, 16))
	return string(b) == "lucy"
}
