package com.chand.minimalhome.companion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The only things the phone companion can ask the launcher to do. The Android side implements
 * this; the router validates every argument against the latest snapshot before calling it.
 */
public interface LauncherBridge {

    Snapshot snapshot();

    boolean launch(String pkg);

    /** Moves a visible app to {@code index} in the visible order; indexes below 5 are the dock. */
    boolean move(String pkg, int index);

    boolean setHidden(String pkg, boolean hidden);

    boolean applySetting(String key, String value);

    final class AppEntry {
        public final String pkg;
        public final String label;

        public AppEntry(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    final class Setting {
        public final String key;
        public final String label;
        public final String value;
        public final List<String> options;

        public Setting(String key, String label, String value, List<String> options) {
            this.key = key;
            this.label = label;
            this.value = value;
            this.options = Collections.unmodifiableList(new ArrayList<>(options));
        }
    }

    final class Snapshot {
        public static final int DOCK_SIZE = 5;
        /** Visible apps in launcher order; the first five are the dock favorites. */
        public final List<AppEntry> apps;
        public final List<AppEntry> hidden;
        public final List<Setting> settings;

        public Snapshot(List<AppEntry> apps, List<AppEntry> hidden, List<Setting> settings) {
            this.apps = Collections.unmodifiableList(new ArrayList<>(apps));
            this.hidden = Collections.unmodifiableList(new ArrayList<>(hidden));
            this.settings = Collections.unmodifiableList(new ArrayList<>(settings));
        }

        AppEntry visible(String pkg) {
            for (AppEntry a : apps) if (a.pkg.equals(pkg)) return a;
            return null;
        }

        AppEntry hiddenApp(String pkg) {
            for (AppEntry a : hidden) if (a.pkg.equals(pkg)) return a;
            return null;
        }

        Setting setting(String key) {
            for (Setting s : settings) if (s.key.equals(key)) return s;
            return null;
        }
    }
}
