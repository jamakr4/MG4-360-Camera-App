package com.drivehub.kamera.settings;

import com.drivehub.kamera.BuildConfig;
import com.drivehub.kamera.R;
import com.drivehub.kamera.ambient.AmbientBrightnessService;

import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.dashcam.DashcamSettingsController;
import com.drivehub.kamera.dashcam.RecordingService;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.dev.DevSettingsController;
import com.drivehub.kamera.ota.OtaController;
import com.drivehub.kamera.signal.SignalCameraSettingsController;
import com.drivehub.kamera.signal.SignalService;
import com.drivehub.kamera.signal.DigitalRearviewPolicy;
import com.drivehub.kamera.camera.IpkRoutePolicy;
import com.drivehub.kamera.settings.SegmentedControl;
import com.drivehub.kamera.ui.AppSystemBars;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.ViewCompat;

import java.io.File;

/**
 * Owns the settings dialog: inflates it, wires up all section controllers (signal cam,
 * dashcam, dev, OTA, appearance), and reacts to recording-status updates while the
 * dialog is on screen. MainActivity only knows show() and onRecordingStatusChanged().
 */
public final class SettingsDialogController {

    private static final int DEFAULT_TAB_INDEX = 1; // Settings
    private static final int DEV_TAB_INDEX = 7;
    private static final int DEV_STATUS_TAB_INDEX = 8;
    private static final int DEV_UNLOCK_TAPS = 5;
    private static final int EXPECTED_TOTAL_CAMERAS = 4;
    private static final int CAMERA_PROBE_MAX_INDEX = 18;
    private static final int[] EXPECTED_VIDEO_INDEXES = {14, 15, 16, 17};
    private static final long DEV_STATUS_REFRESH_INTERVAL_MS = 500L;
    private static volatile boolean sDevUnlockedForSession = false;

    private final MainActivity activity;
    private final SettingsAppearanceController appearance;
    private final OtaController ota;
    private final Runnable onSafetyWarningChanged;

    private final SignalCameraSettingsController signalCam;
    private final DashcamSettingsController dashcam;
    private final DevSettingsController dev = new DevSettingsController();

