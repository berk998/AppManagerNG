// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.view;

import android.content.Context;
import android.view.View;

import androidx.annotation.Px;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

// Source: https://stackoverflow.com/a/55487382
// Copyright 2019 Vishal Nagvadiya
public class AutoFitGridLayoutManager extends GridLayoutManager {
    @Px
    private int mColumnWidth;
    private boolean mColumnWidthChanged = true;
    private boolean mAutoFit = true;
    private int mLastTotalSpace = -1;

    public AutoFitGridLayoutManager(Context context, @Px int columnWidth) {
        super(context, 1);
        setColumnWidth(columnWidth);
    }

    /** Pure span calculation shared by measure/layout and unit tests. */
    static int computeSpanCount(int totalSpace, @Px int columnWidth) {
        if (columnWidth <= 0 || totalSpace <= 0) {
            return 1;
        }
        return Math.max(1, totalSpace / columnWidth);
    }

    public void setColumnWidth(@Px int newColumnWidth) {
        if (newColumnWidth > 0 && newColumnWidth != mColumnWidth) {
            mColumnWidth = newColumnWidth;
            mColumnWidthChanged = true;
        }
    }

    /**
     * Disable auto-fit for linear single-column lists such as the FM tree. Re-enabling
     * restores auto-fit on the next measure/layout pass.
     */
    public void setAutoFit(boolean enabled) {
        if (mAutoFit == enabled) {
            return;
        }
        mAutoFit = enabled;
        if (enabled) {
            mColumnWidthChanged = true;
            mLastTotalSpace = -1;
        } else {
            setSpanCount(1);
        }
    }

    public boolean isAutoFit() {
        return mAutoFit;
    }

    private void updateSpanCount(int totalSpace) {
        if (!mAutoFit || totalSpace <= 0) {
            return;
        }
        if (!mColumnWidthChanged && totalSpace == mLastTotalSpace) {
            return;
        }
        int spanCount = computeSpanCount(totalSpace, mColumnWidth);
        if (spanCount != getSpanCount()) {
            // Called from onMeasure (before the layout pass): changing spanCount here
            // requests a fresh layout instead of mutating the grid mid-layout, which
            // used to desync RecyclerView's scrap views ("Inconsistency detected").
            setSpanCount(spanCount);
        }
        mColumnWidthChanged = false;
        mLastTotalSpace = totalSpace;
    }

    @Override
    public void onMeasure(RecyclerView.Recycler recycler, RecyclerView.State state,
                          int widthSpec, int heightSpec) {
        int widthMode = View.MeasureSpec.getMode(widthSpec);
        int heightMode = View.MeasureSpec.getMode(heightSpec);
        int totalSpace = 0;
        if (getOrientation() == VERTICAL && widthMode != View.MeasureSpec.UNSPECIFIED) {
            totalSpace = View.MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        } else if (getOrientation() == HORIZONTAL && heightMode != View.MeasureSpec.UNSPECIFIED) {
            totalSpace = View.MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom();
        }
        updateSpanCount(totalSpace);
        super.onMeasure(recycler, state, widthSpec, heightSpec);
    }
}
