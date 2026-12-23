// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPressureTest {
  @Test
  fun trimsWhenTheSystemIsShortOfMemory() {
    assertTrue(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
    assertTrue(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
    assertTrue(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
    assertTrue(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
  }

  @Test
  fun doesNotTrimForRoutineSignals() {
    assertFalse(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    assertFalse(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
    assertFalse(MemoryPressure.isUnderPressure(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
  }
}
