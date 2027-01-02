package com.drivehub.kamera.settings;

import com.drivehub.kamera.birdseye.BirdseyeCarColor;
import com.drivehub.kamera.dashcam.DashcamSettingsController;
import com.drivehub.kamera.camera.IpkRoutePolicy;
import com.drivehub.kamera.signal.DigitalRearviewPolicy;
import com.drivehub.kamera.steering.GuidelineWidth;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;

public final class UiPrefs {

    public static final String REC_PREFS_NAME = "rec_prefs";
    public static final String KEY_TILE_CORNER_RADIUS = "tileCornerRadius";
    public static final String KEY_ACCENT_COLOR = "accentColor";
    public static final String KEY_MAIN_SIDE_CAMERA_WHEELS = "main_surround_left_wheels";
    public static final String KEY_PARKING_SURROUND_3D = "parkingSurround3d";
    public static final String KEY_PARKING_SURROUND_WIDE = "parkingSurroundWide";
    public static final String KEY_PARKING_TOW_MODE = "parkingTowMode";
    public static com.drivehub.kamera.tow.TowMode.Mode getParkingTowMode(SharedPreferences prefs) {
        return com.drivehub.kamera.tow.TowMode.Mode.fromId(prefs.getString(KEY_PARKING_TOW_MODE, "auto"));
    }
    public static void setParkingTowMode(SharedPreferences prefs, com.drivehub.kamera.tow.TowMode.Mode mode) {
        prefs.edit().putString(KEY_PARKING_TOW_MODE, mode.id).apply();
    }
    public static final String KEY_TRAILER_HITCH_MM="trailerHitchOverhangMm";
    public static final String KEY_TRAILER_DRAWBAR_MM="trailerDrawbarMm";
    public static int getTrailerHitchMm(SharedPreferences prefs) {
        int v=prefs.getInt(KEY_TRAILER_HITCH_MM,90);return v>=0&&v<=1000?v:90;
    }
    public static int getTrailerDrawbarMm(SharedPreferences prefs) {
        int v=prefs.getInt(KEY_TRAILER_DRAWBAR_MM,2150);return v>=500&&v<=12000?v:2150;
    }
    public static final String KEY_PARKING_SURROUND_WIDE_ZOOM = "parkingSurroundWideZoom";
    public static final String KEY_PARKING_SURROUND_GUIDES = "parkingSurroundGuides";
    public static final String KEY_PARKING_GUIDE_SPEED_LIMIT = "parkingGuideSpeedLimit";
    public static final String KEY_PARKING_GUIDE_SPEED_KMH = "parkingGuideSpeedKmh";
    public static final String KEY_PARKING_GUIDE_STYLE = "parkingGuideStyle";
    public static final String KEY_PARKING_GUIDE_GEOMETRY = "parkingGuideGeometry";
    public static com.drivehub.kamera.steering.WheelGuides.Geometry getParkingGuideGeometry(SharedPreferences prefs) {
        return com.drivehub.kamera.steering.WheelGuides.Geometry.fromId(prefs.getString(KEY_PARKING_GUIDE_GEOMETRY,"front_bumper"));
    }
    public static final String KEY_PARKING_GUIDE_REVERSE_REACH_M = "parkingGuideReverseReachM";
    public static int getParkingGuideReverseReachM(SharedPreferences prefs) {
        return com.drivehub.kamera.steering.CameraGuidelines.clampReverseReachM(prefs.getInt(KEY_PARKING_GUIDE_REVERSE_REACH_M,
                com.drivehub.kamera.steering.CameraGuidelines.DEFAULT_REVERSE_REACH_M));
    }
    public static final String KEY_PARKING_GUIDE_WIDTH_MODE = "parkingGuideWidthMode";
    public static final String KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM = "parkingGuideCustomWidthMm";
    public static GuidelineWidth.Mode getParkingGuideWidthMode(SharedPreferences prefs) {
        return GuidelineWidth.Mode.fromId(prefs.getString(KEY_PARKING_GUIDE_WIDTH_MODE,"mirrors"));
    }
    public static int getParkingGuideCustomWidthMm(SharedPreferences prefs) {
        return GuidelineWidth.validOrDefault(prefs.getInt(KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM,GuidelineWidth.DEFAULT_MM));
    }
    public static int getParkingGuideWidthMm(SharedPreferences prefs) {
        return GuidelineWidth.resolveMm(getParkingGuideWidthMode(prefs),getParkingGuideCustomWidthMm(prefs));
    }
    public static boolean isParkingGuideSpeedLimitEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_GUIDE_SPEED_LIMIT,true);
    }
    public static int getParkingGuideSpeedKmh(SharedPreferences prefs) {
        return com.drivehub.kamera.steering.GuidelinePolicy.clampSpeedKmh(prefs.getInt(KEY_PARKING_GUIDE_SPEED_KMH,
                com.drivehub.kamera.steering.GuidelinePolicy.DEFAULT_SPEED_KMH));
    }
    public static com.drivehub.kamera.steering.WheelGuides.Style getParkingGuideStyle(SharedPreferences prefs) {
        com.drivehub.kamera.steering.WheelGuides.Style style=com.drivehub.kamera.steering.WheelGuides.Style.fromId(
                prefs.getString(KEY_PARKING_GUIDE_STYLE,com.drivehub.kamera.steering.WheelGuides.Style.DEFAULT.id));
        return style==com.drivehub.kamera.steering.WheelGuides.Style.COLORED
                ?com.drivehub.kamera.steering.WheelGuides.Style.DEFAULT:style;
    }
    public static final String KEY_PARKING_AUTO_CLOSE = "parkingAutoClose";
    public static final String KEY_PARKING_REVERSE_FOREGROUND = "parkingReverseForeground";
    public static boolean isParkingReverseForegroundEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_REVERSE_FOREGROUND,true);
    }
    public static final String KEY_PARKING_AUTO_CLOSE_SPEED = "parkingAutoCloseSpeedKmh";
    public static final String KEY_PARKING_AUTO_OPEN_DRIVE = "parkingAutoOpenDrive";
    /** #156: off by default; the main view follows the nearest PDC obstacle. */
    public static final String KEY_PARKING_OBSTACLE_CAMERA = "parkingObstacleCamera";
    public static final String KEY_PARKING_AUTO_CLOSE_ON_PARK = "parkingAutoCloseOnPark";
    public static final int DEFAULT_PARKING_AUTO_CLOSE_SPEED_KMH = 25;

    public static boolean isParkingAutoCloseOnParkEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_AUTO_CLOSE_ON_PARK, true);
    }

    public static boolean isParkingAutoCloseEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_AUTO_CLOSE, true);
    }

    public static boolean isParkingAutoOpenDriveEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_AUTO_OPEN_DRIVE, false);
    }

    public static boolean isParkingObstacleCameraEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_OBSTACLE_CAMERA, false);
    }

    public static int getParkingAutoCloseSpeedKmh(SharedPreferences prefs) {
        return clampParkingAutoCloseSpeedKmh(prefs.getInt(KEY_PARKING_AUTO_CLOSE_SPEED,
                DEFAULT_PARKING_AUTO_CLOSE_SPEED_KMH));
    }

    public static int clampParkingAutoCloseSpeedKmh(int speed) {
        return Math.max(1, Math.min(130, speed));
    }
    public static final String KEY_DEV_STEERING_SCALE = "devSteeringScale";
    public static final String KEY_DEV_STEERING_INVERT = "devSteeringInvert";
    public static float getSteeringScale(SharedPreferences prefs) {
        return com.drivehub.kamera.steering.SteeringMapping.scale(prefs.getFloat(KEY_DEV_STEERING_SCALE,
                com.drivehub.kamera.steering.SteeringMapping.DEFAULT_SCALE));
    }
    public static boolean isSteeringInverted(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_STEERING_INVERT,false);
    }
    public static final String KEY_PARKING_BIRDSEYE_CAR_COLOR = "parkingBirdseyeCarColor";
    public static final String KEY_PARKING_BIRDSEYE_BLACK_BOX = "parkingBirdseyeBlackBox";
    public static final String KEY_PARKING_FRONT_WHEEL_ALIGNMENT = "parkingFrontWheelAlignment";
    public static final String KEY_PARKING_REAR_WHEEL_ALIGNMENT = "parkingRearWheelAlignment";
    public static final String KEY_PARKING_FRONT_WHEEL_MODE = "parkingFrontWheelAlignmentMode";
    public static final String KEY_PARKING_REAR_WHEEL_MODE = "parkingRearWheelAlignmentMode";
    public static final String KEY_PARKING_HIGHLIGHT_MISSING_AREAS = "parkingHighlightMissingAreas";
    public static final String KEY_DEV_PARKING_FRONT_WHEEL_ANGLE = "devParkingFrontWheelAngle";
    public static final String KEY_DEV_PARKING_REAR_WHEEL_ANGLE = "devParkingRearWheelAngle";
    public static final float DEFAULT_PARKING_FRONT_WHEEL_ANGLE = 16.5f;
    public static final float DEFAULT_PARKING_REAR_WHEEL_ANGLE = -45f;
    public static final String KEY_SHOW_STATUS_BAR = "showStatusBar";
    public static final String KEY_ALLOW_BETA_UPDATES = "allowBetaUpdates";
    public static final String KEY_RHD_MODE = "rhdMode";
    public static final String KEY_SMOOTH_ENTRY = "smoothEntry";
    public static final String KEY_OVERLAY_RESIZE_LOCKED = "overlayResizeLocked";
    public static final String KEY_OVERLAY_MOVE_LOCKED = "overlayMoveLocked";
    public static final String KEY_DASHCAM_STATUS_ICON_X = "dashcamStatusIconX";
    public static final String KEY_DASHCAM_STATUS_ICON_Y = "dashcamStatusIconY";
    public static final String KEY_SIGNAL_COMPACT_ENABLED = "signalCompactEnabled";
    public static final String KEY_SIGNAL_COMPACT_LEFT = "signalCompactLeft";
    public static final String KEY_SIGNAL_COMPACT_RIGHT = "signalCompactRight";
    // The settings display 45 - crop: these defaults show left 36 and right 25.
    private static final int DEFAULT_SIGNAL_COMPACT_LEFT_CROP = 45 - 36;
    private static final int DEFAULT_SIGNAL_COMPACT_RIGHT_CROP = 45 - 25;

    public static int getSignalCompactLeft(SharedPreferences prefs) {
        return Math.max(0, Math.min(45, prefs.getInt(KEY_SIGNAL_COMPACT_LEFT,
                DEFAULT_SIGNAL_COMPACT_LEFT_CROP)));
    }

    public static int getSignalCompactRight(SharedPreferences prefs) {
        return Math.max(0, Math.min(45, prefs.getInt(KEY_SIGNAL_COMPACT_RIGHT,
                DEFAULT_SIGNAL_COMPACT_RIGHT_CROP)));
    }

    public static final String KEY_OVERLAY_ON_SIGNAL = "overlayOnSignal";
    public static final String KEY_LANE_CHANGES_ONLY = "laneChangesOnly";
    public static final String KEY_LANE_CHANGE_MIN_SPEED_KMH = "laneChangeMinSpeedKmh";
    public static final String KEY_OVERLAY_ROTATE_TO_DRIVING_DIRECTION = "overlayRotateToDrivingDirection";
    public static final String KEY_DIGITAL_REARVIEW_ENABLED = "digitalRearviewEnabled";
    public static final String KEY_DIGITAL_REARVIEW_DISPLAY_TARGET = "digitalRearviewDisplayTarget";
    public static final String KEY_DIGITAL_REARVIEW_IPK_SCREEN = "digitalRearviewIpkScreen";
    public static final String KEY_DIGITAL_REARVIEW_IPK_NORMAL = "digitalRearviewIpkNormal";
    public static final String KEY_DIGITAL_REARVIEW_TAP_TO_HIDE_ENABLED = "digitalRearviewTapToHideEnabled";
    public static final String KEY_DIGITAL_REARVIEW_TAP_TO_HIDE_DURATION_SEC = "digitalRearviewTapToHideDurationSec";
    public static final int DEFAULT_DIGITAL_REARVIEW_TAP_TO_HIDE_DURATION_SEC = 5;
    public static final int MIN_DIGITAL_REARVIEW_TAP_TO_HIDE_SEC = 5;
    public static final int MAX_DIGITAL_REARVIEW_TAP_TO_HIDE_SEC = 300;
    public static final String KEY_SIGNAL_OVERLAY_TAP_TO_HIDE_ENABLED = "signalOverlayTapToHideEnabled";
    public static final String KEY_SIGNAL_OVERLAY_TAP_TO_HIDE_DURATION_SEC = "signalOverlayTapToHideDurationSec";
    public static final int DEFAULT_SIGNAL_OVERLAY_TAP_TO_HIDE_DURATION_SEC = 2;
    public static final int MIN_SIGNAL_OVERLAY_TAP_TO_HIDE_SEC = 2;
    public static final int MAX_SIGNAL_OVERLAY_TAP_TO_HIDE_SEC = 120;
    public static final String KEY_OVERLAY_HIDE_DELAY_MS = "overlayHideDelayMs";
    public static final String KEY_OVERLAY_MIN_SHOW_MS = "overlayMinShowMs";
    public static final String KEY_DEV_OVERLAY_TOP_INSET_PX = "devOverlayTopInsetPx";
    public static final String KEY_DEV_DEFAULT_POLL_MS = "devDefaultPollMs";
    public static final String KEY_DEV_SIGNAL_POLLING_ENABLED = "devSignalPollingEnabled";
    public static final String KEY_DEV_SIGNAL_OFF_POLL_MS = "devSignalOffPollMs";
    public static final String KEY_DEV_OEM_AVM_MAX_SPEED_KMH = "devOemAvmMaxSpeedKmh";
    public static final String KEY_DEV_PERFORMANCE_OVERLAY_ENABLED = "devPerformanceOverlayEnabled";
    public static final String KEY_SAFETY_WARNING = "safetyWarning";
    public static final String KEY_EXTERNAL_CAMERA_PAUSED = "externalCameraPaused";
    public static final String KEY_OEM_AVM_COEXIST = "oemCoexist";
    public static final String KEY_OEM_TAKEOVER_YIELD = "oemTakeoverYield";
    /** Exclusive mode, outside R: the driver opened the OEM 360 screen (Settings). Cleared when it
     *  stops or in R, where exclusive mode takes the cameras back. */
    public static final String KEY_OEM_MANUAL_VISIT = "oemManualVisit";
    public static final String KEY_OEM_AVM_ACTIVE = "oemAvmActive";
    public static final String KEY_OEM_CAMERA_ACCESS_BLOCKED = "oemCameraAccessBlocked";
    private static final String LEGACY_AVM_PREFS_NAME = "AVM_Settings";
    private static final String LEGACY_KEY_SAFETY_WARNING = "ShowSafetyWarning";
    public static final int MAX_TILE_CORNER_RADIUS = 35;
    public static final int MAX_OVERLAY_HIDE_DELAY_MS = 3000;
    public static final int MAX_OVERLAY_MIN_SHOW_MS = 6000;
    public static final int MIN_LANE_CHANGE_SPEED_KMH = 0;
    public static final int MAX_LANE_CHANGE_SPEED_KMH = 130;
    public static final int MIN_DEV_POLLING_MS = 20;
    public static final int MAX_DEV_POLLING_MS = 5000;
    public static final int MAX_DEV_OVERLAY_TOP_INSET_PX = 200;
    // 0 is intentionally allowed as a dev-only "standstill only" mode, which effectively
    // disables OEM AVM coexistence as soon as the car starts rolling.
    public static final int MIN_DEV_OEM_AVM_MAX_SPEED_KMH = 0;
    public static final int MAX_DEV_OEM_AVM_MAX_SPEED_KMH = 60;
    public static final int OVERLAY_HIDE_DELAY_STEP_MS = 100;
    public static final int OVERLAY_MIN_SHOW_STEP_MS = 100;
    private static final int DEFAULT_TILE_CORNER_RADIUS = 3;
    private static final int DEFAULT_OVERLAY_HIDE_DELAY_MS = 0;
    private static final int DEFAULT_OVERLAY_MIN_SHOW_MS = 3000;
    public static final int DEFAULT_LANE_CHANGE_MIN_SPEED_KMH = 15;
    public static final int DEFAULT_DEV_OVERLAY_TOP_INSET_PX = 80;
    public static final int DEFAULT_DEV_DEFAULT_POLLING_MS = 100;
    public static final int DEFAULT_DEV_SIGNAL_OFF_POLLING_MS = 20;
    public static final int DEFAULT_DEV_OEM_AVM_MAX_SPEED_KMH = 20;
    private static final String DEFAULT_ACCENT_COLOR = "#E7E7E7";

    private UiPrefs() {
    }

    public static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(REC_PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static int getTileCornerRadiusSetting(SharedPreferences prefs) {
        return clampRadiusSetting(prefs.getInt(KEY_TILE_CORNER_RADIUS, DEFAULT_TILE_CORNER_RADIUS));
    }

    public static boolean isBetaUpdatesEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_ALLOW_BETA_UPDATES, false);
    }

    public static int getOverlayHideDelayMs(SharedPreferences prefs) {
        return clampOverlayHideDelayMs(
                readIntMigratingLegacyLong(prefs, KEY_OVERLAY_HIDE_DELAY_MS, DEFAULT_OVERLAY_HIDE_DELAY_MS)
        );
    }

    public static int getOverlayMinShowMs(SharedPreferences prefs) {
        return clampOverlayMinShowMs(
                readIntMigratingLegacyLong(prefs, KEY_OVERLAY_MIN_SHOW_MS, DEFAULT_OVERLAY_MIN_SHOW_MS)
        );
    }

    // v0.7.1 wrote these keys as Long; later versions use Int. Rewrite on first read.
    private static int readIntMigratingLegacyLong(SharedPreferences prefs, String key, int defaultValue) {
        try {
            return prefs.getInt(key, defaultValue);
        } catch (ClassCastException legacy) {
            int value = (int) prefs.getLong(key, defaultValue);
            prefs.edit().putInt(key, value).apply();
            return value;
        }
    }

    public static boolean isOverlayOnSignalEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OVERLAY_ON_SIGNAL, true);
    }

    public static boolean isLaneChangesOnlyEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_LANE_CHANGES_ONLY, false);
    }

    public static int getLaneChangeMinSpeedKmh(SharedPreferences prefs) {
        return clampLaneChangeSpeedKmh(
                prefs.getInt(KEY_LANE_CHANGE_MIN_SPEED_KMH, DEFAULT_LANE_CHANGE_MIN_SPEED_KMH));
    }

    public static boolean isDigitalRearviewEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DIGITAL_REARVIEW_ENABLED, false);
    }

    public static void setDigitalRearviewEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_DIGITAL_REARVIEW_ENABLED, enabled).apply();
    }

    public static int getDigitalRearviewDisplayTarget(SharedPreferences prefs) {
        return DigitalRearviewPolicy.normalizeDisplayTarget(prefs.getInt(
                KEY_DIGITAL_REARVIEW_DISPLAY_TARGET, DigitalRearviewPolicy.DISPLAY_INFOTAINMENT));
    }

    public static void setDigitalRearviewDisplayTarget(SharedPreferences prefs, int target) {
        prefs.edit().putInt(KEY_DIGITAL_REARVIEW_DISPLAY_TARGET,
                DigitalRearviewPolicy.normalizeDisplayTarget(target)).apply();
    }

    public static int getDigitalRearviewIpkScreen(SharedPreferences prefs) {
        return IpkRoutePolicy.normalizeScreen(prefs.getInt(
                KEY_DIGITAL_REARVIEW_IPK_SCREEN, IpkRoutePolicy.NAVIGATION));
    }

    public static void setDigitalRearviewIpkScreen(SharedPreferences prefs, int screen) {
        prefs.edit().putInt(KEY_DIGITAL_REARVIEW_IPK_SCREEN,
                IpkRoutePolicy.normalizeScreen(screen)).apply();
    }

    public static boolean isDigitalRearviewTapToHideEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DIGITAL_REARVIEW_TAP_TO_HIDE_ENABLED, true);
    }

    public static boolean isDigitalRearviewIpkNormal(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DIGITAL_REARVIEW_IPK_NORMAL,false);
    }
    public static void setDigitalRearviewIpkNormal(SharedPreferences prefs,boolean normal) {
        prefs.edit().putBoolean(KEY_DIGITAL_REARVIEW_IPK_NORMAL,normal).apply();
    }

    public static int getDigitalRearviewTapToHideDurationSec(SharedPreferences prefs) {
        return clampRearviewTapToHideDurationSec(
                prefs.getInt(KEY_DIGITAL_REARVIEW_TAP_TO_HIDE_DURATION_SEC,
                        DEFAULT_DIGITAL_REARVIEW_TAP_TO_HIDE_DURATION_SEC));
    }

    public static int clampRearviewTapToHideDurationSec(int value) {
        return Math.max(MIN_DIGITAL_REARVIEW_TAP_TO_HIDE_SEC,
                Math.min(MAX_DIGITAL_REARVIEW_TAP_TO_HIDE_SEC, value));
    }

    public static boolean isSignalOverlayTapToHideEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_SIGNAL_OVERLAY_TAP_TO_HIDE_ENABLED, true);
    }

    public static int getSignalOverlayTapToHideDurationSec(SharedPreferences prefs) {
        return clampSignalTapToHideDurationSec(
                prefs.getInt(KEY_SIGNAL_OVERLAY_TAP_TO_HIDE_DURATION_SEC,
                        DEFAULT_SIGNAL_OVERLAY_TAP_TO_HIDE_DURATION_SEC));
    }

    public static int clampSignalTapToHideDurationSec(int value) {
        return Math.max(MIN_SIGNAL_OVERLAY_TAP_TO_HIDE_SEC,
                Math.min(MAX_SIGNAL_OVERLAY_TAP_TO_HIDE_SEC, value));
    }

    public static boolean isDashcamEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(DashcamSettingsController.KEY_ENABLED, false);
    }

    public static boolean isSafetyWarningEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_SAFETY_WARNING, true);
    }

    public static BirdseyeCarColor getBirdseyeCarColor(SharedPreferences prefs) {
        return BirdseyeCarColor.fromId(prefs.getString(KEY_PARKING_BIRDSEYE_CAR_COLOR, null));
    }

    public static void setBirdseyeCarColor(SharedPreferences prefs, BirdseyeCarColor color) {
        prefs.edit().putString(KEY_PARKING_BIRDSEYE_CAR_COLOR, color.id).apply();
    }

    public static boolean isBirdseyeBlackBoxEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_BIRDSEYE_BLACK_BOX, true);
    }

    public static void setBirdseyeBlackBoxEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_PARKING_BIRDSEYE_BLACK_BOX, enabled).apply();
    }

    public static boolean isParkingFrontWheelAlignmentEnabled(SharedPreferences prefs) {
        return getParkingWheelMode(prefs,true)!=com.drivehub.kamera.side.WheelAlignmentMode.NONE;
    }

    public static void setParkingFrontWheelAlignmentEnabled(SharedPreferences prefs, boolean enabled) {
        setParkingWheelMode(prefs,true,enabled?com.drivehub.kamera.side.WheelAlignmentMode.BASIC:com.drivehub.kamera.side.WheelAlignmentMode.NONE);
    }

    public static boolean isParkingRearWheelAlignmentEnabled(SharedPreferences prefs) {
        return getParkingWheelMode(prefs,false)!=com.drivehub.kamera.side.WheelAlignmentMode.NONE;
    }

    public static void setParkingRearWheelAlignmentEnabled(SharedPreferences prefs, boolean enabled) {
        setParkingWheelMode(prefs,false,enabled?com.drivehub.kamera.side.WheelAlignmentMode.BASIC:com.drivehub.kamera.side.WheelAlignmentMode.NONE);
    }

    public static com.drivehub.kamera.side.WheelAlignmentMode getParkingWheelMode(SharedPreferences prefs,boolean front){
        boolean legacy=!front;String id=null;
        try{legacy=prefs.getBoolean(front?KEY_PARKING_FRONT_WHEEL_ALIGNMENT:KEY_PARKING_REAR_WHEEL_ALIGNMENT,!front);}catch(ClassCastException ignored){}
        try{id=prefs.getString(front?KEY_PARKING_FRONT_WHEEL_MODE:KEY_PARKING_REAR_WHEEL_MODE,null);}catch(ClassCastException ignored){}
        return com.drivehub.kamera.side.WheelAlignmentMode.fromId(id,legacy);
    }

    public static void setParkingWheelMode(SharedPreferences prefs,boolean front,com.drivehub.kamera.side.WheelAlignmentMode mode){
        java.util.Objects.requireNonNull(mode);
        prefs.edit().putString(front?KEY_PARKING_FRONT_WHEEL_MODE:KEY_PARKING_REAR_WHEEL_MODE,mode.id)
                .putBoolean(front?KEY_PARKING_FRONT_WHEEL_ALIGNMENT:KEY_PARKING_REAR_WHEEL_ALIGNMENT,mode!=com.drivehub.kamera.side.WheelAlignmentMode.NONE).apply();
    }

    public static final String KEY_PARKING_SIDE_CORRECTION = "parkingSideLensCorrection";
    public static boolean isParkingSideCorrectionEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_SIDE_CORRECTION,true);
    }
    public static void setParkingSideCorrectionEnabled(SharedPreferences prefs,boolean enabled) {
        prefs.edit().putBoolean(KEY_PARKING_SIDE_CORRECTION,enabled).apply();
    }

    public static boolean isParkingHighlightMissingAreasEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PARKING_HIGHLIGHT_MISSING_AREAS, true);
    }

    public static void setParkingHighlightMissingAreasEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_PARKING_HIGHLIGHT_MISSING_AREAS, enabled).apply();
    }

    public static float getDevParkingFrontWheelAngle(SharedPreferences prefs) {
        return clampParkingWheelAngle(prefs.getFloat(KEY_DEV_PARKING_FRONT_WHEEL_ANGLE,
                DEFAULT_PARKING_FRONT_WHEEL_ANGLE), DEFAULT_PARKING_FRONT_WHEEL_ANGLE);
    }

    public static float getDevParkingRearWheelAngle(SharedPreferences prefs) {
        return clampParkingWheelAngle(prefs.getFloat(KEY_DEV_PARKING_REAR_WHEEL_ANGLE,
                DEFAULT_PARKING_REAR_WHEEL_ANGLE), DEFAULT_PARKING_REAR_WHEEL_ANGLE);
    }

    public static float clampParkingWheelAngle(float value, float fallback) {
        return Float.isFinite(value) ? Math.max(-180f, Math.min(180f, value)) : fallback;
    }

    public static boolean isStatusBarVisible(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_SHOW_STATUS_BAR, true);
    }

    public static void setStatusBarVisible(SharedPreferences prefs, boolean visible) {
        prefs.edit().putBoolean(KEY_SHOW_STATUS_BAR, visible).apply();
    }

    public static void setSafetyWarningEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_SAFETY_WARNING, enabled).apply();
    }

    public static boolean isRhdModeEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_RHD_MODE, false);
    }

    public static void setRhdModeEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_RHD_MODE, enabled).apply();
    }

    public static boolean isSmoothEntryEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_SMOOTH_ENTRY, true);
    }

    public static void setSmoothEntryEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_SMOOTH_ENTRY, enabled).apply();
    }

    public static boolean isOverlayResizeLocked(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OVERLAY_RESIZE_LOCKED, false);
    }

    public static void setOverlayResizeLocked(SharedPreferences prefs, boolean locked) {
        prefs.edit().putBoolean(KEY_OVERLAY_RESIZE_LOCKED, locked).apply();
    }

    public static boolean isOverlayMoveLocked(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OVERLAY_MOVE_LOCKED, false);
    }

    public static void setOverlayMoveLocked(SharedPreferences prefs, boolean locked) {
        prefs.edit().putBoolean(KEY_OVERLAY_MOVE_LOCKED, locked).apply();
    }

    public static boolean isOemAvmCoexistEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OEM_AVM_COEXIST, true);
    }

    /** The OEM may own the cameras now: coexist is on, or the driver is visiting the OEM screen. */
    public static boolean isOemAllowed(SharedPreferences prefs) {
        return isOemAvmCoexistEnabled(prefs) || prefs.getBoolean(KEY_OEM_MANUAL_VISIT, false);
    }

    public static void setOemManualVisit(SharedPreferences prefs, boolean visiting) {
        if (prefs.getBoolean(KEY_OEM_MANUAL_VISIT, false) != visiting)
            prefs.edit().putBoolean(KEY_OEM_MANUAL_VISIT, visiting).commit();
    }

    public static void setOemAvmCoexistEnabled(SharedPreferences prefs, boolean enabled) {
        SharedPreferences.Editor editor = prefs.edit().putBoolean(KEY_OEM_AVM_COEXIST, enabled);
        editor.apply();
    }

    public static boolean isOemAvmActive(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OEM_AVM_ACTIVE, false);
    }

    public static boolean shouldYieldToOem(SharedPreferences prefs) {
        return isOemAllowed(prefs) || prefs.getBoolean(KEY_OEM_TAKEOVER_YIELD, false);
    }

    public static boolean isOemCameraAccessBlocked(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_EXTERNAL_CAMERA_PAUSED, false)
                || prefs.getBoolean(KEY_OEM_TAKEOVER_YIELD, false)
                || isOemAllowed(prefs) && (isOemAvmActive(prefs)
                || prefs.getBoolean(KEY_OEM_CAMERA_ACCESS_BLOCKED, false));
    }

    public static void setOemAvmActive(SharedPreferences prefs, boolean active) {
        prefs.edit().putBoolean(KEY_OEM_AVM_ACTIVE, active).apply();
    }

    /**
     * One-shot migration from the legacy AVM_Settings file. Safe to call on every
     * cold start —
     * only copies values when the new key is missing AND the legacy key exists.
     */
    public static void migrateLegacyPrefsIfNeeded(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(KEY_SAFETY_WARNING))
            return;
        SharedPreferences legacy = context.getSharedPreferences(LEGACY_AVM_PREFS_NAME, Context.MODE_PRIVATE);
        if (!legacy.contains(LEGACY_KEY_SAFETY_WARNING))
            return;
        prefs.edit()
                .putBoolean(KEY_SAFETY_WARNING, legacy.getBoolean(LEGACY_KEY_SAFETY_WARNING, true))
                .apply();
    }

    public static boolean isOverlayRotationToDrivingDirectionEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_OVERLAY_ROTATE_TO_DRIVING_DIRECTION, false);
    }

    public static int getDevDefaultPollMs(SharedPreferences prefs) {
        return clampDevPollingMs(prefs.getInt(KEY_DEV_DEFAULT_POLL_MS, DEFAULT_DEV_DEFAULT_POLLING_MS));
    }

    public static boolean isDevSignalPollingEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_SIGNAL_POLLING_ENABLED, true);
    }

    public static int getDevSignalOffPollMs(SharedPreferences prefs) {
        return clampDevPollingMs(prefs.getInt(KEY_DEV_SIGNAL_OFF_POLL_MS, DEFAULT_DEV_SIGNAL_OFF_POLLING_MS));
    }

    public static int getDevOverlayTopInsetPx(SharedPreferences prefs) {
        return clampDevOverlayTopInsetPx(
                prefs.getInt(KEY_DEV_OVERLAY_TOP_INSET_PX, DEFAULT_DEV_OVERLAY_TOP_INSET_PX));
    }

    public static int getDevOemAvmMaxSpeedKmh(SharedPreferences prefs) {
        return clampDevOemAvmMaxSpeedKmh(
                prefs.getInt(KEY_DEV_OEM_AVM_MAX_SPEED_KMH, DEFAULT_DEV_OEM_AVM_MAX_SPEED_KMH));
    }

    /** Dev: record every manoeuvre to CSV for offline development and replay. */
    public static final String KEY_DEV_MANOEUVRE_RECORDER = "devManoeuvreRecorder";

    public static boolean isDevManoeuvreRecorderEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_MANOEUVRE_RECORDER, false);
    }

    /** Dev: PDC companion drawn above the OEM rear view while Allow OEM holds the cameras. */
    /** Parking setting, on by default: the top view beside the OEM rear view in R (was a Dev switch). */
    public static final String KEY_REVERSE_COMPANION = "reverseCompanion";

    public static boolean isReverseCompanionEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_REVERSE_COMPANION, true);
    }

    /**
     * Dev: the guided-parking target on the 2D view. Off by default until proven on the car:
     * below 1 km/h the car reports no motion (SWI68 publishes no wheel speeds), and only the
     * camera odometry (VisualOdometry) holds the target on the ground there.
     */
    public static final String KEY_DEV_GUIDED_PARKING = "devGuidedParking";

    public static boolean isDevGuidedParkingEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_GUIDED_PARKING, false);
    }

    /** The guide's instructions said aloud by the car's own voice as well. Key kept from the Dev tab. */
    public static final String KEY_GUIDE_VOICE = "devGuideVoice";

    public static boolean isGuideVoiceEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_GUIDE_VOICE, false);
    }

    /**
     * Dev: reversing aids (path corridor, a mark every metre, nose swing, distance to contact) on
     * the 2D top view in R. Off by default: on top of the wheel guides they crowd the small view.
     */
    public static final String KEY_DEV_REVERSING_AIDS = "devReversingAids";

    public static boolean isDevReversingAidsEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_REVERSING_AIDS, false);
    }

    /** Dev: the companion's top view on the driver's cluster screen instead of the centre screen. */
    public static final String KEY_DEV_REVERSE_COMPANION_CLUSTER = "devReverseCompanionCluster";

    public static boolean isDevReverseCompanionOnCluster(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_REVERSE_COMPANION_CLUSTER, false);
    }

    /** Dev: loop a recorded manoeuvre in place of the PDC sources (never in R or moving). */
    public static final String KEY_DEV_MANOEUVRE_REPLAY = "devManoeuvreReplay";

    public static boolean isDevManoeuvreReplayEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_MANOEUVRE_REPLAY, false);
    }

    public static boolean isDevPerformanceOverlayEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_DEV_PERFORMANCE_OVERLAY_ENABLED, false);
    }

    public static void setDevPerformanceOverlayEnabled(SharedPreferences prefs, boolean enabled) {
        prefs.edit().putBoolean(KEY_DEV_PERFORMANCE_OVERLAY_ENABLED, enabled).apply();
    }

    public static float getCornerRadiusFraction(SharedPreferences prefs) {
        return clampRadiusSetting(getTileCornerRadiusSetting(prefs)) / (float) MAX_TILE_CORNER_RADIUS;
    }

    public static float getCornerRadiusPx(View view, SharedPreferences prefs) {
        int minSize = Math.min(view.getWidth(), view.getHeight());
        return minSize * 0.5f * getCornerRadiusFraction(prefs);
    }

    public static String getAccentColorSetting(SharedPreferences prefs) {
        return normalizeAccentColor(prefs.getString(KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR));
    }

    public static int getAccentColorInt(SharedPreferences prefs) {
        try {
            return android.graphics.Color.parseColor(getAccentColorSetting(prefs));
        } catch (IllegalArgumentException ignored) {
            return android.graphics.Color.parseColor(DEFAULT_ACCENT_COLOR);
        }
    }

    public static String normalizeAccentColor(String value) {
        if (value == null)
            return DEFAULT_ACCENT_COLOR;
        String trimmed = value.trim().toUpperCase(java.util.Locale.US);
        if (trimmed.isEmpty())
            return DEFAULT_ACCENT_COLOR;
        if (!trimmed.startsWith("#")) {
            trimmed = "#" + trimmed;
        }
        if (trimmed.matches("^#[0-9A-F]{6}$")) {
            return trimmed;
        }
        if (trimmed.matches("^#[0-9A-F]{8}$")) {
            return trimmed;
        }
        return DEFAULT_ACCENT_COLOR;
    }

    public static Integer tryParseAccentColorOrNull(String value) {
        if (value == null)
            return null;
        String trimmed = value.trim().toUpperCase(java.util.Locale.US);
        if (trimmed.isEmpty())
            return null;
        if (!trimmed.startsWith("#")) {
            trimmed = "#" + trimmed;
        }
        if (!trimmed.matches("^#[0-9A-F]{6}$") && !trimmed.matches("^#[0-9A-F]{8}$")) {
            return null;
        }
        try {
            return android.graphics.Color.parseColor(trimmed);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static boolean isLightColor(int color) {
        double luminance = ((0.299 * android.graphics.Color.red(color)) +
                (0.587 * android.graphics.Color.green(color)) +
                (0.114 * android.graphics.Color.blue(color))) / 255d;
        return luminance >= 0.72d;
    }

    private static int clampRadiusSetting(int value) {
        return Math.max(0, Math.min(MAX_TILE_CORNER_RADIUS, value));
    }

    public static int clampOverlayHideDelayMs(int value) {
        return Math.max(0, Math.min(MAX_OVERLAY_HIDE_DELAY_MS, value));
    }

    public static int clampOverlayMinShowMs(int value) {
        return Math.max(0, Math.min(MAX_OVERLAY_MIN_SHOW_MS, value));
    }

    public static int clampLaneChangeSpeedKmh(int value) {
        return Math.max(MIN_LANE_CHANGE_SPEED_KMH, Math.min(MAX_LANE_CHANGE_SPEED_KMH, value));
    }

    public static int clampDevPollingMs(int value) {
        return Math.max(MIN_DEV_POLLING_MS, Math.min(MAX_DEV_POLLING_MS, value));
    }

    public static int clampDevOverlayTopInsetPx(int value) {
        return Math.max(0, Math.min(MAX_DEV_OVERLAY_TOP_INSET_PX, value));
    }

    public static int clampDevOemAvmMaxSpeedKmh(int value) {
        return Math.max(MIN_DEV_OEM_AVM_MAX_SPEED_KMH, Math.min(MAX_DEV_OEM_AVM_MAX_SPEED_KMH, value));
    }

}
