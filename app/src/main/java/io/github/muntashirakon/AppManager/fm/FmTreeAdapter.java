// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.fm;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.TextUtils;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.muntashirakon.AppManager.R;
import io.github.muntashirakon.AppManager.settings.Ops;
import io.github.muntashirakon.AppManager.logs.Log;
import io.github.muntashirakon.AppManager.plugin.PluginManager;
import io.github.muntashirakon.AppManager.utils.StorageUtils;
import io.github.muntashirakon.AppManager.utils.ContextUtils;
import io.github.muntashirakon.AppManager.utils.ThreadUtils;
import io.github.muntashirakon.io.Path;
import io.github.muntashirakon.util.AdapterUtils;
import io.github.muntashirakon.io.Paths;

/**
 * Twig-style main-pane tree browsing: every storage source is a root that expands in place,
 * folders and files of an expanded branch are shown inline connected by guide lines
 * (│ ├ └), the last tapped folder is the current directory (pill-highlighted) and branches
 * stay open while other branches are explored. Rows carry type icons, child counts or file
 * sizes, modification dates and Twig-style check marks for batch actions.
 */
public class FmTreeAdapter extends RecyclerView.Adapter<FmTreeAdapter.Holder> {
    public interface Listener {
        void onFolderSelected(@NonNull Uri uri, @NonNull Path path);
        void onFileSelected(@NonNull Path path);
        void onFileLongPress(@NonNull Path path);
        /** Tap on the branch dot: show a compact info popup anchored to the dot. */
        void onNodeInfo(@NonNull NodeInfo info, @NonNull View anchor);
        /** Long press on a tree row: X-plore-style context menu. */
        void onNodeContextMenu(@NonNull Path path, @NonNull View anchor);
    }

    /** Compact data for the dot popup: a recursively expanded tree with total counts. */
    public static final class NodeInfo {
        @NonNull public final Path path;
        @NonNull public final String name;
        public final boolean directory;
        public final int folders;
        public final int files;
        public final long size;
        public final long modified;
        @NonNull public final String treeText;

        private static final int MAX_DEPTH = 6;
        private static final int MAX_ENTRIES = 300;

        NodeInfo(@NonNull Node node) {
            path = node.path;
            name = node.name;
            directory = node.isDir;
            final int[] counts = new int[2]; // recursive folders, files
            final boolean[] truncated = new boolean[1];
            modified = node.lastModified;
            long sizeValue = -1;
            try {
                sizeValue = node.path.length();
            } catch (Exception ignored) {
                // unreadable entry: size stays unknown
            }
            size = sizeValue;
            StringBuilder text = new StringBuilder(name).append(directory ? "/" : "");
            if (directory) {
                appendTree(node.path, "", 0, text, counts, truncated);
                if (truncated[0]) text.append("\n… (дальше не показано)");
            }
            treeText = text.toString();
            folders = counts[0];
            files = counts[1];
        }

        private static void appendTree(@NonNull Path dir, @NonNull String prefix, int depth,
                                       @NonNull StringBuilder out, @NonNull int[] counts,
                                       @NonNull boolean[] truncated) {
            List<EntryInfo> entries = listEntriesUncached(dir);
            for (int i = 0; i < entries.size(); i++) {
                if (counts[0] + counts[1] >= MAX_ENTRIES) {
                    truncated[0] = true;
                    return;
                }
                EntryInfo info = entries.get(i);
                Path child = info.path;
                boolean last = i == entries.size() - 1;
                String name = info.name;
                boolean isDir = info.directory;
                if (isDir) counts[0]++; else counts[1]++;
                out.append('\n').append(prefix).append(last ? "└─ " : "├─ ").append(name)
                        .append(isDir ? "/" : "");
                if (isDir && depth < MAX_DEPTH) {
                    appendTree(child, prefix + (last ? "   " : "│  "), depth + 1,
                            out, counts, truncated);
                }
            }
        }
    }

