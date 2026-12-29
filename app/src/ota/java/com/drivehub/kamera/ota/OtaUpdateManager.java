package com.drivehub.kamera.ota;

import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import com.drivehub.kamera.R;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class OtaUpdateManager {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private OtaUpdateManager() {
    }

    interface CheckCallback {
        void onResult(UpdateInfo info);
    }

    static final class UpdateInfo {
        final boolean success;
        final boolean updateAvailable;
        final String currentVersion;
        final String latestVersion;
        final String releaseName;
        final String releaseNotes;
        final String downloadUrl;
        final String assetFileName;
        final String expectedSha256;
        final String message;
        final boolean prerelease;
        final boolean betaAllowed;
        final SourceStatus githubStatus;
        final SourceStatus gitlabStatus;
        final String resolvedSource;

        UpdateInfo(
                boolean success,
                boolean updateAvailable,
                String currentVersion,
                String latestVersion,
                String releaseName,
                String releaseNotes,
                String downloadUrl,
                String assetFileName,
                String expectedSha256,
                String message,
                boolean prerelease,
                boolean betaAllowed,
                SourceStatus githubStatus,
                SourceStatus gitlabStatus,
                String resolvedSource
        ) {
            this.success = success;
            this.updateAvailable = updateAvailable;
            this.currentVersion = currentVersion;
            this.latestVersion = latestVersion;
            this.releaseName = releaseName;
            this.releaseNotes = releaseNotes;
            this.downloadUrl = downloadUrl;
            this.assetFileName = assetFileName;
            this.expectedSha256 = expectedSha256;
            this.message = message;
            this.prerelease = prerelease;
            this.betaAllowed = betaAllowed;
            this.githubStatus = githubStatus;
            this.gitlabStatus = gitlabStatus;
            this.resolvedSource = resolvedSource;
        }

        UpdateInfo withStatuses(SourceStatus githubStatus, SourceStatus gitlabStatus, String resolvedSource) {
            return new UpdateInfo(
                    success,
                    updateAvailable,
                    currentVersion,
                    latestVersion,
                    releaseName,
                    releaseNotes,
                    downloadUrl,
                    assetFileName,
                    expectedSha256,
                    message,
                    prerelease,
                    betaAllowed,
                    githubStatus,
                    gitlabStatus,
                    resolvedSource
            );
        }
    }

    static final class SourceStatus {
        final String sourceName;
        final boolean available;
        final String detail;

        SourceStatus(String sourceName, boolean available, String detail) {
            this.sourceName = sourceName;
            this.available = available;
            this.detail = detail;
        }
    }

    interface VerifyCallback {
        void onResult(boolean success, String computedSha256, String message);
    }

    static void checkForUpdates(Context context, boolean allowBetaUpdates, CheckCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            UpdateInfo info = OtaReleaseFetcher.fetchLatestRelease(appContext, allowBetaUpdates);
            MAIN_HANDLER.post(() -> callback.onResult(info));
        });
    }

    // Downloading remains here because the UI already talks to the Android DownloadManager via this facade.
    static long enqueueDownload(Context context, UpdateInfo info) {
        if (info == null || info.downloadUrl == null || info.downloadUrl.isEmpty()) {
            throw new IllegalArgumentException("No APK download URL available.");
        }

        DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            throw new IllegalStateException("DownloadManager not available.");
        }

        String fileName = sanitizeFileName(
                (info.assetFileName == null || info.assetFileName.trim().isEmpty())
                        ? String.format(Locale.US, "mg4-360-cam-%s.apk", info.latestVersion)
                        : info.assetFileName
        );
        File targetFile = preparePublicDownloadFile(fileName);

        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(info.downloadUrl))
                .setTitle(context.getString(R.string.ota_download_title))
                .setDescription(context.getString(R.string.ota_download_version, info.latestVersion))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(targetFile))
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true);

        return dm.enqueue(request);
    }

    static void verifyDownloadedApk(Context context, long downloadId, Uri apkUri, UpdateInfo info, VerifyCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            OtaApkVerifier.VerificationResult result =
                    OtaApkVerifier.verifyDownloadedApk(appContext, downloadId, apkUri, info);
            MAIN_HANDLER.post(() -> callback.onResult(result.success, result.computedSha256, result.message));
        });
    }

    interface InstallCallback {
        /** fallback: this build may not install by itself; the APK has to be opened by hand. */
        void onResult(boolean fallback, String error);
    }

    private static final String ACTION_INSTALL_STATUS = "com.drivehub.kamera.ota.INSTALL_STATUS";

    /**
     * Installs the verified download through a PackageInstaller session. The SHA-256 is checked again
     * on the very bytes written into the session, so an APK swapped in public Downloads after the
     * verification cannot be installed.
     */
    static void installVerifiedApk(Context context, long downloadId, Uri apkUri, UpdateInfo info, InstallCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            android.content.pm.PackageInstaller installer = appContext.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params = new android.content.pm.PackageInstaller.SessionParams(
                    android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(appContext.getPackageName());
            int sessionId;
            try {
                sessionId = installer.createSession(params);
            } catch (Exception e) {
                MAIN_HANDLER.post(() -> callback.onResult(true, e.getClass().getSimpleName()));
                return;
            }
            try (android.content.pm.PackageInstaller.Session session = installer.openSession(sessionId)) {
                String computed;
                try (java.io.InputStream in = OtaApkVerifier.openApkStream(appContext, downloadId, apkUri);
                        java.io.OutputStream out = session.openWrite("base.apk", 0, -1)) {
                    computed = OtaApkVerifier.computeSha256(in, out);
                    session.fsync(out);
                }
                if (info == null || info.expectedSha256 == null || !computed.equalsIgnoreCase(info.expectedSha256)) {
                    session.abandon();
                    MAIN_HANDLER.post(() -> callback.onResult(false, "SHA256 mismatch"));
                    return;
                }
                listenForInstallStatus(appContext, callback);
                Intent status = new Intent(ACTION_INSTALL_STATUS).setPackage(appContext.getPackageName());
                session.commit(android.app.PendingIntent.getBroadcast(appContext, sessionId, status,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_MUTABLE).getIntentSender());
            } catch (Exception e) {
                try { installer.abandonSession(sessionId); } catch (RuntimeException ignored) { /* Already gone. */ }
                MAIN_HANDLER.post(() -> callback.onResult(false, e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        });
    }

    /** On success the app is replaced and this process ends; only a refusal or a prompt comes back. */
    private static void listenForInstallStatus(Context appContext, InstallCallback callback) {
        androidx.core.content.ContextCompat.registerReceiver(appContext, new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                int status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999);
                if (status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }
                context.unregisterReceiver(this);
                if (status != android.content.pm.PackageInstaller.STATUS_SUCCESS)
                    callback.onResult(false, intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
        }, new android.content.IntentFilter(ACTION_INSTALL_STATUS), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private static String sanitizeFileName(String fileName) {
        return fileName.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static File preparePublicDownloadFile(String fileName) {
        File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (downloadsDir == null) {
            throw new IllegalStateException("Public Downloads directory unavailable");
        }
        if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
            throw new IllegalStateException("Could not create public Downloads directory");
        }
        File targetFile = new File(downloadsDir, fileName);
        if (targetFile.exists() && !targetFile.delete()) {
            throw new IllegalStateException("Could not replace existing OTA package");
        }
        return targetFile;
    }
}
