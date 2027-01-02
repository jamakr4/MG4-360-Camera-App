package com.drivehub.kamera;

import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.camera.CameraHandoffController;
import com.drivehub.kamera.camera.OverlayService;
import com.drivehub.kamera.dashcam.DashcamSettingsController;
import com.drivehub.kamera.dashcam.RecordingService;
import com.drivehub.kamera.ota.OtaController;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.settings.SettingsAppearanceController;
import com.drivehub.kamera.settings.SettingsDialogController;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.signal.SignalService;
import com.drivehub.kamera.signal.ParkClosePolicy;
import com.drivehub.kamera.side.SideCameraPanel;
import com.drivehub.kamera.ui.AppSystemBars;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements SurfaceHolder.Callback {

    public static final String ACTION_SHOW_CAMERA = "com.drivehub.kamera.action.SHOW_CAMERA";
    public static final String ACTION_HARD_KEY_CLOSE = "com.android.systemui.ACTION_HARD_KEY_APP_CLOSE";
    public static final String EXTRA_CLOSE_PACKAGE = "PACKAGE_NAME";
    private static final String STATE_PARKING_SESSION = "automaticParkingSession";
    private static final String STATE_PARK_CLOSE_VIEW = "parkCloseView";
    private static final String STATE_TOW_ZOOM = "towZoomEnabled";
    private String parkingSession;
    private CameraExitFrame exitFrame;
    private boolean reverseForegroundUserOpen;
    private String parkCloseViewId;
    // Retained through configuration recreation, cleared when this view leaves the foreground.
    private static volatile String sForegroundCameraViewId;

    public static String foregroundCameraViewId() { return sForegroundCameraViewId; }
    private static java.lang.ref.WeakReference<MainActivity> resumedCamera=new java.lang.ref.WeakReference<>(null);
    public static MainActivity resumedCameraActivity(){return resumedCamera.get();}

    /** Automatic routes must show the camera, never toggle a visible Activity closed. */
    public static Intent showCameraIntent(Context context, int videoIndex) {
        return new Intent(context, MainActivity.class).setAction(ACTION_SHOW_CAMERA)
                .putExtra(SignalService.EXTRA_CAMERA_INDEX,videoIndex)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    public static Intent showAutomaticParkingIntent(Context context, int videoIndex, String session) {
        return showCameraIntent(context, videoIndex).putExtra(SignalService.EXTRA_PARKING_SESSION, session);
    }

    private final BroadcastReceiver parkingCloseReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !SignalService.ACTION_CLOSE_PARKING.equals(intent.getAction())) return;
            String session = intent.getStringExtra(SignalService.EXTRA_PARKING_SESSION);
            if (previewResumed && parkingSession != null && parkingSession.equals(session)
                    && SignalService.closeAutomaticParkingSession(session)) {
                parkingSession = null;
                finishMainView();
            }
        }
    };

    private final BroadcastReceiver parkCloseReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !SignalService.ACTION_CLOSE_ON_PARK.equals(intent.getAction())) return;
            closeOnPark(intent.getStringExtra(SignalService.EXTRA_PARK_CLOSE_VIEW),
                    intent.getStringExtra(SignalService.EXTRA_PARK_CLOSE_TRANSITION));
        }
    };

    private boolean closeOnPark(String viewId, String transition) {
        if (!previewResumed || isFinishing() || parkCloseViewId == null || !parkCloseViewId.equals(viewId)
                || !SignalService.closeOnPark(viewId, transition)) return false;
        finishMainView();
        return true;
    }

    private final BroadcastReceiver hardKeyCloseReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(intent!=null&&ACTION_HARD_KEY_CLOSE.equals(intent.getAction())
                    &&getPackageName().equals(intent.getStringExtra(EXTRA_CLOSE_PACKAGE)))closeFromUser();
        }
    };

    @Override protected void onNewIntent(Intent intent) {
        boolean wasVisible=sMainVisible&&!stoppedForLauncher; // Restart may call onStart before delivering the Intent.
        super.onNewIntent(intent);
        if(intent==null)return;
        if(wasVisible&&Intent.ACTION_MAIN.equals(intent.getAction())
                &&(intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0) {
            closeFromUser();return;
        }
        reverseForegroundUserOpen=isUserCameraOpen(intent);
        String nextSession = ACTION_SHOW_CAMERA.equals(intent.getAction())
                ? intent.getStringExtra(SignalService.EXTRA_PARKING_SESSION) : null;
        // A delayed automatic launch must not take ownership of a manual view.
        if (wasVisible && parkingSession == null) nextSession = null;
        if (parkingSession != null && !parkingSession.equals(nextSession))
            SignalService.onParkingActivityStopped(parkingSession, false);
        parkingSession = nextSession;
        setIntent(intent);
        applyCameraIntent(intent);
        if (previewResumed && !SignalService.onParkingActivityShown(parkingSession)) parkingSession = null;
        if(tvStatus!=null)tvStatus.setText(getString(R.string.main_preview_status,cameraLabel(currentVideoIndex)));
        startPreviewIfReady();
    }

    public void closeFromUser(){SignalService.onMainClosedByUser();finishMainView();}

    private static boolean isUserCameraOpen(Intent intent) {
        return intent!=null&&(Intent.ACTION_MAIN.equals(intent.getAction())
                ||ACTION_SHOW_CAMERA.equals(intent.getAction())&&!intent.hasExtra(SignalService.EXTRA_PARKING_SESSION));
    }

    private void finishMainView() {
        if (exitFrame != null || isFinishing()) return;
        endParkCloseView();
        parkingSession = null;
        settingsDialog.dismiss();
        if (!previewResumed || UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this))
                || CameraProbe.isOemCameraAccessBlocked()) {
            finishAndRemoveTask();
            return;
        }
        exitFrame = new CameraExitFrame(findViewById(R.id.main), this::finishAndRemoveTask);
        birdseyeView.prepareForClose(exitFrame::capture);
        sideCameraPanel.prepareForClose(exitFrame::capture);
        if (previewRunning) exitFrame.capture(findViewById(R.id.surfaceView));
        exitFrame.start();
    }

    private void endParkCloseView() {
        SignalService.onParkCloseViewStopped(parkCloseViewId);
        if (parkCloseViewId != null && parkCloseViewId.equals(sForegroundCameraViewId))
            sForegroundCameraViewId = null;
        parkCloseViewId = null;
    }

    private void applyCameraIntent(Intent intent) {
        if(intent==null||!ACTION_SHOW_CAMERA.equals(intent.getAction()))return;
        int index=intent.getIntExtra(SignalService.EXTRA_CAMERA_INDEX,currentVideoIndex);
        for(CameraIndex camera:CameraIndex.values())if(camera.getVideoIndex()==index){currentVideoIndex=index;return;}
    }

    private static final int SWIPE_THRESHOLD_PX = 140;
    private static final int REQ_DASHCAM_USB_FOLDER = 1842;

    private SurfaceHolder surfaceHolder;
    private SideCameraPanel sideCameraPanel;
    private com.drivehub.kamera.birdseye.BirdseyeView birdseyeView;
    private com.drivehub.kamera.parking.PdcReader pdcReader;
    private com.drivehub.kamera.steering.SteeringReader steeringReader;
    private com.drivehub.kamera.parking.PdcOverlayView pdcOverlay;
    private com.drivehub.kamera.tow.TrailerOverlayView trailerOverlay;
    private final android.os.Handler towUiHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable towUiTick=new Runnable(){public void run(){
        if(!previewResumed)return;
        onTowModeState(com.drivehub.kamera.tow.TowModeReader.latestState());
        towUiHandler.postDelayed(this,250);
    }};
    private com.drivehub.kamera.tow.TowModeGeometry towCrop;
    private com.drivehub.kamera.tow.TowMode.State oemTowMode=com.drivehub.kamera.tow.TowMode.State.UNKNOWN;
    private boolean pdcActive;
    private boolean towZoomEnabled=true;
    private ImageButton towZoomButton;
    private com.drivehub.kamera.parking.CameraGuidelineView cameraGuidelines;
    private TextView tvStatus;
    private View recordingStatusPill;
    private View recordingStatusDot;
    private TextView tvRecordingStatus;
    private Button btnRecordTestClip;
    private int currentVideoIndex = CameraIndex.FRONT.getVideoIndex();
    private int activePreviewCameraIndex = -1;
    private boolean previewRunning = false;
    // A dedicated sink keeps a delayed detach isolated from the overlay and tile outputs.
    private static final ExecutorService PREVIEW_IO = Executors.newSingleThreadExecutor(
            job -> new Thread(job, "Main-preview"));
    private volatile PreviewRequest previewRequest;

    private static final class PreviewRequest {
        final int camera;
        final Surface surface;
        final long handoff;
        boolean attached; // Accessed only on PREVIEW_IO.

        PreviewRequest(int camera, Surface surface, long handoff) {
            this.camera = camera;
            this.surface = surface;
            this.handoff = handoff;
        }
    }
    private boolean previewPausedForTestClip = false;
    private boolean previewResumed = false;
    private final android.os.Handler previewRetryHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private int previewRetryAttempts;
    private final Runnable previewRetry=()->{
        if(previewResumed&&SignalService.isReverseActive()
                &&!UiPrefs.shouldYieldToOem(UiPrefs.getPrefs(this)))startPreviewIfReady();
    };
    private boolean stoppedForLauncher = true;
    private float downX = 0f;
    private float downY = 0f;

    private static volatile boolean sMainVisible = false;
    private static volatile boolean sSettingsDialogOpen = false;
    private final SettingsAppearanceController appearanceController = new SettingsAppearanceController(this);
    private final OtaController otaController = new OtaController(this);
    private final SettingsDialogController settingsDialog = new SettingsDialogController(
            this, appearanceController, otaController, this::applyWarningVisibility);
    private final SharedPreferences.OnSharedPreferenceChangeListener cameraAccessListener = (prefs, key) -> {
        if (UiPrefs.KEY_PARKING_TOW_MODE.equals(key)) {
            towZoomEnabled=true;
            updateTowMode();
        }
        if (UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED.equals(key) || UiPrefs.KEY_OEM_AVM_ACTIVE.equals(key)
                || UiPrefs.KEY_OEM_AVM_COEXIST.equals(key) || UiPrefs.KEY_OEM_MANUAL_VISIT.equals(key) || UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED.equals(key)) startPreviewIfReady();
    };

    public static void setSettingsDialogOpen(boolean open) {
        sSettingsDialogOpen = open;
    }

    public static boolean isSettingsDialogOpen() {
        return sSettingsDialogOpen;
    }

    private final BroadcastReceiver cameraRouteReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (!SignalService.ACTION_ROUTE_CAMERA.equals(intent.getAction())) return;
            // The side camera stays while the driver picks a space on it. Guided to it, the camera is the
            // gear's: the turn signal would otherwise put a side camera over the path to follow.
            if (spotPicker != null && spotPicker.isOpen() || birdseyeView.guide().isGuiding()) return;
            routeMainCamera(intent.getIntExtra(SignalService.EXTRA_CAMERA_INDEX, currentVideoIndex));
        }
    };

    private void routeMainCamera(int idx) {
        if (idx == currentVideoIndex) return;
        currentVideoIndex = idx;
        if (tvStatus != null) {
            tvStatus.setText(getString(R.string.main_preview_status, cameraLabel(currentVideoIndex)));
        }
        startPreviewIfReady();
    }

    // --- Guided parking: the space picked on a side camera, then the gear's camera ---------------

    private com.drivehub.kamera.parking.SpotPickerView spotPicker;
    private com.drivehub.kamera.birdseye.MainCameraLayout mainLayout;
    /** The picker is for a stopped car: above this, or with no speed reading, it does not open and closes. */
    private static final float SPOT_PICK_MAX_KMH = 10;
    private static final long SPOT_CHECK_MS = 500, GUIDE_FOLLOW_MS = 250;
    private boolean guideReverse;

    /**
     * Side camera on the main view, enlarged over the window, the picker over it. Refused, visibly,
     * unless the car is stopped. Returns whether the picker opened.
     */
    private boolean pickSpot(boolean left, String from) {
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        // Not under the settings dialog, nor while another window covers the view.
        if (!UiPrefs.isDevGuidedParkingEnabled(prefs) || !previewResumed || isSettingsDialogOpen()) return false;
        float speed = com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader.readSpeedKmhOrNaN();
        if (!(speed <= SPOT_PICK_MAX_KMH)) {
            Toast.makeText(this, R.string.guide_pick_stop, Toast.LENGTH_SHORT).show();
            DevRuntimeLog.add("Guide", "spot pick refused (" + from + "), speed " + speed);
            return true; // refused visibly: the double tap must not also enlarge the side panel
        }
        // The guide lives on the 2D top view.
        if (prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D, false))
            prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_3D, false).commit();
        if (!spotPicker.open(left, birdseyeView.guide(), this::spotPicked)) {
            Toast.makeText(this, R.string.guide_pick_no_calibration, Toast.LENGTH_SHORT).show();
            return true;
        }
        routeMainCamera((left ? CameraIndex.LEFT : CameraIndex.RIGHT).getVideoIndex());
        mainLayout.enlarge(R.id.mainCameraPanel);
        previewRetryHandler.removeCallbacks(spotSpeedCheck);
        previewRetryHandler.postDelayed(spotSpeedCheck, SPOT_CHECK_MS);
        DevRuntimeLog.add("Guide", "spot pick " + (left ? "left" : "right") + " (" + from + ")");
        return true;
    }

    private final Runnable spotSpeedCheck = new Runnable() {
        @Override public void run() {
            if (!spotPicker.isOpen()) return;
            float speed = com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader.readSpeedKmhOrNaN();
            if (!(speed <= SPOT_PICK_MAX_KMH)) {
                Toast.makeText(MainActivity.this, R.string.guide_pick_stop, Toast.LENGTH_SHORT).show();
                spotPicker.close(false);
                return;
            }
            previewRetryHandler.postDelayed(this, SPOT_CHECK_MS);
        }
    };

    /** Picked or cancelled: back to the gear's camera; picked, the camera then follows the gear. */
    private void spotPicked(boolean confirmed) {
        previewRetryHandler.removeCallbacks(spotSpeedCheck);
        mainLayout.restore(); // the top view comes back beside the gear's camera
        DevRuntimeLog.add("Guide", confirmed ? "spot confirmed" : "spot pick cancelled");
        showGearCamera();
    }

    /** The gear's camera now, then on each change of gear while the guide is on. */
    private void showGearCamera() {
        guideReverse = com.drivehub.kamera.parking.GuidedParkingView.reverse();
        routeMainCamera((guideReverse ? CameraIndex.REAR : CameraIndex.FRONT).getVideoIndex());
        previewRetryHandler.removeCallbacks(guideFollow);
        if (birdseyeView.guide().isGuiding()) previewRetryHandler.postDelayed(guideFollow, GUIDE_FOLLOW_MS);
    }

    /** While guided: R shows the rear camera, any other gear the front one, on each change of gear. */
    private final Runnable guideFollow = new Runnable() {
        @Override public void run() {
            if (!previewResumed || !birdseyeView.guide().isGuiding()) return;
            boolean reverse = com.drivehub.kamera.parking.GuidedParkingView.reverse();
            // Picking again while guided: the side camera stays, closing the picker sets the gear's.
            if (reverse != guideReverse && !spotPicker.isOpen()) {
                guideReverse = reverse;
                routeMainCamera((reverse ? CameraIndex.REAR : CameraIndex.FRONT).getVideoIndex());
            }
            previewRetryHandler.postDelayed(this, GUIDE_FOLLOW_MS);
        }
    };

    private final com.drivehub.kamera.parking.ObstacleCameraPolicy obstacleCamera =
            new com.drivehub.kamera.parking.ObstacleCameraPolicy();

    /** #156: the PDC reader publishes on the main thread, so the main view can follow it here. */
    private void onPdcSnapshot(com.drivehub.kamera.parking.PdcSnapshot snapshot) {
        birdseyeView.setPdcSnapshot(snapshot);
        if (!UiPrefs.isParkingObstacleCameraEnabled(UiPrefs.getPrefs(this))) return;
        // Picking a space, or guided to it: the camera is the side picked, then the gear's.
        if (spotPicker.isOpen() || birdseyeView.guide().isGuiding()) return;
        int target = obstacleCamera.decide(snapshot, SystemClock.elapsedRealtime(), currentVideoIndex);
        if (target != com.drivehub.kamera.parking.ObstacleCameraPolicy.NONE) routeMainCamera(target);
    }

    private final BroadcastReceiver recordingStatusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (!RecordingService.ACTION_STATUS_CHANGED.equals(intent.getAction())) return;
            renderRecordingStatus(
                    intent.getStringExtra(RecordingService.EXTRA_STATUS),
                    intent.getIntExtra(RecordingService.EXTRA_ACTIVE_CAMERAS, 0),
                    intent.getIntExtra(RecordingService.EXTRA_TOTAL_CAMERAS, 4),
                    intent.getStringExtra(RecordingService.EXTRA_LAST_ERROR)
            );
        }
    };

    public static boolean isMainVisible() {
        return sMainVisible;
    }

    public static boolean shouldBlockOverlay() {
        return sMainVisible || sSettingsDialogOpen;
    }

    @SuppressWarnings("deprecation")
    public void openDashcamUsbFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_DASHCAM_USB_FOLDER);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.settings_dashcam_storage_select_failed, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("WrongConstant") // takeFlags is masked to the two allowed URI grant flags below.
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_DASHCAM_USB_FOLDER
                || resultCode != RESULT_OK
                || data == null) {
            return;
        }
        Uri treeUri = data.getData();
        if (treeUri == null) {
            Toast.makeText(this, R.string.settings_dashcam_storage_select_failed, Toast.LENGTH_LONG).show();
            return;
        }
        int takeFlags = data.getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (takeFlags != 0) {
            try {
                getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
            } catch (SecurityException ignored) {
                // The selected mount is used through its native file path. Persisting the URI
                // permission is helpful on stock Android but not required on the system image.
            }
        }
        settingsDialog.onDashcamUsbTreeSelected(treeUri);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        towZoomEnabled=savedInstanceState==null||savedInstanceState.getBoolean(STATE_TOW_ZOOM,true);
        reverseForegroundUserOpen=savedInstanceState==null&&isUserCameraOpen(getIntent());
        parkCloseViewId = savedInstanceState != null ? savedInstanceState.getString(STATE_PARK_CLOSE_VIEW) : null;
        parkingSession = savedInstanceState != null ? savedInstanceState.getString(STATE_PARKING_SESSION)
                : ACTION_SHOW_CAMERA.equals(getIntent().getAction())
                ? getIntent().getStringExtra(SignalService.EXTRA_PARKING_SESSION) : null;
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){closeFromUser();}
        });
        applyCameraIntent(getIntent());
        EdgeToEdge.enable(this);
        UiPrefs.migrateLegacyPrefsIfNeeded(this);
        SignalService.refreshCameraAccess(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = AppSystemBars.contentInsets(insets,
                    UiPrefs.isStatusBarVisible(UiPrefs.getPrefs(this)));
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
        AppSystemBars.apply(getWindow());

        sideCameraPanel = findViewById(R.id.sideCameraPanel);
        birdseyeView = findViewById(R.id.birdseyeView);
        pdcOverlay=findViewById(R.id.pdcOverlay);
        towZoomButton=findViewById(R.id.btnTowZoom);
        towZoomButton.setOnClickListener(v->{towZoomEnabled=!towZoomEnabled;updateTowMode();});
        trailerOverlay=findViewById(R.id.trailerOverlay);
        findViewById(R.id.btnTrailerReset).setOnClickListener(v->com.drivehub.kamera.tow.TrailerRuntime.resetAligned());
        trailerOverlay.bind(birdseyeView::scene,
                ()->currentVideoIndex==CameraIndex.REAR.getVideoIndex()&&!UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this)),
                ()->previewResumed&&previewRunning&&activePreviewCameraIndex==CameraIndex.REAR.getVideoIndex()
                    ?CameraProbe.previewSinkCaptureAgeMs(activePreviewCameraIndex,CameraProbe.MAIN_ACTIVITY_SINK):-1,
                findViewById(R.id.trailerStatus),findViewById(R.id.btnTrailerReset));
        pdcOverlay.bind(birdseyeView::scene,birdseyeView.pdcGeometry(),findViewById(R.id.pdcStatus),
                ()->SignalService.isReverseActive()&&currentVideoIndex==CameraIndex.REAR.getVideoIndex(),
                ()->previewResumed&&previewRunning&&activePreviewCameraIndex==CameraIndex.REAR.getVideoIndex()
                        ?CameraProbe.previewSinkCaptureAgeMs(activePreviewCameraIndex, CameraProbe.MAIN_ACTIVITY_SINK):-1);
        cameraGuidelines=findViewById(R.id.cameraGuidelines);
        cameraGuidelines.bind(birdseyeView::scene,birdseyeView::cameraGuidanceFrame,
                // Tow-bar zoom shows only the hitch area; active guidelines are meaningless there.
                ()->{CameraIndex camera=CameraIndex.fromVideoIndex(currentVideoIndex);
                    return camera==CameraIndex.REAR&&towCrop==com.drivehub.kamera.tow.TowModeGeometry.FOCUSED?null:camera;},
                ()->previewResumed&&previewRunning&&activePreviewCameraIndex==currentVideoIndex
                        ?CameraProbe.previewSinkCaptureAgeMs(activePreviewCameraIndex,CameraProbe.MAIN_ACTIVITY_SINK):-1);
        sideCameraPanel.bindGuides(birdseyeView::scene,birdseyeView::cameraGuidanceFrame);
        spotPicker=findViewById(R.id.spotPicker);
        birdseyeView.guide().onPickSide=left->pickSpot(left,"arrow");
        cameraGuidelines.bindGuide(birdseyeView.guide());
        birdseyeView.guide().onHiddenEnd=()->steeringReader.stop();
        mainLayout=findViewById(R.id.main);
        mainLayout.onSidePick=left->pickSpot(left,"double tap");
        pdcReader=new com.drivehub.kamera.parking.PdcReader(this,this::onPdcSnapshot);
        steeringReader=new com.drivehub.kamera.steering.SteeringReader(this,birdseyeView::setSteeringSnapshot);
        SurfaceView surfaceView = findViewById(R.id.surfaceView);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.addCallback(this);

        tvStatus = findViewById(R.id.tvStatus);
        if (tvStatus != null) {
            tvStatus.setText(getString(R.string.main_preview_status, cameraLabel(currentVideoIndex)));
        }
        recordingStatusPill = findViewById(R.id.recordingStatusPill);
        recordingStatusDot = findViewById(R.id.recordingStatusDot);
        tvRecordingStatus = findViewById(R.id.tvRecordingStatus);

        ImageButton btnSettings = sideCameraPanel.findViewById(R.id.btnSettings);
        btnSettings.setOnClickListener(v -> settingsDialog.show());

        ImageButton btnClose = sideCameraPanel.findViewById(R.id.btnClose);
        btnClose.setOnClickListener(v -> closeFromUser());
        sideCameraPanel.findViewById(R.id.btnDashcamReview).setOnClickListener(v -> startActivity(
                new Intent(this, com.drivehub.kamera.dashcam.review.DashcamReviewActivity.class)));

        btnRecordTestClip = findViewById(R.id.btnRecordTestClip);
        btnRecordTestClip.setOnClickListener(v -> {
            SharedPreferences prefs = UiPrefs.getPrefs(this);
            if (!DashcamSettingsController.isTestRecordEnabled(prefs) || UiPrefs.isOemCameraAccessBlocked(prefs)) {
                return;
            }
            int testDurationSec = DashcamSettingsController.getTestRecordDurationSec(prefs);
            renderRecordingStatus(RecordingService.STATUS_STARTING, 0, 4, "");
            btnRecordTestClip.setEnabled(false);
            btnRecordTestClip.setText(getString(R.string.main_button_record_test_running, testDurationSec));
            previewPausedForTestClip = true;
            stopPreview();
            try {
                RecordingService.startTestClip(this, testDurationSec);
            } catch (Throwable t) {
                renderRecordingStatus(RecordingService.STATUS_ERROR, 0, 4, t.getClass().getSimpleName());
            }
        });

        Button btnTriggerEventSave = findViewById(R.id.btnTriggerEventSave);
        btnTriggerEventSave.setOnClickListener(v -> RecordingService.triggerEventSaveOrFutureOnly(this));

        applyStoredRecordingStatus();
        refreshTestRecordButtonState();

        appearanceController.applyMainUiIconColors();
        applyWarningVisibility();

        try {
            // Keep the active IPK mirror and existing vehicle listeners running when
            // returning to the app; starting the service again would re-register them.
            if (!SignalService.isRunning()) SignalService.start(this);
        } catch (Throwable ignored) {
        }

        surfaceView.setOnTouchListener((v, event) -> {
            if (event == null) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    return true;
                case MotionEvent.ACTION_UP:
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    if (Math.abs(dx) > Math.abs(dy)) {
                        if (dx > SWIPE_THRESHOLD_PX) currentVideoIndex = CameraIndex.RIGHT.getVideoIndex();
                        else if (dx < -SWIPE_THRESHOLD_PX) currentVideoIndex = CameraIndex.LEFT.getVideoIndex();
                        else return true;
                    } else {
                        if (dy < -SWIPE_THRESHOLD_PX) currentVideoIndex = CameraIndex.FRONT.getVideoIndex();
                        else if (dy > SWIPE_THRESHOLD_PX) currentVideoIndex = CameraIndex.REAR.getVideoIndex();
                        else return true;
                    }
                    if (tvStatus != null) {
                        tvStatus.setText(getString(R.string.main_preview_status, cameraLabel(currentVideoIndex)));
                    }
                    startPreviewIfReady();
                    return true;
            }
            return false;
        });
    }

    @Override
    protected void onResume() {
        SignalService.traceCameraEvent("MainActivity onResume");
        super.onResume();
        previewResumed = true; stoppedForLauncher = false;
        ParkClosePolicy.Request pending = SignalService.pendingParkClose(parkCloseViewId);
        if (pending != null && closeOnPark(pending.viewId, pending.transition)) return;
        SignalService.refreshCameraAccess(this);
        resumedCamera=new java.lang.ref.WeakReference<>(this);
        SignalService.onMainCameraResumed(this,reverseForegroundUserOpen);
        reverseForegroundUserOpen=false;
        AppSystemBars.apply(getWindow());
        if (!SignalService.onParkingActivityShown(parkingSession)) parkingSession = null;
        if (RecordingService.isSurveillanceActive(this) && !RecordingService.isRunning()) {
            try { RecordingService.startIfDashcamEnabled(this); }
            catch (RuntimeException error) {
                com.drivehub.kamera.remote.RemoteRecording.state(this, "error", "foreground_start_rejected", "", -1, "");
            }
        }
        sideCameraPanel.resumeDisplay();
        birdseyeView.resumeDisplay();
        cameraGuidelines.resumeDisplay();
        steeringReader.start();
        if (birdseyeView.guide().isGuiding() && !spotPicker.isOpen()) showGearCamera();
        trailerOverlay.resumeDisplay();
        towUiHandler.removeCallbacks(towUiTick);towUiHandler.post(towUiTick);
        startPreviewIfReady();
    }

    @Override
    protected void onPause() {
        SignalService.traceCameraEvent("MainActivity onPause");
        if (exitFrame != null) exitFrame.finishNow();
        previewResumed = false;
        updateTowMode();
        if(resumedCamera.get()==this)resumedCamera.clear();
        SignalService.onMainCameraPaused(this);
        CameraHandoffController.demand("main", false);
        stopPreview();
        sideCameraPanel.pauseDisplay();
        birdseyeView.pauseDisplay();
        cameraGuidelines.pauseDisplay();
        // A manoeuvre under way keeps its position while another screen is in front.
        if (!birdseyeView.guide().isGuiding()) steeringReader.stop();
        trailerOverlay.pauseDisplay();towUiHandler.removeCallbacks(towUiTick);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) AppSystemBars.apply(getWindow());
    }

    @Override
    protected void onStart() {
        super.onStart();
        sMainVisible = true;
        if (parkCloseViewId == null) parkCloseViewId = java.util.UUID.randomUUID().toString();
        sForegroundCameraViewId = parkCloseViewId;
        SignalService.onParkCloseViewStarted(parkCloseViewId);
        UiPrefs.getPrefs(this).registerOnSharedPreferenceChangeListener(cameraAccessListener);
        if (settingsDialog.isOpen()) {
            sSettingsDialogOpen = true;
        }
        try {
            ContextCompat.registerReceiver(this,hardKeyCloseReceiver,new IntentFilter(ACTION_HARD_KEY_CLOSE),
                    ContextCompat.RECEIVER_EXPORTED);
            ContextCompat.registerReceiver(this, parkingCloseReceiver,
                    new IntentFilter(SignalService.ACTION_CLOSE_PARKING), ContextCompat.RECEIVER_NOT_EXPORTED);
            ContextCompat.registerReceiver(this, parkCloseReceiver,
                    new IntentFilter(SignalService.ACTION_CLOSE_ON_PARK), ContextCompat.RECEIVER_NOT_EXPORTED);
            ContextCompat.registerReceiver(
                    this,
                    cameraRouteReceiver,
                    new IntentFilter(SignalService.ACTION_ROUTE_CAMERA),
                    ContextCompat.RECEIVER_NOT_EXPORTED
            );
            ContextCompat.registerReceiver(
                    this,
                    recordingStatusReceiver,
                    new IntentFilter(RecordingService.ACTION_STATUS_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
            );
        } catch (Throwable ignored) {
        }
        OverlayService.hideOverlay(this);
        SignalService.requestRecheck();
        applyWarningVisibility();
        applyStoredRecordingStatus();
        refreshTestRecordButtonState();
    }

    @Override
    protected void onStop() {
        SignalService.traceCameraEvent("MainActivity onStop");
        super.onStop();
        sMainVisible = false; stoppedForLauncher = true;
        sSettingsDialogOpen = false;
        boolean retainReverseSession=SignalService.retainReverseSession(this);
        SignalService.onParkingActivityStopped(parkingSession, isChangingConfigurations(),retainReverseSession);
        if (!isChangingConfigurations()) endParkCloseView();
        if (!isChangingConfigurations()&&!retainReverseSession) parkingSession = null;
        UiPrefs.getPrefs(this).unregisterOnSharedPreferenceChangeListener(cameraAccessListener);
        // Re-apply signal/rearview overlay state once MainActivity stops blocking it.
        SignalService.requestRecheck();
        otaController.stop();
        try { unregisterReceiver(hardKeyCloseReceiver); } catch (IllegalArgumentException ignored) { }
        spotPicker.close(false);
        previewRetryHandler.removeCallbacks(guideFollow);
        try { unregisterReceiver(parkingCloseReceiver); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(parkCloseReceiver); } catch (IllegalArgumentException ignored) { }
        try {
            unregisterReceiver(cameraRouteReceiver);
        } catch (Throwable ignored) {
        }
        try {
            unregisterReceiver(recordingStatusReceiver);
        } catch (Throwable ignored) {
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean(STATE_TOW_ZOOM,towZoomEnabled);
        state.putString(STATE_PARKING_SESSION, parkingSession);
        state.putString(STATE_PARK_CLOSE_VIEW, parkCloseViewId);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        SignalService.traceCameraEvent("MainActivity onDestroy");
        if (exitFrame != null) exitFrame.clear();
        super.onDestroy();
        birdseyeView.guide().onHiddenEnd=null; // closed below; the guide itself ends with its window
        settingsDialog.dismiss();
        sMainVisible = false;
        otaController.stop();
        if(pdcReader!=null)pdcReader.close();
        if(steeringReader!=null)steeringReader.close();
        towUiHandler.removeCallbacks(towUiTick);
        stopPreview();
    }

    private void applyWarningVisibility() {
        boolean show = UiPrefs.isSafetyWarningEnabled(UiPrefs.getPrefs(this));
        int visibility = show ? View.VISIBLE : View.GONE;
        View bg = findViewById(R.id.bg_tishi);
        View banner = findViewById(R.id.warningBanner);
        if (bg != null) bg.setVisibility(visibility);
        if (banner != null) banner.setVisibility(visibility);
    }

    private void applyStoredRecordingStatus() {
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        RecordingService.resetPersistedStatusIfStale(prefs);
        RecordingService.PersistedStatus s = RecordingService.readPersistedStatus(prefs);
        renderRecordingStatus(s.status, s.activeCameras, s.totalCameras, s.lastError);
    }

    private void renderRecordingStatus(String status, int activeCameras, int totalCameras, String lastError) {
        if (recordingStatusPill == null || recordingStatusDot == null || tvRecordingStatus == null) return;
        if (status == null || RecordingService.STATUS_OFF.equals(status)) {
            recordingStatusPill.setVisibility(View.GONE);
            resetTestClipButton();
            restartPreviewAfterTestClipIfNeeded();
        } else {
            recordingStatusPill.setVisibility(View.VISIBLE);
            if (RecordingService.STATUS_RECORDING.equals(status)) {
                if (btnRecordTestClip != null) btnRecordTestClip.setEnabled(false);
                recordingStatusDot.setVisibility(View.VISIBLE);
                tvRecordingStatus.setText(getString(R.string.main_recording_indicator, activeCameras, totalCameras));
            } else if (RecordingService.STATUS_PAUSED_OEM.equals(status)) {
                if (btnRecordTestClip != null) btnRecordTestClip.setEnabled(false);
                recordingStatusDot.setVisibility(View.GONE);
                tvRecordingStatus.setText(R.string.main_recording_paused_oem);
            } else if (RecordingService.STATUS_STARTING.equals(status)) {
                if (btnRecordTestClip != null) btnRecordTestClip.setEnabled(false);
                recordingStatusDot.setVisibility(View.VISIBLE);
                tvRecordingStatus.setText(R.string.main_recording_starting);
            } else {
                if (activeCameras <= 0) resetTestClipButton();
                recordingStatusDot.setVisibility(View.GONE);
                String error = lastError == null || lastError.trim().isEmpty() ? status : lastError.trim();
                tvRecordingStatus.setText(getString(R.string.main_recording_error, error));
                if (activeCameras <= 0) restartPreviewAfterTestClipIfNeeded();
            }
        }
        settingsDialog.onRecordingStatusChanged(status, activeCameras, totalCameras, lastError);
    }

    private void resetTestClipButton() {
        if (btnRecordTestClip == null) return;
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        boolean enabled = DashcamSettingsController.isTestRecordEnabled(prefs);
        int durationSec = DashcamSettingsController.getTestRecordDurationSec(prefs);
        btnRecordTestClip.setVisibility(enabled ? View.VISIBLE : View.GONE);
        btnRecordTestClip.setEnabled(enabled && !RecordingService.isSurveillanceActive(this));
        btnRecordTestClip.setText(getString(R.string.main_button_record_test_30s, durationSec));
    }

    public void refreshTestRecordButtonState() {
        if (btnRecordTestClip == null) return;
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        boolean settingEnabled = DashcamSettingsController.isTestRecordEnabled(prefs);
        int durationSec = DashcamSettingsController.getTestRecordDurationSec(prefs);
        btnRecordTestClip.setVisibility(settingEnabled ? View.VISIBLE : View.GONE);
        // A running test clip owns the button's enabled state and label — set by the click
        // handler, cleared via renderRecordingStatus(STATUS_OFF) → resetTestClipButton().
        if (previewPausedForTestClip) {
            return;
        }
        String status = RecordingService.readPersistedStatus(prefs).status;
        boolean recordingInProgress = RecordingService.STATUS_RECORDING.equals(status)
                || RecordingService.STATUS_STARTING.equals(status)
                || RecordingService.STATUS_PAUSED_OEM.equals(status);
        btnRecordTestClip.setText(getString(R.string.main_button_record_test_30s, durationSec));
        btnRecordTestClip.setEnabled(settingEnabled && !recordingInProgress && !RecordingService.isSurveillanceActive(this));
    }

    private void restartPreviewAfterTestClipIfNeeded() {
        if (!previewPausedForTestClip) return;
        previewPausedForTestClip = false;
        startPreviewIfReady();
    }

    private void startPreviewIfReady() {
        if (exitFrame != null) {
            if (UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this))) {
                exitFrame.finishNow();
                exitFrame.clear();
                stopPreview();
            }
            return;
        }
        updateTowMode();
        CameraHandoffController.demand("main", previewResumed && !previewPausedForTestClip
                && surfaceHolder != null && surfaceHolder.getSurface().isValid());
        long handoffGeneration = CameraHandoffController.generation();
        boolean blocked = UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this));
        View pausedMessage = findViewById(R.id.mainPreviewOemPaused);
        if (pausedMessage != null) pausedMessage.setVisibility(blocked ? View.VISIBLE : View.GONE);
        if (!previewResumed || previewPausedForTestClip || blocked) {
            stopPreview();
            if (blocked && tvStatus != null) tvStatus.setText(R.string.side_camera_oem_paused);
            return;
        }
        if (surfaceHolder == null || surfaceHolder.getSurface() == null ||
                !surfaceHolder.getSurface().isValid()) {
            if (tvStatus != null) tvStatus.setText(R.string.main_surface_not_ready);
            return;
        }
        Surface surface = surfaceHolder.getSurface();
        PreviewRequest previous = previewRequest;
        if (previous != null && previous.camera == currentVideoIndex && previous.surface == surface
                && previous.handoff == handoffGeneration) {
            CameraHandoffController.ready("main", previewRunning, handoffGeneration);
            return;
        }
        releasePreviewRequest();
        CameraHandoffController.ready("main", false, handoffGeneration);
        PreviewRequest request = new PreviewRequest(currentVideoIndex, surface, handoffGeneration);
        previewRequest = request;
        PREVIEW_IO.execute(() -> openPreview(request));
    }

    private void onTowModeState(com.drivehub.kamera.tow.TowMode.State state) {
        if(state==com.drivehub.kamera.tow.TowMode.State.OFF
                &&oemTowMode==com.drivehub.kamera.tow.TowMode.State.ON)towZoomEnabled=true;
        oemTowMode=state;
        updateTowMode();
    }

    private void updateTowMode() {
        if(towZoomButton==null)return;
        com.drivehub.kamera.tow.TowMode.Mode mode=UiPrefs.getParkingTowMode(UiPrefs.getPrefs(this));
        // OEM towing disables PDC independently of our camera-only zoom override.

        boolean enablePdc=previewResumed&&oemTowMode!=com.drivehub.kamera.tow.TowMode.State.ON;
        birdseyeView.pdcGeometry().setEnabled(enablePdc);
        if(pdcActive!=enablePdc) {
            pdcActive=enablePdc;
            if(enablePdc) {pdcReader.start();pdcOverlay.resumeDisplay();}
            else {pdcReader.stop();pdcOverlay.pauseDisplay();}
        }
        boolean towAvailable=previewResumed&&currentVideoIndex==CameraIndex.REAR.getVideoIndex()
                &&com.drivehub.kamera.tow.TowMode.active(mode,oemTowMode);
        towZoomButton.setVisibility(towAvailable&&!UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this))
                ?View.VISIBLE:View.GONE);
        towZoomButton.setImageResource(towZoomEnabled?R.drawable.ic_zoom_out_material:R.drawable.ic_zoom_in_material);
        String zoomAction=getString(towZoomEnabled?R.string.tow_mode_normal_view:R.string.tow_mode_zoom_view);
        towZoomButton.setContentDescription(zoomAction);
        towZoomButton.setTooltipText(zoomAction);
        boolean focused=towAvailable&&towZoomEnabled;
        com.drivehub.kamera.tow.TowModeGeometry next=focused?com.drivehub.kamera.tow.TowModeGeometry.FOCUSED
                :com.drivehub.kamera.tow.TowModeGeometry.FULL;
        if(towCrop==next)return;
        towCrop=next;
        CameraProbe.setMainRearPreviewCrop(next.left,next.top,next.width,next.height);
        pdcOverlay.setMainRearCrop(next);
        trailerOverlay.setCrop(next);
    }

    private void openPreview(PreviewRequest request) {
        if (previewRequest != request) return;
        if (request.handoff != CameraHandoffController.generation()) {
            previewRetryHandler.post(() -> previewOpened(request, false));
            return;
        }
        long started = SystemClock.elapsedRealtime();
        try {
            request.attached = request.surface.isValid()
                    && CameraProbe.attachPreviewSink(request.camera, CameraProbe.MAIN_ACTIVITY_SINK, request.surface);
        } catch (RuntimeException failure) {
            Log.w("MainPreview", "Cannot attach camera " + request.camera, failure);
        }
        String timing = "main camera " + request.camera + " attach " + (request.attached ? "ready" : "failed")
                + " in " + (SystemClock.elapsedRealtime() - started) + " ms";
        Log.i("PreviewStartup", timing);
        DevRuntimeLog.add("Main preview", timing);
        boolean ok = request.attached;
        previewRetryHandler.post(() -> previewOpened(request, ok));
    }

    private void previewOpened(PreviewRequest request, boolean ok) {
        if (previewRequest != request) return;
        if (request.handoff != CameraHandoffController.generation()) {
            startPreviewIfReady();
            return;
        }
        if (!ok) previewRequest = null;
        CameraHandoffController.ready("main", ok, request.handoff);
        previewRunning = ok;
        activePreviewCameraIndex = ok ? request.camera : -1;
        previewRetryHandler.removeCallbacks(previewRetry);
        if(ok)previewRetryAttempts=0;
        else if(SignalService.isReverseActive()&&!UiPrefs.shouldYieldToOem(UiPrefs.getPrefs(this))
                &&previewRetryAttempts<6) {
            // OEM teardown can lag its close broadcast. Retry only this visible R session.
            previewRetryAttempts++;previewRetryHandler.postDelayed(previewRetry,500);
        }
        if (tvStatus != null) {
            tvStatus.setText(ok
                    ? getString(R.string.main_preview_status, cameraLabel(currentVideoIndex))
                    : getString(R.string.main_preview_stopped));
        }
    }

    private void releasePreviewRequest() {
        PreviewRequest request = previewRequest;
        previewRequest = null;
        previewRunning = false;
        activePreviewCameraIndex = -1;
        if (request != null) PREVIEW_IO.execute(() -> {
            if (request.attached) CameraProbe.detachPreviewSink(request.camera, CameraProbe.MAIN_ACTIVITY_SINK);
        });
    }

    private void stopPreview() {
        CameraHandoffController.ready("main", false, CameraHandoffController.generation());
        previewRetryHandler.removeCallbacks(previewRetry);previewRetryAttempts=0;
        if (previewRequest == null) return;
        releasePreviewRequest();
        if (tvStatus != null) tvStatus.setText(R.string.main_preview_stopped);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        startPreviewIfReady();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        CameraHandoffController.demand("main", false);
        stopPreview();
    }

    private String cameraLabel(int videoIndex) {
        CameraIndex ci = CameraIndex.fromVideoIndex(videoIndex);
        return ci != null
                ? getString(ci.getLabelResId())
                : getString(R.string.main_camera_label_unknown, videoIndex);
    }
}