    private static final String TAG = "FmTreeAdapter";
    private static final int MAX_GUIDES = 8;
    private static final SimpleDateFormat DATE_FORMAT =
            new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault());


    /** Immutable view of a row, so DiffUtil compares state captured before nodes are mutated. */
    private static final class NodeSnapshot {
        @NonNull final String key;
        final boolean expanded;
        final boolean loaded;
        final boolean current;
        final int childFolders;
        final int childFiles;
        @NonNull final String guides;
        final long lastModified;

        NodeSnapshot(@NonNull Node node) {
            this.key = node.path.getUri().toString() + "|" + node.depth + "|" + node.name;
            this.expanded = node.expanded;
            this.loaded = node.loaded;
            this.current = node.current;
            this.childFolders = node.childFolders;
            this.childFiles = node.childFiles;
            this.guides = node.guides;
            this.lastModified = node.lastModified;
        }
    }

    private static final class TreeDiffCallback extends DiffUtil.Callback {
        @NonNull private final List<NodeSnapshot> mOld;
        @NonNull private final List<NodeSnapshot> mNew;

        TreeDiffCallback(@NonNull List<NodeSnapshot> oldList, @NonNull List<NodeSnapshot> newList) {
            mOld = oldList;
            mNew = newList;
        }

        @Override public int getOldListSize() { return mOld.size(); }
        @Override public int getNewListSize() { return mNew.size(); }

        @Override
        public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
            return mOld.get(oldItemPosition).key.equals(mNew.get(newItemPosition).key);
        }

        @Override
        public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
            NodeSnapshot a = mOld.get(oldItemPosition);
            NodeSnapshot b = mNew.get(newItemPosition);
            return a.expanded == b.expanded && a.loaded == b.loaded && a.current == b.current
                    && a.childFolders == b.childFolders && a.childFiles == b.childFiles
                    && a.guides.equals(b.guides) && a.lastModified == b.lastModified;
        }

        @Nullable
        @Override public Object getChangePayload(int oldItemPosition, int newItemPosition) {
            return AdapterUtils.STUB;
        }
    }

    private static final class Node {
        @NonNull final Path path;
        @NonNull final String name;
        final int depth;
        final boolean isDir;
        final boolean isLast;
        @NonNull final String guides;
        final long lastModified;
        final long length;
        @NonNull final String lowerName;
        String cachedSizeText;
        String cachedDateText;
        boolean expanded;
        boolean loaded;
        boolean current;
        int childFolders = -1;
        int childFiles = -1;
        @NonNull final List<Node> children = new ArrayList<>();

        Node(@NonNull Path path, @NonNull String name, int depth, boolean isDir, boolean isLast,
             @NonNull String guides, long lastModified, long length) {
            this.path = path;
            this.name = name;
            this.lowerName = name.toLowerCase(java.util.Locale.ROOT);
            this.length = length;
            this.depth = depth;
            this.isDir = isDir;
            this.isLast = isLast;
            this.guides = guides;
            this.lastModified = lastModified;
        }
    }

    private long lastModifiedOf(@NonNull Path path) {
        EntryInfo info = mEntryMeta.get(path.getUri().toString());
        if (info != null) return info.lastModified;
        try {
            return path.lastModified();
        } catch (Exception e) {
            return 0;
        }
    }

    @NonNull
    private Node makeNode(@Nullable Node parent, @NonNull Path path, boolean isLast) {
        EntryInfo info = mEntryMeta.get(path.getUri().toString());
        boolean isDir;
        long lastModified = 0;
        if (info != null) {
            isDir = info.directory;
            lastModified = info.lastModified;
        } else {
            try {
                isDir = path.isDirectory();
            } catch (Exception e) {
                isDir = false;
            }
        }
        String guides;
        if (parent == null) {
            guides = "";
        } else if (parent.depth == 0) {
            guides = isLast ? "└" : "├";
        } else {
            // The parent's last connector describes how *this* branch hangs off its own
            // parent; keep it, then add the segment for the current level. Without this the
            // │ from one level is dropped on entry to the next, so the vertical line breaks
            // after every row instead of continuing down the branch.
            guides = parent.guides + (isLast ? "└" : "├");
        }
        int depth = parent == null ? 0 : parent.depth + 1;
        String name = info != null ? info.name : displayName(path);
        long length = info != null ? info.length : -1;
        return new Node(path, name, depth, isDir, isLast, guides, lastModified, length);
    }


    @NonNull private final List<Node> mNodes = new ArrayList<>();
    private float mIndentOffsetPx;
    @Nullable private RecyclerView mRecyclerViewRef;
    @Nullable private final Listener mListener;
    @Nullable private Node mCurrentNode;
    @NonNull private final Map<String, Path> mChecked = new LinkedHashMap<>();
    // A single directory can be listed several times while building/revealing the tree. Keep one
    // listing per URI for the lifetime of this adapter (cleared whenever the tree is rebuilt).
    @NonNull private final Map<String, List<Path>> mDirectoryCache = new ConcurrentHashMap<>();
    @NonNull private final Map<String, EntryInfo> mEntryMeta = new ConcurrentHashMap<>();
    // Remember manual expand/collapse of tree rows across launches. Keys are path URIs.
    private static final String TREE_STATE_PREFS = "fm_tree_state";
    private static final String KEY_EXPANDED = "expanded_uris";
    private static final String KEY_COLLAPSED = "collapsed_uris";
    @Nullable private volatile Context mContext;
    @NonNull private final Map<String, Boolean> mSavedExpansion = new ConcurrentHashMap<>();
    // Insertion order, used to keep the persisted set bounded (most recently touched first).
    @NonNull private final List<String> mExpansionOrder = Collections.synchronizedList(new ArrayList<>());
    private static final int MAX_SAVED_EXPANSION = 200;
    // Guards against loadInitial/revealCurrent posts racing each other and blanking the tree:
    // only the newest loadInitial may publish, reveals arriving mid-load are deferred, and a
    // failed/empty rebuild never replaces an already populated tree with an empty one.
    private int mLoadGeneration;
    private boolean mInitialLoading;
    @Nullable private Path mPendingCurrent;

    public FmTreeAdapter(@Nullable Listener listener) {
        mListener = listener;
    }

    @NonNull
    private static List<NodeSnapshot> snapshot(@NonNull List<Node> nodes) {
        List<NodeSnapshot> out = new ArrayList<>(nodes.size());
        for (Node node : nodes) out.add(new NodeSnapshot(node));
        return out;
    }

    private void loadSavedExpansion(@NonNull Context context) {
        mContext = context.getApplicationContext();
        mSavedExpansion.clear();
        mExpansionOrder.clear();
        SharedPreferences prefs = mContext.getSharedPreferences(TREE_STATE_PREFS, Context.MODE_PRIVATE);
        for (String uri : prefs.getStringSet(KEY_EXPANDED, Collections.emptySet())) {
            mSavedExpansion.put(uri, Boolean.TRUE);
            mExpansionOrder.add(uri);
        }
        for (String uri : prefs.getStringSet(KEY_COLLAPSED, Collections.emptySet())) {
            mSavedExpansion.put(uri, Boolean.FALSE);
            mExpansionOrder.add(uri);
        }
    }

    private void rememberExpansion(@NonNull String uri, boolean expanded) {
        mSavedExpansion.put(uri, expanded);
        mExpansionOrder.remove(uri);
        mExpansionOrder.add(uri);
    }

    private void restoreExpansion(@NonNull List<Node> nodes) {
        for (Node node : nodes) {
            Boolean expanded = mSavedExpansion.get(node.path.getUri().toString());
            if (expanded != null) {
                node.expanded = expanded;
                if (expanded && (!node.loaded || node.children.isEmpty())) {
                    loadChildren(node);
                }
            }
            restoreExpansion(node.children);
        }
    }

    private void saveExpansion() {
        if (mContext == null) return;
        final List<String> keys;
        synchronized (mExpansionOrder) {
            int from = Math.max(0, mExpansionOrder.size() - MAX_SAVED_EXPANSION);
            keys = new ArrayList<>(mExpansionOrder.subList(from, mExpansionOrder.size()));
            if (from > 0) mExpansionOrder.subList(0, from).clear();
        }
        Set<String> keep = new HashSet<>(keys);
        mSavedExpansion.keySet().retainAll(keep);
        Set<String> expanded = new HashSet<>();
        Set<String> collapsed = new HashSet<>();
        for (String key : keys) {
            if (Boolean.TRUE.equals(mSavedExpansion.get(key))) expanded.add(key);
            else collapsed.add(key);
        }
        mContext.getSharedPreferences(TREE_STATE_PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_EXPANDED, expanded)
                .putStringSet(KEY_COLLAPSED, collapsed)
                .apply();
    }

    /** Dispatches only the rows whose state actually changed instead of redrawing the whole tree. */
    private void publishNodes(@NonNull List<NodeSnapshot> oldState, @NonNull List<Node> newNodes) {
        DiffUtil.calculateDiff(new TreeDiffCallback(oldState, snapshot(newNodes))).dispatchUpdatesTo(this);
    }

    private void notifyCheckedChanged(@NonNull Set<String> changedKeys) {
        for (int i = 0; i < mNodes.size(); i++) {
            if (changedKeys.contains(mNodes.get(i).path.getUri().toString())) {
                notifyItemChanged(i, AdapterUtils.STUB);
            }
        }
    }

    @NonNull
    public List<Path> getCheckedPaths() {
        return new ArrayList<>(mChecked.values());
    }

    public void setCheckedSole(@NonNull Path path) {
        Set<String> changed = new HashSet<>(mChecked.keySet());
        String key = path.getUri().toString();
        changed.add(key);
        mChecked.clear();
        mChecked.put(key, path);
        notifyCheckedChanged(changed);
    }

    /** Long-press on a row's checkbox toggles every entry of that row's folder. */
    public void selectAllInFolder(@NonNull Node node) {
        java.util.List<Node> siblings = new ArrayList<>();
        io.github.muntashirakon.io.Path parentPath = node.path.getParent();
        Node folderNode = parentPath != null ? findByPath(parentPath) : null;
        if (folderNode != null && !folderNode.children.isEmpty()) {
            siblings.addAll(folderNode.children);
        } else if (node.isDir) {
            // Root (or parent not in the flattened list): its visible child rows.
            synchronized (mNodes) {
                int start = mNodes.indexOf(node);
                if (start >= 0) {
                    for (int i = start + 1; i < mNodes.size(); i++) {
                        Node kid = mNodes.get(i);
                        if (kid.depth <= node.depth) break;
                        if (kid.depth == node.depth + 1) siblings.add(kid);
                    }
                }
            }
        }
        if (siblings.isEmpty()) {
            synchronized (mNodes) {
                for (Node candidate : mNodes) {
                    io.github.muntashirakon.io.Path candidateParent = candidate.path.getParent();
                    if (parentPath == null ? candidateParent == null
                            : parentPath.equals(candidateParent)) {
                        siblings.add(candidate);
                    }
                }
            }
        }
        if (siblings.isEmpty()) {
            siblings.add(node);
        }
        java.util.Set<String> changed = new HashSet<>(mChecked.keySet());
        boolean allChecked = true;
        for (Node sibling : siblings) {
            if (!mChecked.containsKey(sibling.path.getUri().toString())) {
                allChecked = false;
                break;
            }
        }
        // Toggle: a repeat long-press with everything already checked clears the folder.
        for (Node sibling : siblings) {
            String key = sibling.path.getUri().toString();
            if (allChecked) {
                mChecked.remove(key);
            } else {
                mChecked.put(key, sibling.path);
            }
            changed.add(key);
        }
        notifyCheckedChanged(changed);
    }

    public void clearChecked() {
        if (mChecked.isEmpty()) return;
        Set<String> changed = new HashSet<>(mChecked.keySet());
        mChecked.clear();
        notifyCheckedChanged(changed);
    }

    public void loadInitial(@NonNull Context context, @NonNull Path current) {
        final int generation = ++mLoadGeneration;
        mInitialLoading = true;
        loadSavedExpansion(context);
        synchronized (mDirectoryCache) {
            mDirectoryCache.clear();
        }
        synchronized (mEntryMeta) {
            mEntryMeta.clear();
        }
        ThreadUtils.postOnBackgroundThread(() -> {
            List<Node> built = new ArrayList<>();
            List<Node> rootNodes = new ArrayList<>();
            Node currentNode = null;
            List<RootEntry> roots = collectRoots(context, current);
            // "/" contains every path, so it must not steal the expansion from the concrete
            // volume that actually holds the current folder. Expand only the most specific root.
            RootEntry bestRoot = null;
            for (RootEntry rootEntry : roots) {
                if (!contains(rootEntry.path, current)) continue;
                if (bestRoot == null || pathLength(rootEntry.path) > pathLength(bestRoot.path)) {
                    bestRoot = rootEntry;
                }
            }
            for (RootEntry rootEntry : roots) {
                // One unreadable root (e.g. an SD volume) must not abort the whole tree.
                try {
                    Node rootNode = new Node(rootEntry.path, rootEntry.label, 0, true,
                            rootEntry.isLast, "", lastModifiedOf(rootEntry.path), -1);
                    if (rootEntry == bestRoot || rootEntry.path.equals(current)) {
                        List<Path> chain = new ArrayList<>();
                        for (Path p = current; p != null; p = p.getParent()) {
                            chain.add(p);
                            if (p.equals(rootEntry.path)) break;
                        }
                        Collections.reverse(chain);
                        buildChildren(rootNode, chain, 1);
                        rootNode.expanded = true;
                        rootNode.loaded = true;
                        currentNode = findCurrent(rootNode);
                    }
                    rootNodes.add(rootNode);
                } catch (Exception e) {
                    Log.w(TAG, "Could not build tree root " + rootEntry.label, e);
                }
            }
            if (rootNodes.isEmpty()) {
                // Never publish a completely blank tree: fall back to the current folder's root.
                try {
                    Path root = volumeRoot(current);
                    Node rootNode = new Node(root, displayName(root), 0, true, true, "",
                            lastModifiedOf(root), -1);
                    if (contains(root, current)) {
                        List<Path> chain = new ArrayList<>();
                        for (Path p = current; p != null; p = p.getParent()) {
                            chain.add(p);
                            if (p.equals(root)) break;
                        }
                        Collections.reverse(chain);
                        buildChildren(rootNode, chain, 1);
                        rootNode.expanded = true;
                        rootNode.loaded = true;
                        currentNode = findCurrent(rootNode);
                    }
                    rootNodes.add(rootNode);
                } catch (Exception e) {
                    Log.w(TAG, "Could not build fallback tree root", e);
                }
            }
            // Apply saved expand/collapse before flattening: an expanded folder must contribute
            // its children to the published list.
            restoreExpansion(rootNodes);
            for (Node rootNode : rootNodes) flatten(rootNode, built);
            final Node found = currentNode;
            ThreadUtils.postOnMainThread(() -> {
                if (generation != mLoadGeneration) return; // superseded by a newer load
                mInitialLoading = false;
                boolean populated = !mNodes.isEmpty();
                List<NodeSnapshot> oldState = snapshot(mNodes);
                if (!built.isEmpty() || !populated) {
                    synchronized (mNodes) {
                        mNodes.clear();
                        mNodes.addAll(built);
                    }
                    mCurrentNode = found;
                    publishNodes(oldState, built);
                } else {
                    publishNodes(oldState, new ArrayList<>(mNodes));
                }
                Path pending = mPendingCurrent;
                mPendingCurrent = null;
                if (pending != null) {
                    revealCurrent(pending);
                }
            });
        });
    }

    /** Marks the given folder current, expanding ancestors and scrolling it into view. */
    public void revealCurrent(@NonNull Path current) {
        if (mContext == null) loadSavedExpansion(ContextUtils.getContext());
        if (mInitialLoading || mNodes.isEmpty()) {
            // loadInitial has not published yet (or failed): defer instead of posting an
            // empty rebuild that would race the load and blank the tree.
            mPendingCurrent = current;
            return;
        }
        Node target = findByPath(current);
        if (target != null) {
            markCurrent(target);
            return;
        }
        final int generation = mLoadGeneration;
        ThreadUtils.postOnBackgroundThread(() -> {
            synchronized (mDirectoryCache) {
                mDirectoryCache.clear();
            }
            List<Node> snapshot;
            synchronized (mNodes) {
                snapshot = new ArrayList<>(mNodes);
            }
            Node best = null;
            for (Node node : snapshot) {
                if (node.depth == 0 && node.isDir && contains(node.path, current)
                        && (best == null || pathLength(node.path) > pathLength(best.path))) {
                    best = node;
                }
            }
            if (best != null) {
                expandChain(best, current);
                saveExpansion();
            }
            List<Node> rebuilt = new ArrayList<>();
            for (Node node : snapshot) {
                if (node.depth == 0) flatten(node, rebuilt);
            }
            ThreadUtils.postOnMainThread(() -> {
                if (generation != mLoadGeneration || rebuilt.isEmpty()) return;
                List<NodeSnapshot> oldState = snapshot(mNodes);
                if (mCurrentNode != null) mCurrentNode.current = false;
                synchronized (mNodes) {
                    mNodes.clear();
                    mNodes.addAll(rebuilt);
                }
                mCurrentNode = findByPath(current);
                if (mCurrentNode != null) mCurrentNode.current = true;
                publishNodes(oldState, rebuilt);
            });
        });
    }

    private void expandChain(@NonNull Node node, @NonNull Path current) {
        if (!node.isDir || !contains(node.path, current)) return;
        // A folder the user explicitly collapsed stays collapsed, even if it is on the chain
        // to the current folder. Otherwise re-entering FM would undo their choice.
        if (Boolean.FALSE.equals(mSavedExpansion.get(node.path.getUri().toString()))) return;
        node.expanded = true;
        rememberExpansion(node.path.getUri().toString(), true);
        if (!node.loaded) loadChildren(node);
        for (Node child : node.children) {
            expandChain(child, current);
        }
    }

    @Nullable
    private Node findCurrent(@NonNull Node node) {
        if (node.current) return node;
        for (Node child : node.children) {
            Node found = findCurrent(child);
            if (found != null) return found;
        }
        return null;
    }

    @Nullable
    private Node findByPath(@NonNull Path target) {
        for (Node node : mNodes) {
            if (node.path.equals(target)) return node;
        }
        return null;
    }

    private void markCurrent(@NonNull Node target) {
        int index = mNodes.indexOf(target);
        if (mCurrentNode != null && mCurrentNode != target) {
            mCurrentNode.current = false;
            int prev = mNodes.indexOf(mCurrentNode);
            if (prev >= 0) notifyItemChanged(prev);
        }
        target.current = true;
        mCurrentNode = target;
        if (index >= 0) notifyItemChanged(index);
    }

    private void buildChildren(@NonNull Node parent, @NonNull List<Path> chain, int depth) {
        parent.children.clear();
        List<Path> entries = listEntries(parent.path);
        int folders = 0;
        int files = 0;
        for (int i = 0; i < entries.size(); i++) {
            Path child = entries.get(i);
            boolean last = i == entries.size() - 1;
            Node node = makeNode(parent, child, last);
            if (node.isDir) folders++; else files++;
            boolean onChain = depth < chain.size() && chain.get(depth).equals(child);
            node.current = onChain && depth == chain.size() - 1;
            parent.children.add(node);
            if (onChain && node.isDir) {
                node.expanded = true;
                node.loaded = true;
                buildChildren(node, chain, depth + 1);
            }
        }
        parent.childFolders = folders;
        parent.childFiles = files;
    }

    private void loadChildren(@NonNull Node parent) {
        parent.children.clear();
        List<Path> entries = listEntries(parent.path);
        int folders = 0;
        int files = 0;
        for (int i = 0; i < entries.size(); i++) {
            Node node = makeNode(parent, entries.get(i), i == entries.size() - 1);
            if (node.isDir) folders++; else files++;
            parent.children.add(node);
        }
        parent.childFolders = folders;
        parent.childFiles = files;
        parent.loaded = true;
    }

    private void flatten(@NonNull Node node, @NonNull List<Node> out) {
        out.add(node);
        if (node.expanded) {
            for (Node child : node.children) {
                flatten(child, out);
            }
        }
    }

    private void toggle(@NonNull Node node, int position) {
        if (!node.loaded) {
            node.loaded = true;
            node.expanded = true;
            rememberExpansion(node.path.getUri().toString(), true);
            saveExpansion();
            notifyItemChanged(position);
            ThreadUtils.postOnBackgroundThread(() -> {
                List<Node> kids = new ArrayList<>();
                List<Path> entries = listEntries(node.path);
                int folders = 0;
                int files = 0;
                for (int i = 0; i < entries.size(); i++) {
                    Node kid = makeNode(node, entries.get(i), i == entries.size() - 1);
                    if (kid.isDir) folders++; else files++;
                    kids.add(kid);
                }
                final int folderCount = folders;
                final int fileCount = files;
                ThreadUtils.postOnMainThread(() -> {
                    if (!node.expanded) return;
                    node.children.clear();
                    node.children.addAll(kids);
                    node.childFolders = folderCount;
                    node.childFiles = fileCount;
                    int at = mNodes.indexOf(node);
                    if (at < 0) return;
                    // Insert whole subtrees, not only direct children: a child restored as
                    // expanded must bring its own visible descendants along.
                    List<Node> flat = new ArrayList<>();
                    for (Node kid : kids) flatten(kid, flat);
                    mNodes.addAll(at + 1, flat);
                    if (!flat.isEmpty()) notifyItemRangeInserted(at + 1, flat.size());
                    notifyItemChanged(at);
                });
            });
            return;
        }
        if (node.expanded) {
            node.expanded = false;
            rememberExpansion(node.path.getUri().toString(), false);
            saveExpansion();
            int end = position + 1;
            while (end < mNodes.size() && mNodes.get(end).depth > node.depth) end++;
            int removed = end - position - 1;
            mNodes.subList(position + 1, end).clear();
            if (removed > 0) notifyItemRangeRemoved(position + 1, removed);
            notifyItemChanged(position);
        } else {
            node.expanded = true;
            rememberExpansion(node.path.getUri().toString(), true);
            saveExpansion();
            int at = position + 1;
            List<Node> flat = new ArrayList<>();
            for (Node child : node.children) flatten(child, flat);
            mNodes.addAll(at, flat);
            if (!flat.isEmpty()) notifyItemRangeInserted(at, flat.size());
            notifyItemChanged(position);
        }
    }

    /** Whether any folder with actually visible descendant rows is expanded in the tree. */
    public boolean hasExpandedFolder() {
        synchronized (mNodes) {
            for (int i = 0; i < mNodes.size(); i++) {
                Node node = mNodes.get(i);
                if (node.isDir && node.expanded && i + 1 < mNodes.size()
                        && mNodes.get(i + 1).depth > node.depth) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Collapses the deepest (last shown) expanded folder on Back before navigating up a directory.
     * Returns false when there is nothing to collapse.
     */
    public boolean collapseLastExpanded() {
        int position;
        int removed = 0;
        Node target;
        synchronized (mNodes) {
            position = -1;
            for (int i = mNodes.size() - 1; i >= 0; i--) {
                Node node = mNodes.get(i);
                if (node.isDir && node.expanded && i + 1 < mNodes.size()
                        && mNodes.get(i + 1).depth > node.depth) {
                    position = i;
                    break;
                }
            }
            if (position < 0) {
                return false;
            }
            target = mNodes.get(position);
            target.expanded = false;
            rememberExpansion(target.path.getUri().toString(), false);
            saveExpansion();
            int end = position + 1;
            while (end < mNodes.size() && mNodes.get(end).depth > target.depth) {
                end++;
            }
            removed = end - position - 1;
            mNodes.subList(position + 1, end).clear();
        }
        if (removed > 0) {
            notifyItemRangeRemoved(position + 1, removed);
        }
        notifyItemChanged(position);
        return true;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (parent instanceof RecyclerView) {
            mRecyclerViewRef = (RecyclerView) parent;
        }
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_fm_tree_node, parent, false);
        return new Holder(view);
    }

    public int getDepthAt(int position) {
        synchronized (mNodes) {
            return position >= 0 && position < mNodes.size() ? mNodes.get(position).depth : 0;
        }
    }

    public void setRecyclerView(@NonNull RecyclerView recyclerView) {
        mRecyclerViewRef = recyclerView;
    }

    public float getIndentOffsetPx() {
        return mIndentOffsetPx;
    }

    /**
     * Compresses guide columns from the left (auto tree indent): ancestor trunks scroll off
     * while deep rows keep their relative indentation, freeing width for names.
     */
    public void setIndentOffsetPx(float offsetPx) {
        mIndentOffsetPx = offsetPx;
        if (mRecyclerViewRef == null) return;
        for (int i = 0; i < mRecyclerViewRef.getChildCount(); i++) {
            RecyclerView.ViewHolder vh = mRecyclerViewRef.getChildViewHolder(
                    mRecyclerViewRef.getChildAt(i));
            if (vh instanceof Holder) {
                applyIndent((Holder) vh, ((Holder) vh).boundGuideLen);
            }
        }
    }

    private void applyIndent(@NonNull Holder holder, int guideLen) {
        // Negative start padding shifts guide columns left inside the container (ancestor
        // columns scroll off, the row's own branch stays visible) and shrinks the measured
        // container width, pulling the chevron/icon/text left with it. Skip unchanged values
        // so binds and animation frames do not trigger redundant layout passes.
        int pad = -Math.round(mIndentOffsetPx);
        if (holder.lastIndentPadPx != pad) {
            holder.lastIndentPadPx = pad;
            holder.guideContainer.setPaddingRelative(pad, 0, 0, 0);
        }
        if (holder.itemView.getTranslationX() != 0f) {
            holder.itemView.setTranslationX(0);
        }
    }

    /** Cheap per-frame visual shift during the indent animation; no layout is triggered. */
    public void setIndentVisualOffsetPx(float visualPx) {
        if (mRecyclerViewRef == null) return;
        float delta = -(visualPx - mIndentOffsetPx);
        for (int i = 0; i < mRecyclerViewRef.getChildCount(); i++) {
            RecyclerView.ViewHolder vh = mRecyclerViewRef.getChildViewHolder(
                    mRecyclerViewRef.getChildAt(i));
            if (vh instanceof Holder) {
                vh.itemView.setTranslationX(delta);
            }
        }
    }

    @Override
    public void onViewAttachedToWindow(@NonNull Holder holder) {
        super.onViewAttachedToWindow(holder);
        // Prefetched holders attach without a fresh bind; re-apply the current indent so a
        // row bound before the animation finished does not stay at the old offset.
        applyIndent(holder, holder.boundGuideLen);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Node node = mNodes.get(position);
        // Draw the child trunk only when deeper rows actually follow in the flattened list;
        // an expanded-but-not-inserted folder must not leave a dangling vertical tail.
        boolean hasVisibleChildren = position + 1 < mNodes.size()
                && mNodes.get(position + 1).depth > node.depth;
        boolean leaf = !node.isDir || (node.loaded && node.children.isEmpty());
        // Guide lines are drawn as real vertical/horizontal strokes that fill the full row
        // height (see GuideDrawable), not as centred glyphs which break between rows.
        int guideLen = node.guides.length();
        // No reserved connector column: a folder occupies exactly its guide columns, so each
        // deeper level (folders and files alike) shifts one column right from its parent.
        int columns = guideLen;
        holder.boundGuideLen = guideLen;
        applyIndent(holder, guideLen);
        for (int i = 0; i < MAX_GUIDES; i++) {
            ImageView guide = holder.guides[i];
            if (i < guideLen) {
                char kind = node.guides.charAt(i);
                boolean ownBranch = i == guideLen - 1;
                guide.setVisibility(View.VISIBLE);
                boolean continuesDown = ownBranch && node.isDir && hasVisibleChildren;
                Drawable old = guide.getDrawable();
                if (old instanceof GuideDrawable) {
                    ((GuideDrawable) old).configure(kind, ownBranch, continuesDown);
                } else {
                    guide.setImageDrawable(new GuideDrawable(kind, holder.guideColor,
                            ownBranch, continuesDown));
                }
                if (ownBranch) {
                    guide.setTag("fork_node_info");
                    guide.setOnClickListener(v -> {
                        if (mListener != null) mListener.onNodeInfo(new NodeInfo(node), v);
                    });
                } else {
                    guide.setTag(null);
                    guide.setOnClickListener(null);
                }
            } else {
                guide.setVisibility(View.GONE);
                guide.setOnClickListener(null);
            }
        }
        // Carry the branch across the chevron column so the rounded line visibly reaches the
        // folder/file icon instead of stopping at the edge of the guide column.
        boolean hasBranch = guideLen > 0 || hasVisibleChildren;
        holder.branchLine.setBend(node.isDir && hasVisibleChildren);
        holder.chevronView.setBackground(hasBranch ? holder.branchLine : null);
        holder.chevronView.setText(leaf ? "" : (node.expanded ? "▾" : "▸"));
        bindIcon(holder, node);
        holder.textView.setText(node.name);
        // Only the active folder scrolls its full name; a marquee on every tree row is visual noise.
        if (node.current) {
            holder.textView.setSingleLine(true);
            holder.textView.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            holder.textView.setMarqueeRepeatLimit(-1);
            holder.textView.setSelected(true);
        } else {
            holder.textView.setSelected(false);
            holder.textView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        }
        holder.textView.setTypeface(node.current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        int color = MaterialColors.getColor(holder.textView,
                node.current ? com.google.android.material.R.attr.colorOnPrimaryContainer
                        : com.google.android.material.R.attr.colorOnSurface);
        holder.textView.setTextColor(color);
        holder.chevronView.setTextColor(0xFF2196F3);
        boolean checkedRow = mChecked.containsKey(node.path.getUri().toString());
        if (node.current) {
            holder.itemView.setBackgroundColor(MaterialColors.getColor(holder.itemView,
                    com.google.android.material.R.attr.colorPrimaryContainer));
        } else if (checkedRow) {
            int tint = MaterialColors.getColor(holder.itemView,
                    com.google.android.material.R.attr.colorSecondaryContainer);
            holder.itemView.setBackgroundColor(Color.argb(110,
                    Color.red(tint), Color.green(tint), Color.blue(tint)));
        } else {
            holder.itemView.setBackgroundColor(Color.TRANSPARENT);
        }
        // Meta line: child counts for loaded folders, file size for files.
        holder.metaView.setText(metaText(holder.itemView.getContext(), node));
        if (node.lastModified <= 0) {
            holder.dateView.setText("");
        } else {
            if (node.cachedDateText == null) {
                node.cachedDateText = DATE_FORMAT.format(new Date(node.lastModified));
            }
            holder.dateView.setText(node.cachedDateText);
        }
        // In narrow (dual-pane portrait) widths the date column starves the name; drop it there.
        int rowWidth = holder.itemView.getWidth();
        int narrowThreshold = Math.round(500 * holder.itemView.getResources().getDisplayMetrics().density);
        holder.dateView.setVisibility(rowWidth > 0 && rowWidth < narrowThreshold ? View.GONE : View.VISIBLE);
        boolean checked = checkedRow;
        holder.checkView.setText(checked ? "☑" : "☐");
        holder.checkView.setTextColor(MaterialColors.getColor(holder.checkView,
                checked ? androidx.appcompat.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorOnSurfaceVariant));
        holder.checkView.setOnClickListener(v -> {
            int at = holder.getBindingAdapterPosition();
            if (at < 0) return;
            String key = node.path.getUri().toString();
            if (mChecked.containsKey(key)) mChecked.remove(key);
            else mChecked.put(key, node.path);
            notifyItemChanged(at);
        });
        holder.checkView.setOnLongClickListener(v -> {
            selectAllInFolder(node);
            return true;
        });
        holder.chevronView.setOnClickListener(v -> {
            int at = holder.getBindingAdapterPosition();
            if (at >= 0 && !leaf) toggle(node, at);
        });
        holder.itemView.setOnClickListener(v -> {
            if (mListener == null) return;
            if (node.isDir) {
                int at = holder.getBindingAdapterPosition();
                if (node.expanded) {
                    // Tapping an already open folder closes it; no navigation.
                    if (at >= 0 && !leaf) toggle(node, at);
                    return;
                }
                mListener.onFolderSelected(node.path.getUri(), node.path);
                markCurrent(node);
                if (at >= 0 && !leaf) toggle(node, at);
            } else {
                mListener.onFileSelected(node.path);
            }
        });
        holder.itemView.setOnLongClickListener(v -> {
            if (mListener != null) mListener.onNodeContextMenu(node.path, v);
            return true;
        });
    }

    @NonNull private final java.util.Map<String, android.graphics.drawable.Drawable> mApkIcons =
            new java.util.LinkedHashMap<>();

    @Nullable
    private android.graphics.drawable.Drawable apkIconFor(@NonNull Holder holder, @NonNull Node node) {
        String key = node.path.getUri().toString();
        if (mApkIcons.containsKey(key)) return mApkIcons.get(key);
        android.graphics.drawable.Drawable drawable = null;
        try {
            String filePath = node.path.getFilePath();
            if (filePath != null) {
                android.content.pm.PackageManager pm = holder.itemView.getContext().getPackageManager();
                android.content.pm.PackageInfo info = pm.getPackageArchiveInfo(filePath, 0);
                if (info != null && info.applicationInfo != null) {
                    info.applicationInfo.sourceDir = filePath;
                    info.applicationInfo.publicSourceDir = filePath;
                    drawable = info.applicationInfo.loadIcon(pm);
                }
            }
        } catch (Exception ignored) {
            drawable = null;
        }
        if (drawable != null && mApkIcons.size() < 64) {
            mApkIcons.put(key, drawable);
        }
        return drawable;
    }

    private void bindIcon(@NonNull Holder holder, @NonNull Node node) {
        if (!node.isDir && node.lowerName.endsWith(".apk")) {
            android.graphics.drawable.Drawable apkIcon = apkIconFor(holder, node);
            if (apkIcon != null) {
                holder.lastIconRes = -1;
                holder.iconView.setImageDrawable(apkIcon);
                holder.iconView.setColorFilter(null);
                return;
            }
        }
        final int res;
        final int tint;
        if (node.isDir) {
            res = R.drawable.ic_folder;
            tint = 0xFFFFB300;
        } else if (node.lowerName.endsWith(".zip") || node.lowerName.endsWith(".7z")
                || node.lowerName.endsWith(".rar") || node.lowerName.endsWith(".tar")
                || node.lowerName.endsWith(".gz") || node.lowerName.endsWith(".xz")
                || node.lowerName.endsWith(".bz2") || node.lowerName.endsWith(".zst")
                || node.lowerName.endsWith(".tgz") || node.lowerName.endsWith(".txz")) {
            res = R.drawable.ic_archive;
            tint = 0xFFFB8C00;
        } else if (node.lowerName.endsWith(".jpg") || node.lowerName.endsWith(".jpeg")
                || node.lowerName.endsWith(".png") || node.lowerName.endsWith(".gif")
                || node.lowerName.endsWith(".webp") || node.lowerName.endsWith(".bmp")
                || node.lowerName.endsWith(".svg")) {
            res = R.drawable.ic_image;
            tint = 0xFF42A5F5;
        } else {
            res = R.drawable.ic_description;
            tint = 0xFF90CAF9;
        }
        if (holder.lastIconRes == res && holder.lastIconTint == tint
                && holder.iconView.getDrawable() != null) {
            return;
        }
        holder.lastIconRes = res;
        holder.lastIconTint = tint;
        holder.iconView.setImageResource(res);
        holder.iconView.setColorFilter(tint);
    }

    @NonNull
    private String metaText(@NonNull Context context, @NonNull Node node) {
        if (node.isDir) {
            if (node.childFolders < 0) return "";
            StringBuilder sb = new StringBuilder();
            if (node.childFolders > 0) {
                sb.append(context.getResources().getQuantityString(
                        R.plurals.folder_count, node.childFolders, node.childFolders));
            }
            if (node.childFiles > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(context.getResources().getQuantityString(
                        R.plurals.file_count, node.childFiles, node.childFiles));
            }
            return sb.toString();
        }
        if (node.cachedSizeText == null) {
            node.cachedSizeText = node.length >= 0
                    ? android.text.format.Formatter.formatShortFileSize(context, node.length) : "";
        }
        return node.cachedSizeText;
    }

    @Override
    public int getItemCount() {
        return mNodes.size();
    }

    class Holder extends RecyclerView.ViewHolder {
        final TextView textView;
        final TextView chevronView;
        final TextView metaView;
        final TextView dateView;
        final TextView checkView;
        final ImageView iconView;
        final ImageView[] guides = new ImageView[MAX_GUIDES];
        final LinearLayout guideContainer;
        int boundGuideLen;
        final int guideColor;
        final BranchLineDrawable branchLine;
        int lastIconRes = -1;
        int lastIconTint;
        int lastIndentPadPx = Integer.MIN_VALUE;

        Holder(@NonNull View itemView) {
            super(itemView);
            textView = itemView.findViewById(R.id.fm_tree_name);
            chevronView = itemView.findViewById(R.id.fm_tree_chevron);
            metaView = itemView.findViewById(R.id.fm_tree_meta);
            dateView = itemView.findViewById(R.id.fm_tree_date);
            checkView = itemView.findViewById(R.id.fm_tree_check);
            iconView = itemView.findViewById(R.id.fm_tree_icon);
            guideContainer = itemView.findViewById(R.id.fm_tree_guides);
            guideColor = MaterialColors.getColor(itemView,
                    com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
            branchLine = new BranchLineDrawable(guideColor);
            for (int i = 0; i < MAX_GUIDES; i++) {
                ImageView guide = new ImageView(itemView.getContext());
                guide.setLayoutParams(new LinearLayout.LayoutParams(
                        Math.round(16 * itemView.getResources().getDisplayMetrics().density),
                        ViewGroup.LayoutParams.MATCH_PARENT));
                guide.setVisibility(View.GONE);
                guideContainer.addView(guide);
                guides[i] = guide;
            }
        }
    }

    private static final class RootEntry {
        @NonNull final Path path;
        @NonNull final String label;
        final boolean isLast;

        RootEntry(@NonNull Path path, @NonNull String label, boolean isLast) {
            this.path = path;
            this.label = label;
            this.isLast = isLast;
        }
    }

    @NonNull
    private static List<RootEntry> collectRoots(@NonNull Context ctx, @NonNull Path current) {
        List<RootEntry> roots = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // With root/Shizuku/ADB the whole filesystem is reachable: expose / as a tree root so
        // /data, /system and other closed partitions can be browsed like any other source.
        if (Ops.hasRoot() || Ops.isShizuku() || Ops.isAdb()) {
            roots.add(new RootEntry(Paths.get("/"), ctx.getString(R.string.fm_system_root), true));
            seen.add("/");
        }
        try {
            ArrayMap<String, Uri> locations = StorageUtils.getAllStorageLocations(ctx);
            for (int i = 0; i < locations.size(); i++) {
                Uri uri = locations.valueAt(i);
                if (uri == null || !seen.add(uri.toString())) continue;
                try {
                    roots.add(new RootEntry(Paths.get(uri), String.valueOf(locations.keyAt(i)), true));
                } catch (Exception ignored) {
                    // unreadable location: skip it, other roots still show
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not list storage locations for tree", e);
        }
        try {
            File trashDir = FmTrash.primaryTrashDir();
            if (trashDir.isDirectory() && seen.add(trashDir.getAbsolutePath())) {
                roots.add(new RootEntry(Paths.get(trashDir), ctx.getString(R.string.fm_trash), true));
            }
        } catch (Exception ignored) {
            // trash root is optional
        }
        if (roots.isEmpty()) {
            Path root = volumeRoot(current);
            roots.add(new RootEntry(root, displayName(root), true));
        }
        // Different providers can expose the same folder more than once (e.g. "External storage"
        // and the volume named "0"), and a granted SAF folder can be nested in a volume that is
        // already a root. Keep one root per real path and drop folders already reachable through
        // a broader root. The Trash stays even though it lives inside internal storage.
        return dedupeRoots(roots);
    }

    @NonNull
    private static List<RootEntry> dedupeRoots(@NonNull List<RootEntry> roots) {
        List<RootEntry> unique = new ArrayList<>();
        List<String> keptPaths = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();
        Map<String, Integer> keptIndex = new LinkedHashMap<>();
        for (RootEntry r : roots) {
            String path = rootKey(r.path);
            if (!seenPaths.add(path)) {
                // The same physical volume can be reported through /mnt/media_rw/<uuid>
                // and /storage/<uuid> in arbitrary order; prefer a human-readable label
                // over a raw FAT volume ID such as "BDD7-1CE8".
                Integer idx = keptIndex.get(path);
                if (idx != null) {
                    RootEntry kept = unique.get(idx);
                    if (isRawVolumeId(kept.label) && !isRawVolumeId(r.label)) {
                        unique.set(idx, new RootEntry(kept.path, r.label, kept.isLast));
                    }
                }
                continue;
            }
            // On-device test patches can hide a root without rebuilding the APK.
            if (PluginManager.dropFmRoot(path)) continue;
            boolean isTrash = path.contains(".AppManagerNGTrash");
            boolean covered = false;
            if (!"/".equals(path) && !isTrash) {
                for (String kept : keptPaths) {
                    if (!"/".equals(kept) && (path.equals(kept) || path.startsWith(kept + "/"))) {
                        covered = true;
                        break;
                    }
                }
            }
            if (covered) continue;
            unique.add(r);
            keptPaths.add(path);
            keptIndex.put(path, unique.size() - 1);
        }
        for (int i = 0; i < unique.size(); i++) {
            RootEntry r = unique.get(i);
            unique.set(i, new RootEntry(r.path, r.label, i == unique.size() - 1));
        }
        return unique;
    }

    private static boolean isRawVolumeId(@NonNull String label) {
        return label.matches("(?i)[0-9a-f]{4}-[0-9a-f]{4}");
    }

    @NonNull
    private static String trimTrailingSlash(@NonNull String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    /** Resolves a SAF tree URI to the underlying path so duplicates can be compared by location. */
    @NonNull
    private static String rootKey(@NonNull Path path) {
        String filePath = path.getFilePath();
        if (filePath != null) return canonicalRootPath(filePath);
        Uri uri = path.getUri();
        if ("content".equals(uri.getScheme())) {
            try {
                String id = DocumentsContract.getTreeDocumentId(uri);
                if (id != null) {
                    int colon = id.indexOf(':');
                    String volume = colon < 0 ? id : id.substring(0, colon);
                    String relative = colon < 0 ? "" : id.substring(colon + 1);
                    String root = ("primary".equals(volume) || "0".equals(volume))
                            ? "/storage/emulated/0" : "/storage/" + volume;
                    return canonicalRootPath(relative.isEmpty() ? root : root + "/" + relative);
                }
            } catch (Exception ignored) {
                // Fall through to the URI string: no reliable path for this provider.
            }
        }
        return uri.toString();
    }

    /**
     * Android exposes the same storage volume through several mount points and symlinks
     * (/storage/emulated/0, /sdcard, /mnt/user/0/emulated/0, /mnt/media_rw/<uuid>, ...).
     * Canonicalize those aliases so dedupeRoots drops them as one location.
     */
    @NonNull
    private static String canonicalRootPath(@NonNull String rawPath) {
        String path = trimTrailingSlash(rawPath);
        for (String alias : new String[]{"/sdcard", "/mnt/sdcard", "/storage/self/primary",
                "/storage/emulated/legacy", "/mnt/emulated/0", "/data/media/0",
                "/mnt/user/0/emulated/0", "/mnt/pass_through/0/emulated/0"}) {
            if (path.equals(alias)) return "/storage/emulated/0";
            if (path.startsWith(alias + "/")) return "/storage/emulated/0" + path.substring(alias.length());
        }
        if (path.startsWith("/mnt/media_rw/")) {
            return "/storage/" + path.substring("/mnt/media_rw/".length());
        }
        if (path.startsWith("/mnt/pass_through/")) {
            // /mnt/pass_through/<user>/<uuid>[/sub]
            int slash = path.indexOf('/', "/mnt/pass_through/".length());
            if (slash > 0) return "/storage/" + path.substring(slash + 1);
        }
        if (path.startsWith("/mnt/user/")) {
            // /mnt/user/<user>/emulated/<user>[/sub]
            int slash = path.indexOf('/', "/mnt/user/".length());
            if (slash > 0 && path.startsWith("/emulated/", slash)) {
                return "/storage" + path.substring(slash);
            }
        }
        return path;
    }

    private static int pathLength(@NonNull Path path) {
        String filePath = path.getFilePath();
        return filePath != null ? filePath.length() : path.getUri().toString().length();
    }

    private static boolean contains(@NonNull Path root, @NonNull Path current) {
        String rootPath = root.getFilePath();
        String currentPath = current.getFilePath();
        if (rootPath != null && currentPath != null) {
            if ("/".equals(rootPath)) return currentPath.startsWith("/");
            return currentPath.equals(rootPath) || currentPath.startsWith(rootPath + "/");
        }
        String rootUri = root.getUri().toString();
        String currentUri = current.getUri().toString();
        return currentUri.equals(rootUri) || currentUri.startsWith(rootUri);
    }

    private static final class EntryInfo {
        @NonNull final Path path;
        final boolean directory;
        @NonNull final String name;
        final long lastModified;
        final long length;

        EntryInfo(@NonNull Path path) {
            this.path = path;
            boolean dir = false;
            long lm = 0;
            long len = -1;
            try {
                dir = path.isDirectory();
            } catch (Exception ignored) {
            }
            try {
                lm = path.lastModified();
            } catch (Exception ignored) {
                // date stays blank for unreadable entries
            }
            try {
                len = path.length();
            } catch (Exception ignored) {
            }
            this.directory = dir;
            this.length = len;
            this.name = displayName(path);
            this.lastModified = lm;
        }
    }

    @NonNull
    private static List<EntryInfo> listEntriesUncached(@NonNull Path dir) {
        List<EntryInfo> out = new ArrayList<>();
        Path[] children;
        try {
            children = dir.listFiles();
        } catch (Exception e) {
            // Unreadable folder (revoked SAF grant, unmounted SD): treat as empty, keep going.
            return out;
        }
        if (children == null) return out;
        // isDirectory() and displayName() can both mean an IPC/stat call. Compute them once per
        // entry instead of once per comparison in the sort below.
        List<EntryInfo> infos = new ArrayList<>(children.length);
        for (Path child : children) {
            if (child != null) infos.add(new EntryInfo(child));
        }
        infos.sort((a, b) -> {
            if (a.directory != b.directory) return a.directory ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        out.addAll(infos);
        return out;
    }

    @NonNull
    private List<Path> listEntries(@NonNull Path dir) {
        String key = dir.getUri().toString();
        List<Path> cached = mDirectoryCache.get(key);
        if (cached != null) return cached;
        List<EntryInfo> infos = listEntriesUncached(dir);
        List<Path> entries = new ArrayList<>(infos.size());
        for (EntryInfo info : infos) {
            mEntryMeta.put(info.path.getUri().toString(), info);
            entries.add(info.path);
        }
        mDirectoryCache.put(key, entries);
        return entries;
    }

    @NonNull
    private static Path volumeRoot(@NonNull Path current) {
        Path root = current;
        Path parent;
        while ((parent = root.getParent()) != null) {
            String parentPath = parent.getFilePath();
            if ("/storage/emulated".equals(parentPath) || "/storage".equals(parentPath)) {
                break;
            }
            root = parent;
        }
        return root;
    }

    /**
     * X-plore-style guide column: a continuous vertical stroke through the full row height,
     * a small node dot where this row branches off, an elbow to the chevron, and a rounded
     * bend for the last child instead of a sharp └ corner.
     */
    /** Horizontal continuation of a tree branch across the chevron column up to the row icon. */
    private static final class BranchLineDrawable extends Drawable {
        private final Paint paint;
        private final android.graphics.Path path = new android.graphics.Path();
        private boolean bend;

        BranchLineDrawable(int color) {
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setBend(boolean bend) {
            this.bend = bend;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float half = h / 2f;
            paint.setStrokeWidth(Math.max(1.5f, w / 28f));
            if (!bend) {
                canvas.drawLine(0, half, w * 0.92f, half, paint);
                return;
            }
            // Bend down into the children trunk. The trunk x offset (8dp into the 28dp chevron
            // column) is exactly the center of the children's own guide column, so the line
            // continues straight into the next row with no jog.
            float x = w * 0.286f;
            float r = Math.min(x, h * 0.18f);
            canvas.drawLine(0, half, x - r, half, paint);
            path.reset();
            path.moveTo(x - r, half);
            path.quadTo(x, half, x, half + r);
            canvas.drawPath(path, paint);
            canvas.drawLine(x, half + r, x, h, paint);
            canvas.drawLine(x, half, w * 0.92f, half, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    private static final class GuideDrawable extends Drawable {
        private char kind;
        private boolean ownBranch;
        private boolean continuesDown;
        private final Paint paint;
        private final android.graphics.Path path = new android.graphics.Path();

        GuideDrawable(char kind, int color, boolean ownBranch, boolean continuesDown) {
            this.kind = kind;
            this.ownBranch = ownBranch;
            this.continuesDown = continuesDown;
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void configure(char kind, boolean ownBranch, boolean continuesDown) {
            this.kind = kind;
            this.ownBranch = ownBranch;
            this.continuesDown = continuesDown;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float x = w / 2f;
            float half = h / 2f;
            float stroke = Math.max(1.5f, w / 14f);
            float r = Math.min(w * 0.45f, h * 0.18f);
            paint.setStrokeWidth(stroke);
            boolean last = kind == '└';
            if (!ownBranch) {
                // Ancestor trunk: uninterrupted vertical line through the whole row.
                canvas.drawLine(x, 0, x, h, paint);
                return;
            }
            if (last && !continuesDown) {
                // Final file or folder: smooth quarter-turn from the vertical trunk into the row.
                canvas.drawLine(x, 0, x, half - r, paint);
                path.reset();
                path.moveTo(x, half - r);
                path.quadTo(x, half, x + r, half);
                canvas.drawPath(path, paint);
                canvas.drawLine(x + r, half, w, half, paint);
                return;
            }
            // Non-last branch (or a last folder that continues down for its own children):
            // the trunk runs unbroken through the junction and the branch to the row curves
            // out of it, so there is no notch between the vertical line and the horizontal.
            canvas.drawLine(x, 0, x, h, paint);
            path.reset();
            path.moveTo(x, half - r);
            path.quadTo(x, half, x + r, half);
            canvas.drawPath(path, paint);
            // Continue only from where the curve lands; drawing the horizontal from the trunk
            // center as well leaves a small lens-shaped tail between curve and straight line.
            canvas.drawLine(x + r, half, w, half, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    @NonNull
    private static String displayName(@NonNull Path path) {
        String name = path.getName();
        if (name != null && !name.isEmpty()) return name;
        String filePath = path.getFilePath();
        return filePath == null || filePath.isEmpty() ? "/" : filePath;
    }
}
