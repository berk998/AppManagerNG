// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.view;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Regression coverage for the width-change span recomputation that used to stay stale after the
 * first layout. A TV / wide phone showing 2 columns in single-pane mode kept 2 columns after
 * entering dual-pane mode, overlaying rows in each half-width pane.
 */
public class AutoFitGridLayoutManagerSpanTest {
    private static final int COLUMN_WIDTH = 450;

    @Test
    public void recomputesSpanCountWhenPaneWidthShrinks() {
        assertEquals(2, AutoFitGridLayoutManager.computeSpanCount(900, COLUMN_WIDTH));
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(450, COLUMN_WIDTH));
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(600, COLUMN_WIDTH));
        assertEquals(3, AutoFitGridLayoutManager.computeSpanCount(1400, COLUMN_WIDTH));
    }

    @Test
    public void clampsToSingleColumnForDegenerateSizes() {
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(0, COLUMN_WIDTH));
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(-10, COLUMN_WIDTH));
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(900, 0));
        assertEquals(1, AutoFitGridLayoutManager.computeSpanCount(900, -1));
    }
}
