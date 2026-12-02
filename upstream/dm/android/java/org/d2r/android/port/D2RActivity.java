// 原生游戏窗口与 Android 文本输入；游戏线程等待结果，主线程保持响应。
// Native game window and Android text entry; the guest waits for a result while the UI remains responsive.
package org.d2r.android.port;

import android.app.AlertDialog;
import android.app.GameManager;
import android.app.GameState;
import android.app.NativeActivity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ComponentCallbacks2;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.input.InputManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.WindowManager;
import android.view.Display;
import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.Toast;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Arrays;
import android.view.Gravity;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import java.nio.charset.StandardCharsets;

public final class D2RActivity extends NativeActivity {
    private AlertDialog textDialog;
    private long textRequest;
    private TextView debugView;
    private PopupWindow debugPopup;
    private TouchControls touchControls;
    private boolean activityResumed;
    private BroadcastReceiver batteryReceiver;
    private PowerManager.OnThermalStatusChangedListener thermalListener;
    private volatile int batteryVoltageMv = -1;
    private volatile int batteryLevel = -1;
    private volatile int batteryStatus = -1;
    private boolean physicalController;
    // 手柄模式 = 实体手柄接管（屏幕虚拟手柄隐藏）。与 iOS 前端同语义：谁有明确输入谁接管 ——
    // 手柄按下任何键或把摇杆推出来 → 手柄模式；碰了游戏画面 → 触屏模式（虚拟手柄回来）。
    // 原生那边是权威（它才看得到手柄事件），状态变化时回调 onPadMode 告诉这里。
    // Controller mode: a physical controller has taken over, so the on-screen controls are hidden. Same semantics as
    // the iOS front end: whoever has explicit input takes over -- a button press or a stick pushed out -> controller
    // mode; the game screen touched -> touch mode (the on-screen controls come back). The native side is the authority
    // (only it sees controller events) and calls onPadMode when the mode changes.
    private volatile boolean padMode;
    private boolean touchVisible;
    // 同一进程里「游戏活动是否还活着」的标记，启动界面据此决定让位（见 LauncherActivity.stepAsideForRunningGame）。
    // 一个进程只跑一个游戏，所以它也等于「这一局还在」。
    // Same-process flag: is the game activity still alive. The launcher uses it to decide whether to step aside (see
    // LauncherActivity.stepAsideForRunningGame). One process hosts one guest, so it also means "this session is live".
    static volatile boolean hostRunning;
    private static native void onTextResult(long request, String text, boolean accepted);
    private static native void onTouchPad(long buttons, int leftX, int leftY, int rightX, int rightY);
    // 有没有实体手柄在场，以及要的模式（1 手柄 / 0 触屏）。原生那边据此清掉拔掉时按住的键。
    // Whether a controller is present, and the wanted mode (1 controller, 0 touch). The native side uses it to clear
    // the buttons that were held while the controller was unplugged.
    private static native void setPadMode(int pad, boolean present);
    // IDs de dispositivos que o Android confirmou como controles com eixos. O nativo usa a lista como fallback
    // quando um firmware anuncia eventos HID com source incorreto (incluindo alguns modos do GameSir G8 Plus).
    // Device IDs Android confirmed as controllers with axes. Native input uses this as a fallback when controller
    // firmware tags HID events with the wrong source (including some GameSir G8 Plus modes).
    private static native void setPadDevices(int[] ids);
    private static native void setOverlayEnabled(boolean enabled);
    private static native void setQualityPreset(int preset);
    private static native void setAutoBounds(int minPct, int maxPct);
    private static native void onThermalStatus(int status);
    private static native int[] getRenderReadout();
    // 帧率目标：>0 固定帧率，<0 跟随屏幕最高刷新率。运行中可改，下一次出图生效。
    // The frame rate target: >0 a fixed rate, <0 follow the screen's maximum refresh rate. It can change at run time
    // and takes effect on the next present.
    private static native void setPresentHz(int hz);
    private static native void setMenuOpen(boolean open);
    private static native void setSkipSaveOnExit(boolean skip);
    private static native void trimGpuBuffers();
    private static native void setSharpenStrength(float strength);
    private static native void setSharpenRadius(int radius);
    private static native void setSharpenThreshold(float threshold);
    // 存档导入/导出的文件选择器请求码（与文本输入等其它结果回调区分开）。
    // Request codes for the save pickers, kept apart from the other result callbacks.
    private static final int EXPORT_SAVE = 21;
    private static final int IMPORT_SAVE = 22;

    // ---------- 游戏内菜单（返回键呼出，照 Eden 那样）----------
    // 返回键在安卓上默认结束当前页面，而本移植里结束游戏页面 = 结束整个进程（一个进程只跑一个游戏）；
    // 横屏gesture导航下"边缘内滑"极易误触，一下就整局退出。所以返回键改成呼出这个菜单：
    // 帧率显示 / 虚拟摇杆 / 画质 / 退出游戏。再按一次返回（或点菜单外面）收起。
    // The in-game menu, opened with the system back key (as Eden does). Back ends the page by default, and here
    // ending the game page ends the whole process (one guest per process), while an edge swipe in landscape is very
    // easy to hit by accident and would quit the whole run. So back opens this menu instead: frame rate display /
    // on-screen controls / quality / exit game. Press back again (or tap outside) to close it.
    private PopupWindow menuPopup;
    private TextView menuOverlayRow, menuControlsRow, menuQualityRow, menuAutoRangeRow, menuFrameRateRow, menuRenderNowRow, menuDiagnosticsRow, menuFontLabel, menuFontMinus, menuFontPlus, menuSharpenMinus, menuSharpenPlus;
    private boolean fontLarge;
    private boolean handheldProfile = true;
    private boolean diagnosticsEnabled;
    private boolean overlayEnabled = true;
    private boolean controlsEnabled = true;
    private int qualityPreset = 3;                              // Default: performance / 70% 3D scale; 0 auto / 1 high / 2 balanced / 3 performance / 4 ultra performance
    private static final int[] QUALITY_LEVELS = {-1, 0, 1, 2, 3}; // 与 native 约定：-1 自动、0 高、1 平衡、2 性能、3 超性能 | the native contract
    private static final int[][] AUTO_BOUNDS_PRESETS = {{50, 100}, {60, 100}, {70, 100}, {60, 85}, {75, 100}};
    private int autoBoundsIndex;
    // 帧率档：30 / 40(仅120Hz面板) / 60 / 跟随屏幕（-1 = 跟随屏幕最高刷新率）。
    // Default cap: 60 fps; 40 fps is only offered when the display supports 120 Hz.
    private int[] presentHzValues = {30, 60, -1};
    private int presentHzIndex = 1;
    private static final String[] QUALITY_KEYS = {"dmAndroidMenuQualityAuto", "dmAndroidMenuQualityHigh", "dmAndroidMenuQualityBalanced", "dmAndroidMenuQualityPerformance", "dmAndroidMenuQualityUltra"};
    // Sharpening presets: Off / Low / Medium / High, plus a persisted custom strength.
    private static final String[] SHARPEN_KEYS = {"dmAndroidMenuSharpenOff", "dmAndroidMenuSharpenLow", "dmAndroidMenuSharpenMedium", "dmAndroidMenuSharpenHigh"};
    private static final float[][] SHARPEN_PRESETS = {
        {0.0f, 1, 0.0f},
        {0.3f, 1, 0.01f},
        {0.5f, 2, 0.02f},
        {0.7f, 2, 0.03f}
    };
    private static final int SHARPEN_CUSTOM = SHARPEN_PRESETS.length;
    private int sharpenPreset = 1;                              // Default: low sharpening for the 70% performance profile
    private float sharpenStrength = SHARPEN_PRESETS[1][0];
    private TextView menuSharpenRow;
    // The same palette as the launcher (GOLD/PARCHMENT there), so the menu looks like part of the same app.
    private static final int GOLD = 0xffe8c078;
    private static final int PARCHMENT = 0xffe8e0d0;

