package org.adaptivefit.mobile;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds forward screen-reader order from the accessibility service's active window. */
final class DashboardHomeAccessibility {
    private DashboardHomeAccessibility() {}

    record Stop(String label, boolean clickable, boolean exact) {
        Stop(String label, boolean clickable) {
            this(label, clickable, false);
        }

        boolean matches(Stop expected) {
            return clickable == expected.clickable
                    && (expected.exact ? label.equals(expected.label) : label.startsWith(expected.label));
        }
    }

    static List<Stop> tabs(Context context) {
        return List.of(new Stop(context.getString(R.string.tab_home), true, true),
                new Stop(context.getString(R.string.tab_workout), true, true),
                new Stop(context.getString(R.string.tab_meal), true, true),
                new Stop(context.getString(R.string.tab_my), true, true));
    }

    static void verify(UiAutomation automation, Context context, List<Stop> visualOrder, String filename)
            throws IOException {
        AccessibilityServiceInfo service = automation.getServiceInfo();
        int originalFlags = service.flags;
        service.flags &= ~AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        service.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(service);
        try {
            AccessibilityNodeInfo root = awaitDashboardRoot(automation, context);
            Map<AccessibilityNodeInfo, Entry> tree = new LinkedHashMap<>();
            collect(root, tree);
            List<Stop> spoken = new ArrayList<>();
            for (Entry entry : traversalOrder(tree)) {
                String name = entry.name();
                // Scroll panes expose descendants outside the current viewport. Keep them in
                // the forward sequence since a screen reader can scroll to reach those nodes.
                if (entry.isStop(name)) {
                    String label = name.isEmpty() ? entry.node.getClassName().toString() : name;
                    spoken.add(new Stop(label, entry.node.isClickable()));
                }
            }
            writeOrder(context, filename, spoken);
            int previous = -1;
            for (Stop expected : visualOrder) {
                int index = -1;
                for (int i = 0; i < spoken.size(); i++) {
                    if (spoken.get(i).matches(expected)) {
                        require(index == -1, "duplicate accessibility stop for " + expected);
                        index = i;
                    }
                }
                require(index > previous, "missing or out-of-order accessibility stop for " + expected
                        + " (position " + index + ", previous " + previous + ")");
                previous = index;
            }
        } finally {
            service.flags = originalFlags;
            automation.setServiceInfo(service);
        }
    }

    private static AccessibilityNodeInfo awaitDashboardRoot(UiAutomation automation, Context context) {
        String expectedPackage = context.getPackageName();
        String recordButtonId = context.getResources().getResourceName(R.id.home_record);
        long deadline = SystemClock.uptimeMillis() + 8000;
        CharSequence activePackage;
        do {
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            activePackage = root == null ? null : root.getPackageName();
            if (activePackage != null && expectedPackage.contentEquals(activePackage)
                    && !root.findAccessibilityNodeInfosByViewId(recordButtonId).isEmpty()) {
                return root;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("dashboard accessibility root with " + recordButtonId
                + " did not become ready; expected package=" + expectedPackage + ", active package="
                + (activePackage == null ? "<unavailable>" : activePackage));
    }

    private static Entry collect(AccessibilityNodeInfo node, Map<AccessibilityNodeInfo, Entry> tree) {
        Entry entry = new Entry(node);
        tree.put(node, entry);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) entry.children.add(collect(child, tree));
        }
        return entry;
    }

    private static List<Entry> traversalOrder(Map<AccessibilityNodeInfo, Entry> tree) {
        for (Entry entry : tree.values()) {
            precedes(entry, tree.get(entry.node.getTraversalBefore()));
            precedes(tree.get(entry.node.getTraversalAfter()), entry);
        }
        // Entries start in depth-first order. At each step take the first whose
        // explicit predecessors have already been emitted.
        Set<Entry> remaining = new LinkedHashSet<>(tree.values());
        Set<Entry> visited = new LinkedHashSet<>();
        while (!remaining.isEmpty()) {
            Entry next = remaining.stream().filter(entry -> visited.containsAll(entry.predecessors))
                    .findFirst().orElseThrow(() -> new AssertionError("cyclic accessibility traversal relations"));
            visited.add(next);
            remaining.remove(next);
        }
        return new ArrayList<>(visited);
    }

    private static void precedes(Entry first, Entry second) {
        if (first == null || second == null) return;
        // A traversal target can be a container, so order its descendants as well.
        List<Entry> predecessors = new ArrayList<>();
        flatten(first, predecessors);
        List<Entry> successors = new ArrayList<>();
        flatten(second, successors);
        for (Entry successor : successors) successor.predecessors.addAll(predecessors);
    }

    private static void flatten(Entry entry, List<Entry> ordered) {
        ordered.add(entry);
        for (Entry child : entry.children) flatten(child, ordered);
    }

    private static void writeOrder(Context context, String filename, List<Stop> spoken) throws IOException {
        File folder = new File(context.getCacheDir(), "dashboard-home");
        require(folder.isDirectory() || folder.mkdir(), "accessibility evidence directory");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < spoken.size(); i++) {
            Stop stop = spoken.get(i);
            String role = stop.clickable() ? "[clickable] " : "";
            lines.add((i + 1) + ". " + role + stop.label().replace('\n', ' '));
        }
        Files.write(new File(folder, filename).toPath(), lines);
    }

    private static final class Entry {
        final AccessibilityNodeInfo node;
        final List<Entry> children = new ArrayList<>();
        final Set<Entry> predecessors = new LinkedHashSet<>();

        Entry(AccessibilityNodeInfo node) {
            this.node = node;
        }

        String name() {
            CharSequence description = node.getContentDescription();
            if (description != null && description.length() > 0) return description.toString();
            CharSequence text = node.getText();
            return text == null ? "" : text.toString();
        }

        boolean isStop(String name) {
            return node.isImportantForAccessibility()
                    && (node.isScreenReaderFocusable() || node.isClickable() || node.isLongClickable()
                    || (!name.isEmpty() && (children.isEmpty() || node.getContentDescription() != null)));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
