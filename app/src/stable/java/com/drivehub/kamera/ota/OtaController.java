package com.drivehub.kamera.ota;

import android.app.Dialog;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.drivehub.kamera.R;

/**
 * Stable build: no self-updater. The OTA code (src/ota) is not compiled into this APK, so it can
 * only change when the owner installs a new one by hand (#148). This stand-in hides the Update tab
 * and the footer update tag.
 */
public final class OtaController {
    public OtaController(AppCompatActivity activity) {
    }

    public void setup(
            Dialog settingsDialog,
            TextView updateTag,
            Switch allowBetaSwitch,
            TextView releaseTitle,
            TextView releaseChannel,
            TextView changelog,
            TextView githubStatus,
            TextView gitlabStatus
    ) {
        View tab = settingsDialog.findViewById(R.id.tabUpdate);
        if (tab != null) tab.setVisibility(View.GONE);
        if (updateTag != null) updateTag.setVisibility(View.GONE);
    }

    public void stop() {
    }
}
