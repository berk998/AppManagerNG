// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import android.app.ActivityManager;
import android.app.ApplicationStartInfo;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import androidx.lifecycle.Observer;

import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Deque;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.List;

import io.github.muntashirakon.AppManager.R;
import io.github.muntashirakon.AppManager.compat.ActivityManagerCompat;
import io.github.muntashirakon.AppManager.details.AppDetailsActivity;
import io.github.muntashirakon.AppManager.details.AppDetailsFragment;
import io.github.muntashirakon.AppManager.details.AppDetailsViewModel;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsComponentItem;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsItem;
import io.github.muntashirakon.AppManager.rules.RuleType;
import io.github.muntashirakon.AppManager.rules.struct.ComponentRule;
import io.github.muntashirakon.AppManager.settings.Prefs;
import io.github.muntashirakon.AppManager.utils.ThreadUtils;

/**
 * Shows how the selected component is linked to the other components of the same app, and lets the user freeze any of
 * the linked ones straight from the tree. The graph is built from the lists the component tabs have already loaded.
 */
public class ComponentRelationDialogFragment extends DialogFragment {
    public static final String TAG = ComponentRelationDialogFragment.class.getSimpleName();

    private static final String ARG_COMPONENT_NAME = "component";
    private static final String ARG_PROPERTY = "property";
    private static final String STATE_ROOT = "root";
    private static final String STATE_PROPERTY = "property";
    private static final String STATE_ROOT_STACK = "root_stack";
    private static final String STATE_SEARCH = "search";
    private static final String STATE_HIDDEN = "hidden";
    private static final String STATE_COLLAPSED = "collapsed";
    private static final String STATE_BUDGET = "budget";
    private static final String STATE_ONLY_BLOCKED = "only_blocked";
    private static final String STATE_ONLY_EXPORTED = "only_exported";
    private static final String STATE_ONLY_RECENT = "only_recent";
    private static final String STATE_SORT = "sort";
    private static final String STATE_UNDO = "undo";

    private static final int[] SORT_LABELS = {
            R.string.component_relations_sort_order,
            R.string.component_relations_sort_name,
            R.string.component_relations_sort_type,
            R.string.component_relations_sort_links,
            R.string.component_relations_sort_blocked
    };
    private static final ComponentRelationGraph.SortMode[] SORT_MODES = {
            ComponentRelationGraph.SortMode.ORDER,
            ComponentRelationGraph.SortMode.NAME,
            ComponentRelationGraph.SortMode.TYPE,
            ComponentRelationGraph.SortMode.LINKS,
            ComponentRelationGraph.SortMode.BLOCKED_FIRST
    };

    private static final class UndoTarget {
        @NonNull final String name;
        @AppDetailsFragment.Property final int property;
        final boolean wasBlocked;

        UndoTarget(@NonNull String name, @AppDetailsFragment.Property int property, boolean wasBlocked) {
            this.name = name;
            this.property = property;
            this.wasBlocked = wasBlocked;
        }
    }

    private static final class UndoEntry {
        @NonNull final String label;
        @NonNull final List<UndoTarget> targets;

        UndoEntry(@NonNull String label, @NonNull List<UndoTarget> targets) {
            this.label = label;
            this.targets = targets;
        }
    }

