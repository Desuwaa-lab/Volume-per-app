package id.appvol;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.*;

public class Hook implements IXposedHookLoadPackage {
    private final Map<Integer, Float> volumes = new HashMap<>();
    private Button button;
    private boolean registered;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!lp.packageName.equals("com.android.systemui")) return;
        Class<?> c = XposedHelpers.findClass("com.android.systemui.volume.TrVolumeDialogImpl", lp.classLoader);

        XposedBridge.hookAllMethods(c, "initDialog", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                try { addButton(p.thisObject); } catch (Throwable t) { XposedBridge.log(t); }
            }
        });

        // Agar tombol tambahan bisa disentuh
        XposedBridge.hookAllMethods(c, "onComputeInternalInsets", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (button == null || !button.isShown()) return;
                int[] xy = new int[2];
                button.getLocationInWindow(xy);
                Region r = (Region) XposedHelpers.getObjectField(p.args[0], "touchableRegion");
                r.op(new Rect(xy[0], xy[1], xy[0] + button.getWidth(), xy[1] + button.getHeight()), Region.Op.UNION);
            }
        });
    }

    private void addButton(final Object dlg) {
        final Context ctx = (Context) XposedHelpers.getObjectField(dlg, "mContext");
        final ViewGroup root = (ViewGroup) XposedHelpers.getObjectField(dlg, "mDialogRootView");
        final View panel = (View) XposedHelpers.getObjectField(dlg, "mDialogView");
        watch(ctx);

        final Button b = new Button(ctx);
        b.setText("App");
        b.setOnClickListener(v -> {
            XposedHelpers.callMethod(dlg, "dismissH", 5);
            showPanel(ctx);
        });
        int size = (int) (48 * ctx.getResources().getDisplayMetrics().density);
        root.addView(b, new FrameLayout.LayoutParams(size, size));
        button = b;

        // Posisikan tepat di bawah panel volume
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            int[] a = new int[2], o = new int[2];
            panel.getLocationInWindow(a);
            root.getLocationInWindow(o);
            float x = a[0] - o[0] + (panel.getWidth() - size) / 2f;
            float y = Math.min(a[1] - o[1] + panel.getHeight(), root.getHeight() - size);
            if (b.getX() != x) b.setX(x);
            if (b.getY() != y) b.setY(y);
            return true;
        });
    }

    private void watch(Context ctx) {
        if (registered) return;
        registered = true;
        AudioManager am = ctx.getSystemService(AudioManager.class);
        am.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
            @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> list) {
                for (AudioPlaybackConfiguration cfg : list) apply(cfg);
            }
        }, new Handler(Looper.getMainLooper()));
    }

    private int uidOf(AudioPlaybackConfiguration cfg) {
        return (int) XposedHelpers.callMethod(cfg, "getClientUid");
    }

    private void apply(AudioPlaybackConfiguration cfg) {
        try {
            Float v = volumes.get(uidOf(cfg));
            if (v == null) return;
            Object proxy = XposedHelpers.callMethod(cfg, "getPlayerProxy");
            XposedHelpers.callMethod(proxy, "setVolume", v.floatValue());
        } catch (Throwable t) { XposedBridge.log(t); }
    }

    private void showPanel(Context ctx) {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        PackageManager pm = ctx.getPackageManager();
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(48, 24, 48, 24);

        Set<Integer> uids = new LinkedHashSet<>(volumes.keySet());
        for (AudioPlaybackConfiguration cfg : am.getActivePlaybackConfigurations()) {
            int uid = uidOf(cfg);
            if (uid >= 10000) uids.add(uid);
        }
        for (int uid : uids) {
            String name = "UID " + uid;
            String[] pk = pm.getPackagesForUid(uid);
            if (pk != null) try {
                name = pm.getApplicationInfo(pk[0], 0).loadLabel(pm).toString();
            } catch (PackageManager.NameNotFoundException ignored) { }

            TextView t = new TextView(ctx);
            t.setText(name);
            SeekBar s = new SeekBar(ctx);
            s.setMax(100);
            s.setProgress(Math.round(volumes.getOrDefault(uid, 1f) * 100));
            s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int value, boolean user) {
                    if (!user) return;
                    volumes.put(uid, value / 100f);
                    for (AudioPlaybackConfiguration cfg : am.getActivePlaybackConfigurations())
                        if (uidOf(cfg) == uid) apply(cfg);
                }
                public void onStartTrackingTouch(SeekBar bar) { }
                public void onStopTrackingTouch(SeekBar bar) { }
            });
            list.addView(t);
            list.addView(s);
        }
        if (uids.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText("Belum ada aplikasi yang memutar suara");
            list.addView(t);
        }
        ScrollView sv = new ScrollView(ctx);
        sv.addView(list);
        AlertDialog d = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Volume aplikasi").setView(sv).create();
        d.getWindow().setType(2020); // TYPE_VOLUME_OVERLAY
        d.show();
    }
}
