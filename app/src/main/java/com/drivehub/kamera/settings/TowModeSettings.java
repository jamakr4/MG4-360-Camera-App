package com.drivehub.kamera.settings;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;
import com.drivehub.kamera.R;
import com.drivehub.kamera.tow.TowMode;
import com.drivehub.kamera.tow.TowModeReader;

final class TowModeSettings {
    private TowModeSettings() {}
    static void bind(Dialog dialog, SharedPreferences prefs) {
        TrailerGeometryControl.bind(dialog.findViewById(R.id.sectionParking),prefs);
        SegmentedControl group=dialog.findViewById(R.id.segParkingTowMode);
        TextView status=dialog.findViewById(R.id.tvParkingTowModeStatus);
        int[] ids={R.id.segParkingTowOn,R.id.segParkingTowOff,R.id.segParkingTowAuto};
        TowMode.Mode[] modes=TowMode.Mode.values();
        group.check(ids[UiPrefs.getParkingTowMode(prefs).ordinal()]);
        for(int i=0;i<ids.length;i++) {
            TextView button=group.findViewById(ids[i]);
            button.setContentDescription(dialog.getContext().getString(R.string.tow_mode_title)+": "+button.getText());
        }
        Runnable refresh=new Runnable() {
            @Override public void run() {
                boolean auto=UiPrefs.getParkingTowMode(prefs)==TowMode.Mode.AUTO;
                status.setVisibility(auto?View.VISIBLE:View.GONE);
                TowMode.State state=TowModeReader.latestState();
                status.setText(state==TowMode.State.ON?R.string.tow_mode_vehicle_on:
                        state==TowMode.State.OFF?R.string.tow_mode_vehicle_off:R.string.tow_mode_vehicle_unknown);
                if(status.isAttachedToWindow())status.postDelayed(this,500);
            }
        };
        group.addOnButtonCheckedListener((control,id,checked)->{
            if(!checked)return;
            for(int i=0;i<ids.length;i++)if(ids[i]==id)UiPrefs.setParkingTowMode(prefs,modes[i]);
            status.removeCallbacks(refresh);refresh.run();
        });
        status.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { refresh.run(); }
            @Override public void onViewDetachedFromWindow(View view) { status.removeCallbacks(refresh); }
        });
        refresh.run();
    }
}