    @Nullable private ComponentRelationTreeView mTreeView;
    @Nullable private TextView mEmptyView;
    @Nullable private TextView mChipExplanation;
    @Nullable private MaterialButton mBackButton;
    @Nullable private Chip mUndoChip;
    @Nullable private Chip mSortChip;
    @Nullable private Chip mFilterBlockedChip;
    @Nullable private Chip mFilterExportedChip;
    @Nullable private Chip mFilterRecentChip;
    @Nullable private View mCrashBanner;
    @Nullable private TextView mCrashText;
    @NonNull private List<String> mCrashLines = Collections.emptyList();
    @NonNull private final Set<String> mRecentlyFrozenNames = new HashSet<>();
    private int mDiagnosticsGeneration;
    @Nullable private Context mAppContext;
    @NonNull private List<ComponentRelationGraph.Node> mBuiltNodes = Collections.emptyList();
    @NonNull private List<ComponentRelationGraph.Node> mNodes = Collections.emptyList();
    @NonNull private Map<String, List<ComponentRelationGraph.Node>> mGroupMembers = Collections.emptyMap();
    @Nullable private AppDetailsViewModel mViewModel;
    // Properties whose tab is expected to reload after a freeze toggle from the tree. The toggle
    // itself is applied asynchronously by the view model (executor + load() in its finally block),
    // so rebuilding immediately after the call would repaint the old blocked state until the next
    // toggle or dialog visit. Instead, the observer below rebuilds once the tab emits fresh values.
    @NonNull private final Map<Integer, Observer<List<AppDetailsItem<?>>>> mTabObservers = new HashMap<>();
    @NonNull private final Set<Integer> mPendingToggleProperties = new HashSet<>();
    @NonNull private final Set<String> mCollapsedGroups = new HashSet<>();
    // Re-rooting is a navigation: keep a history so the user can step back.
    @NonNull private final Deque<String[]> mRootStack = new ArrayDeque<>();
    // Relation-type chips hide whole groups without losing the current search/collapse state.
    @NonNull private final Set<String> mHiddenGroups = new HashSet<>();
    @NonNull private final Map<String, Integer> mRelationChips = new HashMap<>();
    @NonNull private final Deque<UndoEntry> mUndoStack = new ArrayDeque<>();
    @NonNull private String mBuiltSignature = "";
    private int mReloadGeneration;
    @NonNull private String mSearchQuery = "";
    private boolean mOnlyBlocked;
    private boolean mOnlyExported;
    private boolean mOnlyRecent;
    @NonNull private ComponentRelationGraph.SortMode mSortMode = ComponentRelationGraph.SortMode.ORDER;
    @NonNull private ComponentRelationObservability mObserved = ComponentRelationObservability.empty();
    private int mLeafBudget = ComponentRelationGraph.MAX_LEAVES;
    // Last seen size of each tab list (ACTIVITIES/SERVICES/RECEIVERS/PROVIDERS): a change means a
    // tab finished loading (or refreshed) since the tree was built, so group counts are stale.
    @NonNull private final int[] mLastTabSizes = {-1, -1, -1, -1};
    private String mComponentName = "";
    @AppDetailsFragment.Property private int mProperty = AppDetailsFragment.ACTIVITIES;
    @Nullable private TextInputEditText mImportInput;
    private final Runnable mHideChipExplanation = () -> {
        if (mChipExplanation != null) mChipExplanation.setVisibility(View.GONE);
    };
    private final ActivityResultLauncher<String> mImportFileLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::onImportFileSelected);

    public static void show(@NonNull FragmentManager fragmentManager, @NonNull String componentName,
                            @AppDetailsFragment.Property int property) {
        ComponentRelationDialogFragment dialog = new ComponentRelationDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_COMPONENT_NAME, componentName);
        args.putInt(ARG_PROPERTY, property);
        dialog.setArguments(args);
        dialog.show(fragmentManager, TAG);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Context context = requireContext();
        mAppContext = context.getApplicationContext();
        Bundle args = requireArguments();
        String componentName = args.getString(ARG_COMPONENT_NAME);
        mProperty = args.getInt(ARG_PROPERTY, AppDetailsFragment.ACTIVITIES);
        if (componentName == null) throw new IllegalArgumentException("Missing component name");
        mComponentName = componentName;
        if (savedInstanceState != null) restoreState(savedInstanceState);

        View view = View.inflate(context, R.layout.dialog_component_relations, null);
        mTreeView = view.findViewById(R.id.component_relations_tree);
        mEmptyView = view.findViewById(R.id.component_relations_empty);
        mChipExplanation = view.findViewById(R.id.component_relations_chip_explanation);
        MaterialButton helpButton = view.findViewById(R.id.component_relations_help);
        helpButton.setOnClickListener(v -> showRelationsHelpDialog(context));
        EditText searchView = view.findViewById(R.id.component_relations_search);
        searchView.setText(mSearchQuery);
        searchView.setSelection(searchView.length());
        searchView.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable editable) {
                mSearchQuery = editable == null ? "" : editable.toString();
                applyView();
            }
        });

        mBackButton = view.findViewById(R.id.component_relations_back);
        mBackButton.setOnClickListener(v -> {
            if (mRootStack.isEmpty() || mViewModel == null) return;
            String[] previous = mRootStack.pop();
            mComponentName = previous[0];
            mProperty = Integer.parseInt(previous[1]);
            updateBackButton();
            reload(mViewModel, true);
        });
        mRelationChips.clear();
        addRelationChip(view, R.id.component_relations_chip_process,
                R.string.component_relations_same_process, R.string.component_relations_desc_process);
        addRelationChip(view, R.id.component_relations_chip_action,
                R.string.component_relations_shared_action, R.string.component_relations_desc_action);
        addRelationChip(view, R.id.component_relations_chip_category,
                R.string.component_relations_shared_category, R.string.component_relations_desc_category);
        addRelationChip(view, R.id.component_relations_chip_authority,
                R.string.component_relations_shared_authority, R.string.component_relations_desc_authority);
        addRelationChip(view, R.id.component_relations_chip_scheme,
                R.string.component_relations_shared_scheme, R.string.component_relations_desc_scheme);
        addRelationChip(view, R.id.component_relations_chip_permission,
                R.string.component_relations_shared_permission, R.string.component_relations_desc_permission);

        mFilterBlockedChip = view.findViewById(R.id.component_relations_filter_blocked);
        mFilterBlockedChip.setChecked(mOnlyBlocked);
        mFilterBlockedChip.setOnCheckedChangeListener((button, checked) -> {
            mOnlyBlocked = checked;
            applyView();
        });
        mFilterExportedChip = view.findViewById(R.id.component_relations_filter_exported);
        mFilterExportedChip.setChecked(mOnlyExported);
        mFilterExportedChip.setOnCheckedChangeListener((button, checked) -> {
            mOnlyExported = checked;
            applyView();
        });
        mFilterRecentChip = view.findViewById(R.id.component_relations_filter_recent);
        mFilterRecentChip.setChecked(mOnlyRecent);
        mFilterRecentChip.setOnCheckedChangeListener((button, checked) -> {
            mOnlyRecent = checked;
            applyView();
        });
        mCrashBanner = view.findViewById(R.id.component_relations_crash_banner);
        mCrashText = view.findViewById(R.id.component_relations_crash_text);
        MaterialButton crashDetails = view.findViewById(R.id.component_relations_crash_details);
        crashDetails.setOnClickListener(v -> {
            if (mCrashLines.isEmpty()) return;
            StringBuilder body = new StringBuilder();
            for (String line : mCrashLines) body.append(line).append('\n');
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.component_relations_freeze_crash_title)
                    .setMessage(body.toString())
                    .setPositiveButton(R.string.close, null)
                    .show();
        });
        view.findViewById(R.id.component_relations_crash_hide)
                .setOnClickListener(v -> mCrashBanner.setVisibility(View.GONE));
        mSortChip = view.findViewById(R.id.component_relations_sort);
        updateSortChip();
        mSortChip.setOnClickListener(v -> showSortDialog(context));
        mUndoChip = view.findViewById(R.id.component_relations_undo);
        mUndoChip.setOnClickListener(v -> showUndoMenu(context));
        updateUndoChip();

        AppDetailsViewModel viewModel = new ViewModelProvider(requireActivity()).get(AppDetailsViewModel.class);
        mViewModel = viewModel;
        int[] allProperties = {AppDetailsFragment.ACTIVITIES, AppDetailsFragment.SERVICES,
                AppDetailsFragment.RECEIVERS, AppDetailsFragment.PROVIDERS};
        for (int property : allProperties) {
            Observer<List<AppDetailsItem<?>>> observer = values -> {
                int index = indexOfProperty(property);
                int size = values == null ? 0 : values.size();
                boolean changed = mLastTabSizes[index] != size;
                mLastTabSizes[index] = size;
                // Rebuild when a freeze toggle lands (pending) OR when a tab finishes loading after
                // the dialog opened: group membership is counted from the already-loaded tab lists,
                // so without this the same group could read 68 components on first open and 74 later.
                if (mPendingToggleProperties.remove(property) || changed) reload(viewModel, true);
            };
            mTabObservers.put(property, observer);
            viewModel.get(property).observeForever(observer);
        }
        mTreeView.setOnNodeClickListener(node -> {
            if (node.expandTarget != null) {
                mLeafBudget += ComponentRelationGraph.EXPAND_STEP;
                reload(viewModel, true);
                return;
            }
            if (viewModel.isExternalApk()) return;
            if (node.kind == ComponentRelationGraph.KIND_GROUP) {
                // A plain tap on a group header just collapses/expands it; the batch freeze/unfreeze
                // menu lives on long-press (see setOnNodeLongClickListener below).
                if (node.depth == 1) toggleCollapsed(node.title);
                return;
            }
            if (node.item == null) return;
            // A tap must not freeze on the spot: offer re-rooting into the tapped component's own relations,
            // or toggling it after an explicit confirmation.
            List<String> actions = new ArrayList<>();
            List<Integer> codes = new ArrayList<>();
            actions.add(context.getString(R.string.component_relations_show_relations));
            codes.add(0);
            actions.add(context.getString(node.blocked ? R.string.unfreeze : R.string.freeze));
            codes.add(1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                actions.add(context.getString(R.string.component_relations_why_launched));
                codes.add(2);
            }
            actions.add(context.getString(R.string.component_relations_open_component));
            codes.add(3);
            actions.add(context.getString(R.string.component_relations_compare));
            codes.add(4);
            if (node.item.item.exported) {
                actions.add(context.getString(R.string.component_relations_cross_package));
                codes.add(5);
            }
            new MaterialAlertDialogBuilder(context)
                    .setTitle(node.title)
                    .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                        int code = codes.get(which);
                        if (code == 0) {
                            mRootStack.push(new String[]{mComponentName, String.valueOf(mProperty)});
                            mComponentName = node.item.name;
                            mProperty = node.property;
                            updateBackButton();
                            reload(viewModel, true);
                        } else if (code == 1) {
                            confirmToggle(context, viewModel, node);
                        } else if (code == 3) {
                            openComponentOnTab(context, viewModel, node);
                        } else if (code == 4) {
                            showCompareDialog(context, viewModel, node);
                        } else if (code == 5) {
                            showCrossPackageDialog(context, viewModel, node);
                        } else {
                            showStartReasons(context, node);
                        }
                    })
                    .setNegativeButton(R.string.close, null)
                    .show();
        });

        mTreeView.setOnNodeLongClickListener(node -> {
            if (!isAdded() || viewModel.isExternalApk()) return false;
            if (node.kind == ComponentRelationGraph.KIND_GROUP && node.depth == 1) {
                onGroupClick(context, viewModel, node);
                return true;
            }
            return false;
        });

        // Group membership is counted from the already-loaded tab lists, and tabs load lazily:
        // without this the same group reads one number on first open and another after the user
        // visited the other tabs. Kick every tab load now; the size-change observer above rebuilds
        // the tree as each one lands.
        for (int property : allProperties) {
            viewModel.load(property);
        }
        updateBackButton();
        reload(viewModel, true);
        return new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations)
                .setView(view)
                .setPositiveButton(R.string.share, (dialog, which) -> shareTree())
                .setNegativeButton(R.string.close, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        Window window = dialog != null ? dialog.getWindow() : null;
        if (window == null) return;
        // The relation tree needs the whole screen, not a fixed-height card. Replacing the
        // themed inset background with a plain surface colour removes the dialog side margins.
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
        window.setAttributes(lp);
        window.setBackgroundDrawable(new ColorDrawable(
                MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorSurface, Color.BLACK)));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_ROOT, mComponentName);
        outState.putInt(STATE_PROPERTY, mProperty);
        outState.putString(STATE_SEARCH, mSearchQuery);
        outState.putStringArrayList(STATE_HIDDEN, new ArrayList<>(mHiddenGroups));
        outState.putStringArrayList(STATE_COLLAPSED, new ArrayList<>(mCollapsedGroups));
        outState.putInt(STATE_BUDGET, mLeafBudget);
        outState.putBoolean(STATE_ONLY_BLOCKED, mOnlyBlocked);
        outState.putBoolean(STATE_ONLY_EXPORTED, mOnlyExported);
        outState.putBoolean(STATE_ONLY_RECENT, mOnlyRecent);
        outState.putString(STATE_SORT, mSortMode.name());
        ArrayList<String> roots = new ArrayList<>();
        for (String[] entry : mRootStack) {
            roots.add(entry[0] + "\u0001" + entry[1]);
        }
        outState.putStringArrayList(STATE_ROOT_STACK, roots);
        ArrayList<String> undo = new ArrayList<>();
        for (UndoEntry entry : mUndoStack) {
            StringBuilder encoded = new StringBuilder(entry.label);
            for (UndoTarget target : entry.targets) {
                encoded.append('\u0002').append(target.name).append('\u0001')
                        .append(target.property).append('\u0001').append(target.wasBlocked ? 1 : 0);
            }
            undo.add(encoded.toString());
        }
        outState.putStringArrayList(STATE_UNDO, undo);
    }

    private void restoreState(@NonNull Bundle state) {
        String root = state.getString(STATE_ROOT);
        if (root != null && !root.isEmpty()) mComponentName = root;
        mProperty = state.getInt(STATE_PROPERTY, mProperty);
        mSearchQuery = state.getString(STATE_SEARCH, "");
        List<String> hidden = state.getStringArrayList(STATE_HIDDEN);
        if (hidden != null) mHiddenGroups.addAll(hidden);
        List<String> collapsed = state.getStringArrayList(STATE_COLLAPSED);
        if (collapsed != null) mCollapsedGroups.addAll(collapsed);
        mLeafBudget = Math.max(ComponentRelationGraph.MAX_LEAVES,
                state.getInt(STATE_BUDGET, ComponentRelationGraph.MAX_LEAVES));
        mOnlyBlocked = state.getBoolean(STATE_ONLY_BLOCKED, false);
        mOnlyExported = state.getBoolean(STATE_ONLY_EXPORTED, false);
        mOnlyRecent = state.getBoolean(STATE_ONLY_RECENT, false);
        try {
            mSortMode = ComponentRelationGraph.SortMode.valueOf(
                    state.getString(STATE_SORT, ComponentRelationGraph.SortMode.ORDER.name()));
        } catch (IllegalArgumentException ignored) {
            mSortMode = ComponentRelationGraph.SortMode.ORDER;
        }
        List<String> roots = state.getStringArrayList(STATE_ROOT_STACK);
        if (roots != null) {
            for (String encoded : roots) {
                String[] parts = encoded.split("\u0001", -1);
                if (parts.length == 2) mRootStack.add(new String[]{parts[0], parts[1]});
            }
        }
        List<String> undo = state.getStringArrayList(STATE_UNDO);
        if (undo != null) {
            for (String encoded : undo) {
                String[] parts = encoded.split("\u0002", -1);
                if (parts.length < 2) continue;
                List<UndoTarget> targets = new ArrayList<>();
                for (int i = 1; i < parts.length; i++) {
                    String[] fields = parts[i].split("\u0001", -1);
                    if (fields.length != 3) continue;
                    try {
                        targets.add(new UndoTarget(fields[0], Integer.parseInt(fields[1]),
                                "1".equals(fields[2])));
                    } catch (NumberFormatException ignored) {
                        // Skip a malformed entry instead of losing the whole history.
                    }
                }
                if (!targets.isEmpty()) mUndoStack.add(new UndoEntry(parts[0], targets));
            }
        }
    }

    private void confirmToggle(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                               @NonNull ComponentRelationGraph.Node node) {
        if (node.item == null) return;
        int message = node.blocked ? R.string.component_relations_unfreeze_confirm
                : R.string.component_relations_freeze_confirm;
        List<UndoTarget> targets = Collections.singletonList(
                new UndoTarget(node.item.name, node.property, node.blocked));
        String preview = buildPreview(context, viewModel, targets, !node.blocked);
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations)
                .setMessage(context.getString(message, node.item.name) + preview)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    RuleType type = ruleTypeFor(node.property);
                    String status = node.blocked ? ComponentRule.COMPONENT_TO_BE_DEFAULTED
                            : Prefs.Blocking.getDefaultBlockingMethod();
                    // Mark this tab pending BEFORE submitting: the view model applies the rule on its
                    // executor and reloads the tab in a finally block, and the observer registered in
                    // onCreateDialog rebuilds the tree from those fresh values (blocked badge follows
                    // at once, no second tap needed).
                    mPendingToggleProperties.add(node.property);
                    recordUndo(context, !node.blocked, targets);
                    scheduleFreezeDiagnostics(targets, !node.blocked);
                    viewModel.updateRulesForComponent(node.item, type, status);
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void addRelationChip(@NonNull View view, int chipId, int labelRes, int descRes) {
        Chip chip = view.findViewById(chipId);
        if (chip == null) return;
        String groupLabel = getString(labelRes);
        mRelationChips.put(groupLabel, chipId);
        chip.setChecked(!mHiddenGroups.contains(groupLabel));
        chip.setOnCheckedChangeListener((button, checked) -> {
            if (checked) mHiddenGroups.remove(groupLabel);
            else mHiddenGroups.add(groupLabel);
            applyView();
            showChipExplanation(labelRes, descRes, checked);
        });
        chip.setOnLongClickListener(v -> {
            showRelationsHelpDialog(requireContext());
            return true;
        });
    }

    private void showChipExplanation(int labelRes, int descRes, boolean shown) {
        if (mChipExplanation == null) return;
        String state = getString(shown
                ? R.string.component_relations_chip_state_shown
                : R.string.component_relations_chip_state_hidden);
        mChipExplanation.setText(getString(labelRes) + " — " + getString(descRes) + " (" + state + ")");
        mChipExplanation.setVisibility(View.VISIBLE);
        // Keep the control area compact: the explanation disappears on its own so it never pushes
        // the tree out of view while the user explores chips.
        mChipExplanation.removeCallbacks(mHideChipExplanation);
        mChipExplanation.postDelayed(mHideChipExplanation, 5000);
    }

    private void showRelationsHelpDialog(@NonNull Context context) {
        int[][] entries = {
                {R.string.component_relations_same_process, R.string.component_relations_desc_process},
                {R.string.component_relations_shared_action, R.string.component_relations_desc_action},
                {R.string.component_relations_shared_category, R.string.component_relations_desc_category},
                {R.string.component_relations_shared_authority, R.string.component_relations_desc_authority},
                {R.string.component_relations_shared_scheme, R.string.component_relations_desc_scheme},
                {R.string.component_relations_shared_permission, R.string.component_relations_desc_permission},
        };
        StringBuilder body = new StringBuilder();
        body.append(context.getString(R.string.component_relations_intro)).append("\n")
                .append(context.getString(R.string.component_relations_tap_to_toggle)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_purpose)).append("\n")
                .append(context.getString(R.string.component_relations_help_freeze)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_tree)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_how_title)).append("\n")
                .append(context.getString(R.string.component_relations_help_how)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_undo)).append("\n")
                .append(context.getString(R.string.component_relations_help_actions)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_observed)).append("\n")
                .append(context.getString(R.string.component_relations_help_cross)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_caution)).append("\n\n")
                .append(context.getString(R.string.component_relations_help_types_title));
        for (int[] entry : entries) {
            body.append("\n\n").append(context.getString(entry[0])).append(" — ")
                    .append(context.getString(entry[1]));
        }
        body.append("\n\n").append(context.getString(R.string.component_relations_chip_tap_hint));
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations_help_title)
                .setMessage(body.toString())
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private void showSortDialog(@NonNull Context context) {
        String[] labels = new String[SORT_LABELS.length];
        for (int i = 0; i < SORT_LABELS.length; i++) labels[i] = context.getString(SORT_LABELS[i]);
        int current = Arrays.asList(SORT_MODES).indexOf(mSortMode);
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations_sort_title)
                .setSingleChoiceItems(labels, Math.max(0, current), (dialog, which) -> {
                    mSortMode = SORT_MODES[which];
                    updateSortChip();
                    refreshSorted();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void updateSortChip() {
        if (mSortChip == null || mAppContext == null) return;
        int index = Math.max(0, Arrays.asList(SORT_MODES).indexOf(mSortMode));
        mSortChip.setText(mAppContext.getString(R.string.component_relations_sort_chip,
                mAppContext.getString(SORT_LABELS[index])));
    }

    private void showUndoMenu(@NonNull Context context) {
        UndoEntry last = mUndoStack.peekFirst();
        if (last == null) return;
        Set<String> unique = new HashSet<>();
        for (UndoEntry entry : mUndoStack) {
            for (UndoTarget target : entry.targets) unique.add(target.property + ":" + target.name);
        }
        String[] actions = {
                context.getString(R.string.component_relations_undo_last, last.label),
                context.getString(R.string.component_relations_undo_all, unique.size())
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations)
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) {
                        confirmUndo(context, last.targets, false);
                    } else {
                        Map<String, UndoTarget> merged = new LinkedHashMap<>();
                        for (UndoEntry entry : mUndoStack) {
                            for (UndoTarget target : entry.targets) {
                                merged.putIfAbsent(target.property + ":" + target.name, target);
                            }
                        }
                        confirmUndo(context, new ArrayList<>(merged.values()), true);
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void confirmUndo(@NonNull Context context, @NonNull List<UndoTarget> targets, boolean all) {
        if (targets.isEmpty()) return;
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations)
                .setMessage(context.getString(R.string.component_relations_undo_confirm, targets.size()))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (mViewModel == null) return;
                    int applied = 0;
                    for (UndoTarget target : targets) {
                        AppDetailsComponentItem item = findComponent(mViewModel, target.name, target.property);
                        if (item == null || item.isBlocked() == target.wasBlocked) continue;
                        // Restore the state recorded before the operation: wasBlocked=true means the
                        // component is frozen again, wasBlocked=false means it is unfrozen.
                        String status = target.wasBlocked ? Prefs.Blocking.getDefaultBlockingMethod()
                                : ComponentRule.COMPONENT_TO_BE_DEFAULTED;
                        mPendingToggleProperties.add(target.property);
                        mViewModel.updateRulesForComponent(item, ruleTypeFor(target.property), status);
                        applied++;
                    }
                    // Clear the history that was actually reverted (or all of it for "revert all").
                    if (applied > 0) {
                        if (all) mUndoStack.clear();
                        else mUndoStack.pollFirst();
                        updateUndoChip();
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void updateUndoChip() {
        if (mUndoChip == null || mAppContext == null) return;
        UndoEntry last = mUndoStack.peekFirst();
        if (last == null) {
            mUndoChip.setVisibility(View.GONE);
        } else {
            mUndoChip.setText(mAppContext.getString(R.string.component_relations_undo, last.targets.size()));
            mUndoChip.setVisibility(View.VISIBLE);
        }
    }

    private void recordUndo(@NonNull Context context, boolean freeze, @NonNull List<UndoTarget> targets) {
        if (targets.isEmpty()) return;
        int res = freeze ? R.string.component_relations_undo_op_freeze
                : R.string.component_relations_undo_op_unfreeze;
        mUndoStack.addFirst(new UndoEntry(context.getString(res, targets.size()), targets));
        updateUndoChip();
    }

    /** Plain-language facts shown in the freeze confirmation before anything is changed. */
    @NonNull
    private String buildPreview(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                @NonNull List<UndoTarget> targets, boolean freeze) {
        if (targets.isEmpty()) return "";
        List<ComponentRelationObservability.Subject> subjects = new ArrayList<>(targets.size());
        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = viewModel.getComponentIntentDetails();
        for (UndoTarget target : targets) {
            AppDetailsComponentItem item = findComponent(viewModel, target.name, target.property);
            if (item == null) continue;
            AppDetailsViewModel.ComponentIntentDetails info = details.get(target.name);
            boolean entry = info != null && (info.actions.contains(Intent.ACTION_MAIN)
                    || info.categories.contains(Intent.CATEGORY_LAUNCHER)
                    || info.categories.contains(Intent.CATEGORY_DEFAULT));
            boolean running = item.item.processName != null
                    && mObserved.runningProcesses.contains(item.item.processName);
            subjects.add(new ComponentRelationObservability.Subject(
                    target.name, item.item.exported, entry, running));
        }
        if (targets.size() == 1) {
            return ComponentRelationObservability.previewText(context, subjects, freeze,
                    context.getString(R.string.component_relations_preview_selected, 1, 1));
        }
        StringBuilder out = new StringBuilder("\n");
        int limit = Math.min(10, subjects.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) out.append(", ");
            out.append(simpleName(subjects.get(i).name));
        }
        if (subjects.size() > limit) {
            out.append('\n').append(context.getString(R.string.component_relations_preview_more,
                    subjects.size() - limit));
        }
        return out.toString();
    }

    @Nullable
    private static AppDetailsComponentItem findComponent(@NonNull AppDetailsViewModel viewModel,
                                                         @NonNull String name, int property) {
        List<AppDetailsItem<?>> values = viewModel.get(property).getValue();
        if (values == null) return null;
        for (AppDetailsItem<?> value : values) {
            if (value instanceof AppDetailsComponentItem && name.equals(((AppDetailsComponentItem) value).name)) {
                return (AppDetailsComponentItem) value;
            }
        }
        return null;
    }

    @NonNull
    private static String simpleName(@NonNull String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? name : name.substring(dot + 1);
    }

    private void updateBackButton() {
        if (mBackButton != null) {
            mBackButton.setVisibility(mRootStack.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void toggleCollapsed(@NonNull String groupTitle) {
        if (!mCollapsedGroups.remove(groupTitle)) mCollapsedGroups.add(groupTitle);
        applyView();
    }

    private void onGroupClick(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                              @NonNull ComponentRelationGraph.Node group) {
        // Full group membership, including rows hidden by the display budget, so that "Freeze all (N)"
        // covers exactly what the group header announces.
        List<ComponentRelationGraph.Node> candidates = mGroupMembers.get(group.title);
        if (candidates == null || candidates.isEmpty()) return;
        List<ComponentRelationGraph.Node> members = new ArrayList<>();
        for (ComponentRelationGraph.Node member : candidates) {
            if (member.item != null) members.add(member);
        }
        if (members.isEmpty()) return;
        int blockedCount = 0;
        for (ComponentRelationGraph.Node member : members) {
            if (member.blocked) blockedCount++;
        }
        List<String> actions = new ArrayList<>();
        List<Integer> codes = new ArrayList<>();
        if (blockedCount < members.size()) {
            actions.add(context.getString(R.string.component_relations_freeze_all,
                    members.size() - blockedCount));
            codes.add(1);
        }
        if (blockedCount > 0) {
            actions.add(context.getString(R.string.component_relations_unfreeze_all, blockedCount));
            codes.add(2);
        }
        actions.add(context.getString(R.string.component_relations_export_group_rules));
        codes.add(3);
        if (!viewModel.isExternalApk()) {
            actions.add(context.getString(R.string.component_relations_import_group_rules));
            codes.add(4);
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(group.title)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    int code = codes.get(which);
                    if (code == 3) exportGroupRules(context, viewModel, group.title, members);
                    else if (code == 4) showImportGroupRulesDialog(context, viewModel, group.title, members);
                    else confirmToggleAll(context, viewModel, members, code == 1);
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void confirmToggleAll(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                  @NonNull List<ComponentRelationGraph.Node> members, boolean freeze) {
        List<UndoTarget> targets = new ArrayList<>();
        for (ComponentRelationGraph.Node member : members) {
            if (member.item != null && member.blocked != freeze) {
                targets.add(new UndoTarget(member.item.name, member.property, member.blocked));
            }
        }
        if (targets.isEmpty()) return;
        int message = freeze ? R.string.component_relations_freeze_all_confirm
                : R.string.component_relations_unfreeze_all_confirm;
        List<ComponentRelationObservability.Subject> subjects = new ArrayList<>(targets.size());
        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = viewModel.getComponentIntentDetails();
        for (UndoTarget target : targets) {
            AppDetailsComponentItem item = findComponent(viewModel, target.name, target.property);
            if (item == null) continue;
            AppDetailsViewModel.ComponentIntentDetails info = details.get(target.name);
            boolean entry = info != null && (info.actions.contains(Intent.ACTION_MAIN)
                    || info.categories.contains(Intent.CATEGORY_LAUNCHER)
                    || info.categories.contains(Intent.CATEGORY_DEFAULT));
            boolean running = item.item.processName != null
                    && mObserved.runningProcesses.contains(item.item.processName);
            subjects.add(new ComponentRelationObservability.Subject(
                    target.name, item.item.exported, entry, running));
        }
        if (subjects.isEmpty()) return;

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * context.getResources().getDisplayMetrics().density);
        container.setPadding(padding, 0, padding, 0);
        TextView summary = new TextView(context);
        TextView counter = new TextView(context);
        counter.setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Body1);
        List<CheckBox> boxes = new ArrayList<>(subjects.size());
        MaterialButton selectAll = new MaterialButton(context);
        selectAll.setText(R.string.component_relations_preview_select_all);
        MaterialButton clearAll = new MaterialButton(context);
        clearAll.setText(R.string.component_relations_preview_clear_all);
        LinearLayout buttons = new LinearLayout(context);
        buttons.addView(selectAll, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(clearAll, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // The list stays scrollable; above the cap only the first rows offer checkboxes, and the
        // dialog states that explicitly so the counter never promises more than it can apply.
        int shown = Math.min(subjects.size(), ComponentRelationGraph.MAX_PER_GROUP);
        android.widget.ScrollView scroll = new android.widget.ScrollView(context);
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < shown; i++) {
            ComponentRelationObservability.Subject subject = subjects.get(i);
            CheckBox box = new CheckBox(context);
            StringBuilder label = new StringBuilder(simpleName(subject.name));
            if (subject.exported) label.append(" · ").append(getString(R.string.component_relations_exported));
            if (subject.running) label.append(" · ").append(getString(R.string.component_relations_running));
            box.setText(label.toString());
            box.setChecked(true);
            boxes.add(box);
            list.addView(box, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        scroll.addView(list);
        Runnable updateSummary = () -> {
            int selected = 0;
            for (CheckBox box : boxes) if (box.isChecked()) selected++;
            List<ComponentRelationObservability.Subject> chosen = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) {
                if (boxes.get(i).isChecked()) chosen.add(subjects.get(i));
            }
            counter.setText(context.getString(R.string.component_relations_preview_selected,
                    selected, subjects.size()));
            summary.setText(context.getString(message, selected)
                    + ComponentRelationObservability.previewText(context, chosen, freeze, ""));
        };
        selectAll.setOnClickListener(v -> {
            for (CheckBox box : boxes) box.setChecked(true);
            updateSummary.run();
        });
        clearAll.setOnClickListener(v -> {
            for (CheckBox box : boxes) box.setChecked(false);
            updateSummary.run();
        });
        for (CheckBox box : boxes) box.setOnCheckedChangeListener((b, checked) -> updateSummary.run());
        container.addView(counter);
        if (shown < subjects.size()) {
            TextView capNote = new TextView(context);
            capNote.setText(context.getString(R.string.component_relations_preview_cap,
                    shown, subjects.size()));
            capNote.setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Caption);
            container.addView(capNote);
        }
        container.addView(buttons);
        container.addView(summary);
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        updateSummary.run();

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations)
                .setView(container)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    List<UndoTarget> chosenTargets = new ArrayList<>();
                    for (int i = 0; i < boxes.size(); i++) {
                        if (boxes.get(i).isChecked()) {
                            UndoTarget target = targets.get(i);
                            chosenTargets.add(target);
                            AppDetailsComponentItem item = findComponent(viewModel,
                                    target.name, target.property);
                            if (item == null) continue;
                            mPendingToggleProperties.add(target.property);
                            viewModel.updateRulesForComponent(item,
                                    ruleTypeFor(target.property),
                                    freeze ? Prefs.Blocking.getDefaultBlockingMethod()
                                            : ComponentRule.COMPONENT_TO_BE_DEFAULTED);
                        }
                    }
                    if (!chosenTargets.isEmpty()) {
                        recordUndo(context, freeze, chosenTargets);
                        scheduleFreezeDiagnostics(chosenTargets, freeze);
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void openComponentOnTab(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                    @NonNull ComponentRelationGraph.Node node) {
        if (node.item == null) return;
        String packageName = node.item.item.packageName;
        if (packageName == null) return;
        dismiss();
        context.startActivity(AppDetailsActivity.getIntentForComponent(context, packageName,
                viewModel.getUserId(), node.property, node.item.name));
    }

    private void showCompareDialog(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                   @NonNull ComponentRelationGraph.Node node) {
        if (node.item == null) return;
        final String firstRoot = mComponentName;
        final int firstProperty = mProperty;
        final String secondRoot = node.item.name;
        final int secondProperty = node.property;
        List<AppDetailsItem<?>> activities = snapshot(viewModel, AppDetailsFragment.ACTIVITIES);
        List<AppDetailsItem<?>> services = snapshot(viewModel, AppDetailsFragment.SERVICES);
        List<AppDetailsItem<?>> receivers = snapshot(viewModel, AppDetailsFragment.RECEIVERS);
        List<AppDetailsItem<?>> providers = snapshot(viewModel, AppDetailsFragment.PROVIDERS);
        AppDetailsComponentItem firstItem = findRootInLists(activities, services, receivers,
                providers, firstRoot, firstProperty);
        AppDetailsComponentItem secondItem = findRootInLists(activities, services, receivers,
                providers, secondRoot, secondProperty);
        ThreadUtils.postOnBackgroundThread(() -> {
            ComponentRelationGraph.Graph first = buildGraph(viewModel, activities, services, receivers,
                    providers, firstItem, firstProperty, mLeafBudget);
            ComponentRelationGraph.Graph second = buildGraph(viewModel, activities, services, receivers,
                    providers, secondItem, secondProperty, mLeafBudget);
            ComponentRelationGraph.GroupDiff diff = ComponentRelationGraph.groupDiff(first, second);
            ThreadUtils.postOnMainThread(() -> {
                if (!isAdded()) return;
                showCompareResult(context, viewModel, firstRoot, secondRoot, secondProperty,
                        diff.common, diff.onlyFirst, diff.onlySecond);
            });
        });
    }

    private void showCompareResult(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                   @NonNull String firstRoot, @NonNull String secondRoot,
                                   @AppDetailsFragment.Property int secondProperty,
                                   @NonNull List<String> common, @NonNull List<String> onlyFirst,
                                   @NonNull List<String> onlySecond) {
        String firstLabel = simpleName(firstRoot);
        String secondLabel = simpleName(secondRoot);
        StringBuilder body = new StringBuilder();
        if (common.isEmpty() && onlyFirst.isEmpty() && onlySecond.isEmpty()) {
            body.append(context.getString(R.string.component_relations_compare_empty));
        } else {
            appendCompareSection(body, context.getString(R.string.component_relations_compare_common,
                    common.size()), common);
            appendCompareSection(body, context.getString(R.string.component_relations_compare_only_first,
                    firstLabel, onlyFirst.size()), onlyFirst);
            appendCompareSection(body, context.getString(R.string.component_relations_compare_only_second,
                    secondLabel, onlySecond.size()), onlySecond);
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.component_relations_compare_title)
                .setMessage(body.toString())
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(context.getString(R.string.component_relations_compare_open, secondLabel),
                        (dialog, which) -> {
                            mRootStack.push(new String[]{mComponentName, String.valueOf(mProperty)});
                            mComponentName = secondRoot;
                            mProperty = secondProperty;
                            updateBackButton();
                            reload(viewModel, true);
                        })
                .show();
    }

    private static void appendCompareSection(@NonNull StringBuilder out, @NonNull String title,
                                             @NonNull List<String> items) {
        if (out.length() > 0) out.append("\n\n");
        out.append(title);
        for (String item : items) out.append('\n').append("• ").append(item);
    }

    private void exportGroupRules(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                  @NonNull String groupTitle, @NonNull List<ComponentRelationGraph.Node> members) {
        StringBuilder text = new StringBuilder();
        for (ComponentRelationGraph.Node member : members) {
            if (member.item == null) continue;
            AppDetailsComponentItem item = findComponent(viewModel, member.item.name, member.property);
            if (item == null) continue;
            String status = ComponentRelationsRules.statusFor(item.getRule(), member.blocked,
                    Prefs.Blocking.getDefaultBlockingMethod(), ComponentRule.COMPONENT_TO_BE_DEFAULTED);
            text.append(new ComponentRule(item.item.packageName, item.name,
                    ruleTypeFor(member.property), status).flattenToString(true)).append('\n');
        }
        if (text.length() == 0) return;
        String title = context.getString(R.string.component_relations_export_title, groupTitle);
        Intent intent = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title)
                .putExtra(Intent.EXTRA_TEXT, text.toString());
        context.startActivity(Intent.createChooser(intent, title));
    }

    private void showImportGroupRulesDialog(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                            @NonNull String groupTitle,
                                            @NonNull List<ComponentRelationGraph.Node> members) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * context.getResources().getDisplayMetrics().density);
        container.setPadding(padding, 0, padding, 0);
        TextInputEditText input = new TextInputEditText(context);
        input.setHint(R.string.component_relations_import_hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(4);
        input.setMaxLines(8);
        container.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        MaterialButton chooseFile = new MaterialButton(context);
        chooseFile.setText(R.string.component_relations_import_choose_file);
        chooseFile.setOnClickListener(v -> {
            mImportInput = input;
            mImportFileLauncher.launch("text/plain");
        });
        container.addView(chooseFile, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.component_relations_import_title, groupTitle))
                .setView(container)
                .setPositiveButton(android.R.string.ok,
                        (d, which) -> applyImportedRules(context, viewModel, groupTitle, members,
                                input.getText() == null ? "" : input.getText().toString()))
                .setNegativeButton(R.string.close, null)
                .create();
        dialog.setOnDismissListener(d -> mImportInput = null);
        dialog.show();
    }

    private void onImportFileSelected(@Nullable android.net.Uri uri) {
        TextInputEditText input = mImportInput;
        Context context = mAppContext;
        if (uri == null || input == null || context == null) return;
        ThreadUtils.postOnBackgroundThread(() -> {
            StringBuilder text = new StringBuilder();
            try (InputStream stream = context.getContentResolver().openInputStream(uri);
                 BufferedReader reader = stream == null ? null
                         : new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                if (reader != null) {
                    String line;
                    while ((line = reader.readLine()) != null) text.append(line).append('\n');
                }
            } catch (IOException ignored) {
                // Treat an unreadable file as empty; the user sees the "no rules" message.
            }
            String result = text.toString();
            ThreadUtils.postOnMainThread(() -> {
                if (isAdded() && mImportInput == input) input.setText(result);
            });
        });
    }

    private void applyImportedRules(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                    @NonNull String groupTitle,
                                    @NonNull List<ComponentRelationGraph.Node> members,
                                    @NonNull String text) {
        String packageName = null;
        Map<String, Integer> allowed = new HashMap<>();
        for (ComponentRelationGraph.Node member : members) {
            if (member.item == null) continue;
            if (packageName == null) packageName = member.item.item.packageName;
            allowed.put(ruleTypeFor(member.property).name() + ":" + member.item.name, member.property);
        }
        if (packageName == null) return;
        ComponentRelationsRules.ParseResult parsed = ComponentRelationsRules.parse(
                text, packageName, allowed.keySet());
        int applied = 0;
        int skipped = parsed.skipped;
        Map<String, UndoTarget> undo = new LinkedHashMap<>();
        for (ComponentRule entry : parsed.rules) {
            String key = ComponentRelationsRules.key(entry.type.name(), entry.name);
            Integer property = allowed.get(key);
            AppDetailsComponentItem item = property == null ? null
                    : findComponent(viewModel, entry.name, property);
            if (item == null) {
                skipped++;
                continue;
            }
            undo.putIfAbsent(key, new UndoTarget(entry.name, property, item.isBlocked()));
            mPendingToggleProperties.add(property);
            viewModel.updateRulesForComponent(item, entry.type, entry.getComponentStatus());
            applied++;
        }
        if (applied > 0) {
            mUndoStack.addFirst(new UndoEntry(context.getString(
                    R.string.component_relations_undo_op_import, applied), new ArrayList<>(undo.values())));
            updateUndoChip();
        }
        int message = applied == 0 && skipped == 0
                ? R.string.component_relations_import_empty : R.string.component_relations_import_result;
        Toast.makeText(context, context.getString(message, applied, skipped), Toast.LENGTH_SHORT).show();
    }

    private void showCrossPackageDialog(@NonNull Context context, @NonNull AppDetailsViewModel viewModel,
                                        @NonNull ComponentRelationGraph.Node node) {
        if (node.item == null) return;
        Map<String, AppDetailsViewModel.ComponentIntentDetails> all = viewModel.getComponentIntentDetails();
        AppDetailsViewModel.ComponentIntentDetails target = all.get(node.item.name);
        if (target == null) target = all.get(simpleName(node.item.name));
        if (target == null) target = new AppDetailsViewModel.ComponentIntentDetails();
        final AppDetailsViewModel.ComponentIntentDetails targetDetails = target;
        final Set<String> authorities = ComponentRelationCrossPackage.authoritiesOf(node.item.item);
        final String packageName = node.item.item.packageName;
        final int userId = viewModel.getUserId();
        final int generation = ++mDiagnosticsGeneration;

        AlertDialog progress = new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.component_relations_cross_title, node.title))
                .setMessage(R.string.component_relations_cross_scanning)
                .setNegativeButton(R.string.close, null)
                .setCancelable(false)
                .show();
        ThreadUtils.postOnBackgroundThread(() -> {
            List<ComponentRelationCrossPackage.Match> matches = ComponentRelationCrossPackage.scan(
                    context, packageName, targetDetails, authorities, userId);
            ThreadUtils.postOnMainThread(() -> {
                if (progress.isShowing()) progress.dismiss();
                if (!isAdded() || generation != mDiagnosticsGeneration) return;
                StringBuilder body = new StringBuilder(context.getString(R.string.component_relations_cross_caveat));
                if (matches.isEmpty()) {
                    body.append("\n\n").append(context.getString(R.string.component_relations_cross_empty));
                } else {
                    for (ComponentRelationCrossPackage.Match match : matches) {
                        body.append("\n\n• ").append(match.label).append(" (").append(match.packageName)
                                .append(") — ").append(match.components).append(' ').append(getString(R.string.component_relations_components));
                        for (String key : match.keys) body.append("\n    ").append(key);
                    }
                }
                new MaterialAlertDialogBuilder(context)
                        .setTitle(context.getString(R.string.component_relations_cross_title, node.title))
                        .setMessage(body.toString())
                        .setPositiveButton(R.string.close, null)
                        .show();
            });
        });
    }

    private void scheduleFreezeDiagnostics(@NonNull List<UndoTarget> targets, boolean freeze) {
        if (!freeze || targets.isEmpty()) return;
        Set<String> frozen = new HashSet<>();
        for (UndoTarget target : targets) {
            if (!target.wasBlocked) {
                String simple = simpleName(target.name);
                frozen.add(simple);
                frozen.add(target.name);
            }
        }
        if (frozen.isEmpty()) return;
        mRecentlyFrozenNames.addAll(frozen);
        final int generation = ++mDiagnosticsGeneration;
        ThreadUtils.postOnBackgroundThread(() -> {
            // Give the target app a moment to react to the newly disabled component.
            SystemClock.sleep(2200);
            List<String> lines = ComponentRelationFreezeDiagnostics.findCrashLines(
                    ComponentRelationFreezeDiagnostics.readLogcatTail(), new HashSet<>(frozen));
            if (lines.isEmpty()) return;
            ThreadUtils.postOnMainThread(() -> {
                if (!isAdded() || generation != mDiagnosticsGeneration) return;
                mCrashLines = lines;
                if (mCrashText != null) mCrashText.setText(lines.get(0));
                if (mCrashBanner != null) mCrashBanner.setVisibility(View.VISIBLE);
            });
        });
    }

    private void showStartReasons(@NonNull Context context, @NonNull ComponentRelationGraph.Node node) {
        if (node.item == null) return;
        String processName = node.item.item.processName;
        String packageName = node.item.item.packageName;
        ThreadUtils.postOnBackgroundThread(() -> {
            String unavailable = context.getString(
                    R.string.component_relations_start_reasons_unavailable);
            String message = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
                    ? collectStartReasons(context, processName, packageName, unavailable)
                    : unavailable;
            ThreadUtils.postOnMainThread(() -> {
                if (!isAdded()) return;
                new MaterialAlertDialogBuilder(context)
                        .setTitle(node.title)
                        .setMessage(message)
                        .setPositiveButton(R.string.close, null)
                        .show();
            });
        });
    }

    // Android 15+ only. The public API has no package filter and, for a third-party caller, the system
    // may only hand back this app's own starts, so an empty result is reported honestly instead of
    // inventing a reason. Matching is by the component's process name (package or package:sub).
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @NonNull
    private String collectStartReasons(@NonNull Context context, @Nullable String processName,
                                       @Nullable String packageName, @NonNull String unavailable) {
        // Privileged route first: through the root/Shizuku/ADB server process the system returns
        // other packages' starts too (same path as historical exit reasons). In no-root mode the
        // proxy falls back to a direct call and the list comes back empty or own-UID only.
        try {
            String pkg = packageName == null ? processName : packageName;
            int userId = mViewModel == null ? 0 : mViewModel.getUserId();
            List<ApplicationStartInfo> privileged = pkg == null ? Collections.emptyList()
                    : ActivityManagerCompat.getHistoricalProcessStartReasons(pkg, 200, userId);
            if (!privileged.isEmpty()) {
                String scanned = scanStartReasons(context, processName, packageName, privileged);
                if (!scanned.isEmpty()) return scanned;
            }
        } catch (Throwable ignored) {
            // fall through to the public API below
        }
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return unavailable;
        List<ApplicationStartInfo> infos;
        try {
            infos = manager.getHistoricalProcessStartReasons(100);
        } catch (RuntimeException e) {
            return unavailable;
        }
        if (infos == null || infos.isEmpty()) return unavailable;
        try {
            String scanned = scanStartReasons(context, processName, packageName, infos);
            return scanned.isEmpty() ? unavailable : scanned;
        } catch (RuntimeException e) {
            return unavailable;
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @NonNull
    private String scanStartReasons(@NonNull Context context, @Nullable String processName,
                                    @Nullable String packageName,
                                    @NonNull List<ApplicationStartInfo> infos) {
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        long nowWall = System.currentTimeMillis();
        long nowMono = SystemClock.elapsedRealtimeNanos();
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (ApplicationStartInfo info : infos) {
            String proc = info.getProcessName();
            boolean matches = proc != null && (proc.equals(processName) || proc.equals(packageName)
                    || (packageName != null && proc.startsWith(packageName + ":")));
            if (!matches && packageName != null) {
                Intent intent = info.getIntent();
                matches = intent != null && intent.getComponent() != null
                        && packageName.equals(intent.getComponent().getPackageName());
            }
            if (!matches) continue;
            if (out.length() > 0) out.append('\n');
            out.append(startReasonLabel(context, info.getReason()));
            Map<Integer, Long> timestamps = info.getStartupTimestamps();
            Long launch = timestamps == null ? null
                    : timestamps.get(ApplicationStartInfo.START_TIMESTAMP_LAUNCH);
            if (launch != null) {
                long wall = wallTimeFromStartTimestamp(launch, nowWall, nowMono);
                if (wall > 0) out.append(" · ").append(format.format(new Date(wall)));
            }
            if (++shown >= 10) break;
        }
        return out.toString();
    }


    // START_TIMESTAMP_LAUNCH is monotonic nanoseconds since boot; wall-clock millis plus a
    // nanosecond delta produced years like 6483 in testing, so convert units explicitly and
    // sanity-check the window (also tolerates builds returning epoch-based nanos).
    private static long wallTimeFromStartTimestamp(long timestampNs, long nowWallMs, long nowMonoNs) {
        long fromMonotonic = nowWallMs - (nowMonoNs - timestampNs) / 1_000_000L;
        if (fromMonotonic > 946684800000L && fromMonotonic <= nowWallMs + 86400000L) {
            return fromMonotonic;
        }
        long fromEpoch = timestampNs / 1_000_000L;
        if (fromEpoch > 946684800000L && fromEpoch <= nowWallMs + 86400000L) {
            return fromEpoch;
        }
        return -1;
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @NonNull
    private String startReasonLabel(@NonNull Context context, int reason) {
        switch (reason) {
            case ApplicationStartInfo.START_REASON_ALARM:
                return context.getString(R.string.component_start_reason_alarm);
            case ApplicationStartInfo.START_REASON_BACKUP:
                return context.getString(R.string.component_start_reason_backup);
            case ApplicationStartInfo.START_REASON_BOOT_COMPLETE:
                return context.getString(R.string.component_start_reason_boot_complete);
            case ApplicationStartInfo.START_REASON_BROADCAST:
                return context.getString(R.string.component_start_reason_broadcast);
            case ApplicationStartInfo.START_REASON_CONTENT_PROVIDER:
                return context.getString(R.string.component_start_reason_content_provider);
            case ApplicationStartInfo.START_REASON_JOB:
                return context.getString(R.string.component_start_reason_job);
            case ApplicationStartInfo.START_REASON_LAUNCHER:
                return context.getString(R.string.component_start_reason_launcher);
            case ApplicationStartInfo.START_REASON_LAUNCHER_RECENTS:
                return context.getString(R.string.component_start_reason_launcher_recents);
            case ApplicationStartInfo.START_REASON_PUSH:
                return context.getString(R.string.component_start_reason_push);
            case ApplicationStartInfo.START_REASON_SERVICE:
                return context.getString(R.string.component_start_reason_service);
            case ApplicationStartInfo.START_REASON_START_ACTIVITY:
                return context.getString(R.string.component_start_reason_start_activity);
            default:
                return context.getString(R.string.component_start_reason_other);
        }
    }

    private void shareTree() {
        Context context = mAppContext;
        if (context == null || mNodes.isEmpty()) return;
        StringBuilder text = new StringBuilder(context.getString(R.string.component_relations));
        for (ComponentRelationGraph.Node node : mNodes) {
            text.append('\n');
            for (int i = 0; i < node.depth; i++) text.append("  ");
            text.append(node.title).append(" — ").append(node.subtitle);
        }
        Intent intent = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.component_relations))
                .putExtra(Intent.EXTRA_TEXT, text.toString());
        Intent chooser = Intent.createChooser(intent,
                context.getString(R.string.component_relations));
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(chooser);
    }

    @Override
    public void onDestroy() {
        if (mViewModel != null) {
            for (Map.Entry<Integer, Observer<List<AppDetailsItem<?>>>> entry : mTabObservers.entrySet()) {
                mViewModel.get(entry.getKey()).removeObserver(entry.getValue());
            }
        }
        mTabObservers.clear();
        mPendingToggleProperties.clear();
        mRootStack.clear();
        mHiddenGroups.clear();
        mCollapsedGroups.clear();
        mUndoStack.clear();
        mRecentlyFrozenNames.clear();
        mCrashLines = Collections.emptyList();
        mDiagnosticsGeneration++;
        mImportInput = null;
        if (mChipExplanation != null) mChipExplanation.removeCallbacks(mHideChipExplanation);
        mRelationChips.clear();
        mBuiltSignature = "";
        mReloadGeneration++;
        super.onDestroy();
    }

    private void reload(@NonNull AppDetailsViewModel viewModel, boolean force) {
        // LiveData values and the root item are read on the main thread; parsing the manifest for intent details is
        // left to the background thread because it can touch the APK on disk.
        List<AppDetailsItem<?>> activities = snapshot(viewModel, AppDetailsFragment.ACTIVITIES);
        List<AppDetailsItem<?>> services = snapshot(viewModel, AppDetailsFragment.SERVICES);
        List<AppDetailsItem<?>> receivers = snapshot(viewModel, AppDetailsFragment.RECEIVERS);
        List<AppDetailsItem<?>> providers = snapshot(viewModel, AppDetailsFragment.PROVIDERS);
        String signature = mComponentName + "|" + mProperty + "|" + mLeafBudget + "|"
                + activities.size() + "," + services.size() + "," + receivers.size() + "," + providers.size();
        if (!force && signature.equals(mBuiltSignature)) {
            applyView();
            return;
        }
        final int generation = ++mReloadGeneration;
        AppDetailsComponentItem root = findRootInLists(activities, services, receivers, providers,
                mComponentName, mProperty);
        if (root == null || mAppContext == null) {
            showNodes(Collections.emptyList(), Collections.emptyMap());
            return;
        }
        final AppDetailsComponentItem rootItem = root;
        final String packageName = rootItem.item.packageName;
        final int userId = viewModel.getUserId();
        ThreadUtils.postOnBackgroundThread(() -> {
            ComponentRelationGraph.Graph graph = buildGraph(viewModel, activities, services, receivers,
                    providers, rootItem, mProperty, mLeafBudget);
            ComponentRelationObservability observed = ComponentRelationObservability.collect(
                    activities, services, receivers, providers, packageName, userId);
            if (generation != mReloadGeneration) return; // a newer tab/root won; drop stale result
            ThreadUtils.postOnMainThread(() -> {
                if (isAdded() && generation == mReloadGeneration) {
                    mBuiltSignature = signature;
                    mObserved = observed;
                    showNodes(graph.nodes, graph.groupMembers);
                }
            });
        });
    }

    @Nullable
    private static AppDetailsComponentItem findRootInLists(@NonNull List<AppDetailsItem<?>> activities,
                                                           @NonNull List<AppDetailsItem<?>> services,
                                                           @NonNull List<AppDetailsItem<?>> receivers,
                                                           @NonNull List<AppDetailsItem<?>> providers,
                                                           @NonNull String name,
                                                           @AppDetailsFragment.Property int property) {
        List<AppDetailsItem<?>> items;
        switch (property) {
            case AppDetailsFragment.SERVICES: items = services; break;
            case AppDetailsFragment.RECEIVERS: items = receivers; break;
            case AppDetailsFragment.PROVIDERS: items = providers; break;
            case AppDetailsFragment.ACTIVITIES:
            default: items = activities; break;
        }
        for (AppDetailsItem<?> item : items) {
            if (item instanceof AppDetailsComponentItem && name.equals(((AppDetailsComponentItem) item).name)) {
                return (AppDetailsComponentItem) item;
            }
        }
        return null;
    }

    @NonNull
    private ComponentRelationGraph.Graph buildGraph(@NonNull AppDetailsViewModel viewModel,
                                                    @NonNull List<AppDetailsItem<?>> activities,
                                                    @NonNull List<AppDetailsItem<?>> services,
                                                    @NonNull List<AppDetailsItem<?>> receivers,
                                                    @NonNull List<AppDetailsItem<?>> providers,
                                                    @Nullable AppDetailsComponentItem root,
                                                    @AppDetailsFragment.Property int property, int budget) {
        Context context = mAppContext;
        if (context == null || root == null) {
            return new ComponentRelationGraph.Graph(Collections.emptyList(), Collections.emptyMap());
        }
        String[] kindLabels = {
                context.getString(R.string.component_relations_activity),
                context.getString(R.string.component_relations_service),
                context.getString(R.string.component_relations_receiver),
                context.getString(R.string.component_relations_provider)
        };
        return ComponentRelationGraph.build(root, property,
                activities, services, receivers, providers, viewModel.getComponentIntentDetails(), kindLabels,
                context.getString(R.string.component_relations_same_process),
                context.getString(R.string.component_relations_shared_action),
                context.getString(R.string.component_relations_shared_category),
                context.getString(R.string.component_relations_shared_authority),
                context.getString(R.string.component_relations_shared_scheme),
                context.getString(R.string.component_relations_shared_permission),
                context.getString(R.string.component_relations_components),
                context.getString(R.string.component_relations_blocked),
                context.getString(R.string.component_relations_root),
                context.getString(R.string.component_relations_exported),
                context.getString(R.string.component_relations_show_more), budget);
    }

    private void showNodes(@NonNull List<ComponentRelationGraph.Node> nodes,
                           @NonNull Map<String, List<ComponentRelationGraph.Node>> groupMembers) {
        mBuiltNodes = nodes;
        mGroupMembers = groupMembers;
        refreshSorted();
    }

    private void refreshSorted() {
        mNodes = ComponentRelationGraph.sorted(mBuiltNodes, mSortMode);
        applyView();
    }

    private void applyView() {
        if (mTreeView == null || mEmptyView == null) return;
        ComponentRelationGraph.ViewOptions options = new ComponentRelationGraph.ViewOptions();
        options.query = mSearchQuery;
        options.collapsedGroupTitles = mCollapsedGroups;
        options.hiddenGroupTitles = mHiddenGroups;
        options.onlyBlocked = mOnlyBlocked;
        options.onlyExported = mOnlyExported;
        options.onlyRecent = mOnlyRecent;
        options.recentComponentNames = mObserved.recentlyStartedComponents;
        options.recentProcessNames = mObserved.recentlyStartedProcesses;
        List<ComponentRelationGraph.Node> visible = ComponentRelationGraph.visibleNodes(mNodes, options);
        mTreeView.setCollapsedGroups(mCollapsedGroups);
        mTreeView.setObserved(mObserved);
        mTreeView.setNodes(visible);
        boolean filtering = !mSearchQuery.trim().isEmpty() || mOnlyBlocked || mOnlyExported || mOnlyRecent;
        mEmptyView.setText(filtering ? R.string.component_relations_no_results
                : R.string.component_relations_no_links);
        mEmptyView.setVisibility(visible.size() > 1 ? View.GONE : View.VISIBLE);
    }

    private static int indexOfProperty(@AppDetailsFragment.Property int property) {
        switch (property) {
            case AppDetailsFragment.SERVICES: return 1;
            case AppDetailsFragment.RECEIVERS: return 2;
            case AppDetailsFragment.PROVIDERS: return 3;
            case AppDetailsFragment.ACTIVITIES:
            default: return 0;
        }
    }

    @NonNull
    private static List<AppDetailsItem<?>> snapshot(@NonNull AppDetailsViewModel viewModel, int property) {
        List<AppDetailsItem<?>> values = viewModel.get(property).getValue();
        return values == null ? Collections.emptyList() : new ArrayList<>(values);
    }

    @NonNull
    private static RuleType ruleTypeFor(@AppDetailsFragment.Property int property) {
        switch (property) {
            case AppDetailsFragment.SERVICES:
                return RuleType.SERVICE;
            case AppDetailsFragment.RECEIVERS:
                return RuleType.RECEIVER;
            case AppDetailsFragment.PROVIDERS:
                return RuleType.PROVIDER;
            case AppDetailsFragment.ACTIVITIES:
            default:
                return RuleType.ACTIVITY;
        }
    }
}