    private final Handler devStatusHandler = new Handler(Looper.getMainLooper());
    private final Runnable devStatusRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (views == null) return;
            RecordingService.PersistedStatus s = RecordingService.readPersistedStatus(UiPrefs.getPrefs(activity));
            refreshDevStatusSection(s.status, s.activeCameras, s.totalCameras, s.lastError);
            devStatusHandler.postDelayed(this, DEV_STATUS_REFRESH_INTERVAL_MS);
        }
    };

    private Dialog dialog;
    private Dialog oemDisableWarning;
    private Views views;

    public SettingsDialogController(
            MainActivity activity,
            SettingsAppearanceController appearance,
            OtaController ota,
            Runnable onSafetyWarningChanged
    ) {
        this.activity = activity;
        this.appearance = appearance;
        this.ota = ota;
        this.onSafetyWarningChanged = onSafetyWarningChanged;
        // Sub-controllers need the activity for permission requests / lifecycle hooks.
        this.signalCam = new SignalCameraSettingsController(activity);
        this.dashcam = new DashcamSettingsController(activity);
    }

    public boolean isOpen() {
        return dialog != null;
    }

    public void dismiss() {
        if (dialog != null) dialog.dismiss();
    }

    /**
     * Forwards a fresh recording-status snapshot into the dialog. No-op when closed.
     */
    public void onRecordingStatusChanged(String status, int activeCameras, int totalCameras, String lastError) {
        if (views == null) return;
        String text = RecordingService.formatStatusText(activity, status, activeCameras, totalCameras, lastError);
        if (views.tvDashcamRecordingStatus != null) {
            views.tvDashcamRecordingStatus.setText(text);
        }
        refreshDevStatusSection(status, activeCameras, totalCameras, lastError);
    }

    public void onDashcamUsbTreeSelected(Uri treeUri) {
        dashcam.onUsbTreeSelected(treeUri);
    }

    @SuppressWarnings("deprecation")
    public void show() {
        MainActivity.setSettingsDialogOpen(true);
        SignalService.requestRecheck();

        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_settings);
        // AppSystemBars lays the dialog out under the system bars, like MainActivity: without
        // this padding the SAIC top strip covered the first rows of the full-screen settings.
        View settingsRoot = ((android.view.ViewGroup) dialog.findViewById(android.R.id.content)).getChildAt(0);
        ViewCompat.setOnApplyWindowInsetsListener(settingsRoot, (v, insets) -> {
            androidx.core.graphics.Insets bars = AppSystemBars.contentInsets(insets,
                    UiPrefs.isStatusBarVisible(UiPrefs.getPrefs(activity)));
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }

        SharedPreferences prefs = UiPrefs.getPrefs(activity);
        views = bindViews(prefs);
        wireOemCameraControls();
        wireParkingSettings(prefs);
        wireSubControllers(prefs);
        wireRearviewDisplaySettings(prefs);
        wireAppearance(prefs);
        wireAmbientBrightness(prefs);
        wireDevLogControls();
        wireReverseCompanion(prefs);
        wireManoeuvreRecorder(prefs);
        wireManoeuvreReplay(prefs);
        wireDashcamAdvancedNavigation();
        wireTabs();
        wireDevUnlock();
        wireOta();

        views.dialogClose.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnDismissListener(d -> handleDismiss());

        // Render the dialog's status views with the current persisted state.
        RecordingService.PersistedStatus s = RecordingService.readPersistedStatus(prefs);
        onRecordingStatusChanged(s.status, s.activeCameras, s.totalCameras, s.lastError);

        makeSwitchRowsTappable(dialog.getWindow().getDecorView());
        AppSystemBars.showDialog(dialog);
        applyDialogWindowSize(dialog);
    }

    /** #164: the whole row toggles its switch, not only the switch itself. */
    static void makeSwitchRowsTappable(View view) {
        if (view instanceof Switch) {
            Switch toggle = (Switch) view;
            if (toggle.getParent() instanceof android.widget.LinearLayout) {
                android.widget.LinearLayout row = (android.widget.LinearLayout) toggle.getParent();
                if (row.getOrientation() == android.widget.LinearLayout.HORIZONTAL && !row.hasOnClickListeners())
                    row.setOnClickListener(v -> { if (toggle.isEnabled()) toggle.toggle(); });
            }
        } else if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                makeSwitchRowsTappable(group.getChildAt(i));
        }
    }

    private void wireAmbientBrightness(SharedPreferences prefs) {
        Switch toggle = dialog.findViewById(R.id.switchAmbientBrightness);
        toggle.setChecked(prefs.getBoolean(AmbientBrightnessService.ENABLED, false));
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            AmbientBrightnessService.setEnabled(prefs, enabled);
            if (enabled && !SignalService.isRunning()) SignalService.start(activity);
            if (enabled && activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,
                        android.Manifest.permission.ACCESS_FINE_LOCATION}, 167);
            }
        });
    }

    private void handleDismiss() {
        if (oemDisableWarning != null) oemDisableWarning.dismiss();
        MainActivity.setSettingsDialogOpen(false);
        devStatusHandler.removeCallbacks(devStatusRefreshRunnable);
        dashcam.onDismiss();
        views = null;
        dialog = null;
        appearance.applyMainUiIconColors();
        SignalService.requestRecheck();
    }

    private void applyDialogWindowSize(Dialog d) {
        Window w = d.getWindow();
        if (w == null) return;
        // Full app area: at arm's length nothing should be shrunk to fit a card (#164).
        w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- bind + wire

    private Views bindViews(SharedPreferences prefs) {
        Views v = new Views();
        v.swOverlay = dialog.findViewById(R.id.switchOverlayOnSignal);
        v.swLaneChangesOnly = dialog.findViewById(R.id.switchLaneChangesOnly);
        v.seekLaneChangeMinSpeed = dialog.findViewById(R.id.seekLaneChangeMinSpeed);
        v.etLaneChangeMinSpeedValue = dialog.findViewById(R.id.etLaneChangeMinSpeedValue);
        v.swDigitalRearview = dialog.findViewById(R.id.switchDigitalRearview);
        v.swRearviewTapToHide = dialog.findViewById(R.id.switchRearviewTapToHide);
        v.etRearviewTapToHideDurationSec = dialog.findViewById(R.id.etRearviewTapToHideDurationSec);
        v.swRotateToDrivingDirection = dialog.findViewById(R.id.switchOverlayRotateToDrivingDirection);
        v.swSignalCompact = dialog.findViewById(R.id.switchSignalCompact);
        v.seekSignalCompactLeft = dialog.findViewById(R.id.seekSignalCompactLeft);
        v.seekSignalCompactRight = dialog.findViewById(R.id.seekSignalCompactRight);
        v.etSignalCompactLeft = dialog.findViewById(R.id.etSignalCompactLeft);
        v.etSignalCompactRight = dialog.findViewById(R.id.etSignalCompactRight);
        v.swDashcamEnabled = dialog.findViewById(R.id.switchDashcamEnabled);
        v.swSafetyWarning = dialog.findViewById(R.id.switchSafetyWarning);
        v.swParkingHighlightMissingAreas = dialog.findViewById(R.id.switchParkingHighlightMissingAreas);
        v.swShowStatusBar = dialog.findViewById(R.id.switchShowStatusBar);
        v.swRhdMode = dialog.findViewById(R.id.switchRhdMode);
        v.swSmoothEntry = dialog.findViewById(R.id.switchSmoothEntry);
        v.swLockTileResizing = dialog.findViewById(R.id.switchLockTileResizing);
        v.swLockTileMoving = dialog.findViewById(R.id.switchLockTileMoving);
        v.swOemAvmCoexist = dialog.findViewById(R.id.switchOemAvmCoexist);
        v.swAllowBetaUpdates = dialog.findViewById(R.id.switchAllowBetaUpdates);
        v.seekOverlayHideDelay = dialog.findViewById(R.id.seekOverlayHideDelay);
        v.etOverlayHideDelayValue = dialog.findViewById(R.id.etOverlayHideDelayValue);
        v.seekOverlayMinShow = dialog.findViewById(R.id.seekOverlayMinShow);
        v.etOverlayMinShowValue = dialog.findViewById(R.id.etOverlayMinShowValue);
        v.swSignalTapToHide = dialog.findViewById(R.id.switchSignalTapToHide);
        v.etSignalTapToHideDurationSec = dialog.findViewById(R.id.etSignalTapToHideDurationSec);
        v.etDashcamFps = dialog.findViewById(R.id.etDashcamFps);
        v.etDashcamSignature = dialog.findViewById(R.id.etDashcamSignature);
        v.sectionDashcamMain = dialog.findViewById(R.id.sectionDashcamMain);
        v.sectionDashcamAdvanced = dialog.findViewById(R.id.sectionDashcamAdvanced);
        v.btnDashcamAdvanced = dialog.findViewById(R.id.btnDashcamAdvanced);
        v.btnDashcamAdvancedBack = dialog.findViewById(R.id.btnDashcamAdvancedBack);
        v.swDashcamShowSpeed = dialog.findViewById(R.id.switchDashcamShowSpeed);
        v.tvDashcamCameraDropdown = dialog.findViewById(R.id.tvDashcamCameraDropdown);
        v.layoutDashcamCameraDropdown = dialog.findViewById(R.id.layoutDashcamCameraDropdown);
        v.swDashcamCameraFront = dialog.findViewById(R.id.switchDashcamCameraFront);
        v.swDashcamCameraRight = dialog.findViewById(R.id.switchDashcamCameraRight);
        v.swDashcamCameraLeft = dialog.findViewById(R.id.switchDashcamCameraLeft);
        v.swDashcamCameraRear = dialog.findViewById(R.id.switchDashcamCameraRear);
        v.swDashcamTestRecordEnabled = dialog.findViewById(R.id.switchDashcamTestRecordEnabled);
        v.etDashcamTestRecordDuration = dialog.findViewById(R.id.etDashcamTestRecordDuration);
        v.segDashcamStorageTarget = dialog.findViewById(R.id.segDashcamStorageTarget);
        v.tvDashcamStorageStatus = dialog.findViewById(R.id.tvDashcamStorageStatus);
        v.tvDashcamStorageActivePath = dialog.findViewById(R.id.tvDashcamStorageActivePath);
        v.btnDashcamStorageSelectUsb = dialog.findViewById(R.id.btnDashcamStorageSelectUsb);
        v.btnDashcamStorageEjectUsb = dialog.findViewById(R.id.btnDashcamStorageEjectUsb);
        v.tvDashcamStorageInternalWarning = dialog.findViewById(R.id.tvDashcamStorageInternalWarning);
        v.etDashcamUsbClipCount = dialog.findViewById(R.id.etDashcamUsbClipCount);
        v.etDashcamUsbEventDirs = dialog.findViewById(R.id.etDashcamUsbEventDirs);
        v.swBannerEvent = dialog.findViewById(R.id.switchBannerEvent);
        v.segBannerEventSize = dialog.findViewById(R.id.segBannerEventSize);
        v.seekBannerEventVolume = dialog.findViewById(R.id.seekBannerEventVolume);
        v.tvBannerEventVolumeValue = dialog.findViewById(R.id.tvBannerEventVolumeValue);
        v.btnBannerEventTest = dialog.findViewById(R.id.btnBannerEventTest);
        v.swBannerPauseResume = dialog.findViewById(R.id.switchBannerPauseResume);
        v.segBannerPauseResumeSize = dialog.findViewById(R.id.segBannerPauseResumeSize);
        v.seekBannerPauseResumeVolume = dialog.findViewById(R.id.seekBannerPauseResumeVolume);
        v.tvBannerPauseResumeVolumeValue = dialog.findViewById(R.id.tvBannerPauseResumeVolumeValue);
        v.btnBannerPauseResumeTest = dialog.findViewById(R.id.btnBannerPauseResumeTest);
        v.swBannerErrorRecovered = dialog.findViewById(R.id.switchBannerErrorRecovered);
        v.segBannerErrorRecoveredSize = dialog.findViewById(R.id.segBannerErrorRecoveredSize);
        v.seekBannerErrorRecoveredVolume = dialog.findViewById(R.id.seekBannerErrorRecoveredVolume);
        v.tvBannerErrorRecoveredVolumeValue = dialog.findViewById(R.id.tvBannerErrorRecoveredVolumeValue);
        v.btnBannerErrorRecoveredTest = dialog.findViewById(R.id.btnBannerErrorRecoveredTest);
        v.tvDashcamRecordingStatus = dialog.findViewById(R.id.tvDashcamRecordingStatus);
        v.swDevPerformanceOverlay = dialog.findViewById(R.id.switchDevPerformanceOverlay);
        v.swDevSignalPolling = dialog.findViewById(R.id.switchDevSignalPolling);
        v.etDevDefaultPollMs = dialog.findViewById(R.id.etDevDefaultPollMs);
        v.etDevSignalOffPollMs = dialog.findViewById(R.id.etDevSignalOffPollMs);
        v.etDevOemAvmMaxSpeedKmh = dialog.findViewById(R.id.etDevOemAvmMaxSpeedKmh);
        v.seekDevOverlayTopInsetPx = dialog.findViewById(R.id.seekDevOverlayTopInsetPx);
        v.etDevOverlayTopInsetPx = dialog.findViewById(R.id.etDevOverlayTopInsetPx);
        v.etDevDashcamRetentionClipCount = dialog.findViewById(R.id.etDevDashcamRetentionClipCount);
        v.etDevDashcamMaxEventDirs = dialog.findViewById(R.id.etDevDashcamMaxEventDirs);
        v.etDevDashcamRecordsPath = dialog.findViewById(R.id.etDevDashcamRecordsPath);
        v.tvDevDashcamRecordsPath = dialog.findViewById(R.id.tvDevDashcamRecordsPath);
        v.btnDevDashcamBrowseFolder = dialog.findViewById(R.id.btnDevDashcamBrowseFolder);
        v.btnDevOemCaptures = dialog.findViewById(R.id.btnDevOemCaptures);
        v.seekDashcamStatusIconX = dialog.findViewById(R.id.seekDashcamStatusIconX);
        v.seekDashcamStatusIconY = dialog.findViewById(R.id.seekDashcamStatusIconY);
        v.swDashcamStatusIcon = dialog.findViewById(R.id.switchDashcamStatusIcon);
        v.btnDevResetDefaults = dialog.findViewById(R.id.btnDevResetDefaults);
        v.seekCorner = dialog.findViewById(R.id.seekCornerRadius);
        v.etCorner = dialog.findViewById(R.id.etCornerRadius);
        v.dialogClose = dialog.findViewById(R.id.btnClose);
        v.tabUpdate = dialog.findViewById(R.id.tabUpdate);
        v.tabSettings = dialog.findViewById(R.id.tabSettings);
        v.tabParking = dialog.findViewById(R.id.tabParking);
        v.tabSignalCamera = dialog.findViewById(R.id.tabSignalCamera);
        v.tabDigitalRearview = dialog.findViewById(R.id.tabDigitalRearview);
        v.tabDashcam = dialog.findViewById(R.id.tabDashcam);
        v.tabCredits = dialog.findViewById(R.id.tabCredits);
        v.tabDev = dialog.findViewById(R.id.tabDev);
        v.tabDevStatus = dialog.findViewById(R.id.tabDevStatus);
        v.settingsTabs = new TextView[]{
                v.tabUpdate, v.tabSettings, v.tabParking, v.tabSignalCamera, v.tabDigitalRearview, v.tabDashcam,
                v.tabCredits, v.tabDev, v.tabDevStatus
        };
        v.sectionUpdate = dialog.findViewById(R.id.sectionUpdate);
        v.sectionSettings = dialog.findViewById(R.id.sectionSettings);
        v.sectionParking = dialog.findViewById(R.id.sectionParking);
        v.sectionSignalCamera = dialog.findViewById(R.id.sectionSignalCamera);
        v.sectionDigitalRearview = dialog.findViewById(R.id.sectionDigitalRearview);
        v.sectionDashcam = dialog.findViewById(R.id.sectionDashcam);
        v.sectionCredits = dialog.findViewById(R.id.sectionCredits);
        v.sectionDev = dialog.findViewById(R.id.sectionDev);
        v.sectionDevStatus = dialog.findViewById(R.id.sectionDevStatus);
        v.settingsSections = new View[]{
                v.sectionUpdate, v.sectionSettings, v.sectionParking, v.sectionSignalCamera, v.sectionDigitalRearview, v.sectionDashcam,
                v.sectionCredits, v.sectionDev, v.sectionDevStatus
        };
        v.accentRow = dialog.findViewById(R.id.rowAccentColor);
        v.accentPreview = dialog.findViewById(R.id.viewAccentPreview);
        v.etAccentColor = dialog.findViewById(R.id.etAccentColor);
        v.btnDevStatusLogClear = dialog.findViewById(R.id.btnDevStatusLogClear);
        v.tvVersion = dialog.findViewById(R.id.tvDialogVersion);
        v.tvBeta = dialog.findViewById(R.id.tvDialogVersionBeta);
        v.tvDevStatusSignalService = dialog.findViewById(R.id.tvDevStatusSignalService);
        v.tvDevStatusRecordingService = dialog.findViewById(R.id.tvDevStatusRecordingService);
        v.tvDevStatusTurnLamp = dialog.findViewById(R.id.tvDevStatusTurnLamp);
        v.tvDevStatusHazardLights = dialog.findViewById(R.id.tvDevStatusHazardLights);
        v.tvDevStatusDashcamEnabled = dialog.findViewById(R.id.tvDevStatusDashcamEnabled);
        v.tvDevStatusRecordingState = dialog.findViewById(R.id.tvDevStatusRecordingState);
        v.tvDevStatusLastError = dialog.findViewById(R.id.tvDevStatusLastError);
        v.tvDevStatusAvailableCameras = dialog.findViewById(R.id.tvDevStatusAvailableCameras);
        v.tvDevStatusCameraProbe = dialog.findViewById(R.id.tvDevStatusCameraProbe);
        v.tvDevStatusStorageWritable = dialog.findViewById(R.id.tvDevStatusStorageWritable);
        v.tvDevStatusRecordsPath = dialog.findViewById(R.id.tvDevStatusRecordsPath);
        v.tvDevStatusEventLog = dialog.findViewById(R.id.tvDevStatusEventLog);
        v.contentScroll = dialog.findViewById(R.id.settingsContentScroll);

        v.swShowStatusBar.setChecked(UiPrefs.isStatusBarVisible(prefs));
        v.swShowStatusBar.setOnCheckedChangeListener((btn, checked) -> {
            UiPrefs.setStatusBarVisible(prefs, checked);
            AppSystemBars.apply(activity.getWindow());
            AppSystemBars.apply(dialog.getWindow());
        });
        v.swSafetyWarning.setChecked(UiPrefs.isSafetyWarningEnabled(prefs));
        v.swSafetyWarning.setOnCheckedChangeListener((btn, checked) -> {
            UiPrefs.setSafetyWarningEnabled(prefs, checked);
            onSafetyWarningChanged.run();
        });
        v.swRhdMode.setChecked(UiPrefs.isRhdModeEnabled(prefs));
        v.swRhdMode.setOnCheckedChangeListener((btn, checked) ->
                UiPrefs.setRhdModeEnabled(prefs, checked));
        if (v.swSmoothEntry != null) {
            v.swSmoothEntry.setChecked(UiPrefs.isSmoothEntryEnabled(prefs));
            v.swSmoothEntry.setOnCheckedChangeListener((btn, checked) ->
                    UiPrefs.setSmoothEntryEnabled(prefs, checked));
        }
        if (v.swLockTileResizing != null) {
            v.swLockTileResizing.setChecked(UiPrefs.isOverlayResizeLocked(prefs));
            v.swLockTileResizing.setOnCheckedChangeListener((btn, checked) ->
                    UiPrefs.setOverlayResizeLocked(prefs, checked));
        }
        if (v.swLockTileMoving != null) {
            v.swLockTileMoving.setChecked(UiPrefs.isOverlayMoveLocked(prefs));
            v.swLockTileMoving.setOnCheckedChangeListener((btn, checked) ->
                    UiPrefs.setOverlayMoveLocked(prefs, checked));
        }
        if (v.swOemAvmCoexist != null) {
            v.swOemAvmCoexist.setChecked(UiPrefs.isOemAvmCoexistEnabled(prefs));
            v.swOemAvmCoexist.setOnCheckedChangeListener((btn, checked) -> {
                // Initial binding and confirmed/programmatic updates need no confirmation.
                if (checked == UiPrefs.isOemAvmCoexistEnabled(prefs)) return;
                if (checked) {
                    UiPrefs.setOemAvmCoexistEnabled(prefs, true);
                } else {
                    // Keep OEM access enabled until the user explicitly confirms.
                    btn.setChecked(true);
                    showOemDisableWarning(prefs);
                }
            });
        }
        return v;
    }

    private void showOemDisableWarning(SharedPreferences prefs) {
        if (oemDisableWarning != null) return;
        Dialog warning = new Dialog(activity);
        warning.requestWindowFeature(Window.FEATURE_NO_TITLE);
        warning.setContentView(R.layout.dialog_oem_camera_warning);
        Window window = warning.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        TextView message = warning.findViewById(R.id.tvOemDisableWarningMessage);
        message.setText(activity.getString(R.string.settings_oem_disable_warning_message,
                activity.getString(R.string.parking_oem_restore)));
        warning.findViewById(R.id.btnOemDisableCancel).setOnClickListener(view -> warning.dismiss());
        Button confirm = warning.findViewById(R.id.btnOemDisableConfirm);
        int accent = UiPrefs.getAccentColorInt(prefs);
        confirm.setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent));
        confirm.setTextColor(UiPrefs.isLightColor(accent) ? 0xFF111111 : Color.WHITE);
        confirm.setOnClickListener(view -> {
            // The preference changes before the switch, so its listener does not warn again.
            UiPrefs.setOemAvmCoexistEnabled(prefs, false);
            if (views != null) views.swOemAvmCoexist.setChecked(false);
            warning.dismiss();
        });
        warning.setOnDismissListener(dismissed -> oemDisableWarning = null);
        oemDisableWarning = warning;
        AppSystemBars.showDialog(warning);
        if (window != null) {
            float density = activity.getResources().getDisplayMetrics().density;
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min((int) (600 * density), screenWidth - (int) (48 * density));
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private void wireOemCameraControls() {
        dialog.findViewById(R.id.btnSettingsRestoreOem).setOnClickListener(view -> {
            TextView status = dialog.findViewById(R.id.tvSettingsRestoreOemStatus);
            status.setText(R.string.settings_oem_restore_running);
            status.setVisibility(View.VISIBLE);
            // Keep the button enabled, including when Allow OEM was already on.
            SignalService.restoreOemCamera(activity, restored -> {
                if (!status.isAttachedToWindow()) return;
                status.setText(restored ? R.string.settings_oem_restore_success : R.string.settings_oem_restore_failed);
            });
            if (views.swOemAvmCoexist != null) views.swOemAvmCoexist.setChecked(true);
        });
        dialog.findViewById(R.id.btnDevSaveOemDiagnostic).setOnClickListener(view -> {
            view.setEnabled(false);
            new Thread(() -> {
                String result;
                try { result=com.drivehub.kamera.signal.OemTakeoverManager.exportDiagnostic(activity).getAbsolutePath(); }
                catch(Exception error){ result=error.getClass().getSimpleName()+": "+error.getMessage(); }
                String message=result;
                activity.runOnUiThread(() -> {
                    view.setEnabled(true);
                    if(activity.isFinishing()||activity.isDestroyed())return;
                    new androidx.appcompat.app.AlertDialog.Builder(activity)
                            .setTitle(R.string.parking_oem_save_diagnostic).setMessage(message)
                            .setPositiveButton(android.R.string.ok,null).show();
                });
            },"OEM-diagnostic-export").start();
        });
        dialog.findViewById(R.id.btnDevCopyOemDiagnostic).setOnClickListener(view -> {
            new Thread(() -> {
                String text = com.drivehub.kamera.signal.OemTakeoverManager.diagnosticText(activity);
                activity.runOnUiThread(() -> {
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                            activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("OEM camera diagnostics", text));
                        android.widget.Toast.makeText(activity, R.string.parking_oem_diagnostic_copied,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
            }, "OEM-diagnostic-copy").start();
        });
    }

    private void wireParkingSettings(SharedPreferences prefs) {
        ParkingAutomationSettings.bind(dialog, prefs);
        TowModeSettings.bind(dialog, prefs);
        GuidelineSettings.bind(dialog,prefs);
        Switch blackBox = dialog.findViewById(R.id.switchParkingBirdseyeBlackBox);
        blackBox.setChecked(UiPrefs.isBirdseyeBlackBoxEnabled(prefs));
        blackBox.setOnCheckedChangeListener((button, enabled) -> UiPrefs.setBirdseyeBlackBoxEnabled(prefs, enabled));
        SegmentedControl sideCorrection=dialog.findViewById(R.id.segParkingSideCorrection);
        sideCorrection.check(UiPrefs.isParkingSideCorrectionEnabled(prefs)?R.id.segParkingSideStraight:R.id.segParkingSideNone);
        sideCorrection.getChildAt(0).setContentDescription(activity.getString(R.string.settings_parking_side_correction)+": "+activity.getString(R.string.settings_parking_alignment_none));
        sideCorrection.getChildAt(1).setContentDescription(activity.getString(R.string.settings_parking_side_correction)+": "+activity.getString(R.string.settings_parking_alignment_straight));
        sideCorrection.addOnButtonCheckedListener((group,id,checked)->{
            if(checked)UiPrefs.setParkingSideCorrectionEnabled(prefs,id==R.id.segParkingSideStraight);
        });
        wireWheelMode(prefs,true,R.id.segParkingFrontWheelAlignment,R.string.settings_parking_front_axle);
        wireWheelMode(prefs,false,R.id.segParkingRearWheelAlignment,R.string.settings_parking_rear_axle);
        views.swParkingHighlightMissingAreas.setChecked(UiPrefs.isParkingHighlightMissingAreasEnabled(prefs));
        views.swParkingHighlightMissingAreas.setOnCheckedChangeListener((button, enabled) ->
                UiPrefs.setParkingHighlightMissingAreasEnabled(prefs, enabled));
        View row = dialog.findViewById(R.id.rowParkingWheelAlignment);
        View options = dialog.findViewById(R.id.parkingWheelAlignmentOptions);
        View chevron = dialog.findViewById(R.id.ivParkingWheelAlignmentChevron);
        ViewCompat.setStateDescription(row, activity.getString(R.string.settings_options_collapsed));
        row.setOnClickListener(v -> {
            boolean expanded = options.getVisibility() != View.VISIBLE;
            options.setVisibility(expanded ? View.VISIBLE : View.GONE);
            chevron.setRotation(expanded ? 180 : 0);
            ViewCompat.setStateDescription(row, activity.getString(expanded
                    ? R.string.settings_options_expanded : R.string.settings_options_collapsed));
        });
    }

    private void wireWheelMode(SharedPreferences prefs,boolean front,int groupId,int axleLabel){
        SegmentedControl group=dialog.findViewById(groupId);
        com.drivehub.kamera.side.WheelAlignmentMode[] modes=com.drivehub.kamera.side.WheelAlignmentMode.values();
        group.check(group.getChildAt(UiPrefs.getParkingWheelMode(prefs,front).code).getId());
        for(int i=0;i<modes.length;i++)group.getChildAt(i).setContentDescription(activity.getString(axleLabel)+": "+modes[i].id);
        group.addOnButtonCheckedListener((control,id,checked)->{
            if(checked)for(int i=0;i<modes.length;i++)if(control.getChildAt(i).getId()==id){UiPrefs.setParkingWheelMode(prefs,front,modes[i]);break;}
        });
    }

    private void wireRearviewDisplaySettings(SharedPreferences prefs) {
        SegmentedControl target = dialog.findViewById(R.id.segRearviewDisplayTarget);
        SegmentedControl screen = dialog.findViewById(R.id.segRearviewIpkScreen);
        SegmentedControl view = dialog.findViewById(R.id.segRearviewIpkView);
        view.check(UiPrefs.isDigitalRearviewIpkNormal(prefs)?R.id.segRearviewIpkNormal:R.id.segRearviewIpkWide);
        view.addOnButtonCheckedListener((group,id,checked)->{
            if(checked)UiPrefs.setDigitalRearviewIpkNormal(prefs,id==R.id.segRearviewIpkNormal);
        });
        View ipkOptions = dialog.findViewById(R.id.rearviewIpkOptions);
        View tapOptions = dialog.findViewById(R.id.rearviewTapToHideOptions);
        int initialTarget = UiPrefs.getDigitalRearviewDisplayTarget(prefs);
        target.check(target.getChildAt(initialTarget).getId());
        screen.check(UiPrefs.getDigitalRearviewIpkScreen(prefs) == IpkRoutePolicy.MEDIA
                ? R.id.segRearviewIpkMedia : R.id.segRearviewIpkNavigation);
        ipkOptions.setVisibility(DigitalRearviewPolicy.usesIpk(initialTarget) ? View.VISIBLE : View.GONE);
        tapOptions.setVisibility(DigitalRearviewPolicy.usesInfotainment(initialTarget) ? View.VISIBLE : View.GONE);
        target.addOnButtonCheckedListener((group, id, checked) -> {
            if (!checked) return;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (group.getChildAt(i).getId() != id) continue;
                UiPrefs.setDigitalRearviewDisplayTarget(prefs, i);
                ipkOptions.setVisibility(DigitalRearviewPolicy.usesIpk(i) ? View.VISIBLE : View.GONE);
                tapOptions.setVisibility(DigitalRearviewPolicy.usesInfotainment(i) ? View.VISIBLE : View.GONE);
                break;
            }
        });
        screen.addOnButtonCheckedListener((group, id, checked) -> {
            if (checked) UiPrefs.setDigitalRearviewIpkScreen(prefs,
                    id == R.id.segRearviewIpkMedia ? IpkRoutePolicy.MEDIA : IpkRoutePolicy.NAVIGATION);
        });
    }

    private void wireSubControllers(SharedPreferences prefs) {
        signalCam.bind(
                prefs,
                views.swOverlay,
                views.swLaneChangesOnly,
                views.seekLaneChangeMinSpeed,
                views.etLaneChangeMinSpeedValue,
                views.swDigitalRearview,
                views.swRearviewTapToHide,
                views.etRearviewTapToHideDurationSec,
                views.swSignalTapToHide,
                views.etSignalTapToHideDurationSec,
                views.swRotateToDrivingDirection,
                views.swSignalCompact,
                views.seekSignalCompactLeft,
                views.seekSignalCompactRight,
                views.etSignalCompactLeft,
                views.etSignalCompactRight,
                views.seekOverlayHideDelay,
                views.etOverlayHideDelayValue,
                views.seekOverlayMinShow,
                views.etOverlayMinShowValue
        );
        dashcam.bind(
                prefs,
                views.swDashcamEnabled,
                views.etDashcamFps,
                views.etDashcamSignature,
                views.swDashcamShowSpeed,
                views.tvDashcamCameraDropdown,
                views.layoutDashcamCameraDropdown,
                views.swDashcamCameraFront,
                views.swDashcamCameraRight,
                views.swDashcamCameraLeft,
                views.swDashcamCameraRear,
                views.swDashcamTestRecordEnabled,
                views.etDashcamTestRecordDuration,
                new DashcamSettingsController.StorageViews(
                        views.segDashcamStorageTarget,
                        views.tvDashcamStorageStatus,
                        views.tvDashcamStorageActivePath,
                        views.btnDashcamStorageSelectUsb,
                        views.btnDashcamStorageEjectUsb,
                        views.tvDashcamStorageInternalWarning,
                        views.etDashcamUsbClipCount,
                        views.etDashcamUsbEventDirs),
                new DashcamSettingsController.BannerGroupViews(
                        views.swBannerEvent,
                        views.segBannerEventSize,
                        views.seekBannerEventVolume,
                        views.tvBannerEventVolumeValue,
                        views.btnBannerEventTest),
                new DashcamSettingsController.BannerGroupViews(
                        views.swBannerPauseResume,
                        views.segBannerPauseResumeSize,
                        views.seekBannerPauseResumeVolume,
                        views.tvBannerPauseResumeVolumeValue,
                        views.btnBannerPauseResumeTest),
                new DashcamSettingsController.BannerGroupViews(
                        views.swBannerErrorRecovered,
                        views.segBannerErrorRecoveredSize,
                        views.seekBannerErrorRecoveredVolume,
                        views.tvBannerErrorRecoveredVolumeValue,
                        views.btnBannerErrorRecoveredTest)
        );
        dashcam.bindSurveillance(dialog);
        dev.bind(
                prefs,
                views.swDevPerformanceOverlay,
                views.swDevSignalPolling,
                views.seekDevOverlayTopInsetPx,
                views.etDevOverlayTopInsetPx,
                views.etDevDefaultPollMs,
                views.etDevSignalOffPollMs,
                views.etDevOemAvmMaxSpeedKmh,
                views.etDevDashcamRetentionClipCount,
                views.etDevDashcamMaxEventDirs,
                views.etDevDashcamRecordsPath,
                views.tvDevDashcamRecordsPath,
                views.btnDevDashcamBrowseFolder,
                views.btnDevResetDefaults
        );
        dev.bindParkingWheelAngles(prefs,
                dialog.findViewById(R.id.etDevParkingFrontWheelAngle),
                dialog.findViewById(R.id.btnDevParkingFrontWheelAngleReset),
                dialog.findViewById(R.id.etDevParkingRearWheelAngle),
                dialog.findViewById(R.id.btnDevParkingRearWheelAngleReset));
        com.drivehub.kamera.dev.CameraSnapshotExporter.bind(activity,dialog.findViewById(R.id.btnDevCameraSnapshots));
        dev.bindThreeDDiagnostics(activity,dialog.findViewById(R.id.tvDevThreeDDiagnostics));
        views.btnDevOemCaptures.setOnClickListener(v -> com.drivehub.kamera.dev.OemCapturesDialog.show(activity));
    }

    private void wireAppearance(SharedPreferences prefs) {
        appearance.bindSettingsAppearance(
                prefs,
                new Switch[]{
                        views.swOverlay,
                        views.swLaneChangesOnly,
                        views.swDigitalRearview,
                        views.swRearviewTapToHide,
                        views.swSignalTapToHide,
                        views.swRotateToDrivingDirection,
                        views.swSignalCompact,
                        views.swDashcamEnabled,
                        views.swDashcamStatusIcon,
                        views.swDashcamShowSpeed,
                        views.swDashcamCameraFront,
                        views.swDashcamCameraRight,
                        views.swDashcamCameraLeft,
                        views.swDashcamCameraRear,
                        views.swDashcamTestRecordEnabled,
                        views.swOemAvmCoexist,
                        views.swBannerEvent,
                        views.swBannerPauseResume,
                        views.swBannerErrorRecovered,
                        views.swSafetyWarning,
                        views.swParkingHighlightMissingAreas,
                        dialog.findViewById(R.id.switchParkingBirdseyeBlackBox),
                        dialog.findViewById(R.id.switchParkingAutoClose),
                        dialog.findViewById(R.id.switchParkingAutoOpenDrive),
                        dialog.findViewById(R.id.switchParkingAutoCloseOnPark),
                        dialog.findViewById(R.id.switchParkingReverseForeground),
                        dialog.findViewById(R.id.switchGuidelineSpeedLimit),
                        dialog.findViewById(R.id.switchAmbientBrightness),
                        views.swShowStatusBar,
                        views.swRhdMode,
                        views.swSmoothEntry,
                        views.swLockTileResizing,
                        views.swLockTileMoving,
                        views.swDevPerformanceOverlay,
                        views.swDevSignalPolling,
                        views.swAllowBetaUpdates
                },
                new SeekBar[]{
                        views.seekDashcamStatusIconX,
                        views.seekDashcamStatusIconY,
                        views.seekCorner,
                        views.seekSignalCompactLeft,
                        views.seekSignalCompactRight,
                        views.seekLaneChangeMinSpeed,
                        views.seekOverlayHideDelay,
                        views.seekOverlayMinShow,
                        views.seekBannerEventVolume,
                        views.seekBannerPauseResumeVolume,
                        views.seekBannerErrorRecoveredVolume
                },
                views.seekCorner,
                views.etCorner,
                views.accentRow,
                views.accentPreview,
                views.etAccentColor,
                views.tabUpdate,
                views.tabSettings,
                views.tabParking,
                views.tabSignalCamera,
                views.tabDigitalRearview,
                views.tabDashcam,
                views.tabCredits,
                views.tabDev,
                views.tabDevStatus
        );
    }

    private void wireManoeuvreRecorder(SharedPreferences prefs) {
        Switch toggle = dialog.findViewById(R.id.switchDevManoeuvreRecorder);
        if (toggle == null) return;
        toggle.setChecked(UiPrefs.isDevManoeuvreRecorderEnabled(prefs));
        // SignalService listens to this key and starts or stops the recorder.
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            prefs.edit().putBoolean(UiPrefs.KEY_DEV_MANOEUVRE_RECORDER, enabled).apply();
            if (enabled && !SignalService.isRunning()) SignalService.start(activity);
        });
    }

    private void wireReverseCompanion(SharedPreferences prefs) {
        Switch toggle = dialog.findViewById(R.id.switchParkingReverseCompanion);
        if (toggle != null) {
            toggle.setChecked(UiPrefs.isReverseCompanionEnabled(prefs));
            // SignalService listens to this key and shows the companion on the next R with Allow OEM.
            toggle.setOnCheckedChangeListener((button, enabled) ->
                    prefs.edit().putBoolean(UiPrefs.KEY_REVERSE_COMPANION, enabled).apply());
        }
        Switch guided = dialog.findViewById(R.id.switchDevGuidedParking);
        if (guided != null) {
            guided.setChecked(UiPrefs.isDevGuidedParkingEnabled(prefs));
            guided.setOnCheckedChangeListener((button, enabled) ->
                    prefs.edit().putBoolean(UiPrefs.KEY_DEV_GUIDED_PARKING, enabled).apply());
        }
        Switch voice = dialog.findViewById(R.id.switchParkingGuideVoice);
        if (voice != null) {
            voice.setChecked(UiPrefs.isGuideVoiceEnabled(prefs));
            voice.setOnCheckedChangeListener((button, enabled) ->
                    prefs.edit().putBoolean(UiPrefs.KEY_GUIDE_VOICE, enabled).apply());
        }
        Switch aids = dialog.findViewById(R.id.switchDevReversingAids);
        if (aids != null) {
            aids.setChecked(UiPrefs.isDevReversingAidsEnabled(prefs));
            aids.setOnCheckedChangeListener((button, enabled) ->
                    prefs.edit().putBoolean(UiPrefs.KEY_DEV_REVERSING_AIDS, enabled).apply());
        }
        Switch cluster = dialog.findViewById(R.id.switchDevReverseCompanionCluster);
        if (cluster == null) return;
        cluster.setChecked(UiPrefs.isDevReverseCompanionOnCluster(prefs));
        cluster.setOnCheckedChangeListener((button, enabled) ->
                prefs.edit().putBoolean(UiPrefs.KEY_DEV_REVERSE_COMPANION_CLUSTER, enabled).apply());
    }

    private void wireManoeuvreReplay(SharedPreferences prefs) {
        Switch toggle = dialog.findViewById(R.id.switchDevManoeuvreReplay);
        if (toggle == null) return;
        toggle.setChecked(UiPrefs.isDevManoeuvreReplayEnabled(prefs));
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            prefs.edit().putBoolean(UiPrefs.KEY_DEV_MANOEUVRE_REPLAY, enabled).apply();
            if (enabled && !SignalService.isRunning()) SignalService.start(activity);
        });
    }

    private void wireDevLogControls() {
        if (views.btnDevStatusLogClear == null) return;
        views.btnDevStatusLogClear.setOnClickListener(v -> {
            DevRuntimeLog.clear();
            DevRuntimeLog.add("UI", "Dev runtime log cleared");
            if (views.tvDevStatusEventLog != null) {
                views.tvDevStatusEventLog.setText(DevRuntimeLog.snapshot());
                TextView pdc=dialog.findViewById(R.id.tvDevStatusPdc);
                if(pdc!=null)pdc.setText(com.drivehub.kamera.parking.PdcReader.diagnostic()+"\n\nManoeuvre recorder: "+com.drivehub.kamera.parking.ManoeuvreRecorder.status()+"\nReplay: "+com.drivehub.kamera.parking.ManoeuvreReplay.source()+"; odometry "+com.drivehub.kamera.parking.ManoeuvreRecorder.odometry().summary());
                refreshSteeringStatus();
            }
        });
    }

    private void wireDashcamAdvancedNavigation() {
        showDashcamMainContent(false);
        if (views.btnDashcamAdvanced != null) {
            views.btnDashcamAdvanced.setOnClickListener(v -> showDashcamAdvancedContent());
        }
        if (views.btnDashcamAdvancedBack != null) {
            views.btnDashcamAdvancedBack.setOnClickListener(v -> showDashcamMainContent(true));
        }
    }

    private void showDashcamAdvancedContent() {
        if (views.sectionDashcamMain != null) {
            views.sectionDashcamMain.setVisibility(View.GONE);
        }
        if (views.sectionDashcamAdvanced != null) {
            views.sectionDashcamAdvanced.setVisibility(View.VISIBLE);
        }
        scrollContentToTop();
    }

    private void showDashcamMainContent(boolean scrollToTop) {
        if (views.sectionDashcamMain != null) {
            views.sectionDashcamMain.setVisibility(View.VISIBLE);
        }
        if (views.sectionDashcamAdvanced != null) {
            views.sectionDashcamAdvanced.setVisibility(View.GONE);
        }
        if (scrollToTop) {
            scrollContentToTop();
        }
    }

    private void scrollContentToTop() {
        ScrollView scroll = views.contentScroll;
        if (scroll == null) return;
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    private void wireTabs() {
        switchTab(DEFAULT_TAB_INDEX);
        for (int i = 0; i < views.settingsTabs.length; i++) {
            final int tabIndex = i;
            TextView tab = views.settingsTabs[i];
            if (tab == null) continue;
            tab.setOnClickListener(v -> switchTab(tabIndex));
        }
    }

    private void switchTab(int activeIndex) {
        showDashcamMainContent(false);
        for (int i = 0; i < views.settingsSections.length; i++) {
            if (views.settingsSections[i] != null) {
                views.settingsSections[i].setVisibility(i == activeIndex ? View.VISIBLE : View.GONE);
            }
        }
        for (int i = 0; i < views.settingsTabs.length; i++) {
            if (views.settingsTabs[i] != null) {
                appearance.styleSettingsTab(views.settingsTabs[i], i == activeIndex);
            }
        }
        appearance.reapplyForActiveTab(activeIndex);
        // Dev status tab shows live updates (turn lamp, dashcam enabled, ...) — poll
        // periodically; otherwise the display freezes at the state when the dialog opened.
        devStatusHandler.removeCallbacks(devStatusRefreshRunnable);
        if (activeIndex == DEV_STATUS_TAB_INDEX) {
            devStatusHandler.post(devStatusRefreshRunnable);
        }
        scrollContentToTop();
    }

    private void wireDevUnlock() {
        final int[] devTapCount = {0};
        try {
            String version = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
            views.tvVersion.setText(activity.getString(R.string.settings_version_format, version));
        } catch (Exception ignored) {
            views.tvVersion.setText(R.string.settings_version_unknown);
        }
        views.tvBeta.setVisibility(BuildConfig.IS_BETA ? View.VISIBLE : View.GONE);
        applyDevTabVisibility();
        View.OnClickListener unlockDevListener = v -> {
            if (sDevUnlockedForSession) return;
            devTapCount[0]++;
            if (devTapCount[0] < DEV_UNLOCK_TAPS) return;
            sDevUnlockedForSession = true;
            applyDevTabVisibility();
            switchTab(DEV_TAB_INDEX);
            Toast.makeText(activity, R.string.settings_dev_unlocked, Toast.LENGTH_SHORT).show();
        };
        views.tvVersion.setOnClickListener(unlockDevListener);
        views.tvBeta.setOnClickListener(unlockDevListener);
    }

    private void applyDevTabVisibility() {
        int visibility = sDevUnlockedForSession ? View.VISIBLE : View.GONE;
        if (views.tabDev != null) views.tabDev.setVisibility(visibility);
        if (views.tabDevStatus != null) views.tabDevStatus.setVisibility(visibility);
    }

    private void wireOta() {
        ota.setup(
                dialog,
                dialog.findViewById(R.id.tvDialogUpdateTag),
                dialog.findViewById(R.id.switchAllowBetaUpdates),
                dialog.findViewById(R.id.tvUpdateReleaseTitle),
                dialog.findViewById(R.id.tvUpdateChannelStatus),
                dialog.findViewById(R.id.tvUpdateChangelog),
                dialog.findViewById(R.id.tvUpdateSourceGithub),
                dialog.findViewById(R.id.tvUpdateSourceGitlab)
        );
    }

    // ---------------------------------------------------------------- dev status

    private void refreshDevStatusSection(String recordingStatus, int activeCameras, int totalCameras, String lastError) {
        if (views == null
                || views.tvDevStatusSignalService == null
                || views.tvDevStatusRecordingService == null
                || views.tvDevStatusTurnLamp == null
                || views.tvDevStatusHazardLights == null
                || views.tvDevStatusDashcamEnabled == null
                || views.tvDevStatusRecordingState == null
                || views.tvDevStatusLastError == null
                || views.tvDevStatusAvailableCameras == null
                || views.tvDevStatusCameraProbe == null
                || views.tvDevStatusStorageWritable == null
                || views.tvDevStatusRecordsPath == null
                || views.tvDevStatusEventLog == null) {
            return;
        }

        SharedPreferences prefs = UiPrefs.getPrefs(activity);
        File recordsDir = DashcamSettingsController.getRecordsBaseDir(activity);
        String error = lastError == null || lastError.trim().isEmpty()
                ? activity.getString(R.string.settings_status_none)
                : lastError.trim();
        String cameraProbe = readCameraProbeSummary();

        views.tvDevStatusSignalService.setText(activity.getString(
                SignalService.isRunning() ? R.string.settings_status_active : R.string.settings_status_inactive));
        views.tvDevStatusRecordingService.setText(activity.getString(
                RecordingService.isRunning() ? R.string.settings_status_active : R.string.settings_status_inactive));
        views.tvDevStatusTurnLamp.setText(SignalService.getCurrentTurnLampDebugText());
        views.tvDevStatusHazardLights.setText(SignalService.getCurrentHazardDebugText(activity));
        views.tvDevStatusDashcamEnabled.setText(activity.getString(
                UiPrefs.isDashcamEnabled(prefs)
                        ? R.string.settings_status_enabled
                        : R.string.settings_status_disabled));
        views.tvDevStatusRecordingState.setText(RecordingService.formatStatusText(
                activity, recordingStatus, activeCameras, totalCameras, lastError));
        views.tvDevStatusLastError.setText(error);
        views.tvDevStatusAvailableCameras.setText(String.valueOf(countExpectedAvailableCameras(cameraProbe)));
        views.tvDevStatusCameraProbe.setText(cameraProbe);
        views.tvDevStatusStorageWritable.setText(activity.getString(
                recordsDir.exists() && recordsDir.canWrite()
                        ? R.string.settings_status_active
                        : R.string.settings_status_inactive));
        views.tvDevStatusRecordsPath.setText(recordsDir.getAbsolutePath());
        views.tvDevStatusEventLog.setText(DevRuntimeLog.snapshot());
        refreshSteeringStatus();
        TextView pdc=dialog.findViewById(R.id.tvDevStatusPdc);
        if(pdc!=null)pdc.setText(com.drivehub.kamera.parking.PdcReader.diagnostic()+"\n\nManoeuvre recorder: "+com.drivehub.kamera.parking.ManoeuvreRecorder.status()+"\nReplay: "+com.drivehub.kamera.parking.ManoeuvreReplay.source()+"; odometry "+com.drivehub.kamera.parking.ManoeuvreRecorder.odometry().summary());
    }

    private void refreshSteeringStatus() {
        TextView ambient = dialog.findViewById(R.id.tvAmbientDiagnostic);
        ambient.setText(AmbientBrightnessService.diagnostic());
        TextView rendering=dialog.findViewById(R.id.tvDevStatusBirdseye);
        if(rendering!=null)rendering.setText(com.drivehub.kamera.birdseye.BirdseyeRenderer.timingStatus());
        TextView steering=dialog.findViewById(R.id.tvDevStatusSteering);
        if(steering!=null)steering.setText(com.drivehub.kamera.steering.SteeringReader.diagnostic()+"\n\n"+com.drivehub.kamera.tow.TrailerRuntime.diagnostic()+"\n\n"+SignalService.reverseForegroundDiagnostic());
    }

    private String readCameraProbeSummary() {
        try {
            String summary = CameraProbe.probeAll(CAMERA_PROBE_MAX_INDEX);
            if (summary == null || summary.trim().isEmpty()) {
                return activity.getString(R.string.settings_status_none);
            }
            return summary.trim();
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    private int countExpectedAvailableCameras(String cameraProbe) {
        if (cameraProbe == null || cameraProbe.trim().isEmpty()) return 0;
        int count = 0;
        for (int videoIndex : EXPECTED_VIDEO_INDEXES) {
            if (cameraProbe.contains("/dev/video" + videoIndex)
                    || cameraProbe.contains("video" + videoIndex)) {
                count++;
            }
        }
        return count;
    }

    // ---------------------------------------------------------------- view holder

    private static final class Views {
        Switch swOverlay;
        Switch swLaneChangesOnly;
        SeekBar seekLaneChangeMinSpeed;
        EditText etLaneChangeMinSpeedValue;
        Switch swDigitalRearview;
        Switch swRearviewTapToHide;
        EditText etRearviewTapToHideDurationSec;
        Switch swSignalTapToHide;
        EditText etSignalTapToHideDurationSec;
        Switch swRotateToDrivingDirection;
        Switch swSignalCompact;
        SeekBar seekSignalCompactLeft;
        SeekBar seekSignalCompactRight;
        EditText etSignalCompactLeft;
        EditText etSignalCompactRight;
        Switch swDashcamEnabled;
        Switch swSafetyWarning;
        Switch swParkingHighlightMissingAreas;
        Switch swShowStatusBar;
        Switch swRhdMode;
        Switch swSmoothEntry;
        Switch swLockTileResizing;
        Switch swLockTileMoving;
        Switch swOemAvmCoexist;
        Switch swAllowBetaUpdates;
        SeekBar seekOverlayHideDelay;
        EditText etOverlayHideDelayValue;
        SeekBar seekOverlayMinShow;
        EditText etOverlayMinShowValue;
        EditText etDashcamFps;
        EditText etDashcamSignature;
        View sectionDashcamMain;
        View sectionDashcamAdvanced;
        Button btnDashcamAdvanced;
        Button btnDashcamAdvancedBack;
        Switch swDashcamShowSpeed;
        TextView tvDashcamCameraDropdown;
        View layoutDashcamCameraDropdown;
        Switch swDashcamCameraFront;
        Switch swDashcamCameraRight;
        Switch swDashcamCameraLeft;
        Switch swDashcamCameraRear;
        Switch swDashcamTestRecordEnabled;
        EditText etDashcamTestRecordDuration;
        SegmentedControl segDashcamStorageTarget;
        TextView tvDashcamStorageStatus;
        TextView tvDashcamStorageActivePath;
        Button btnDashcamStorageSelectUsb;
        Button btnDashcamStorageEjectUsb;
        TextView tvDashcamStorageInternalWarning;
        EditText etDashcamUsbClipCount;
        EditText etDashcamUsbEventDirs;
        Switch swBannerEvent;
        SegmentedControl segBannerEventSize;
        SeekBar seekBannerEventVolume;
        TextView tvBannerEventVolumeValue;
        Button btnBannerEventTest;
        Switch swBannerPauseResume;
        SegmentedControl segBannerPauseResumeSize;
        SeekBar seekBannerPauseResumeVolume;
        TextView tvBannerPauseResumeVolumeValue;
        Button btnBannerPauseResumeTest;
        Switch swBannerErrorRecovered;
        SegmentedControl segBannerErrorRecoveredSize;
        SeekBar seekBannerErrorRecoveredVolume;
        TextView tvBannerErrorRecoveredVolumeValue;
        Button btnBannerErrorRecoveredTest;
        TextView tvDashcamRecordingStatus;
        Switch swDevPerformanceOverlay;
        Switch swDevSignalPolling;
        EditText etDevDefaultPollMs;
        EditText etDevSignalOffPollMs;
        EditText etDevOemAvmMaxSpeedKmh;
        SeekBar seekDevOverlayTopInsetPx;
        EditText etDevOverlayTopInsetPx;
        EditText etDevDashcamRetentionClipCount;
        EditText etDevDashcamMaxEventDirs;
        EditText etDevDashcamRecordsPath;
        TextView tvDevDashcamRecordsPath;
        Button btnDevDashcamBrowseFolder;
        Button btnDevOemCaptures;
        Switch swDashcamStatusIcon;
        SeekBar seekDashcamStatusIconX;
        SeekBar seekDashcamStatusIconY;
        Button btnDevResetDefaults;
        SeekBar seekCorner;
        EditText etCorner;
        Button dialogClose;
        TextView tabUpdate;
        TextView tabSettings;
        TextView tabParking;
        TextView tabSignalCamera;
        TextView tabDigitalRearview;
        TextView tabDashcam;
        TextView tabCredits;
        TextView tabDev;
        TextView tabDevStatus;
        TextView[] settingsTabs;
        View sectionUpdate;
        View sectionSettings;
        View sectionParking;
        View sectionSignalCamera;
        View sectionDigitalRearview;
        View sectionDashcam;
        View sectionCredits;
        View sectionDev;
        View sectionDevStatus;
        View[] settingsSections;
        View accentRow;
        View accentPreview;
        EditText etAccentColor;
        Button btnDevStatusLogClear;
        TextView tvVersion;
        TextView tvBeta;
        TextView tvDevStatusSignalService;
        TextView tvDevStatusRecordingService;
        TextView tvDevStatusTurnLamp;
        TextView tvDevStatusHazardLights;
        TextView tvDevStatusDashcamEnabled;
        TextView tvDevStatusRecordingState;
        TextView tvDevStatusLastError;
        TextView tvDevStatusAvailableCameras;
        TextView tvDevStatusCameraProbe;
        TextView tvDevStatusStorageWritable;
        TextView tvDevStatusRecordsPath;
        TextView tvDevStatusEventLog;
        ScrollView contentScroll;
    }
}
