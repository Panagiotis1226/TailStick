// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package tailstickmem

import (
	"testing"
	"time"
)

func TestLimit(t *testing.T) {
	const gib = 1 << 30
	tests := []struct {
		name     string
		totalRAM int64
		want     int64
	}{
		{"unknown", 0, 0},
		{"negative", -1, 0},
		{"tiny device gets the floor", 256 * mib, MinLimit},
		{"1 GB stick as the kernel reports it", 936 * mib, 117 * mib},
		{"2 GB device", 2 * gib, 256 * mib},
		{"large device is capped", 8 * gib, MaxLimit},
	}
	for _, tt := range tests {
		if got := Limit(tt.totalRAM); got != tt.want {
			t.Errorf("%s: Limit(%d) = %d, want %d", tt.name, tt.totalRAM, got, tt.want)
		}
	}
}

func TestParseMemTotal(t *testing.T) {
	meminfo := "MemFree:          123456 kB\nMemTotal:         958464 kB\nMemAvailable:     400000 kB\n"
	got, ok := ParseMemTotal([]byte(meminfo))
	if !ok || got != 958464*1024 {
		t.Errorf("ParseMemTotal = %d, %v; want %d, true", got, ok, 958464*1024)
	}
	for _, bad := range []string{
		"",
		"MemFree: 1 kB\n",
		"MemTotal: lots kB\n",
		"MemTotal: 958464\n",
		"MemTotal: 0 kB\n",
		"MemTotal: 958464 MB\n",
	} {
		if got, ok := ParseMemTotal([]byte(bad)); ok {
			t.Errorf("ParseMemTotal(%q) = %d, true; want false", bad, got)
		}
	}
}

func TestShouldTrim(t *testing.T) {
	now := time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)
	if !ShouldTrim(now, time.Time{}) {
		t.Error("first trim should be allowed")
	}
	if ShouldTrim(now, now.Add(-TrimInterval+time.Second)) {
		t.Error("a trim inside the interval should be skipped")
	}
	if !ShouldTrim(now, now.Add(-TrimInterval)) {
		t.Error("a trim after the interval should be allowed")
	}
}
