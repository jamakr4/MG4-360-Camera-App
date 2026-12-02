# Side-camera preview tile API

`PreviewTileService` lets another platform-signed app show one of the MG4 side-camera feeds
inside its own `Surface` — for example a launcher dashboard card that displays left or right
camera video. It is a small, exported **bound** service with a **signature-level permission**;
it is not an OEM replacement and does not expose the front or rear cameras.

The service reuses the app's existing camera path
(`CameraProbe.attachPreview`/`detachPreview`) and its camera-ownership handoff, so dashcam
recording, the floating overlays, the tile view, digital rearview and external camera handoff
continue to work. The external preview yields to the app's own previews whenever they share the
same camera output (see [Lifecycle and camera handoff](#lifecycle-and-camera-handoff)).
Access is limited to apps signed with the same platform certificate as this app (the app runs as
the system user, so this is a platform-only API).

## Permission

The app declares a signature permission:

```xml
<permission
    android:name="com.drivehub.kamera.permission.PREVIEW_TILE"
    android:protectionLevel="signature" />
```

A client must be signed with the same platform key and declare:

```xml
<uses-permission android:name="com.drivehub.kamera.permission.PREVIEW_TILE" />
```

Without the permission Android rejects `bindService()` with a `SecurityException`; the service
also re-checks the permission on every transaction as defence in depth. The client manifest
should also declare the package so Android 11+ package visibility does not hide it:

```xml
<queries>
    <package android:name="com.drivehub.kamera" />
</queries>
```

## Binding

| Item | Value |
| --- | --- |
| Package | `com.drivehub.kamera` |
| Service component | `com.drivehub.kamera/.camera.PreviewTileService` |
| Permission | `com.drivehub.kamera.permission.PREVIEW_TILE` |
| Bind action (informational) | `com.drivehub.kamera.action.BIND_PREVIEW_TILE` |

Bind by **explicit component**. The service declares no intent filter, so an implicit
`Intent(ACTION)` does not resolve; the action constant can still be set on the explicit Intent.
The exported component is the contract:

```java
Intent intent = new Intent(ACTION)
        .setComponent(new ComponentName("com.drivehub.kamera",
                "com.drivehub.kamera.camera.PreviewTileService"));
try {
    if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
        // Component missing (app version predates the feature) or not visible to this app.
        listener.onTileStatus(STATUS_BIND_FAILED, "preview tile service unavailable");
    }
} catch (SecurityException denied) {
    // This app is not signed with the platform key or forgot <uses-permission>.
    listener.onTileStatus(STATUS_PERMISSION_DENIED, "signature permission missing");
}
```

`STATUS_BIND_FAILED` (`-100`) is a **client-local** status: the server never sends it, and it is
deliberately different from the protocol's `STATUS_BUSY` (`-2`). `bindService()` returns
`false` only when the component cannot be resolved/created; a permission mismatch throws
`SecurityException` — catch both paths if you use binding as an availability test.

Call `detach()` before `unbindService()` (the example below does). `onUnbind()` is only called
when **all** clients have disconnected, so a client that unbinds without detaching can keep the
camera attached while a second bound client is still around; the second client then sees
`STATUS_BUSY` until the first client detaches, dies or unbinds last.

## Binder contract

The service has no AIDL file. `onBind()` returns a plain `android.os.Binder` whose
`onTransact()` implements five transactions. The transaction code is the first argument of
`IBinder.transact(code, data, reply, flags)` — it is *not* stored in the `Parcel`. Every request
parcel starts with the interface descriptor, which the service enforces:

```
DESCRIPTOR = "com.drivehub.kamera.camera.PreviewTileService"
```

Transactions must not be `FLAG_ONEWAY`: every transaction returns a result, and `attach()`/
`detach()` change camera state, so a oneway call is rejected before it has any side effect.
The reply has no AIDL exception header.

For an unexpected server-side failure the service writes a sentinel instead of throwing:
`-1` (`STATUS_INVALID_ARGUMENT`) for a wrong interface token, `-7` (`STATUS_INTERNAL_ERROR`) for
an internal exception, `-1` for `frameAgeMs()`, `0` for `isReady()` and `-1` for
`getApiVersion()`.

### Transaction codes

| Code | Name | Request fields after the interface token | Reply |
| --- | --- | --- | --- |
| 1 | `TRANSACTION_ATTACH` | `int videoIndex`, `int width`, `int height`, `Parcelable Surface` (`writeParcelable`), `IBinder deathToken` (`writeStrongBinder`) | `int status` |
| 2 | `TRANSACTION_DETACH` | none | `int status` |
| 3 | `TRANSACTION_FRAME_AGE_MS` | `int videoIndex` | `long frameAgeMs` (`-1` when unavailable) |
| 4 | `TRANSACTION_IS_READY` | none | `int` `1` = ready, `0` = not ready |
| 5 | `TRANSACTION_GET_API_VERSION` | none | `int` API version (`1`), or `-1` when not permitted |

`attach` arguments:

| Field | Type | Meaning |
| --- | --- | --- |
| `videoIndex` | int | `14` right camera, `16` left camera; any other index is rejected. |
| `width`, `height` | int | Advisory size hint, `1..4096`. Accepted for forward compatibility but **currently ignored** by the producer: the Surface buffer geometry is set to the native frame size (720 × 240, see [Frame format](#frame-format-and-orientation)) and the client scales. Values outside the range are rejected; pass your Surface size. |
| `Surface` | Parcelable | A Surface owned by the client, obtained from `SurfaceView.getHolder().getSurface()` or `TextureView.getSurfaceTexture()`. It must be valid when `attach` is called. |
| `deathToken` | IBinder | A **local** `Binder` created and kept alive by the client. The service links to its death, so a crashed client cannot leave the camera attached. A later same-camera `attach` may pass a new token: the service moves the death link to the newest token and unregisters the previous one. |

The same app (same UID) may call `attach` again to replace the Surface or switch camera; another
app gets `STATUS_BUSY` until the owner detaches. A second client from the same UID is treated as
the same consumer (the protocol identifies consumers by UID).

### API versioning

`getApiVersion()` returns `1` (`API_VERSION`). The version is bumped only for a change that
breaks the documented parcel layout; additive transactions/status values keep it. If a client
calls transaction 5 on a build that predates it, the `transact()` call fails (failed remote call,
empty reply) — treat that as "API unavailable", not as a stream failure.

### Example client (Java)

The helper below binds, checks the API version, attaches the current Surface, polls freshness,
detaches, and unbinds. Copy the constants from this table; the app does not share
`PreviewTileProtocol` with clients. `attach()`/`detach()` may block for the camera open/teardown
(tens to a few hundred ms) and run off the main thread; `unbind()` performs a synchronous detach
and should also be called from a worker thread.

```java
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class SideCameraTile implements ServiceConnection {
    private static final String TAG = "SideCameraTile";
    private static final String PACKAGE = "com.drivehub.kamera";
    private static final String SERVICE = "com.drivehub.kamera.camera.PreviewTileService";
    private static final String ACTION = "com.drivehub.kamera.action.BIND_PREVIEW_TILE";
    private static final String DESCRIPTOR = "com.drivehub.kamera.camera.PreviewTileService";
    private static final int TX_ATTACH = 1, TX_DETACH = 2, TX_FRAME_AGE_MS = 3,
            TX_IS_READY = 4, TX_API_VERSION = 5;
    private static final int CAMERA_RIGHT = 14, CAMERA_LEFT = 16;
    private static final int API_VERSION = 1;
    private static final int STATUS_OK = 0;
    /** Client-local; −2 is the protocol's STATUS_BUSY. */
    private static final int STATUS_BIND_FAILED = -100;
    private static final int STATUS_PERMISSION_DENIED = -6;

    interface Listener {
        void onTileStatus(int status, String detail);
    }

    private final Context context;
    private final Listener listener;
    private final IBinder deathToken = new Binder(); // kept alive while bound
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile IBinder service;
    private volatile Surface surface;
    private volatile int surfaceWidth = 720;
    private volatile int surfaceHeight = 240;
    private volatile int videoIndex = CAMERA_RIGHT; // written by selectCamera, read by io

    SideCameraTile(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void bind() {
        Intent intent = new Intent(ACTION).setComponent(new ComponentName(PACKAGE, SERVICE));
        try {
            if (!context.bindService(intent, this, Context.BIND_AUTO_CREATE)) {
                listener.onTileStatus(STATUS_BIND_FAILED, "service missing or not visible");
            }
        } catch (SecurityException denied) {
            listener.onTileStatus(STATUS_PERMISSION_DENIED, "signature permission missing");
        }
    }

    /** Call from a worker thread: detach may block while the camera is released. */
    void unbind() {
        detachBlocking(); // must complete before the binding goes away
        try {
            context.unbindService(this);
        } catch (IllegalArgumentException ignored) {
            // Already unbound.
        }
        io.shutdown();
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        service = binder;
        if (apiVersion() < API_VERSION) {
            listener.onTileStatus(STATUS_BIND_FAILED, "unsupported API version");
            return;
        }
        Surface current = surface;
        if (current != null && current.isValid()) {
            attachAsync(current, surfaceWidth, surfaceHeight);
        }
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        service = null;
    }

    @Override
    public void onBindingDied(ComponentName name) {
        service = null;
        listener.onTileStatus(STATUS_BIND_FAILED, "binding died");
    }

    @Override
    public void onNullBinding(ComponentName name) {
        service = null;
        listener.onTileStatus(STATUS_BIND_FAILED, "service returned no binder");
    }

    /** Call from SurfaceHolder.Callback.surfaceCreated/surfaceChanged. */
    void setSurface(Surface value, int width, int height) {
        surface = value;
        surfaceWidth = width;
        surfaceHeight = height;
        IBinder binder = service;
        if (binder == null) return;
        if (value == null || !value.isValid()) {
            detachAsync();
        } else {
            attachAsync(value, width, height);
        }
    }

    private int apiVersion() {
        IBinder binder = service;
        if (binder == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TX_API_VERSION, data, reply, 0)) return -1;
            return reply.readInt();
        } catch (RemoteException | RuntimeException failure) {
            return -1;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void attachAsync(Surface target, int width, int height) {
        io.execute(() -> {
            IBinder binder = service;
            if (binder == null) return;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(videoIndex);
                data.writeInt(width);
                data.writeInt(height);
                data.writeParcelable(target, 0);
                data.writeStrongBinder(deathToken);
                binder.transact(TX_ATTACH, data, reply, 0);
                int status = reply.readInt();
                listener.onTileStatus(status, status == STATUS_OK ? "attached" : "attach failed");
            } catch (RemoteException | RuntimeException failure) {
                Log.w(TAG, "attach failed", failure);
                listener.onTileStatus(-7, "attach exception");
            } finally {
                reply.recycle();
                data.recycle();
            }
        });
    }

    private void detachAsync() {
        io.execute(this::detachOnce);
    }

    /** Runs on the helper's io thread; unbind() submits it and waits for the result. */
    private void detachOnce() {
        IBinder binder = service;
        if (binder == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (binder.transact(TX_DETACH, data, reply, 0)) {
                int status = reply.readInt();
                listener.onTileStatus(status, "detached");
            }
        } catch (RemoteException | RuntimeException failure) {
            Log.w(TAG, "detach failed", failure);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void detachBlocking() {
        if (io.isShutdown()) return;
        try {
            io.submit(this::detachOnce).get(3, TimeUnit.SECONDS);
        } catch (Exception failure) {
            Log.w(TAG, "detach before unbind failed", failure);
        }
    }

    /** Safe to call from a UI refresh; cheap binder round trip. */
    long frameAgeMs() {
        IBinder binder = service;
        if (binder == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(videoIndex);
            if (!binder.transact(TX_FRAME_AGE_MS, data, reply, 0)) return -1;
            return reply.readLong();
        } catch (RemoteException | RuntimeException failure) {
            return -1;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** true while the service is producing fresh frames for this card. */
    boolean isReady() {
        IBinder binder = service;
        if (binder == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TX_IS_READY, data, reply, 0)) return false;
            return reply.readInt() != 0;
        } catch (RemoteException | RuntimeException failure) {
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    void selectCamera(boolean left) {
        int next = left ? CAMERA_LEFT : CAMERA_RIGHT;
        if (next == videoIndex) return;
        videoIndex = next;
        Surface current = surface;
        if (current != null && current.isValid()) {
            attachAsync(current, surfaceWidth, surfaceHeight); // switch camera on the same Surface
        }
    }
}
```

The width/height fields come from the Surface callback. They are hints today (the producer
sets the 720 × 240 buffer geometry itself), but values outside `1..4096` are rejected, so never
pass `0`. After
`detach()` returns, the client may `release()` its Surface; do not release it while an attach is
active — the producer posts into it until the detach completes.

## Camera indices

| Camera | `/dev/video` index | Exposed by this API |
| --- | --- | --- |
| Right (passenger side) | 14 | yes |
| Front | 15 | no |
| Left (driver side) | 16 | yes |
| Rear | 17 | no |

The values are `CameraIndex.RIGHT`/`CameraIndex.LEFT` inside the app. Only one camera is shown
per consumer at a time; switch cameras by calling `attach` again with the other index.

## Frame format and orientation

The produced frames are **720 × 240 RGBA** (`AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM`), at the
camera frame rate. This is not a bug: the V4L2 side cameras deliver a 720 × 480 UYVY buffer that
stacks the two interlaced fields, and the app's default main-preview path
(`CameraProbe.attachPreview`, the same call the turn-signal overlay uses) converts **one field**
(720 × 240). The 720 × 480 RGBA variant exists only on the app's *enhanced* deinterlacing path
(`CameraProbe.attachEnhancedPreview`, an optional signal-overlay quality setting) and this API
does not use it.

Implications for a consumer:

- The preview is **3:1 landscape**. Size the card's texture/video view for 3:1 (or letterbox/
  center-crop inside a different card shape); `attach()` width/height are hints and do not change
  the buffer geometry — the producer sets the Surface buffer size.
- Frames are **not rotated** (raw sensor orientation) and not mirrored or cropped, and carry no
  overlays. Use `SurfaceTexture.getTransformMatrix()` / a rotation matrix to display them.
- The app's *optional* turn-signal overlay setting "rotate to driving direction" rotates the
  left image 90° counter-clockwise and the right image 90° clockwise for the driving-direction
  view. This API does not apply that transform; a card that wants the same orientation applies
  the same rotation itself.
- While the service yields (app preview visible or camera handoff) it reports not-ready and
  removes its notification; the card may keep showing its last frame until the app's own preview
  takes the shared output, and receives fresh frames again when the service reattaches.

## Status codes

`attach()` and `detach()` return `int`; `0` is success, every failure is negative.

| Code | Name | Meaning / client action |
| --- | --- | --- |
| `0` | `STATUS_OK` | Accepted. Poll `isReady()`/`frameAgeMs()` for the actual stream. |
| `-1` | `STATUS_INVALID_ARGUMENT` | Not a side camera, size outside `1..4096`, null/invalid Surface, null/dead death token, or a malformed request (wrong interface token/non-Surface Parcelable). Fix the call; do not retry blindly. |
| `-2` | `STATUS_BUSY` | Another app already owns the external preview, or the app's own tile view / turn-signal overlay currently owns the shared preview. Retry when the app UI/overlay is gone. Not a bind failure — use a client-local status for that. |
| `-3` | `STATUS_BLOCKED` | Camera handoff or OEM 360/reverse currently owns the cameras. Retry after the handoff resumes. |
| `-4` | `STATUS_CAMERA_UNAVAILABLE` | The native camera preview could not be attached (device busy or unavailable). Retry later. A handoff that starts during the native attach can also produce `-4` instead of `-3` in that narrow race; if the app's own preview starts during the attach, the attach succeeds but the service yields immediately (polls report not-ready). |
| `-5` | `STATUS_NOT_OWNER` | `detach()` came from a different app than the one that attached. |
| `-6` | `STATUS_PERMISSION_DENIED` | Caller lacks `com.drivehub.kamera.permission.PREVIEW_TILE`. |
| `-7` | `STATUS_INTERNAL_ERROR` | Unexpected service-side failure or a camera operation that exceeded the service's 5 s transaction timeout (the operation may still complete later; the monitor reconciles). See logcat tag `PreviewTile`. |
| `-100` | `STATUS_BIND_FAILED` | Client-local only; never sent by the service. Binding returned false, the binding died, or the API version is unsupported. |

`frameAgeMs()` returns `-1` when no preview is attached for that camera, when the caller is not
the owner, while the preview is yielded, or before the first frame. `isReady()` is `1` only while
the attached preview produced a frame within the last 1500 ms. Frame age is measured on the
shared per-camera main-preview output, so a poll landing in the up-to-500 ms between the app's own
preview taking the output and the service yielding can briefly report the app preview's frames;
treat stale or frozen data as "not ready", not as proof of failure.

## Lifecycle and camera handoff

The service behaves like one of the app's own previews:

- `attach()` registers `CameraHandoffController.demand("preview-tile-<videoIndex>", true)` and
  reports `ready` through the same generation-token path as the overlay and tile view.
  `detach()` (or unbind) removes the demand and releases the camera output through
  `CameraProbe.detachPreview()` — unless the app's own preview owns that shared output at that
  moment (see below).
- **External handoff** (`com.drivehub.kamera.action.RELEASE_CAMERAS`): the native gate releases
  every preview output. Within one monitor tick (≤ 500 ms) the service reports not-ready,
  removes its notification and drops its handoff demand, so the handoff status is not affected
  by a bound card. On `RESUME_CAMERAS` it reattaches automatically while the client stays
  bound, provided the camera is free again, and re-registers the demand first.
- **OEM 360 / reverse / OEM takeover** (the same effective gate): identical yield and recovery.
- **App preview priority**: the app's four-camera tile view and its turn-signal overlay share
  the same main-preview output. While either is visible, `attach()` returns `STATUS_BUSY` and an
  attached service yields (not-ready, no handoff demand, notification removed) and retries every
  500 ms. **Residual race:** the visibility check and the native attach are not atomic; the
  app's own preview can start in the small window between them, and the service may briefly
  replace it (the app retries on its next Surface/preference event). On release the service
  never calls `detachPreview()` while an app preview is visible, but the same window exists
  between that check and the detach. The clean long-term fix is a dedicated native preview sink
  or an ownership query in the native API; both need changes outside this patch.
- **Client death**: the death token passed to `attach()` is watched with `linkToDeath`. If the
  client process dies, the service detaches, releases the camera and unregisters the demand.
  Calling `attach()` again with a newer token moves the death link to that token.
- **Client Surface destroyed**: the client must call `detach()` (or unbind) when its
  `SurfaceView`/`TextureView` Surface is destroyed; the service does not own that Surface. As a
  safety net the service releases an attachment after **5 s without a fresh frame** — before the
  first frame or after a stream freezes (a blocked native window post, a Surface that stopped
  consuming). It is skipped while the preview is yielded; recovery is then driven by the app
  preview/handoff state instead.
- **One consumer at a time**: a second app from a different UID gets `STATUS_BUSY` until the
  first consumer detaches. The same app may replace its camera or Surface with another
  `attach()` call. Call `detach()` before `unbindService()`; `onUnbind()` only fires when the
  last bound client disconnects, so a second binding defers the automatic release.
- The service shows a low-priority, silent, ongoing foreground notification while a preview is
  attached — from the attach attempt until the preview is released or yielded — so camera access
  remains allowed while the launcher (not this app) is in the foreground. Yielding stops the
  notification and the not-ready report; the app's own preview takes over the shared output when
  it attaches, and the card may keep its last frame until then.

## Validation

Local checks are host JVM unit tests plus a debug/release build; V4L2 camera hardware and the
real launcher require the vehicle.

```sh
./gradlew :app:testDebugUnitTest --tests 'com.drivehub.kamera.camera.PreviewTile*'
./gradlew :app:assembleDebug :app:assembleRelease
bash .github/security/check-permissions.sh
./gradlew :app:lintDebug   # optional locally; CI does not run lint
```

On the head unit, after binding a card once:

```sh
adb shell dumpsys activity services com.drivehub.kamera | grep -A 6 PreviewTileService
adb logcat -s PreviewTile CameraStreamManager CameraHandoff
```

Expected: the service is listed while bound; the notification appears while a preview is
attached and disappears within ~500 ms after the card yields to an app preview or a handoff; the
app's own turn-signal overlay still appears (the card yields); `CameraHandoff` log lines still
report `released`/`claimed` correctly with the card attached, and a `RESUME_CAMERAS` while the
card is yielded still reports `claimed` rather than `timeout`.

Vehicle acceptance still required:

- Bind from the real launcher card, both side cameras; check the 3:1 frame, orientation and
  freshness, and that the card scales the 720 × 240 buffer correctly.
- Release/Resume cameras from a companion app and from adb while the card is attached, and while
  the card is yielded (must report `claimed`).
- Turn signals, reverse, OEM 360 and OEM takeover while the card is attached: the card must yield
  and recover, and the app must not lose its own preview or dashcam recording.
- **Turn-signal overlay while the card is attached, then detach/unbind the card while the
  overlay is shown: the overlay's preview must keep working** (no black signal camera).
- Unbind, launcher restart, process death and reboot while the card is attached.
- Multi-camera: card on one side while the app records/previews the other side.
- Check that the card does not hold the camera when it is not visible (battery/heat), and whether
  the foreground notification is actually needed on the car build.

## Compatibility notes

- Vehicle target is Android 9 (API 28, AAOS); `minSdk` is 28. `targetSdk` is 36.
- **Foreground service**: the car's Android 9 permits a bound service to call `startForeground()`
  (the app's other camera services use the same pattern), so the notification is a compatibility
  measure for the platform's background-camera policy on that build. On Android 12+ a background
  `startForeground()` can throw `ForegroundServiceStartNotAllowedException`; the service catches
  it (no notification, camera access may then be restricted) and on Android 14+ the `camera`
  foreground-service type has while-in-use start restrictions. Whether the system-uid V4L2 path
  needs the foreground notification at all is unverified on the vehicle; the car test above
  covers it.
- Cross-process `Surface` handoff is standard Android `Parcelable` transport; the client must
  keep the Surface alive while the preview is attached and must not call `release()` on it
  before `detach()` completes.
- The service component does not exist in releases before this feature. Guard `bindService()`
  (boolean **and** `SecurityException`) rather than assuming the API is always present.
- The API is an explicit component with a signature permission and declares no intent filter, so
  it is not discoverable by implicit broadcast, action or category. The action constant is
  informational only.
- API version 1: additive transactions/status values keep the version, a changed parcel layout
  bumps it. Unknown transactions are passed to `Binder.onTransact()`, which fails the remote
  call; treat a failed `getApiVersion()`/`transact()` as an older service.
- **Trust boundary / denial of service**: any app signed with the platform key can bind (that is
  the intended model) and one of them can hold a camera output while producing frames. A loop of
  `attach`/`detach` calls repeatedly opens/closes the V4L2 device and posts/removes the
  notification; v1 has no rate limit or per-UID cooldown. This is inside the platform trust
  boundary but should be reviewed before opening the API to non-platform signers.
- No pixel data crosses Binder: the client owns the `Surface`, the producer posts directly into
  it; the transaction replies carry only status/age/ready values for the caller's own
  attachment.