    private String text(String key) {
        int resource = getResources().getIdentifier(key, "string", getPackageName());
        return resource == 0 ? key : getString(resource);
    }

    private File configFile() {
        File directory = new File(getFilesDir(), "temp");
        if (!directory.isDirectory() && !directory.mkdirs()) return null;
        return new File(directory, "launch-settings.conf");
    }

    @Override public void onBackPressed() {
        // 日志进 logcat（tag 与项目其它 Java 诊断一致）：出问题时能分辨"没被调用"还是"调用了没显示"。
        // Logged to logcat (same tag as the project's other Java diagnostics) so a failure can be told apart as
        // "never called" versus "called but nothing showed".
        boolean showing = menuPopup != null && menuPopup.isShowing();
        Log.i("D2RAndroid", "[menu] back pressed, showing=" + showing);
        if (showing) hideMenu(); else showMenu();
    }

    private void showMenu() {
        if (menuPopup == null) buildMenu();
        updateMenuLabels();
        setMenuOpen(true);
        menuPopup.showAtLocation(getWindow().getDecorView(), Gravity.END | Gravity.CENTER_VERTICAL, 0, 0);
        Log.i("D2RAndroid", "[menu] shown isShowing=" + menuPopup.isShowing()
                + " width=" + menuPopup.getWidth() + " height=" + menuPopup.getHeight());
    }

    private void hideMenu() {
        if (menuPopup != null && menuPopup.isShowing()) menuPopup.dismiss();
        setMenuOpen(false);   // 菜单收起就放开输入，免得菜单关掉后手柄还按不动 | releasing the input block on close
        Log.i("D2RAndroid", "[menu] hidden");
    }

    private TextView menuRow() {
        float density = getResources().getDisplayMetrics().density;
        TextView view = new TextView(this);
        view.setTextColor(PARCHMENT);
        view.setTextSize(15.5f);
        view.setPadding((int)(10 * density), (int)(7 * density), (int)(10 * density), (int)(7 * density));
        view.setClickable(true);
        return view;
    }

