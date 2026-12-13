package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MyPageActivity extends AppThemeActivity {
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private ScrollView scroll;
    private TextView purpose;
    private TextView weight;
    private int request;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        scroll = new ScrollView(this);
        scroll.setId(R.id.my_scroll);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        page.addView(label(R.style.FitTitle, R.string.tab_my, true));

        LinearLayout profile = new LinearLayout(this);
        profile.setId(R.id.my_profile);
        Foundation.card(profile);
        profile.addView(label(R.style.FitHeading, R.string.my_profile, true));
        Foundation.add(profile, label(R.style.FitLabel, R.string.my_goal_label, false), R.dimen.space_medium);
        purpose = label(R.style.FitBody, R.string.my_loading, false);
        purpose.setId(R.id.my_goal);
        profile.addView(purpose);
        Foundation.add(profile, label(R.style.FitLabel, R.string.my_weight_label, false), R.dimen.space_medium);
        weight = label(R.style.FitBody, R.string.my_loading, false);
        weight.setId(R.id.my_weight);
        profile.addView(weight);
        Foundation.add(page, profile, R.dimen.space_medium);

        addMenu(page, R.id.my_personal, R.string.my_personal);
        addMenu(page, R.id.my_energy, R.string.energy_title);
        addMenu(page, R.id.my_ability, R.string.my_ability);
        addMenu(page, R.id.my_exercises, R.string.my_exercises);
        addMenu(page, R.id.my_settings, R.string.my_settings);
        TopLevelTabs.show(this, scroll, TopLevelTabs.Tab.MY, () -> scroll.scrollTo(0, 0));
        TopLevelTabs.registerBack(this, this::backFromMy);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (TopLevelTabs.firstScreen(intent)) scroll.scrollTo(0, 0);
    }

    @SuppressLint("GestureBackNavigation") // API 33+ gestures use the registered platform callback.
    @Override public void onBackPressed() {
        backFromMy();
    }

    private void backFromMy() {
        TopLevelTabs.back(this, TopLevelTabs.Tab.MY, false, null);
    }

    @Override protected void onResume() {
        super.onResume();
        int reading = ++request;
        reader.execute(() -> {
            String goalText = readGoal();
            String weightText = readWeight();
            runOnUiThread(() -> {
                if (reading == request) {
                    purpose.setText(goalText);
                    weight.setText(weightText);
                }
            });
        });
    }

    @Override protected void onPause() {
        request++;
        super.onPause();
    }

    @Override protected void onDestroy() {
        reader.shutdownNow();
        super.onDestroy();
    }

    private String readGoal() {
        try {
            String value = DashboardHomeGoal.read(getApplicationContext());
            if (value == null) return getString(R.string.my_goal_empty);
            return getString(switch (value) {
                case CoachingStore.GROWTH -> R.string.goal_growth;
                case CoachingStore.LOSS -> R.string.goal_loss;
                case CoachingStore.MAINTAIN -> R.string.goal_maintain;
                default -> R.string.my_read_failed;
            });
        } catch (IOException | XmlPullParserException | RuntimeException failure) {
            return getString(R.string.my_read_failed);
        }
    }

    private String readWeight() {
        try {
            LocalDate today = LocalDate.now();
            Map.Entry<LocalDate, BigDecimal> latest = BodyRecords.read(getApplicationContext(), today).latest();
            if (latest == null) return getString(R.string.my_weight_empty);
            String amount = getString(R.string.body_weight_amount, BodyRecords.formatNumber(latest.getValue()));
            return getString(R.string.my_weight_value, amount, ExerciseRecordsDates.format(latest.getKey(), today));
        } catch (RuntimeException failure) {
            return getString(R.string.my_read_failed);
        }
    }

    private TextView label(int style, int text, boolean heading) {
        TextView view = Foundation.text(this, style, heading);
        view.setText(text);
        view.setSaveEnabled(false);
        return view;
    }

    private void addMenu(LinearLayout page, int id, int title) {
        LinearLayout row = new LinearLayout(this);
        row.setId(id);
        row.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        row.setGravity(Gravity.CENTER_VERTICAL);
        Foundation.card(row);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (Build.VERSION.SDK_INT >= 28) row.setScreenReaderFocusable(true);
        TextView name = label(R.style.FitBody, title, false);
        if (id == R.id.my_settings) Foundation.actionIcon(name, R.drawable.ic_tab_settings);
        name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(name);
        if (id == R.id.my_personal || id == R.id.my_energy) {
            row.setContentDescription(getString(title));
            row.setFocusable(true);
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,
                        android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(android.widget.Button.class.getName());
                }
            });
            Class<?> destination = id == R.id.my_personal ? BodyProfileActivity.class : EnergyExpenditureActivity.class;
            row.setOnClickListener(view -> startActivity(new Intent(this, destination)));
        } else if (id == R.id.my_exercises) {
            row.setContentDescription(getString(title));
            row.setFocusable(true);
            row.setOnClickListener(view -> startActivity(new Intent(this, ExerciseCatalogActivity.class)));
        } else if (id == R.id.my_settings) {
            row.setContentDescription(getString(title));
            row.setFocusable(true);
            row.setOnClickListener(view -> startActivity(new Intent(this, SettingsActivity.class)));
        } else if (id == R.id.my_ability) {
            row.setContentDescription(getString(title));
            row.setFocusable(true);
            row.setOnClickListener(view -> startActivity(new Intent(this, AbilityActivity.class)));
        } else {
            row.setContentDescription(getString(R.string.my_menu_accessibility,
                    getString(title), getString(R.string.my_unavailable)));
            TextView status = label(R.style.FitLabel, R.string.my_unavailable, false);
            status.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(status);
        }
        Foundation.add(page, row, R.dimen.space_small);
    }
}
