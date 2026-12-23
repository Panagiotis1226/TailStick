// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

// Package tailstickmem works out how much memory the engine should allow itself on a device, so
// that it behaves on Fire TV sticks with 1 GB of RAM. It is separate from libtailscale so that it
// can be tested without the Android NDK.
package tailstickmem

import (
	"bytes"
	"strconv"
	"time"
)

const (
	mib = 1 << 20

	// MinLimit is the lowest limit ever set. Below this the garbage collector would spend its
	// time fighting a heap that an exit node legitimately needs.
	MinLimit = 64 * mib

	// MaxLimit caps the limit on devices with plenty of RAM, where there is nothing to gain from
	// letting the engine's heap grow further.
	MaxLimit = 256 * mib

	// ramFraction is the share of the device's RAM the engine may use before the garbage
	// collector starts working harder to stay under it.
	ramFraction = 8
)

// Limit returns the soft memory limit, in bytes, for a device with totalRAM bytes of memory. It
// returns 0 if totalRAM is not known, meaning that no limit should be set.
//
// The limit is a ceiling, not a target: in ordinary use the engine stays far below it and it has
// no effect. It only matters during a burst, such as a large transfer through an exit node, where
// Go would otherwise let the heap double before collecting.
func Limit(totalRAM int64) int64 {
	if totalRAM <= 0 {
		return 0
	}
	return min(max(totalRAM/ramFraction, MinLimit), MaxLimit)
}

// ParseMemTotal returns the MemTotal value, in bytes, from the contents of /proc/meminfo.
func ParseMemTotal(meminfo []byte) (int64, bool) {
	for line := range bytes.Lines(meminfo) {
		rest, ok := bytes.CutPrefix(line, []byte("MemTotal:"))
		if !ok {
			continue
		}
		fields := bytes.Fields(rest)
		if len(fields) != 2 || string(fields[1]) != "kB" {
			return 0, false
		}
		kb, err := strconv.ParseInt(string(fields[0]), 10, 64)
		if err != nil || kb <= 0 {
			return 0, false
		}
		return kb * 1024, true
	}
	return 0, false
}

// TrimInterval is the shortest time between two forced returns of memory to the system.
const TrimInterval = 30 * time.Second

// ShouldTrim reports whether memory should be handed back to the system now, given when that was
// last done. Android can report memory pressure many times in a row, and each trim costs a full
// garbage collection.
func ShouldTrim(now, last time.Time) bool {
	return last.IsZero() || now.Sub(last) >= TrimInterval
}