    private void buildMenu() {
        float density = getResources().getDisplayMetrics().density;
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(0xf0131317);
        column.setPadding((int)(16 * density), (int)(12 * density), (int)(16 * density), (int)(12 * density));
        TextView title = new TextView(this);
        title.setText(text("dmAndroidMenuTitle"));
        title.setTextColor(GOLD);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding((int)(10 * density), 0, (int)(10 * density), (int)(4 * density));
        column.addView(title);
        menuOverlayRow = menuRow();
        menuOverlayRow.setOnClickListener(v -> {
            overlayEnabled = !overlayEnabled;
            setOverlayEnabled(overlayEnabled);
            setDebugOverlay(overlayEnabled);
            persistOverlay();
            updateMenuLabels();
        });
        column.addView(menuOverlayRow);
        menuControlsRow = menuRow();
        menuControlsRow.setOnClickListener(v -> { controlsEnabled = !controlsEnabled; updateTouchVisibility(); updateMenuLabels(); });
        column.addView(menuControlsRow);
        menuQualityRow = menuRow();
        menuQualityRow.setOnClickListener(v -> { qualityPreset = (qualityPreset + 1) % QUALITY_KEYS.length; applyQualityPreset(); updateMenuLabels(); });
        column.addView(menuQualityRow);
        menuSharpenRow = menuRow();
        menuSharpenRow.setOnClickListener(v -> {
            sharpenPreset = sharpenPreset >= SHARPEN_KEYS.length ? 0 : (sharpenPreset + 1) % SHARPEN_KEYS.length;
            applySharpenPreset();
            updateMenuLabels();
        });
        column.addView(menuSharpenRow);
        // Sharpen strength fine-tune row (like font +/-)
        LinearLayout sharpenRow = new LinearLayout(this);
        sharpenRow.setOrientation(LinearLayout.HORIZONTAL);
        sharpenRow.setGravity(Gravity.CENTER_VERTICAL);
        int sharpenPadV = (int)(7 * density), sharpenPadH = (int)(12 * density);
        TextView sharpenLabel = menuRow();
        sharpenLabel.setSingleLine(true);
        sharpenLabel.setClickable(false);
        sharpenLabel.setText(text("dmAndroidMenuSharpenStrength"));
        sharpenRow.addView(sharpenLabel, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        menuSharpenMinus = menuRow();
        menuSharpenMinus.setText("−");
        menuSharpenMinus.setGravity(Gravity.CENTER);
        menuSharpenMinus.setMinWidth((int)(36 * density));
        menuSharpenMinus.setPadding(sharpenPadH, sharpenPadV, sharpenPadH, sharpenPadV);
        menuSharpenMinus.setBackgroundColor(0x26ffffff);
        menuSharpenMinus.setContentDescription(text("dmAndroidMenuSharpenDecrease"));
        menuSharpenMinus.setOnClickListener(v -> adjustSharpenStrength(-0.1f));
        LinearLayout.LayoutParams sharpenMinusParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sharpenMinusParams.setMarginStart((int)(10 * density));
        sharpenRow.addView(menuSharpenMinus, sharpenMinusParams);
        menuSharpenPlus = menuRow();
        menuSharpenPlus.setText("+");
        menuSharpenPlus.setGravity(Gravity.CENTER);
        menuSharpenPlus.setMinWidth((int)(36 * density));
        menuSharpenPlus.setPadding(sharpenPadH, sharpenPadV, sharpenPadH, sharpenPadV);
        menuSharpenPlus.setBackgroundColor(0x26ffffff);
        menuSharpenPlus.setContentDescription(text("dmAndroidMenuSharpenIncrease"));
        menuSharpenPlus.setOnClickListener(v -> adjustSharpenStrength(+0.1f));
        LinearLayout.LayoutParams sharpenPlusParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sharpenPlusParams.setMarginStart((int)(6 * density));
        sharpenRow.addView(menuSharpenPlus, sharpenPlusParams);
        column.addView(sharpenRow, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        menuAutoRangeRow = menuRow();
        menuAutoRangeRow.setOnClickListener(v -> { autoBoundsIndex = (autoBoundsIndex + 1) % AUTO_BOUNDS_PRESETS.length; applyAutoBounds(); updateMenuLabels(); });
        column.addView(menuAutoRangeRow);
        // 帧率：出图节拍（60 帧是缺省；「跟随屏幕」在高刷屏上按屏幕的刷新率走）。
        // Frame rate: the present rate (60 by default; "follow the screen" uses the screen's refresh rate).
        menuFrameRateRow = menuRow();
        menuFrameRateRow.setOnClickListener(v -> { presentHzIndex = (presentHzIndex + 1) % presentHzValues.length; applyPresentHz(); updateMenuLabels(); });
        column.addView(menuFrameRateRow);
        menuRenderNowRow = menuRow();
        menuRenderNowRow.setTextColor(GOLD);
        menuRenderNowRow.setTextSize(13.5f);
        menuRenderNowRow.setClickable(false);
        column.addView(menuRenderNowRow);
        menuDiagnosticsRow = menuRow();
        menuDiagnosticsRow.setOnClickListener(v -> { diagnosticsEnabled = !diagnosticsEnabled; persistDiagnostics(); updateMenuLabels(); });
        column.addView(menuDiagnosticsRow);
        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setGravity(Gravity.CENTER_VERTICAL);
        int fontPadV = (int)(7 * density), fontPadH = (int)(12 * density);
        menuFontLabel = menuRow();
        menuFontLabel.setSingleLine(true);
        menuFontLabel.setClickable(false);
        fontRow.addView(menuFontLabel, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        menuFontMinus = menuRow();
        menuFontMinus.setText("−");
        menuFontMinus.setGravity(Gravity.CENTER);
        menuFontMinus.setMinWidth((int)(36 * density));
        menuFontMinus.setPadding(fontPadH, fontPadV, fontPadH, fontPadV);
        menuFontMinus.setBackgroundColor(0x26ffffff);
        menuFontMinus.setOnClickListener(v -> setFontLevel(false));
        LinearLayout.LayoutParams minusParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        minusParams.setMarginStart((int)(10 * density));
        fontRow.addView(menuFontMinus, minusParams);
        menuFontPlus = menuRow();
        menuFontPlus.setText("+");
        menuFontPlus.setGravity(Gravity.CENTER);
        menuFontPlus.setMinWidth((int)(36 * density));
        menuFontPlus.setPadding(fontPadH, fontPadV, fontPadH, fontPadV);
        menuFontPlus.setBackgroundColor(0x26ffffff);
        menuFontPlus.setOnClickListener(v -> setFontLevel(true));
        LinearLayout.LayoutParams plusParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plusParams.setMarginStart((int)(6 * density));
        fontRow.addView(menuFontPlus, plusParams);
        column.addView(fontRow, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        // 存档导入 / 导出：走系统的文件选择器，导出到玩家选的位置（下载目录等），导入也是玩家选文件。
        // Save import/export goes through the system file picker: export writes to wherever the player picks
        // (Downloads and so on), import reads a file the player picks.
        TextView exportRow = menuRow();
        exportRow.setText(text("dmAndroidSaveExport"));
        exportRow.setOnClickListener(v -> { hideMenu(); startSaveExport(); });
        column.addView(exportRow);
        TextView importRow = menuRow();
        importRow.setText(text("dmAndroidSaveImport"));
        importRow.setOnClickListener(v -> confirmImportSave());
        column.addView(importRow);
        TextView exitRow = menuRow();
        exitRow.setTextColor(GOLD);
        exitRow.setText(text("dmAndroidMenuExit"));
        // 退出走 finish()：与按返回键退出同一条路（先请游戏存盘、再释放窗口、再结束进程）。
        // Exit goes through finish(): the same path the back key used to take (ask the game to save, release the
        // window, then end the process).
        exitRow.setOnClickListener(v -> { Log.i("D2RAndroid", "[menu] exit row tapped"); hideMenu(); finish(); });
        column.addView(exitRow);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xf0131317);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(column, new ScrollView.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        menuPopup = new PopupWindow(scroll, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true);
        // 透明背景 + 可点外面：点菜单以外的地方就收起；焦点交给菜单，这样返回键先被菜单吃掉。
        // Transparent background plus outside-touchable: tapping elsewhere closes it, and giving the popup focus is
        // what lets it consume the back key first.
        menuPopup.setBackgroundDrawable(new ColorDrawable(0));
        menuPopup.setOutsideTouchable(true);
        menuPopup.setOnDismissListener(() -> setMenuOpen(false));
    }

    private String profilePrefix() {
        return handheldProfile ? "handheld_" : "console_";
    }

    private String readProfileSetting(String key) {
        File file = configFile();
        if (file == null) return null;
        String scoped = LaunchSettings.read(file, profilePrefix() + key);
        return scoped != null ? scoped : LaunchSettings.read(file, key);
    }
    private void updateMenuLabels() {
        if (menuOverlayRow == null) return;
        String on = text("dmAndroidMenuOn"), off = text("dmAndroidMenuOff");
        menuOverlayRow.setText(text("dmAndroidMenuOverlay") + "：" + (overlayEnabled ? on : off));
        menuControlsRow.setText(text("dmAndroidMenuControls") + "：" + (controlsEnabled ? on : off));
        menuQualityRow.setText(text("dmAndroidMenuQuality") + "：" + text(QUALITY_KEYS[qualityPreset]));
        if (menuAutoRangeRow != null) {
            int[] b = AUTO_BOUNDS_PRESETS[autoBoundsIndex];
            menuAutoRangeRow.setText(text("dmAndroidMenuAutoRange") + "：" + b[0] + "–" + b[1] + "%");
            menuAutoRangeRow.setAlpha(QUALITY_LEVELS[qualityPreset] < 0 ? 1.0f : 0.55f);
        }
        if (menuSharpenRow != null) {
            if (sharpenPreset < SHARPEN_KEYS.length) {
                menuSharpenRow.setText(text("dmAndroidMenuSharpen") + "：" + text(SHARPEN_KEYS[sharpenPreset]));
            } else {
                menuSharpenRow.setText(text("dmAndroidMenuSharpen") + "：" + text("dmAndroidMenuSharpenCustom")
                        + " " + String.format(java.util.Locale.ROOT, "%.1f", sharpenStrength));
            }
        }
        if (menuFrameRateRow != null) menuFrameRateRow.setText(text("dmAndroidMenuFrameRate") + "：" + frameRateLabel());
        if (menuRenderNowRow != null) {
            int[] r = getRenderReadout();
            String modeTag = text(handheldProfile ? "dmAndroidLaunchHandheld" : "dmAndroidLaunchConsole").split(" ")[0];
            String detail = (r != null && r.length >= 5 && r[1] > 0 && r[3] > 0)
                ? (r[0] + "% · " + r[1] + "×" + r[2] + " → " + r[3] + "×" + r[4] + " (" + modeTag + ")")
                : ((r != null && r.length >= 1 ? r[0] : 100) + "% (" + modeTag + ")");
            menuRenderNowRow.setText(text("dmAndroidMenuRenderNow") + "：" + detail);
        }
        if (menuDiagnosticsRow != null) menuDiagnosticsRow.setText(text("dmAndroidMenuDiagnostics") + "：" + (diagnosticsEnabled ? on : off));
        if (menuFontLabel != null) menuFontLabel.setText(text("dmAndroidMenuFont") + "：" +
            text(fontLarge ? "dmAndroidMenuFontLarge" : "dmAndroidMenuFontNormal"));
        if (menuFontMinus != null) menuFontMinus.setAlpha(fontLarge ? 1.0f : 0.45f);
        if (menuFontPlus != null) menuFontPlus.setAlpha(fontLarge ? 0.45f : 1.0f);
        // Sharpen +/- buttons alpha (disable at bounds)
        if (menuSharpenMinus != null) menuSharpenMinus.setAlpha(getCurrentSharpenStrength() > 0.05f ? 1.0f : 0.45f);
        if (menuSharpenPlus != null) menuSharpenPlus.setAlpha(getCurrentSharpenStrength() < 0.95f ? 1.0f : 0.45f);
    }


    // 帧率档的当前值与它的写法（配置里同一个键：0 = 跟随屏幕，其余是固定帧率）。
    // The frame rate preset's current value and how it is written (the same key in the configuration: 0 = follow the
    // screen, otherwise a fixed rate).
    private String frameRateLabel() {
        int hz = presentHzValues[presentHzIndex];
        if (hz < 0) return text("dmAndroidMenuFpsFollow");
        return hz + " " + text("dmAndroidMenuFpsUnit");
    }

    private String presentHzSetting() {
        int hz = presentHzValues[presentHzIndex];
        return hz < 0 ? "0" : String.valueOf(hz);
    }

    // 应用帧率档：立刻告诉原生（下一次出图生效），并写回配置，下次启动还是这一档。
    // Apply the frame rate preset: tell the native side at once (effective on the next present) and write it back so
    // the next launch starts with the same preset.
    private void applyPresentHz() {
        setPresentHz(presentHzValues[presentHzIndex]);
        File file = configFile();
        if (file != null) LaunchSettings.write(file, profilePrefix() + "present_hz", presentHzSetting());
        Log.i("D2RAndroid", "[fps] profile=" + (handheldProfile ? "handheld" : "console") + " target=" + presentHzSetting() + " Hz");
    }

    private void applyQualityPreset() {
        int preset = QUALITY_LEVELS[qualityPreset];
        setQualityPreset(preset);
        File file = configFile();
        if (file != null) LaunchSettings.write(file, profilePrefix() + "quality_preset", String.valueOf(preset));
        Log.i("D2RAndroid", "[quality] profile=" + (handheldProfile ? "handheld" : "console") + " preset=" + preset);
    }

    private void applyAutoBounds() {
        int[] b = AUTO_BOUNDS_PRESETS[autoBoundsIndex];
        setAutoBounds(b[0], b[1]);
        File file = configFile();
        if (file != null) {
            LaunchSettings.write(file, profilePrefix() + "auto_min", String.valueOf(b[0]));
            LaunchSettings.write(file, profilePrefix() + "auto_max", String.valueOf(b[1]));
        }
        Log.i("D2RAndroid", "[quality] profile=" + (handheldProfile ? "handheld" : "console") + " auto_bounds=" + b[0] + "-" + b[1] + "%");
    }
    private void applySharpenPreset() {
        float[] preset = SHARPEN_PRESETS[sharpenPreset];
        sharpenStrength = preset[0];
        setSharpenStrength(sharpenStrength);
        setSharpenRadius((int)preset[1]);
        setSharpenThreshold(preset[2]);
        File file = configFile();
        if (file != null) {
            LaunchSettings.write(file, profilePrefix() + "sharpen_preset", String.valueOf(sharpenPreset));
            LaunchSettings.write(file, profilePrefix() + "sharpen_strength", String.valueOf(sharpenStrength));
        }
        Log.i("D2RAndroid", "[sharpen] profile=" + (handheldProfile ? "handheld" : "console")
                + " preset=" + sharpenPreset + " strength=" + sharpenStrength
                + " radius=" + (int)preset[1] + " threshold=" + preset[2]);
    }

    private void persistDiagnostics() {
        File file = configFile();
        if (file != null) LaunchSettings.write(file, "diagnostics", diagnosticsEnabled ? "1" : "0");
    }
    private void setFontLevel(boolean large) {
        if (fontLarge == large) return;
        fontLarge = large;
        File file = configFile();
        if (file != null) LaunchSettings.write(file, "font_large", large ? "1" : "0");
        Log.i("D2RAndroid", "[font] overlay profile stored for next launch=" + (large ? "large" : "normal"));
        updateMenuLabels();
    }
    private void adjustSharpenStrength(float delta) {
        float newStrength = Math.max(0.0f, Math.min(1.0f, sharpenStrength + delta));
        if (Math.abs(newStrength - sharpenStrength) < 0.001f) return;
        sharpenStrength = newStrength;
        sharpenPreset = SHARPEN_CUSTOM;
        setSharpenStrength(sharpenStrength);
        setSharpenRadius(1);
        setSharpenThreshold(0.01f);
        File file = configFile();
        if (file != null) {
            LaunchSettings.write(file, profilePrefix() + "sharpen_preset", String.valueOf(SHARPEN_CUSTOM));
            LaunchSettings.write(file, profilePrefix() + "sharpen_strength", String.valueOf(sharpenStrength));
        }
        Log.i("D2RAndroid", "[sharpen] profile=" + (handheldProfile ? "handheld" : "console")
                + " preset=custom strength=" + sharpenStrength);
        updateMenuLabels();
    }

    private float getCurrentSharpenStrength() {
        return sharpenStrength;
    }

    // 「帧率显示」写回配置：重启后还记得（native 启动时读 DM_DEBUG_OVERLAY）。
    // "Frame rate display" is written back so a restart remembers it (native reads DM_DEBUG_OVERLAY at startup).
    private void persistOverlay() {
        File file = configFile();
        if (file != null) LaunchSettings.write(file, "debug_overlay", overlayEnabled ? "1" : "0");
    }

    // ---------- 存档导入 / 导出（游戏内）----------
    // 导出走系统的"新建文档"选择器，玩家自己选存到哪（下载目录等），应用不需要存储权限。
    // Export uses the system "create document" picker so the player chooses where it lands (Downloads and so on);
    // the app needs no storage permission.
    private File saveDirectory() { return new File(getFilesDir(), "save"); }

    private void startSaveExport() {
        if (!saveDirectory().isDirectory()) {
            Toast.makeText(this, text("dmAndroidSaveNone"), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "d2r-save-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".zip");
        try {
            startActivityForResult(intent, EXPORT_SAVE);
        } catch (RuntimeException error) {
            Toast.makeText(this, String.format(text("dmAndroidSaveExportFailed"), String.valueOf(error.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    // 游戏内导入必须先退出游戏：这局的内存状态不能再去覆盖导入的存档（退出前请存盘那一步会跳过），
    // 下次启动加载的就是导入的存档。确认框把这一点写明，免得玩家以为是"就地换档"。
    // Importing from a running game has to exit first: the live in-memory state must not overwrite the imported
    // save (the save-on-exit step is skipped) and the next launch loads what was imported. The confirmation says
    // so, so nobody expects an in-place swap.
    private void confirmImportSave() {
        new AlertDialog.Builder(this)
                .setMessage(text("dmAndroidSaveImportConfirmGame"))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> { hideMenu(); pickSaveArchive(); })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickSaveArchive() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");   // 有的提供方把 zip 报成 octet-stream | some providers report a zip as octet-stream
        try {
            startActivityForResult(intent, IMPORT_SAVE);
        } catch (RuntimeException error) {
            Toast.makeText(this, String.format(text("dmAndroidSaveImportFailed"), String.valueOf(error.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == EXPORT_SAVE) writeSaveArchive(data.getData());
        else if (request == IMPORT_SAVE) readSaveArchive(data.getData());
    }

    private void writeSaveArchive(Uri target) {
        try (OutputStream out = getContentResolver().openOutputStream(target)) {
            if (out == null) throw new IOException("无法写入所选位置");
            int files = SaveArchive.zip(saveDirectory(), out, System.currentTimeMillis());
            Toast.makeText(this, String.format(text("dmAndroidSaveExported"), files), Toast.LENGTH_SHORT).show();
            Log.i("D2RAndroid", "[save] exported files=" + files);
        } catch (Exception error) {
            Toast.makeText(this, String.format(text("dmAndroidSaveExportFailed"), String.valueOf(error.getMessage())), Toast.LENGTH_LONG).show();
            Log.e("D2RAndroid", "[save] export failed", error);
        }
    }

    private void readSaveArchive(Uri source) {
        File staging = new File(getFilesDir(), "save.import");
        SaveArchive.deleteTree(staging);
        try (InputStream in = getContentResolver().openInputStream(source)) {
            if (in == null) throw new IOException("无法读取所选文件");
            int files = SaveArchive.unzip(in, staging);
            SaveArchive.replace(saveDirectory(), staging);
            // 先让退出路径别存盘，再退出：否则旧的内存状态会把刚导入的存档覆盖掉。
            // Stop the exit path from saving first, then exit: otherwise the stale in-memory state would overwrite
            // the save that was just imported.
            setSkipSaveOnExit(true);
            Toast.makeText(this, String.format(text("dmAndroidSaveImported"), files), Toast.LENGTH_SHORT).show();
            Log.i("D2RAndroid", "[save] imported files=" + files + ", exiting to reload");
            finish();
        } catch (Exception error) {
            SaveArchive.deleteTree(staging);
            Toast.makeText(this, String.format(text("dmAndroidSaveImportFailed"), String.valueOf(error.getMessage())), Toast.LENGTH_LONG).show();
            Log.e("D2RAndroid", "[save] import failed", error);
        }
    }

    // 电池读数由框架提供（system_server 读内核节点、经 Binder 返回），应用不需要 root；
    // 直接读 /sys/class/power_supply/battery/current_now 才会被 SELinux 拒绝。
    // Battery readings come from the framework (system_server reads the kernel node and returns it over Binder),
    // so the app needs no root; reading /sys/class/power_supply/battery/current_now directly is SELinux-denied.
    // 只做只读查询：不请求频率、不改变游戏或显示节拍。
    // Read-only queries only: no rate requests, no change to game or display pacing.
    public int batteryCurrentMa() {
        BatteryManager manager = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        if (manager == null) return Integer.MIN_VALUE;
        int raw = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        if (raw == 0 || raw == Integer.MIN_VALUE)
            raw = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
        if (raw == 0 || raw == Integer.MIN_VALUE) return Integer.MIN_VALUE;
        // API 契约单位是微安，但实测本机（OPD2409 / Adreno 830）
        // `cmd battery get current_now` = 2791，同期电池计实测均 2350 mA，数量级一致，说明本机 HAL 给的是毫安。
        // 用数量级判单位而不是按机型硬编码：毫安读数不可能达到 20 A，微安读数在负载下不会低于 20 mA。
        // The API contract says microamps, but on this device (OPD2409 / Adreno 830) `cmd battery get current_now`
        // returned 2791 while the fuel gauge measured 2350 mA average, so this HAL reports milliamps. Decide by
        // magnitude rather than by device model: a milliamp reading cannot reach 20 A, and a microamp reading
        // under load is never below 20 mA.
        long magnitude = Math.abs((long) raw);
        if (magnitude >= 20000) magnitude /= 1000;
        return magnitude > Integer.MAX_VALUE ? Integer.MIN_VALUE : (int) magnitude;
    }

    public int batteryVoltageMv() { return batteryVoltageMv; }
    public int batteryLevelPercent() { return batteryLevel; }
    public int batteryStatusValue() { return batteryStatus; }

    // 只读真实屏幕支持的最高刷新率；不请求新模式、不改变游戏或显示节拍。
    // Read the display's actual highest supported refresh rate without requesting a mode or changing pacing.
    @SuppressWarnings("deprecation")
    public float getMaximumDisplayRefreshRate() {
        Display display = getWindowManager().getDefaultDisplay();
        if (display == null) return 0;
        float maximum = 0;
        for (Display.Mode mode : display.getSupportedModes()) {
            float rate = mode.getRefreshRate();
            if (Float.isFinite(rate) && rate > maximum) maximum = rate;
        }
        if (maximum == 0) {
            float rate = display.getRefreshRate();
            if (Float.isFinite(rate) && rate > 0) maximum = rate;
        }
        return maximum;
    }

    // 只修改本窗口偏好；匹配当前物理分辨率，保持游戏渲染分辨率。
    // Change only this window's preference, matching its current physical resolution.
    @SuppressWarnings("deprecation")
    public void requestDisplayFrameRate(float requested) {
        if (!Float.isFinite(requested) || requested < 0) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                Display display = getWindowManager().getDefaultDisplay();
                Display.Mode current = display == null ? null : display.getMode();
                int selected = 0;
                float bestDifference = Float.MAX_VALUE;
                float selectedRate = requested;
                if (requested > 0 && current != null) {
                    for (Display.Mode mode : display.getSupportedModes()) {
                        if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                            mode.getPhysicalHeight() != current.getPhysicalHeight()) continue;
                        float difference = Math.abs(mode.getRefreshRate() - requested);
                        // 仅容忍浮点周期换算误差，不把邻近但不同的刷新率当作目标。
                        // Tolerate period conversion rounding, not a distinct nearby refresh rate.
                        if (difference <= 0.01f && (difference < bestDifference ||
                            (difference == bestDifference && mode.getModeId() == current.getModeId()))) {
                            selected = mode.getModeId();
                            bestDifference = difference;
                            selectedRate = mode.getRefreshRate();
                        }
                    }
                    // 40 fps on a 120 Hz display divides 120 Hz evenly; keep the 120 Hz mode active rather than dropping to 60 Hz.
                    if (selected == 0 && Math.abs(requested - 40.0f) <= 0.1f) {
                        for (Display.Mode mode : display.getSupportedModes()) {
                            if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                                mode.getPhysicalHeight() != current.getPhysicalHeight()) continue;
                            float rate = mode.getRefreshRate();
                            if (rate >= 119.0f && Math.abs(rate % 40.0f) <= 1.0f &&
                                (selected == 0 || rate < selectedRate)) {
                                selected = mode.getModeId();
                                selectedRate = rate;
                            }
                        }
                    }
                }
                WindowManager.LayoutParams attributes = getWindow().getAttributes();
                attributes.preferredDisplayModeId = selected;
                attributes.preferredRefreshRate = selectedRate;
                getWindow().setAttributes(attributes);
                Log.i("D2RAndroid", "[android-display-preference] requested=" + requested +
                    " modeId=" + selected + " previousMode=" + (current == null ? 0 : current.getModeId()) +
                    " physical=" + (current == null ? "unknown" : current.getPhysicalWidth() + "x" + current.getPhysicalHeight()) +
                    " window preference only; actual refresh requires observation");
            } catch (RuntimeException error) {
                Log.e("D2RAndroid", "[android-display-preference] request failed", error);
            }
        });
    }

    private void applyImmersiveMode() {
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                             WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        applyImmersiveMode();
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(attributes);
        }
        // 标记与活动的「创建 / 销毁」这一对绑定，语义就是"这个进程里还住着一个游戏活动"。
        // The flag is paired with activity creation/destruction: it means "a game activity still lives in this process".
        hostRunning = true;
        // 菜单里「帧率显示」的当前值：与 native 启动时读的是同一个键，**缺省关闭**（只有明确写 1 才是开）。
        // The menu's "frame rate display" starts from the same key native reads at startup; **off by default**
        // (only an explicit 1 means on).
        handheldProfile = !"console".equals(LaunchSettings.read(configFile(), "operation_mode"));
        boolean supports120 = getMaximumDisplayRefreshRate() >= 119.0f;
        presentHzValues = supports120 ? new int[]{30, 40, 60, -1} : new int[]{30, 60, -1};
        presentHzIndex = supports120 ? 2 : 1;
        String overlaySetting = LaunchSettings.read(configFile(), "debug_overlay");
        overlayEnabled = overlaySetting != null && overlaySetting.equals("1");
        diagnosticsEnabled = "1".equals(LaunchSettings.read(configFile(), "diagnostics"));
        String fontSetting = LaunchSettings.read(configFile(), "font_large");
        fontLarge = fontSetting == null || fontSetting.equals("1");
        String qualitySetting = readProfileSetting("quality_preset");
        if (qualitySetting != null) {
            for (int i = 0; i < QUALITY_LEVELS.length; i++) {
                if (qualitySetting.equals(String.valueOf(QUALITY_LEVELS[i]))) { qualityPreset = i; break; }
            }
        }
        String minSetting = readProfileSetting("auto_min"), maxSetting = readProfileSetting("auto_max");
        if (minSetting != null || maxSetting != null) {
            try {
                int minV = minSetting != null ? Integer.parseInt(minSetting) : 50;
                int maxV = maxSetting != null ? Integer.parseInt(maxSetting) : 100;
                for (int i = 0; i < AUTO_BOUNDS_PRESETS.length; i++) {
                    if (AUTO_BOUNDS_PRESETS[i][0] == minV && AUTO_BOUNDS_PRESETS[i][1] == maxV) { autoBoundsIndex = i; break; }
                }
            } catch (NumberFormatException ignored) { }
        }
        // A fresh profile starts at a persistent 70% 3D scale; an existing saved profile remains authoritative.
        applyQualityPreset();
        // 帧率档：配置里写了就按配置；缺省上限为 60 Hz。原生启动与这里的菜单标签使用同一设置。
        // Use the saved frame-rate preset when present; default to a 60 Hz cap. Native startup and this menu label share the setting.
        String hzSetting = readProfileSetting("present_hz");
        if (hzSetting != null) {
            for (int i = 0; i < presentHzValues.length; i++) {
                int hz = presentHzValues[i];
                if (hzSetting.equals(hz < 0 ? "0" : String.valueOf(hz))) { presentHzIndex = i; break; }
            }
        }
        String sharpenSetting = readProfileSetting("sharpen_preset");
        if (sharpenSetting != null) {
            try {
                int preset = Integer.parseInt(sharpenSetting);
                if (preset >= 0 && preset <= SHARPEN_CUSTOM) sharpenPreset = preset;
            } catch (NumberFormatException ignored) { }
        }
        String strengthSetting = readProfileSetting("sharpen_strength");
        if (sharpenPreset == SHARPEN_CUSTOM && strengthSetting != null) {
            try {
                sharpenStrength = Math.max(0.0f, Math.min(1.0f, Float.parseFloat(strengthSetting)));
            } catch (NumberFormatException ignored) {
                sharpenStrength = 0.0f;
            }
            setSharpenStrength(sharpenStrength);
            setSharpenRadius(1);
            setSharpenThreshold(0.01f);
        } else {
            applySharpenPreset();
        }
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        if (Build.VERSION.SDK_INT >= 24) {
            try { getWindow().setSustainedPerformanceMode(true); } catch (Throwable ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                thermalListener = status -> {
                    Log.i("D2RAndroid", "[thermal] status=" + status);
                    try { onThermalStatus(status); } catch (UnsatisfiedLinkError ignored) { }
                };
                try {
                    pm.addThermalStatusListener(thermalListener);
                    onThermalStatus(pm.getCurrentThermalStatus());
                } catch (Throwable ignored) { }
            }
        }
        debugView = new TextView(this);
        debugView.setTypeface(Typeface.MONOSPACE);
        debugView.setTextSize(12);
        debugView.setTextColor(0xffe4dcc9);
        debugView.setBackgroundColor(0x88000000);
        debugView.setFocusable(false);
        debugView.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int padding = (int)(8 * getResources().getDisplayMetrics().density);
        debugView.setPadding(padding, padding, padding, padding);
        debugView.setVisibility(overlayEnabled ? android.view.View.VISIBLE : android.view.View.GONE);
        // Vulkan owns the main window buffer; a separate app window keeps system-drawn text visible above it.
        debugPopup = new PopupWindow(debugView, FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, false);
        debugPopup.setTouchable(false);
        debugPopup.setTouchModal(false);
        debugPopup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        debugPopup.setBackgroundDrawable(new ColorDrawable(0));
        if (overlayEnabled) {
            getWindow().getDecorView().post(() -> {
                if (overlayEnabled && !isFinishing() && !isDestroyed() && !debugPopup.isShowing())
                    debugPopup.showAtLocation(getWindow().getDecorView(), Gravity.TOP | Gravity.LEFT, padding, padding);
            });
        }
        // 粘性广播：注册即回调一次当前值，之后只在系统电量变化时推送，不产生轮询开销。
        // Sticky broadcast: registering delivers the current value once, then only on system battery changes; no polling.
        batteryReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                batteryVoltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
                batteryLevel = (level < 0 || scale <= 0) ? -1 : (int)Math.round(level * 100.0 / scale);
                batteryStatus = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            }
        };
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        // 设备监听只在变化时回调，所以要先用一次扫描拿到"启动时就已接入"的手柄。
        // The listener only fires on change, so scan once to catch a controller already connected at launch.
        InputManager inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (inputManager != null) inputManager.registerInputDeviceListener(inputDeviceListener, null);
        refreshPhysicalController(true);
        touchControls = new TouchControls(this, (buttons, x, y) -> onTouchPad(buttons, x, y, 0, 0));
    }

    private void updateTouchVisibility() {
        if (touchControls == null) return;
        boolean value = controlsEnabled && activityResumed && hasWindowFocus() && textDialog == null && !padMode;
        // 诊断构建：每次求值都打印。只打「状态翻转」时，恒为 false 的情况一行日志都不会留下，正是最难查的那种。
        // Diagnostic build: log every evaluation. Logging only transitions leaves the always-false case with no line at
        // all, which is exactly the case that is hardest to diagnose.
        Log.i("D2RAndroid", "[touch] evaluate=" + value + " (enabled=" + controlsEnabled + " resumed=" + activityResumed +
            " focus=" + hasWindowFocus() + " dialog=" + (textDialog != null) + " padMode=" + padMode +
            " gamepad=" + physicalController + ")");
        touchVisible = value;
        touchControls.setVisible(value);
    }

    // 原生 → Java：模式已经切了，屏幕虚拟手柄跟着显隐。
    // **视图操作必须 post 出去**：这个回调是从 native 的输入回调里经 JNI 调进来的（那边还握着 native 的
    // game_app）。在这里同步改视图会同步触发窗口事件，而窗口事件在 native 侧要拿锁、甚至释放 game_app ——
    // 回到输入回调就是 use-after-free。真机实测：接上手柄后每次运行几十秒到几分钟就 SIGSEGV，
    // 没有 die 日志、没有 tombstone（崩溃处理器打印的现场随 stderr 缓冲一起丢了）。
    // Native -> Java: the mode has switched, the on-screen controls follow.
    // **The view work must be posted**: this callback arrives through JNI from the native input callback (which still
    // holds the native game_app). Changing views synchronously here triggers window events synchronously, and those
    // take the lock and may even free the game_app in native code -- returning into the input callback would then use
    // it after free. Measured on a real device: with a controller attached, every run died with SIGSEGV after tens of
    // seconds to a few minutes, with no die log and no tombstone (the crash handler's diagnostics were lost with the
    // stderr buffer).
    private void onPadMode(boolean pad) {
        padMode = pad;
        getWindow().getDecorView().post(() -> updateTouchVisibility());
    }

    // Lista de controles conectados. Além de decidir se os controles virtuais devem aparecer, os IDs seguem para o
    // AInputQueue nativo: alguns firmwares enviam os eixos corretos, mas marcam o evento com source incorreto.
    // Connected controller list. Besides deciding whether virtual controls should be visible, these IDs are sent to
    // the native AInputQueue: some firmware exposes the correct axes but tags events with the wrong source.
    //
    // Só entram dispositivos com source de controle completo e eixos reais. Isso exclui o `uinput-xiaomi`
    // (KEYBOARD | GAMEPAD sem eixo), que do contrário esconderia o controle virtual para sempre.
    // Only devices with a complete controller source and real axes qualify. This excludes Xiaomi's `uinput-xiaomi`
    // (KEYBOARD | GAMEPAD with no axes), which would otherwise hide the virtual controls forever.
    private int[] gamepadDeviceIds() {
        InputManager manager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (manager == null) return new int[0];
        int[] all = manager.getInputDeviceIds();
        int[] found = new int[all.length];
        int count = 0;
        for (int id : all) {
            InputDevice device = manager.getInputDevice(id);
            if (device == null) continue;
            int sources = device.getSources();
            String name = device.getName();
            boolean isGamepadSource = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
            boolean isJoystickSource = (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            boolean isTouchOrMouse =
                (sources & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN ||
                (sources & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                (sources & InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS ||
                (sources & InputDevice.SOURCE_TRACKBALL) == InputDevice.SOURCE_TRACKBALL;
            boolean isJoystickClass = !isTouchOrMouse &&
                (sources & InputDevice.SOURCE_CLASS_JOYSTICK) == InputDevice.SOURCE_CLASS_JOYSTICK;
            boolean isGameSir = !isTouchOrMouse && name != null &&
                name.toLowerCase(Locale.ROOT).contains("gamesir");
            if (!isGamepadSource && !isJoystickSource && !isJoystickClass && !isGameSir) continue;
            boolean hasAxis = false;
            for (InputDevice.MotionRange range : device.getMotionRanges()) {
                int axis = range.getAxis();
                if (axis == MotionEvent.AXIS_X || axis == MotionEvent.AXIS_Y ||
                    axis == MotionEvent.AXIS_Z || axis == MotionEvent.AXIS_RZ ||
                    axis == MotionEvent.AXIS_RX || axis == MotionEvent.AXIS_RY ||
                    axis == MotionEvent.AXIS_HAT_X || axis == MotionEvent.AXIS_HAT_Y) {
                    hasAxis = true;
                    break;
                }
            }
            boolean hasGamepadKey = false;
            if (isGameSir && !hasAxis) {
                boolean[] keys = device.hasKeys(
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
                    KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
                    KeyEvent.KEYCODE_BUTTON_START);
                for (boolean k : keys) { if (k) { hasGamepadKey = true; break; } }
            }
            boolean accept = hasAxis || (isGameSir && (hasGamepadKey || isGamepadSource || isJoystickSource));
            Log.i("D2RAndroid", "[touch] device " + id + " '" + name + "' sources=0x" +
                Integer.toHexString(sources) + " vid=0x" + Integer.toHexString(device.getVendorId()) +
                " pid=0x" + Integer.toHexString(device.getProductId()) +
                " ranges=" + device.getMotionRanges().size() +
                " axis=" + hasAxis + " gamesir=" + isGameSir + " controller=" + accept);
            if (accept) found[count++] = id;
        }
        return Arrays.copyOf(found, count);
    }

    // 用设备级监听而不是事件分发：NativeActivity 把 AInputQueue 直接挂到主 Looper 消费了手柄事件，
    // 窗口的事件分发看不到它们；设备增删回调与谁消费事件无关，所以这条路可靠。
    // A device-level listener rather than event dispatch: NativeActivity attaches the AInputQueue to the main
    // Looper and consumes pad events, so window dispatch never sees them, while add/remove callbacks do not care
    // who consumes the events.
    private final InputManager.InputDeviceListener inputDeviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { refreshPhysicalController(true); }
        @Override public void onInputDeviceRemoved(int id) { refreshPhysicalController(false); }
        @Override public void onInputDeviceChanged(int id) { refreshPhysicalController(false); }
    };

    // appeared = 刚接上一个设备。接上手柄 → 手柄模式（屏幕虚拟手柄隐藏，这是用户要求的）；
    // 手柄没了 → 触屏模式（虚拟手柄回来）。
    // 只是设备状态变了（onInputDeviceChanged）不夺走接管权：玩家刚碰过屏幕时不该被拉回手柄模式。
    // appeared = a device was just connected. A controller appears -> controller mode (the on-screen controls hide, as
    // asked); it is gone -> touch mode (the on-screen controls come back).
    // A mere device change does not take the takeover away: a player who just touched the screen must not be pulled
    // back into controller mode.
    private void refreshPhysicalController(boolean appeared) {
        int[] ids = gamepadDeviceIds();
        physicalController = ids.length != 0;
        // A lista é atualizada no mesmo Looper principal que entrega os eventos à NativeActivity, portanto o próximo
        // evento já pode ser classificado pelo ID mesmo se o firmware omitir SOURCE_JOYSTICK/GAMEPAD.
        // Updated on the same main Looper that feeds NativeActivity, so the next event can be classified by device ID
        // even when firmware omits SOURCE_JOYSTICK/GAMEPAD.
        setPadDevices(ids);
        // Record the state here first. Native only calls back when actual input changes the mode.
        if (appeared && physicalController) { padMode = true; setPadMode(1, true); }
        else if (!physicalController) { padMode = false; setPadMode(0, false); }
        updateTouchVisibility();
    }

    @Override protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        activityResumed = true;
        boolean hadController = physicalController;
        refreshPhysicalController(!hadController);
        // 把当前模式再告诉原生一次：进程重建后原生那边是新状态，这里是旧的，对齐一下。
        // Tell the native side the current mode once more: after a process restart the native state is fresh while this
        // one is stale, so bring them back in line.
        setPadMode(padMode ? 1 : 0, physicalController);
        updateTouchVisibility();
        if (Build.VERSION.SDK_INT >= 33) {
            Api33.setGameplayUninterruptible(this);
        }
    }

    private static final class Api33 {
        static void setGameplayUninterruptible(Context context) {
            try {
                GameManager gm = context.getSystemService(GameManager.class);
                if (gm != null) gm.setGameState(new GameState(false, GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE));
            } catch (Throwable ignored) { }
        }
    }

    @Override protected void onPause() {
        activityResumed = false;
        updateTouchVisibility();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) applyImmersiveMode();
        updateTouchVisibility();
    }

    public void updateDebug(String text) {
        runOnUiThread(() -> { if (debugView != null && !isFinishing() && !isDestroyed()) debugView.setText(text); });
    }

    // Called from the native debug thread at startup and directly from the in-game toggle.
    // Dismiss the popup itself when hidden: GONE on its content can leave the old PopupWindow surface
    // composited with its last frame on some Android window paths.
    public void setDebugOverlay(boolean visible) {
        runOnUiThread(() -> {
            if (debugView == null || isFinishing() || isDestroyed()) return;
            if (!visible) {
                if (debugPopup != null && debugPopup.isShowing()) debugPopup.dismiss();
                debugView.setVisibility(android.view.View.GONE);
                return;
            }
            debugView.setVisibility(android.view.View.VISIBLE);
            if (debugPopup != null && !debugPopup.isShowing())
                debugPopup.showAtLocation(getWindow().getDecorView(), Gravity.TOP | Gravity.LEFT,
                    debugView.getPaddingLeft(), debugView.getPaddingTop());
        });
    }

    private void finishText(long request, String text, boolean accepted) {
        if (textRequest != request) return;
        textRequest = 0;
        onTextResult(request, text, accepted);
        if (textDialog != null) { textDialog.dismiss(); textDialog = null; }
        updateTouchVisibility();
    }

    public void requestText(long request, String title, String message, String hint,
                            String initial, int maxChars, int numericMax, boolean nameRule) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) { onTextResult(request, "", false); return; }
            if (textDialog != null) finishText(textRequest, "", false);
            textRequest = request;
            EditText input = new EditText(this);
            input.setSingleLine(true);
            input.setInputType(numericMax >= 0 ? InputType.TYPE_CLASS_NUMBER :
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxChars > 0 ? maxChars : 1002)});
            input.setHint(hint);
            input.setText(initial);
            input.setSelection(input.length());
            int margin = (int)(24 * getResources().getDisplayMetrics().density);
            input.setPadding(margin, margin / 2, margin, margin / 2);
            AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title).setMessage(message).setView(input)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, (d, which) -> finishText(request, "", false))
                .create();
            textDialog = dialog;
            updateTouchVisibility();
            dialog.setOnCancelListener(d -> finishText(request, "", false));
            dialog.setOnDismissListener(d -> finishText(request, "", false));
            dialog.setOnShowListener(d -> {
                Runnable validate = () -> {
                    String text = input.getText().toString();
                    boolean valid = true;
                    if (nameRule && !text.isEmpty()) {
                        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
                        int separators = 0;
                        for (int i = 0; i < text.length(); i++) {
                            char c = text.charAt(i);
                            if (c == '-' || c == '_') separators++;
                            else if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                                (c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf'))) valid = false;
                        }
                        valid &= bytes >= 2 && bytes <= 15 && separators <= 1 &&
                            text.charAt(0) != '-' && text.charAt(0) != '_' &&
                            text.charAt(text.length() - 1) != '-' && text.charAt(text.length() - 1) != '_';
                    }
                    if (numericMax >= 0) {
                        try { long value = Long.parseLong(text); valid = !text.isEmpty() && value >= 0 && value <= numericMax; }
                        catch (NumberFormatException e) { valid = false; }
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(valid);
                };
                input.addTextChangedListener(new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    public void onTextChanged(CharSequence s, int start, int before, int count) { validate.run(); }
                    public void afterTextChanged(Editable s) {}
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v ->
                    finishText(request, input.getText().toString(), true));
                validate.run();
                input.requestFocus();
                dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE |
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            });
            dialog.show();
        });
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            Log.i("D2RAndroid", "[android-memory] trimming idle Vulkan upload buffers level=" + level);
            trimGpuBuffers();
        }
    }

    @Override protected void onDestroy() {
        hostRunning = false;
        if (batteryReceiver != null) { unregisterReceiver(batteryReceiver); batteryReceiver = null; }
        if (thermalListener != null && Build.VERSION.SDK_INT >= 29) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                try { pm.removeThermalStatusListener(thermalListener); } catch (Throwable ignored) { }
            }
            thermalListener = null;
        }
        InputManager inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (inputManager != null) inputManager.unregisterInputDeviceListener(inputDeviceListener);
        if (touchControls != null) touchControls.destroy();
        if (debugPopup != null) debugPopup.dismiss();
        if (textDialog != null) finishText(textRequest, "", false);
        super.onDestroy();
    }
}
