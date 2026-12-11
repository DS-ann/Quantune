package com.dsann.music.update;

import android.app.DownloadManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.dsann.music.MainActivity;
import com.dsann.music.R;

public class UpdateReceiver extends BroadcastReceiver {

    private static final String TAG = "UpdateReceiver";
    private static final String CHANNEL_ID = "quantune_updates";
    private static final int NOTIFICATION_ID = 7124;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
            return;
        }

        long downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
        SharedPreferences prefs = context.getSharedPreferences("update_prefs", Context.MODE_PRIVATE);
        if (downloadId < 0L || downloadId != prefs.getLong("download_id", -1L)) {
            return;
        }

        DownloadManager manager =
                (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            Log.e(TAG, "Download Manager is unavailable after the update download completed.");
            return;
        }

        try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(downloadId))) {
            if (cursor == null || !cursor.moveToFirst()) {
                Log.w(TAG, "Completed update download could not be queried.");
                return;
            }

            int statusColumn = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            if (statusColumn < 0 || cursor.getInt(statusColumn) != DownloadManager.STATUS_SUCCESSFUL) {
                // The foreground updater will surface a useful error the next time it polls.
                return;
            }

            // Do not pass an unverified DownloadManager URI to Android's installer.
            // UpdateManager reopens the saved download, verifies checksum/package/version,
            // and only then makes the APK available to the package installer.
            postInstallReadyNotification(context);
        } catch (Exception e) {
            Log.e(TAG, "Could not inspect the completed Quantune update download.", e);
        }
    }

    private void postInstallReadyNotification(Context context) {
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Quantune updates",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("Notifications when a Quantune update download is complete.");
            manager.createNotificationChannel(channel);
        }

        Intent openApp = new Intent(context, MainActivity.class);
        openApp.setAction("com.dsann.music.action.OPEN_UPDATE_MANAGER");
        openApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder notification = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_update)
                .setContentTitle("Quantune download complete")
                .setContentText("Open Quantune to verify and install the update.")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(
                        "The update APK has downloaded. Open Quantune to verify the file and continue to Android's installer."
                ))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification.build());
        } catch (SecurityException e) {
            // Android 13+ may deny notifications. The in-app updater will recover the
            // completed DownloadManager task the next time Quantune is opened.
            Log.w(TAG, "Update notification permission is unavailable; download state was retained.", e);
        }
    }
}
