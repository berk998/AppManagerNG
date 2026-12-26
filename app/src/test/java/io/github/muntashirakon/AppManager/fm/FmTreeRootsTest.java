// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.fm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.net.Uri;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.muntashirakon.io.Paths;

/** The tree must not list the same storage twice or a SAF folder already inside a volume. */
@RunWith(RobolectricTestRunner.class)
public class FmTreeRootsTest {
    private static Class<?> rootClass() throws Exception {
        return Class.forName("io.github.muntashirakon.AppManager.fm.FmTreeAdapter$RootEntry");
    }

    private static Object root(String path, String label) throws Exception {
        Constructor<?> c = rootClass().getDeclaredConstructor(io.github.muntashirakon.io.Path.class,
                String.class, boolean.class);
        c.setAccessible(true);
        return c.newInstance(Paths.get(path), label, true);
    }

    private static Object rootUri(String uri, String label) throws Exception {
        Constructor<?> c = rootClass().getDeclaredConstructor(io.github.muntashirakon.io.Path.class,
                String.class, boolean.class);
        c.setAccessible(true);
        return c.newInstance(Paths.get(Uri.parse(uri)), label, true);
    }

    @Test
    public void androidMountAliasesAreCollapsedToOneVolume() throws Exception {
        List<Object> roots = new ArrayList<>();
        roots.add(root("/", "Root"));
        roots.add(root("/storage/emulated/0", "External storage"));
        roots.add(root("/sdcard", "sdcard alias"));
        roots.add(root("/storage/self/primary", "primary alias"));
        roots.add(root("/mnt/user/0/emulated/0", "0"));
        roots.add(root("/mnt/media_rw/BDD7-1CE8", "BDD7-1CE8"));
        roots.add(root("/storage/BDD7-1CE8", "SD card"));
        roots.add(root("/storage/emulated/0/.AppManagerNGTrash", "Trash"));

        Method dedupe = FmTreeAdapter.class.getDeclaredMethod("dedupeRoots", List.class);
        dedupe.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Object> result = (List<Object>) dedupe.invoke(null, roots);

        assertEquals(4, result.size());
        Field labelField = rootClass().getDeclaredField("label");
        labelField.setAccessible(true);
        List<String> labels = new ArrayList<>();
        for (Object r : result) labels.add((String) labelField.get(r));
        assertTrue(labels.contains("External storage"));
        assertTrue(labels.contains("SD card"));
        assertTrue(labels.contains("Trash"));
        assertEquals(false, labels.contains("0"));
        assertEquals(false, labels.contains("sdcard alias"));
        assertEquals(false, labels.contains("primary alias"));
        assertEquals(false, labels.contains("BDD7-1CE8"));
    }

    @Test
    public void duplicateAndNestedRootsAreDroppedButTrashStays() throws Exception {
        List<Object> roots = new ArrayList<>();
        roots.add(root("/", "Root"));
        roots.add(root("/storage/emulated/0", "External storage"));
        roots.add(root("/storage/emulated/0/", "0")); // same folder, trailing slash
        roots.add(rootUri("content://com.android.externalstorage.documents/tree/primary%3A", "Primary"));
        roots.add(root("/storage/BDD7-1CE8", "SD card"));
        roots.add(rootUri("content://com.android.externalstorage.documents/tree/BDD7-1CE8%3AAudiobooks",
                "Audiobooks 15.12.2026"));
        roots.add(root("/storage/emulated/0/.AppManagerNGTrash", "Trash"));

        Method dedupe = FmTreeAdapter.class.getDeclaredMethod("dedupeRoots", List.class);
        dedupe.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Object> result = (List<Object>) dedupe.invoke(null, roots);

        assertEquals(4, result.size());
        Field labelField = rootClass().getDeclaredField("label");
        labelField.setAccessible(true);
        List<String> labels = new ArrayList<>();
        for (Object r : result) labels.add((String) labelField.get(r));
        assertTrue(labels.contains("External storage"));
        assertTrue(labels.contains("SD card"));
        assertTrue(labels.contains("Trash"));
        assertEquals(false, labels.contains("0"));
        assertEquals(false, labels.contains("Audiobooks 15.12.2026"));
    }
}
