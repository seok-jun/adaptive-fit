package org.adaptivefit.mobile;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public final class TopLevelTabsTest {
    @Test public void tabsHaveStableVisualOrder() {
        assertArrayEquals(new TopLevelTabs.Tab[]{TopLevelTabs.Tab.HOME, TopLevelTabs.Tab.WORKOUT,
                TopLevelTabs.Tab.MEAL, TopLevelTabs.Tab.MY}, TopLevelTabs.Tab.values());
    }

    @Test public void backUsesCurrentScreenNotPreviousTab() {
        assertEquals(TopLevelTabs.Back.BACKGROUND, TopLevelTabs.Tab.HOME.back(false));
        assertEquals(TopLevelTabs.Back.HOME, TopLevelTabs.Tab.MEAL.back(false));
        assertEquals(TopLevelTabs.Back.HOME, TopLevelTabs.Tab.MY.back(false));
        assertEquals(TopLevelTabs.Back.HOME, TopLevelTabs.Tab.WORKOUT.back(false));
        assertEquals(TopLevelTabs.Back.EXERCISE_CHOOSER, TopLevelTabs.Tab.WORKOUT.back(true));
    }
}
