// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Cold application list loading used to fail with a fixed 30 s timeout on slow devices even when
 * the package DB was still being built. Refresh with an already displayed list needs less time
 * than the first cold load.
 */
public class MainViewModelLoadTimeoutTest {
    @Test
    public void coldLoadGetsMoreHeadroomThanRefresh() {
        assertTrue(MainViewModel.applicationListLoadTimeoutMs(0) > 30_000L);
        assertEquals(MainViewModel.APPLICATION_LIST_LOAD_COLD_TIMEOUT_MS,
                MainViewModel.applicationListLoadTimeoutMs(0));
        assertEquals(MainViewModel.APPLICATION_LIST_LOAD_TIMEOUT_MS,
                MainViewModel.applicationListLoadTimeoutMs(1));
        assertEquals(MainViewModel.APPLICATION_LIST_LOAD_TIMEOUT_MS,
                MainViewModel.applicationListLoadTimeoutMs(100));
        assertTrue(MainViewModel.applicationListLoadTimeoutMs(0)
                > MainViewModel.applicationListLoadTimeoutMs(1));
    }
}
