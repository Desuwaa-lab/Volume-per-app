package id.appvol;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.Window;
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
        XposedHelpers.findAndHookMethod("com.android.systemui.SystemUIApplication",
                lp.classLoader, "onCreate", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                final Context ctx = (Context) p.thisObject;
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try { addHandle(ctx); } catch (Throwable e) { XposedBridge.log(e); }
                }, 5000);
            }
        });

        Class<?> c = XposedHelpers.findClass("com.android.systemui.volume.TrVolumeDialogImpl", lp.classLoader);

        XposedBridge.hookAllMethods(c, "initDialog", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                try { addButton(p.thisObject); } catch (Throwable t) { XposedBridge.log(t); }
            }
        });

        // Agar tombol tambahan bisa disentuh
        XposedBridge.hookAllMethods(c, "onComputeInternalInsets", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                try {
                if (button == null || !button.isShown()) return;
                int[] xy = new int[2];
                button.getLocationInWindow(xy);
                Region r = (Region) XposedHelpers.getObjectField(p.args[0], "touchableRegion");
                r.op(new Rect(xy[0], xy[1], xy[0] + button.getWidth(), xy[1] + button.getHeight()), Region.Op.UNION);
                } catch (Throwable e) { XposedBridge.log(e); }
            }
        });
    }

    private boolean handleAdded;

    // Garis navigasi: tahan untuk Circle to Search (lewat MiCTS)
    private void addHandle(final Context ctx) {
        if (handleAdded) return;
        float dp = ctx.getResources().getDisplayMetrics().density;
        final FrameLayout box = new FrameLayout(ctx);
        View line = new View(ctx);
        line.setBackground(round(0xCCBBBBBB, 2 * dp));
        box.addView(line, new FrameLayout.LayoutParams((int) (108 * dp), (int) (4 * dp),
                android.view.Gravity.CENTER));
        box.setOnLongClickListener(v -> {
            try {
                android.content.Intent i = ctx.getPackageManager()
                        .getLaunchIntentForPackage("com.parallelc.micts");
                if (i != null) {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                }
            } catch (Throwable e) { XposedBridge.log(e); }
            return true;
        });
        android.view.WindowManager.LayoutParams p = new android.view.WindowManager.LayoutParams(
                (int) (140 * dp), (int) (18 * dp), 2024,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        p.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
        p.setFitInsetsTypes(0);
        ctx.getSystemService(android.view.WindowManager.class).addView(box, p);
        handleAdded = true;
        // Lanskap: garis tersembunyi, muncul 2,5 detik saat digeser dari tepi bawah
        final android.hardware.display.DisplayManager dm =
                ctx.getSystemService(android.hardware.display.DisplayManager.class);
        final boolean[] penuh = {false};
        final java.util.function.BooleanSupplier land =
                () -> penuh[0] || dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).getRotation() % 2 == 1;
        final Runnable hide = () -> {
            if (land.getAsBoolean()) line.animate().alpha(0f).setDuration(300).start();
        };
        box.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                v.removeCallbacks(hide);
                line.animate().alpha(1f).setDuration(150).start();
                v.postDelayed(hide, 2500);
            }
            return false;
        });
        dm.registerDisplayListener(new android.hardware.display.DisplayManager.DisplayListener() {
            @Override public void onDisplayChanged(int id) {
                if (id != android.view.Display.DEFAULT_DISPLAY) return;
                box.removeCallbacks(hide);
                line.animate().cancel();
                line.setAlpha(land.getAsBoolean() ? 0f : 1f);
            }
            @Override public void onDisplayAdded(int id) { }
            @Override public void onDisplayRemoved(int id) { }
        }, new Handler(Looper.getMainLooper()));
        // Layar penuh (status bar hilang) juga dianggap sembunyi
        box.setOnApplyWindowInsetsListener((v, in) -> {
            boolean full = !in.isVisible(android.view.WindowInsets.Type.statusBars());
            if (full != penuh[0]) {
                penuh[0] = full;
                box.removeCallbacks(hide);
                line.animate().cancel();
                line.setAlpha(land.getAsBoolean() ? 0f : 1f);
                XposedBridge.log("AppVol layar penuh=" + full);
            }
            return in;
        });
        box.requestApplyInsets();
        if (land.getAsBoolean()) line.setAlpha(0f);
        XposedBridge.log("AppVol garis terpasang");
    }

    private void addButton(final Object dlg) {
        final Context ctx = (Context) XposedHelpers.getObjectField(dlg, "mContext");
        final ViewGroup root = (ViewGroup) XposedHelpers.getObjectField(dlg, "mDialogRootView");
        final View panel = (View) XposedHelpers.getObjectField(dlg, "mDialogView");
        watch(ctx);
        try { addHandle(ctx); } catch (Throwable e) { XposedBridge.log(e); }

        final Button b = new Button(ctx);
        b.setText("\u266B");
        b.setTextSize(22);
        b.setTextColor(0xFFFFFFFF);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xE6333333);
        bg.setCornerRadius(18 * ctx.getResources().getDisplayMetrics().density);
        b.setBackground(bg);
        final View ringer = (View) XposedHelpers.getObjectField(dlg, "mRingerIcon");
        final View rows = (View) XposedHelpers.getObjectField(dlg, "mDialogRowsViewContainer");
        b.setOnClickListener(v -> {
            try {
                XposedHelpers.callMethod(dlg, "dismissH", 5);
                showPanel(ctx);
            } catch (Throwable e) { XposedBridge.log(e); }
        });
        int size = (int) (48 * ctx.getResources().getDisplayMetrics().density);
        root.addView(b, new FrameLayout.LayoutParams(size, size));
        button = b;

        // Posisikan tepat di bawah panel volume
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            try {
            boolean bell = ringer != null && ringer.isShown();
            View base = rows != null ? rows : bell ? ringer : panel;
            View anchor = bell ? ringer : base;
            float gap = 12 * ctx.getResources().getDisplayMetrics().density;
            int[] at = layoutPos(anchor, root);
            float x = at[0] + (anchor.getWidth() - size) / 2f;
            float y = at[1] + anchor.getHeight() + gap;
            if (y + size > root.getHeight()) { // lanskap: taruh di samping
                x = at[0] - size - gap;
                y = at[1] + (anchor.getHeight() - size) / 2f;
            }
            if (b.getX() != x) b.setX(x);
            if (b.getY() != y) b.setY(y);
            } catch (Throwable e) { XposedBridge.log(e); }
            return true;
        });
    }

    // Posisi menurut layout, tanpa pergeseran animasi
    private static int[] layoutPos(View v, View root) {
        int x = 0, y = 0;
        while (v != null && v != root) {
            x += v.getLeft();
            y += v.getTop();
            Object parent = v.getParent();
            if (!(parent instanceof View)) break;
            v = (View) parent;
            x -= v.getScrollX();
            y -= v.getScrollY();
        }
        return new int[]{x, y};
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

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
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

            float dp = ctx.getResources().getDisplayMetrics().density;
            LinearLayout row = new LinearLayout(ctx);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, (int) (8 * dp), 0, (int) (8 * dp));
            ImageView icon = new ImageView(ctx);
            if (pk != null) try {
                icon.setImageDrawable(pm.getApplicationIcon(pk[0]));
            } catch (PackageManager.NameNotFoundException ignored) { }
            row.addView(icon, (int) (40 * dp), (int) (40 * dp));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            TextView t = new TextView(ctx);
            t.setText(name);
            t.setTextColor(0xFFFFFFFF);
            t.setPadding((int) (14 * dp), 0, 0, (int) (4 * dp));
            SeekBar s = new SeekBar(ctx);
            s.setMax(100);
            LayerDrawable track = new LayerDrawable(new Drawable[]{
                    round(0x40FFFFFF, 14 * dp),
                    new ClipDrawable(round(0xD9FFFFFF, 14 * dp), Gravity.LEFT, ClipDrawable.HORIZONTAL)});
            track.setId(0, android.R.id.background);
            track.setId(1, android.R.id.progress);
            s.setProgressDrawable(track);
            s.setMinHeight((int) (28 * dp));
            s.setMaxHeight((int) (28 * dp));
            s.setThumb(new ColorDrawable(0));
            s.setSplitTrack(false);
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
            col.addView(t);
            col.addView(s);
            list.addView(row);
        }
        if (uids.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText("Belum ada aplikasi yang memutar suara");
            list.addView(t);
        }
        ScrollView sv = new ScrollView(ctx);
        sv.addView(list);
        float dp = ctx.getResources().getDisplayMetrics().density;
        TextView title = new TextView(ctx);
        title.setText("Volume aplikasi");
        title.setTextSize(20);
        title.setTextColor(0xFFFFFFFF);
        title.setPadding(48, 48, 48, 0);
        AlertDialog d = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setCustomTitle(title).setView(sv).create();
        Window w = d.getWindow();
        w.setType(2020); // TYPE_VOLUME_OVERLAY
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xE63A3A48, 0xE6202028, 0xE6303040});
        glass.setCornerRadius(32 * dp);
        glass.setStroke((int) (1.5f * dp), 0x80FFFFFF);
        w.setBackgroundDrawable(glass);
        w.setDimAmount(0.3f);
        d.show();
    }
}
