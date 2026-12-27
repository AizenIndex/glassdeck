package com.ivantrj.glasslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Physical inputs (HDMI ports, AV, ...) from the TV input framework, followed by
 * Fire TV Settings shortcuts with safe try/catch fallbacks.
 */
final class InputsMenu {

    static final int ACTION_LAUNCH = 0;
    static final int ACTION_HEADER = 2;

    static final class Entry {
        final String label;
        final int actionType;
        final List<Intent> intents;

        Entry(String label, List<Intent> intents) {
            this.label = label;
            this.actionType = ACTION_LAUNCH;
            this.intents = intents;
        }

        private Entry(String label, int actionType) {
            this.label = label;
            this.actionType = actionType;
            this.intents = Collections.emptyList();
        }

        static Entry header(String label) {
            return new Entry(label, ACTION_HEADER);
        }
    }

    static List<Entry> load(Context context) {
        PackageManager pm = context.getPackageManager();
        List<Entry> out = new ArrayList<>();

        // 1. Real hardware/passthrough HDMI & video inputs (only if any are actually present)
        List<TvInputInfo> inputs = new ArrayList<>();
        try {
            TvInputManager tim = context.getSystemService(TvInputManager.class);
            if (tim != null) {
                List<TvInputInfo> list = tim.getTvInputList();
                if (list != null) {
                    for (TvInputInfo info : list) {
                        if (info == null) continue;
                        if (rank(info.getType()) < 0) continue;
                        if (info.isHidden(context)) continue;
                        if (TextUtils.isEmpty(info.getId())) continue;
                        inputs.add(info);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        inputs.sort((a, b) -> Integer.compare(rank(a.getType()), rank(b.getType())));

        List<Entry> hardwareEntries = new ArrayList<>();
        for (TvInputInfo info : inputs) {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    TvContract.buildChannelUriForPassthroughInput(info.getId()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (!canResolve(pm, intent)) continue;

            CharSequence label = null;
            try {
                label = info.loadCustomLabel(context);
                if (TextUtils.isEmpty(label)) label = info.loadLabel(context);
            } catch (Throwable ignored) {
            }
            if (TextUtils.isEmpty(label)) {
                label = info.getType() == TvInputInfo.TYPE_COMPOSITE ? "AV Input"
                        : info.getType() == TvInputInfo.TYPE_HDMI ? "HDMI Input"
                        : "TV Input";
            }
            hardwareEntries.add(new Entry(String.valueOf(label), Collections.singletonList(intent)));
        }

        if (!hardwareEntries.isEmpty()) {
            out.add(Entry.header("INPUTS"));
            out.addAll(hardwareEntries);
        }

        // 2. Fire TV Settings (moved from the 3-dot menu, with safe fallbacks for Fire OS 7)
        out.add(Entry.header("FIRE TV SETTINGS"));

        out.add(new Entry("My Fire TV", intents(
                componentIntent("com.amazon.tv.settings.v2",
                        "com.amazon.tv.settings.v2.tv.device.DeviceActivity"),
                actionIntent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent(Settings.ACTION_SETTINGS))));

        out.add(new Entry("Network", intents(
                componentIntent("com.amazon.tv.settings.v2",
                        "com.amazon.tv.settings.v2.tv.network.NetworkActivity"),
                actionIntent(Settings.ACTION_WIFI_SETTINGS),
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent(Settings.ACTION_SETTINGS))));

        out.add(new Entry("Applications", intents(
                componentIntent("com.amazon.tv.settings.v2",
                        "com.amazon.tv.settings.v2.tv.applications.ApplicationsActivity"),
                actionIntent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent(Settings.ACTION_SETTINGS))));

        out.add(new Entry("Remotes & Bluetooth", intents(
                componentIntent("com.amazon.tv.settings.v2",
                        "com.amazon.tv.settings.v2.tv.controllers_bluetooth_devices.ControllersAndBluetoothActivity"),
                actionIntent(Settings.ACTION_BLUETOOTH_SETTINGS),
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent(Settings.ACTION_SETTINGS))));

        out.add(new Entry("Accessibility", intents(
                actionIntent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent(Settings.ACTION_SETTINGS))));

        out.add(new Entry("System Settings", intents(
                componentIntent("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"),
                actionIntent("amazon.intent.action.MAINSETTINGS"),
                actionIntent("android.settings.LEANBACK_SETTINGS"),
                actionIntent(Settings.ACTION_SETTINGS))));

        return out;
    }

    private static List<Intent> intents(Intent... items) {
        List<Intent> list = new ArrayList<>(items.length);
        Collections.addAll(list, items);
        return list;
    }

    /**
     * Safely launches an Inputs menu entry. Every startActivity() call is wrapped
     * in try/catch (Throwable) with a short Toast fallback so clicking any item
     * can never crash GlassDeck.
     */
    static void launch(Context context, Entry entry) {
        if (context == null || entry == null || entry.intents == null || entry.intents.isEmpty()) {
            if (context != null) {
                Toast.makeText(context, "Not available on this device", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        String ownPkg = context.getPackageName();
        Throwable lastError = null;
        for (Intent rawIntent : entry.intents) {
            if (rawIntent == null) continue;
            try {
                Intent intent = new Intent(rawIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                String targetPkg = intent.getPackage();
                if (targetPkg == null && intent.getComponent() != null) {
                    targetPkg = intent.getComponent().getPackageName();
                }
                if (targetPkg != null && !targetPkg.equals(ownPkg)) {
                    LauncherPrefs.markIntentionalLaunch(targetPkg);
                }
                context.startActivity(intent);
                return;
            } catch (Throwable t) {
                lastError = t;
            }
        }
        String msg = lastError != null ? "Unable to open " + entry.label : "Not available on this device";
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
    }

    private static Intent componentIntent(String pkg, String cls) {
        return new Intent()
                .setComponent(new ComponentName(pkg, cls))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private static Intent actionIntent(String action) {
        return new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private static boolean canResolve(PackageManager pm, Intent intent) {
        try {
            return intent != null && intent.resolveActivity(pm) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Sort order for physical input types; -1 for tuners and virtual inputs (app channels, ARC audio). */
    private static int rank(int type) {
        switch (type) {
            case TvInputInfo.TYPE_HDMI: return 0;
            case TvInputInfo.TYPE_DISPLAY_PORT: return 1;
            case TvInputInfo.TYPE_DVI: return 2;
            case TvInputInfo.TYPE_COMPONENT: return 3;
            case TvInputInfo.TYPE_COMPOSITE: return 4;
            case TvInputInfo.TYPE_SVIDEO: return 5;
            case TvInputInfo.TYPE_SCART: return 6;
            case TvInputInfo.TYPE_VGA: return 7;
            default: return -1;
        }
    }

    private InputsMenu() {}
}
