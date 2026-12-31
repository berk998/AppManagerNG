// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.runningapps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * RunningAppsAdapter shows a memory-info header at position 0 and an empty-state row while there
 * are no processes. DiffUtil used to run without the header offset, so RecyclerView scrap views
 * ended up with positions beyond getItemCount() and crashed with "Inconsistency detected".
 */
public class RunningAppsAdapterDiffTest {
    private static final class RecordingCallback implements ListUpdateCallback {
        final List<String> events = new ArrayList<>();

        @Override
        public void onInserted(int position, int count) {
            events.add("insert:" + position + ":" + count);
        }

        @Override
        public void onRemoved(int position, int count) {
            events.add("remove:" + position + ":" + count);
        }

        @Override
        public void onMoved(int fromPosition, int toPosition) {
            events.add("move:" + fromPosition + ":" + toPosition);
        }

        @Override
        public void onChanged(int position, int count, Object payload) {
            events.add("change:" + position + ":" + count);
        }
    }

    private static DiffUtil.DiffResult diff(List<?> oldItems, List<?> newItems) {
        return DiffUtil.calculateDiff(new RunningAppsAdapter.ProcessListDiffCallback(oldItems, newItems), false);
    }

    @Test
    public void headerIsPositionZeroAndRowsAreOffsetByOne() {
        RunningAppsAdapter.ProcessListDiffCallback cb =
                new RunningAppsAdapter.ProcessListDiffCallback(Collections.singletonList("a"),
                        Arrays.asList("a", "b"));
        assertEquals(2, cb.getOldListSize());
        assertEquals(3, cb.getNewListSize());
        assertTrue(cb.areItemsTheSame(0, 0));
        assertFalse(cb.areItemsTheSame(0, 1));
        assertFalse(cb.areItemsTheSame(1, 0));
        assertTrue(cb.areItemsTheSame(1, 1));
    }

    @Test
    public void insertsAndRemovalsAreOffsetPastTheHeader() {
        RecordingCallback callback = new RecordingCallback();
        diff(Collections.emptyList(), Collections.singletonList("a")).dispatchUpdatesTo(callback);
        assertEquals("insert:1:1", callback.events.get(0));

        callback.events.clear();
        diff(Collections.singletonList("a"), Arrays.asList("a", "b")).dispatchUpdatesTo(callback);
        assertEquals("insert:2:1", callback.events.get(0));

        callback.events.clear();
        diff(Arrays.asList("a", "b"), Collections.singletonList("a")).dispatchUpdatesTo(callback);
        assertEquals("remove:2:1", callback.events.get(0));
    }
}
