// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package libtailscale

import (
	"log"
	"os"
	"runtime/debug"
	"sync"
	"time"

	"github.com/tailscale/tailscale-android/libtailscale/tailstickmem"
	"tailscale.com/hostinfo"
)

// This file holds what TailStick adds to the engine's Android entry point. Nothing else in this
// package is changed by the fork.

func init() {
	// Lets a control server tell this fork apart from the official client. The Tailscale version
	// the node reports is left alone, because servers key behaviour off it.
	hostinfo.SetApp("tailstick")

	setMemoryLimit()
}

// setMemoryLimit gives the Go runtime a soft memory limit sized to the device. Go otherwise has
// no idea how much RAM there is, and on a 1 GB stick a burst of traffic can grow the heap far
// enough for Android to kill the app. A GOMEMLIMIT set in the environment wins.
func setMemoryLimit() {
	if os.Getenv("GOMEMLIMIT") != "" {
		return
	}
	meminfo, err := os.ReadFile("/proc/meminfo")
	if err != nil {
		return
	}
	total, ok := tailstickmem.ParseMemTotal(meminfo)
	if !ok {
		return
	}
	if limit := tailstickmem.Limit(total); limit > 0 {
		debug.SetMemoryLimit(limit)
		log.Printf("tailstick: device has %d MiB of RAM; engine memory limit set to %d MiB", total>>20, limit>>20)
	}
}

var trim struct {
	mu   sync.Mutex
	last time.Time
}

// TrimMemory hands memory the engine is not using back to the system. The app calls it when
// Android reports that the device is running low, which is the moment before Android starts
// killing processes. It returns whether it did anything; calls that follow each other closely are
// skipped.
func TrimMemory() bool {
	trim.mu.Lock()
	now := time.Now()
	if !tailstickmem.ShouldTrim(now, trim.last) {
		trim.mu.Unlock()
		return false
	}
	trim.last = now
	trim.mu.Unlock()

	debug.FreeOSMemory()
	return true
}
