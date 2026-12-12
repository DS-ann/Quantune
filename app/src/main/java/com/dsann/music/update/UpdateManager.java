package com.dsann.music.update;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.dsann.music.BuildConfig;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class UpdateManager {

    private static final String TAG = "UpdateManager";
    private static final String GITHUB_OWNER = "DS-ann";
    private static final String GITHUB_REPO = "Quantune";
    private static final String PREFS = "update_prefs";
    private static final long CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    private static final long DOWNLOAD_POLL_MS = 650L;
    private static final Pattern SHA256_PATTERN = Pattern.compile("(?i)([a-f0-9]{64})");

    private final Context appContext;
    private final WeakReference<Activity> activityReference;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean checking = new AtomicBoolean(false);
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final AtomicBoolean verifying = new AtomicBoolean(false);

    private volatile boolean hostResumed;
    private volatile boolean destroyed;
    // Once background mode is selected, no progress-dialog entry point may show it again.
    private volatile boolean progressUiSuppressed;

    private AlertDialog updateDialog;
    private AlertDialog progressDialog;
    private AlertDialog readyDialog;
    private AlertDialog permissionDialog;
    private LinearProgressIndicator progressIndicator;
    private TextView progressStatus;
    private TextView progressDetails;
    private GitHubReleaseClient.ReleaseInfo lastRelease;
    private GitHubReleaseClient.ReleaseInfo deferredRelease;

    private final Runnable pollRunnable = this::pollDownload;

    public UpdateManager(Activity activity) {
        this.appContext = activity.getApplicationContext();
        this.activityReference = new WeakReference<>(activity);
        this.progressUiSuppressed =
                preferences().getBoolean("download_run_in_background", false);
    }

    /**
     * Used by the About screen. Manual checks always run, even when automatic checks are disabled.
     */
    public void checkForUpdate(View rootView, String currentVersion) {
        checkForUpdate(currentVersion, false);
    }

    /**
     * Automatic checks are throttled; manual checks are not.
     */
    public void checkForUpdate(String currentVersion, boolean automatic) {
        if (destroyed || !checking.compareAndSet(false, true)) return;

        if (automatic) {
            SharedPreferences prefs = preferences();
            if (prefs.getBoolean("update_check_disabled", false)) {
                checking.set(false);
                return;
            }
            long lastCheck = prefs.getLong("last_update_check", 0L);
            if (System.currentTimeMillis() - lastCheck < CHECK_INTERVAL_MS) {
                checking.set(false);
                return;
            }
        }

        if (!automatic) {
            showSnackbar("Checking for Quantune updates...");
        }

        ioExecutor.execute(() -> {
            GitHubReleaseClient client = new GitHubReleaseClient(GITHUB_OWNER, GITHUB_REPO);
            GitHubReleaseClient.ReleaseInfo release = client.getLatestRelease();
            Exception error = client.getLastError();

            if (release != null) {
                preferences().edit().putLong("last_update_check", System.currentTimeMillis()).apply();
            }

            mainHandler.post(() -> {
                checking.set(false);
                if (destroyed) return;

                if (release == null) {
                    Log.w(TAG, "Update check failed", error);
                    if (!automatic) {
                        showMessageDialog(
                                "Couldn't check for updates",
                                error == null || error.getMessage() == null
                                        ? "Quantune couldn't reach GitHub Releases. Check your connection and try again."
                                        : "GitHub Releases couldn't be reached: " + error.getMessage(),
                                "Try again",
                                () -> checkForUpdate(currentVersion, false)
                        );
                    }
                    return;
                }

                if (!VersionUtils.isValidVersion(release.tagName)) {
                    Log.w(TAG, "Ignoring a release with an invalid version tag: " + release.tagName);
                    if (!automatic) {
                        showMessageDialog(
                                "Couldn't verify the update",
                                "The latest release has an invalid version tag. Try again later.",
                                "Check again",
                                () -> checkForUpdate(currentVersion, false)
                        );
                    }
                    return;
                }

                if (VersionUtils.isNewer(release.tagName, currentVersion)) {
                    lastRelease = release;
                    // Don't stack another updater prompt over a download or pending install.
                    if (preferences().getLong("download_id", -1L) >= 0L
                            || preferences().getString("pending_update_file", null) != null) {
                        deferredRelease = null;
                        return;
                    }
                    if (hostResumed) {
                        showUpdateAvailable(release);
                    } else {
                        deferredRelease = release;
                    }
                } else if (!automatic) {
                    showSnackbar("You're using the latest Quantune version.");
                }
            });
        });
    }

    public void downloadRelease(View rootView, GitHubReleaseClient.ReleaseInfo release) {
        startDownload(release);
    }

    public void onHostResumed() {
        if (destroyed) return;
        hostResumed = true;

        SharedPreferences prefs = preferences();
        long pendingVersionCode = prefs.getLong("pending_update_version_code", -1L);
        if (pendingVersionCode > 0L && BuildConfig.VERSION_CODE >= pendingVersionCode) {
            clearPendingUpdate();
            showSnackbar("Quantune has been updated successfully.");
        }

        progressUiSuppressed = prefs.getBoolean("download_run_in_background", false);

        long downloadId = prefs.getLong("download_id", -1L);
        if (downloadId >= 0L) {
            if (lastRelease == null) {
                String savedUrl = prefs.getString("download_apk_url", null);
                if (savedUrl != null) {
                    lastRelease = new GitHubReleaseClient.ReleaseInfo(
                            prefs.getString("download_release_tag", "latest"),
                            "",
                            prefs.getString("download_apk_name", ""),
                            savedUrl,
                            prefs.getString("download_checksum_url", ""),
                            prefs.getLong("download_expected_size", -1L),
                            prefs.getString("download_expected_sha256", "")
                    );
                }
            }
            progressUiSuppressed = prefs.getBoolean("download_run_in_background", false);
            if (!progressUiSuppressed) {
                showProgressDialog(
                        prefs.getString("download_release_tag", "latest"),
                        "Checking download status..."
                );
            }
            deferredRelease = null;
            schedulePoll(0L);
            return;
        }

        String pendingFile = prefs.getString("pending_update_file", null);
        if (pendingFile != null) {
            File file = new File(pendingFile);
            if (file.isFile() && file.length() > 0L) {
                if (prefs.getBoolean("waiting_for_install_permission", false)) {
                    if (canInstallPackages()) {
                        prefs.edit().putBoolean("waiting_for_install_permission", false).apply();
                        launchInstaller(file);
                    } else {
                        // The user returned from Android's permission screen without granting access.
                        prefs.edit().putBoolean("waiting_for_install_permission", false).apply();
                        showReadyToInstallDialog(file);
                    }
                    return;
                }

                if (prefs.getBoolean("installer_launch_in_progress", false)) {
                    // Returning from the Android installer without an app-version change means
                    // the install was cancelled or postponed. Keep the verified APK available.
                    prefs.edit().putBoolean("installer_launch_in_progress", false).apply();
                }
                showReadyToInstallDialog(file);
                return;
            } else {
                Log.w(TAG, "The previously verified update APK is no longer available.");
                clearPendingUpdate();
                showSnackbar("The downloaded update file is missing. Please check for updates again.");
            }
        }

        // Old updater versions stored a DownloadManager content URI without validating its APK.
        // Do not install that legacy file automatically; the current updater requires verification.
        String legacyUri = prefs.getString("pending_update_uri", null);
        if (legacyUri != null) {
            prefs.edit().remove("pending_update_uri").apply();
            showSnackbar("Please download the update again so Quantune can verify it safely.");
        }

        // Show a deferred update prompt only after download/install recovery has been handled.
        if (deferredRelease != null) {
            GitHubReleaseClient.ReleaseInfo release = deferredRelease;
            deferredRelease = null;
            showUpdateAvailable(release);
        }
    }

    public void onHostPaused() {
        hostResumed = false;
        if (updateDialog != null && updateDialog.isShowing()
                && preferences().getLong("download_id", -1L) < 0L) {
            deferredRelease = lastRelease;
        }
        mainHandler.removeCallbacks(pollRunnable);
        dismissDialogs();
    }

    public void onHostDestroyed() {
        destroyed = true;
        hostResumed = false;
        mainHandler.removeCallbacksAndMessages(null);
        dismissDialogs();
        ioExecutor.shutdownNow();
        activityReference.clear();
    }

    private SharedPreferences preferences() {
        return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private Activity getActivity() {
        Activity activity = activityReference.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        return activity;
    }

    private boolean canShowDialogs() {
        return !destroyed && hostResumed && getActivity() != null;
    }

    private void showUpdateAvailable(GitHubReleaseClient.ReleaseInfo release) {
        if (preferences().getLong("download_id", -1L) >= 0L
                || preferences().getString("pending_update_file", null) != null) {
            deferredRelease = null;
            return;
        }
        if (!canShowDialogs()) {
            deferredRelease = release;
            return;
        }
        Activity activity = getActivity();
        if (activity == null) return;
        if (updateDialog != null && updateDialog.isShowing()) return;

        lastRelease = release;
        LinearLayout content = createDialogColumn(activity);
        addText(content, "QUANTUNE  •  UPDATE", 12, primaryColor(activity), true, 0, 0);
        addText(content, "Version " + release.tagName + " is ready", 19,
                surfaceTextColor(activity), true, 0, 8);

        String changelog = release.changelog == null ? "" : release.changelog.trim();
        if (changelog.isEmpty()) {
            changelog = "Improvements and fixes are included in this release.";
        }
        if (changelog.length() > 2200) changelog = changelog.substring(0, 2200) + "…";

        ScrollView scrollView = new ScrollView(activity);
        TextView changes = makeText(activity, changelog, 14, secondaryTextColor(activity), false);
        changes.setLineSpacing(dp(activity, 3), 1f);
        scrollView.addView(changes);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 180)
        );
        scrollParams.topMargin = dp(activity, 12);
        content.addView(scrollView, scrollParams);

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle("Quantune update available")
                .setView(content)
                .setPositiveButton("Download update", (dialog, which) -> startDownload(release))
                .setNegativeButton("Later", null)
                .setNeutralButton("Don't show again", (dialog, which) -> {
                    preferences().edit().putBoolean("update_check_disabled", true).apply();
                })
                .setCancelable(true);

        updateDialog = builder.show();
        updateDialog.setOnDismissListener(dialog -> updateDialog = null);
    }

    private void startDownload(GitHubReleaseClient.ReleaseInfo release) {
        if (destroyed || release == null || release.apkUrl == null
                || !release.apkUrl.startsWith("https://")) {
            showSnackbar("This release doesn't have a secure downloadable APK.");
            return;
        }

        long currentId = preferences().getLong("download_id", -1L);
        if (currentId >= 0L) {
            // Re-entering startDownload must not bypass background-mode suppression.
            if (!progressUiSuppressed
                    && !preferences().getBoolean("download_run_in_background", false)) {
                showProgressDialog(preferences().getString("download_release_tag", release.tagName),
                        "Resuming the existing update download...");
            }
            schedulePoll(0L);
            return;
        }

        DownloadManager manager =
                (DownloadManager) appContext.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            showDownloadError("Android's Download Manager is unavailable on this device.");
            return;
        }

        try {
            String safeTag = release.tagName.replaceAll("[^A-Za-z0-9._-]", "_");
            String filename = "Quantune-update-" + safeTag + "-" + System.currentTimeMillis() + ".apk";
            File downloadDirectory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (downloadDirectory == null) {
                throw new IOException("App-specific download storage is unavailable.");
            }

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(release.apkUrl));
            request.setTitle("Quantune " + safeTag + " update");
            request.setDescription("Downloading and verifying the official Quantune release.");
            request.setMimeType("application/vnd.android.package-archive");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            // Metered downloads are allowed by DownloadManager's default policy.
            // Avoid calling setAllowedOverMetered(), which is unavailable on API 23.
            request.setAllowedOverRoaming(false);
            request.setDestinationInExternalFilesDir(
                    appContext, Environment.DIRECTORY_DOWNLOADS, filename
            );

            long id = manager.enqueue(request);
            progressUiSuppressed = false;
            deferredRelease = null;
            preferences().edit()
                    .putLong("download_id", id)
                    .putString("download_filename", filename)
                    .putString("download_release_tag", release.tagName)
                    .putString("download_apk_url", release.apkUrl)
                    .putString("download_apk_name", release.apkName == null ? "" : release.apkName)
                    .putLong("download_expected_size", release.apkSize)
                    .putString("download_expected_sha256", release.apkSha256 == null ? "" : release.apkSha256)
                    .putString("download_checksum_url", release.checksumUrl == null ? "" : release.checksumUrl)
                    .remove("waiting_for_install_permission")
                    .remove("installer_launch_in_progress")
                    .putBoolean("download_run_in_background", false)
                    .apply();

            lastRelease = release;
            showProgressDialog(release.tagName, "Starting download...");
            schedulePoll(250L);
        } catch (Exception e) {
            Log.e(TAG, "Could not start the Quantune update download.", e);
            showDownloadError("The update download couldn't be started. Check available storage and try again.");
        }
    }

    private void showProgressDialog(String version, String initialStatus) {
        // Central invariant: no caller can reopen this after "Continue in background".
        if (!canShowDialogs() || progressUiSuppressed
                || preferences().getBoolean("download_run_in_background", false)) return;
        Activity activity = getActivity();
        if (activity == null) return;
        if (progressDialog != null && progressDialog.isShowing()) return;

        LinearLayout content = createDialogColumn(activity);
        addText(content, "DOWNLOADING UPDATE", 12, primaryColor(activity), true, 0, 0);
        progressStatus = makeText(activity, initialStatus, 15, surfaceTextColor(activity), true);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        statusParams.topMargin = dp(activity, 12);
        content.addView(progressStatus, statusParams);

        progressIndicator = new LinearProgressIndicator(activity);
        progressIndicator.setIndeterminate(true);
        progressIndicator.setIndicatorColor(primaryColor(activity));
        progressIndicator.setTrackColor(secondaryContainerColor(activity));
        LinearLayout.LayoutParams indicatorParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        indicatorParams.topMargin = dp(activity, 16);
        content.addView(progressIndicator, indicatorParams);

        progressDetails = makeText(activity, "Preparing download…", 12, secondaryTextColor(activity), false);
        LinearLayout.LayoutParams detailsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        detailsParams.topMargin = dp(activity, 9);
        content.addView(progressDetails, detailsParams);

        progressDialog = new MaterialAlertDialogBuilder(activity)
                .setTitle("Downloading Quantune " + version)
                .setView(content)
                .setPositiveButton("Continue in background", (dialog, which) -> {
                    // Persist this choice before Android dismisses the dialog. Progress polling
                    // must not recreate the dialog while the download continues.
                    progressUiSuppressed = true;
                    deferredRelease = null;
                    preferences().edit().putBoolean("download_run_in_background", true).apply();
                    showSnackbar("Quantune will continue downloading in the background.");
                })
                .setNegativeButton("Cancel download", (dialog, which) -> cancelDownload())
                .setCancelable(false)
                .show();
        progressDialog.setOnDismissListener(dialog -> {
            progressDialog = null;
            progressIndicator = null;
            progressStatus = null;
            progressDetails = null;
        });
    }

    private void updateProgressUi(int status, long downloaded, long total, int reason) {
        if (!canShowDialogs() || progressUiSuppressed
                || preferences().getBoolean("download_run_in_background", false)) return;

        if (progressDialog == null || !progressDialog.isShowing()) {
            showProgressDialog(
                    preferences().getString("download_release_tag", "latest"),
                    "Downloading update..."
            );
        }
        if (progressStatus == null || progressIndicator == null || progressDetails == null) return;

        String stateText;
        if (status == DownloadManager.STATUS_PENDING) {
            stateText = "Waiting for Android's download service…";
        } else if (status == DownloadManager.STATUS_PAUSED) {
            stateText = pausedReasonText(reason);
        } else {
            stateText = "Downloading Quantune update…";
        }
        progressStatus.setText(stateText);

        if (total > 0L) {
            int percent = (int) Math.min(100L, (downloaded * 100L) / total);
            progressIndicator.setIndeterminate(false);
            progressIndicator.setProgressCompat(percent, true);
            progressDetails.setText(
                    percent + "%  •  " + formatBytes(downloaded) + " of " + formatBytes(total)
            );
        } else {
            progressIndicator.setIndeterminate(true);
            progressDetails.setText(formatBytes(downloaded) + " downloaded");
        }
    }

    private void showVerifyingUi() {
        if (!canShowDialogs() || progressUiSuppressed
                || preferences().getBoolean("download_run_in_background", false)) return;
        if (progressDialog == null || !progressDialog.isShowing()) {
            showProgressDialog(preferences().getString("download_release_tag", "latest"),
                    "Verifying downloaded APK…");
        }
        if (progressStatus != null) progressStatus.setText("Verifying downloaded APK…");
        if (progressIndicator != null) progressIndicator.setIndeterminate(true);
        if (progressDetails != null) progressDetails.setText("Checking file integrity and app compatibility.");
    }

    private void schedulePoll(long delayMs) {
        if (!hostResumed || destroyed) return;
        mainHandler.removeCallbacks(pollRunnable);
        mainHandler.postDelayed(pollRunnable, Math.max(0L, delayMs));
    }

    private void pollDownload() {
        if (!hostResumed || destroyed || !polling.compareAndSet(false, true)) return;

        ioExecutor.execute(() -> {
            DownloadSnapshot snapshot = null;
            Exception queryError = null;
            try {
                long id = preferences().getLong("download_id", -1L);
                if (id < 0L) throw new IOException("No active update download was found.");

                DownloadManager manager =
                        (DownloadManager) appContext.getSystemService(Context.DOWNLOAD_SERVICE);
                if (manager == null) throw new IOException("Android's Download Manager is unavailable.");

                DownloadManager.Query query = new DownloadManager.Query().setFilterById(id);
                try (Cursor cursor = manager.query(query)) {
                    if (cursor == null || !cursor.moveToFirst()) {
                        throw new IOException("Android couldn't find the active update download.");
                    }

                    int statusColumn = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
                    int reasonColumn = cursor.getColumnIndex(DownloadManager.COLUMN_REASON);
                    int downloadedColumn = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                    int totalColumn = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                    if (statusColumn < 0) throw new IOException("Download status is unavailable.");

                    snapshot = new DownloadSnapshot(
                            cursor.getInt(statusColumn),
                            reasonColumn >= 0 ? cursor.getInt(reasonColumn) : 0,
                            downloadedColumn >= 0 ? cursor.getLong(downloadedColumn) : 0L,
                            totalColumn >= 0 ? cursor.getLong(totalColumn) : -1L
                    );
                }
            } catch (Exception e) {
                queryError = e;
            }

            final DownloadSnapshot result = snapshot;
            final Exception error = queryError;
            mainHandler.post(() -> {
                polling.set(false);
                if (!hostResumed || destroyed) return;
                if (error != null) {
                    Log.e(TAG, "Update download status check failed.", error);
                    failDownload("Couldn't read the update download status. Please try again.");
                    return;
                }
                handleDownloadSnapshot(result);
            });
        });
    }

    private void handleDownloadSnapshot(DownloadSnapshot snapshot) {
        if (snapshot == null) return;

        if (snapshot.status == DownloadManager.STATUS_SUCCESSFUL) {
            mainHandler.removeCallbacks(pollRunnable);
            if (verifying.compareAndSet(false, true)) {
                showVerifyingUi();
                ioExecutor.execute(this::verifyDownloadedApk);
            }
            return;
        }

        if (snapshot.status == DownloadManager.STATUS_FAILED) {
            String message = downloadFailureText(snapshot.reason);
            failDownload(message);
            return;
        }

        updateProgressUi(snapshot.status, snapshot.downloaded, snapshot.total, snapshot.reason);
        schedulePoll(DOWNLOAD_POLL_MS);
    }

    private void verifyDownloadedApk() {
        String filename = preferences().getString("download_filename", null);
        String releaseTag = preferences().getString("download_release_tag", "latest");
        String apkName = preferences().getString("download_apk_name", "");
        long expectedSize = preferences().getLong("download_expected_size", -1L);
        String expectedSha256 = preferences().getString("download_expected_sha256", "");
        String checksumUrl = preferences().getString("download_checksum_url", "");

        File downloadDirectory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        File apkFile = filename == null || downloadDirectory == null
                ? null : new File(downloadDirectory, filename);

        try {
            if (apkFile == null || !apkFile.isFile() || !apkFile.canRead() || apkFile.length() < 1024L) {
                throw new IOException("The downloaded APK is missing, empty, or unreadable.");
            }
            if (expectedSize > 0L && apkFile.length() != expectedSize) {
                throw new IOException("The downloaded file size doesn't match the GitHub release asset.");
            }

            if (expectedSha256 == null || expectedSha256.trim().isEmpty()) {
                expectedSha256 = fetchSha256(checksumUrl, apkName);
            }
            if (expectedSha256 != null && !expectedSha256.trim().isEmpty()) {
                String actualSha256 = calculateSha256(apkFile);
                if (!actualSha256.equalsIgnoreCase(expectedSha256.trim())) {
                    throw new IOException("The APK checksum doesn't match the published release checksum.");
                }
            } else if (checksumUrl != null && !checksumUrl.trim().isEmpty()) {
                throw new IOException("The release checksum couldn't be downloaded, so the APK cannot be verified.");
            }

            PackageInfo archiveInfo = appContext.getPackageManager()
                    .getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (archiveInfo == null || archiveInfo.applicationInfo == null) {
                throw new IOException("The downloaded file isn't a valid Android APK.");
            }
            if (!appContext.getPackageName().equals(archiveInfo.packageName)) {
                throw new IOException("The downloaded APK isn't the official Quantune package.");
            }
            if (!VersionUtils.isValidVersion(releaseTag)
                    || !VersionUtils.isSameVersion(archiveInfo.versionName, releaseTag)) {
                throw new IOException("The APK version doesn't match the GitHub release tag.");
            }

            long apkVersionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? archiveInfo.getLongVersionCode() : archiveInfo.versionCode;
            if (apkVersionCode <= BuildConfig.VERSION_CODE) {
                throw new IOException("This APK doesn't contain a version newer than the installed app.");
            }

            SharedPreferences.Editor editor = preferences().edit()
                    .putString("pending_update_file", apkFile.getAbsolutePath())
                    .putString("pending_update_version", archiveInfo.versionName)
                    .putLong("pending_update_version_code", apkVersionCode)
                    .remove("download_id")
                    .remove("download_filename")
                    .remove("download_release_tag")
                    .remove("download_apk_url")
                    .remove("download_apk_name")
                    .remove("download_expected_size")
                    .remove("download_expected_sha256")
                    .remove("download_checksum_url")
                    .remove("download_run_in_background")
                    .remove("installer_launch_in_progress");
            editor.apply();

            mainHandler.post(() -> {
                verifying.set(false);
                progressUiSuppressed = false;
                dismissProgressDialog();
                if (!destroyed && hostResumed) {
                    showSnackbar("Quantune " + archiveInfo.versionName + " has been downloaded and verified.");
                    showReadyToInstallDialog(apkFile);
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Downloaded Quantune APK failed verification.", e);
            mainHandler.post(() -> {
                verifying.set(false);
                failDownload(e.getMessage() == null
                        ? "The downloaded APK couldn't be verified."
                        : e.getMessage());
            });
        }
    }

    private String fetchSha256(String checksumUrl, String apkName) throws IOException {
        if (checksumUrl == null || checksumUrl.trim().isEmpty()) return null;
        if (!checksumUrl.startsWith("https://")) {
            throw new IOException("The release checksum URL is not secure.");
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(checksumUrl).openConnection();
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", "Quantune-Android-Updater");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(true);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub didn't provide the release checksum.");
            }

            String fallback = null;
            StringBuilder lineBuilder = new StringBuilder();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[1024];
                int count;
                int total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > 8192) throw new IOException("The release checksum file is unexpectedly large.");
                    lineBuilder.append(new String(buffer, 0, count, "UTF-8"));
                }
            }

            String[] lines = lineBuilder.toString().split("\\r?\\n");
            for (String line : lines) {
                Matcher matcher = SHA256_PATTERN.matcher(line);
                if (!matcher.find()) continue;
                String hash = matcher.group(1).toLowerCase(Locale.ROOT);
                if (apkName != null && !apkName.isEmpty() && line.contains(apkName)) return hash;
                if (fallback == null) fallback = hash;
            }
            return fallback;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private String calculateSha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }

        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private void showReadyToInstallDialog(File apkFile) {
        if (!canShowDialogs() || apkFile == null || !apkFile.isFile()) return;
        Activity activity = getActivity();
        if (activity == null) return;
        if (readyDialog != null && readyDialog.isShowing()) return;

        String version = preferences().getString("pending_update_version", "new version");
        LinearLayout content = createDialogColumn(activity);
        addText(content, "DOWNLOAD COMPLETE", 12, primaryColor(activity), true, 0, 0);
        addText(content, "Quantune " + version + " is ready", 19,
                surfaceTextColor(activity), true, 0, 8);
        addText(content,
                "The APK has been checked and is ready. Android will ask you to confirm the installation.",
                14, secondaryTextColor(activity), false, 0, 10);

        readyDialog = new MaterialAlertDialogBuilder(activity)
                .setTitle("Install Quantune update")
                .setView(content)
                .setPositiveButton("Install update", (dialog, which) -> installPendingUpdate(apkFile))
                .setNegativeButton("Later", null)
                .setCancelable(true)
                .show();
        readyDialog.setOnDismissListener(dialog -> readyDialog = null);
    }

    private void installPendingUpdate(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            clearPendingUpdate();
            showSnackbar("The verified update APK is missing. Please download it again.");
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages()) {
            showInstallPermissionDialog();
            return;
        }
        launchInstaller(apkFile);
    }

    private boolean canInstallPackages() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || appContext.getPackageManager().canRequestPackageInstalls();
    }

    private void showInstallPermissionDialog() {
        if (!canShowDialogs()) return;
        Activity activity = getActivity();
        if (activity == null) return;
        if (permissionDialog != null && permissionDialog.isShowing()) return;

        LinearLayout content = createDialogColumn(activity);
        addText(content, "ONE-TIME ANDROID PERMISSION", 12, primaryColor(activity), true, 0, 0);
        addText(content, "Allow Quantune to install its update", 18,
                surfaceTextColor(activity), true, 0, 8);
        addText(content,
                "Android requires you to allow installs from this app. The next screen is an Android system setting; enable “Allow from this source”, then return to Quantune. Installation will continue automatically.",
                14, secondaryTextColor(activity), false, 0, 10);

        permissionDialog = new MaterialAlertDialogBuilder(activity)
                .setTitle("Allow app installation")
                .setView(content)
                .setPositiveButton("Open Android settings", (dialog, which) -> openInstallPermissionSettings())
                .setNegativeButton("Not now", (dialog, which) -> {
                    preferences().edit().putBoolean("waiting_for_install_permission", false).apply();
                    File pending = getPendingUpdateFile();
                    if (pending != null) showReadyToInstallDialog(pending);
                })
                .setCancelable(true)
                .show();
        permissionDialog.setOnDismissListener(dialog -> permissionDialog = null);
    }

    private void openInstallPermissionSettings() {
        Activity activity = getActivity();
        if (activity == null) return;

        preferences().edit().putBoolean("waiting_for_install_permission", true).apply();
        try {
            Intent settingsIntent = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + appContext.getPackageName())
            );
            activity.startActivity(settingsIntent);
        } catch (Exception e) {
            Log.e(TAG, "Could not open the app-specific install permission screen.", e);
            preferences().edit().putBoolean("waiting_for_install_permission", false).apply();
            showMessageDialog(
                    "Open Android settings",
                    "Android couldn't open the app-specific permission screen. Open Settings > Apps > Special app access > Install unknown apps, then allow Quantune.",
                    "OK",
                    null
            );
        }
    }

    private void launchInstaller(File apkFile) {
        Activity activity = getActivity();
        if (activity == null) return;

        try {
            Uri apkUri = FileProvider.getUriForFile(
                    activity,
                    activity.getPackageName() + ".fileprovider",
                    apkFile
            );
            Intent installIntent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            preferences().edit()
                    .putBoolean("waiting_for_install_permission", false)
                    .putBoolean("installer_launch_in_progress", true)
                    .apply();
            activity.startActivity(installIntent);
        } catch (Exception e) {
            Log.e(TAG, "Could not open the Android package installer.", e);
            preferences().edit().putBoolean("installer_launch_in_progress", false).apply();
            showMessageDialog(
                    "Couldn't open the installer",
                    "Android couldn't open the downloaded APK. The verified file is still saved; try Install update again.",
                    "Try again",
                    () -> {
                        File pending = getPendingUpdateFile();
                        if (pending != null) launchInstaller(pending);
                    }
            );
        }
    }

    private File getPendingUpdateFile() {
        String path = preferences().getString("pending_update_file", null);
        return path == null ? null : new File(path);
    }

    private void clearPendingUpdate() {
        SharedPreferences prefs = preferences();
        String path = prefs.getString("pending_update_file", null);
        if (path != null) {
            try {
                new File(path).delete();
            } catch (Exception e) {
                Log.w(TAG, "Could not remove the old update APK.", e);
            }
        }
        prefs.edit()
                .remove("pending_update_file")
                .remove("pending_update_version")
                .remove("pending_update_version_code")
                .remove("waiting_for_install_permission")
                .remove("installer_launch_in_progress")
                .apply();
    }

    private void cancelDownload() {
        long id = preferences().getLong("download_id", -1L);
        DownloadManager manager =
                (DownloadManager) appContext.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager != null && id >= 0L) {
            try {
                manager.remove(id);
            } catch (Exception e) {
                Log.w(TAG, "Could not cancel the Quantune update download.", e);
            }
        }

        String filename = preferences().getString("download_filename", null);
        File directory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (filename != null && directory != null) {
            new File(directory, filename).delete();
        }
        clearDownloadPreferences();
        dismissProgressDialog();
        showSnackbar("Quantune update download cancelled.");
    }

    private void failDownload(String message) {
        mainHandler.removeCallbacks(pollRunnable);
        verifying.set(false);
        clearDownloadPreferences();
        dismissProgressDialog();
        showDownloadError(message);
    }

    private void clearDownloadPreferences() {
        progressUiSuppressed = false;
        preferences().edit()
                .remove("download_id")
                .remove("download_filename")
                .remove("download_release_tag")
                .remove("download_apk_url")
                .remove("download_apk_name")
                .remove("download_expected_size")
                .remove("download_expected_sha256")
                .remove("download_checksum_url")
                .remove("download_run_in_background")
                .apply();
    }

    private void showDownloadError(String message) {
        if (!canShowDialogs()) {
            showSnackbar(message);
            return;
        }
        showMessageDialog(
                "Quantune update couldn't be completed",
                message,
                lastRelease == null ? "Close" : "Retry",
                lastRelease == null ? null : () -> startDownload(lastRelease)
        );
    }

    private void showMessageDialog(String title, String message, String positive, Runnable action) {
        if (!canShowDialogs()) {
            showSnackbar(message);
            return;
        }
        Activity activity = getActivity();
        if (activity == null) return;

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positive, (dialog, which) -> {
                    if (action != null) action.run();
                })
                .setCancelable(true);
        builder.show();
    }

    private void dismissProgressDialog() {
        if (progressDialog != null) {
            progressDialog.setOnDismissListener(null);
            progressDialog.dismiss();
            progressDialog = null;
        }
        progressIndicator = null;
        progressStatus = null;
        progressDetails = null;
    }

    private void dismissDialogs() {
        dismissQuietly(updateDialog);
        dismissQuietly(progressDialog);
        dismissQuietly(readyDialog);
        dismissQuietly(permissionDialog);
        updateDialog = null;
        progressDialog = null;
        readyDialog = null;
        permissionDialog = null;
        progressIndicator = null;
        progressStatus = null;
        progressDetails = null;
    }

    private void dismissQuietly(AlertDialog dialog) {
        if (dialog == null) return;
        try {
            dialog.setOnDismissListener(null);
            if (dialog.isShowing()) dialog.dismiss();
        } catch (Exception ignored) {
        }
    }

    private LinearLayout createDialogColumn(Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(activity, 22), dp(activity, 8), dp(activity, 22), dp(activity, 8));
        return layout;
    }

    private void addText(
            LinearLayout parent,
            String value,
            int textSizeSp,
            int color,
            boolean bold,
            int topMarginDp,
            int bottomMarginDp
    ) {
        Activity activity = getActivity();
        if (activity == null) return;
        TextView textView = makeText(activity, value, textSizeSp, color, bold);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        params.topMargin = dp(activity, topMarginDp);
        params.bottomMargin = dp(activity, bottomMarginDp);
        parent.addView(textView, params);
    }

    private TextView makeText(Activity activity, String value, int sizeSp, int color, boolean bold) {
        TextView textView = new TextView(activity);
        textView.setText(value);
        textView.setTextSize(sizeSp);
        textView.setTextColor(color);
        if (bold) textView.setTypeface(textView.getTypeface(), android.graphics.Typeface.BOLD);
        textView.setIncludeFontPadding(false);
        return textView;
    }

    private int primaryColor(Activity activity) {
        return androidx.core.content.ContextCompat.getColor(activity, com.dsann.music.R.color.md_theme_primary);
    }

    private int surfaceTextColor(Activity activity) {
        return MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, 0xff182131);
    }

    private int secondaryTextColor(Activity activity) {
        return MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xff536176);
    }

    private int secondaryContainerColor(Activity activity) {
        return MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSecondaryContainer, 0xffdce5f2);
    }

    private int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private String formatBytes(long bytes) {
        if (bytes < 0L) return "Unknown size";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private String pausedReasonText(int reason) {
        if (reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK) return "Waiting for a network connection…";
        if (reason == DownloadManager.PAUSED_WAITING_TO_RETRY) return "Connection interrupted. Retrying…";
        if (reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI) return "Waiting for Wi-Fi…";
        if (reason == DownloadManager.PAUSED_UNKNOWN) return "Download paused. Waiting to resume…";
        return "Download paused. Retrying…";
    }

    private String downloadFailureText(int reason) {
        switch (reason) {
            case DownloadManager.ERROR_INSUFFICIENT_SPACE:
                return "There isn't enough free storage to download the update.";
            case DownloadManager.ERROR_DEVICE_NOT_FOUND:
                return "Android couldn't access the download storage.";
            case DownloadManager.ERROR_CANNOT_RESUME:
                return "The download couldn't be resumed. Please try again.";
            case DownloadManager.ERROR_FILE_ERROR:
                return "Android couldn't save the downloaded APK.";
            case DownloadManager.ERROR_HTTP_DATA_ERROR:
            case DownloadManager.ERROR_UNHANDLED_HTTP_CODE:
                return "GitHub returned an invalid download response. Please try again.";
            case DownloadManager.ERROR_TOO_MANY_REDIRECTS:
                return "The GitHub download redirected too many times.";
            default:
                return "The update download failed (error " + reason + "). Check your connection and try again.";
        }
    }

    private String formatBytesLabel(long bytes) {
        return formatBytes(bytes);
    }

    private void showSnackbar(String message) {
        mainHandler.post(() -> {
            if (!destroyed && getActivity() != null) {
                com.dsann.music.ui.SnackbarController.INSTANCE.showMessage(message);
            }
        });
    }

    private static final class DownloadSnapshot {
        final int status;
        final int reason;
        final long downloaded;
        final long total;

        DownloadSnapshot(int status, int reason, long downloaded, long total) {
            this.status = status;
            this.reason = reason;
            this.downloaded = downloaded;
            this.total = total;
        }
    }
}
