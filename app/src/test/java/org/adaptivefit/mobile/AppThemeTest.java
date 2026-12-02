package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.UiModeManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public final class AppThemeTest {
    @Test public void absentAndInvalidValuesFollowDeviceWithoutWriting() {
        MemoryPreferences disk = new MemoryPreferences();
        assertEquals(AppTheme.Choice.DEVICE, AppTheme.selected(disk.open()));
        assertTrue(disk.values.isEmpty());
        for (Object invalid : new Object[]{"", "DARK", "unknown", " dark ", 2, true}) {
            disk.values.put(AppTheme.KEY, invalid);
            assertEquals(AppTheme.Choice.DEVICE, AppTheme.selected(disk.open()));
            assertEquals(invalid, disk.values.get(AppTheme.KEY));
        }
        assertEquals(0, disk.commits);
    }

    @Test public void storesOneStableValueAndReadsItThroughANewHandle() {
        MemoryPreferences disk = new MemoryPreferences();
        AppTheme.Choice[] choices = {
                AppTheme.Choice.DEVICE, AppTheme.Choice.LIGHT, AppTheme.Choice.DARK, AppTheme.Choice.DEVICE
        };
        String[] tokens = {"device", "light", "dark", "device"};
        for (int i = 0; i < choices.length; i++) {
            assertTrue(AppTheme.save(disk.open(), choices[i]));
            assertEquals(Map.of(AppTheme.KEY, tokens[i]), disk.values);
            assertEquals(choices[i], AppTheme.selected(disk.open()));
        }
        assertTrue(AppTheme.save(disk.open(), AppTheme.Choice.DEVICE));
        assertEquals(choices.length, disk.commits);
    }

    @Test public void failedCommitRestoresThePreviousEffectiveChoice() {
        MemoryPreferences disk = new MemoryPreferences();
        disk.failNext = true;
        assertFalse(AppTheme.save(disk.open(), AppTheme.Choice.DARK));
        assertTrue(disk.values.isEmpty());
        assertTrue(AppTheme.save(disk.open(), AppTheme.Choice.DARK));
        disk.failNext = true;
        assertFalse(AppTheme.save(disk.open(), AppTheme.Choice.LIGHT));
        assertEquals(AppTheme.Choice.DARK, AppTheme.selected(disk.open()));
    }

    @Test public void allChoicesShareTheApiBoundaryAndModeMapping() {
        int[] configuration = {Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES,
                Configuration.UI_MODE_NIGHT_UNDEFINED};
        int[] platform = {UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES,
                UiModeManager.MODE_NIGHT_AUTO};
        AppTheme.Choice[] choices = {AppTheme.Choice.LIGHT, AppTheme.Choice.DARK, AppTheme.Choice.DEVICE};
        for (int i = 0; i < choices.length; i++) {
            for (int sdk : new int[]{26, 27, 28, 29, 30, 31, 32, 36}) {
                for (boolean forceLegacy : new boolean[]{false, true}) {
                    AppTheme.Decision decision = AppTheme.decide(choices[i], sdk, forceLegacy);
                    assertEquals("SDK " + sdk + " forceLegacy " + forceLegacy,
                            sdk >= 31 && !forceLegacy, decision.platform());
                    assertEquals(configuration[i], decision.nightOverride());
                    assertEquals(platform[i], decision.platformMode());
                }
            }
        }
    }

    private static final class MemoryPreferences {
        private final Map<String, Object> values = new HashMap<>();
        private int commits;
        private boolean failNext;

        SharedPreferences open() {
            return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getAll" -> new HashMap<>(values);
                        case "edit" -> editor();
                        default -> throw new AssertionError(method);
                    });
        }

        private SharedPreferences.Editor editor() {
            Map<String, Object> pending = new HashMap<>();
            return (SharedPreferences.Editor) Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.Editor.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "putString" -> pending.put((String) args[0], args[1]);
                            case "remove" -> pending.put((String) args[0], null);
                            case "commit", "apply" -> {
                                pending.forEach((key, value) -> {
                                    if (value == null) values.remove(key);
                                    else values.put(key, value);
                                });
                                if (method.getName().equals("apply")) return null;
                                commits++;
                                boolean success = !failNext;
                                failNext = false;
                                return success;
                            }
                            default -> throw new AssertionError(method);
                        }
                        return proxy;
                    });
        }
    }
}
