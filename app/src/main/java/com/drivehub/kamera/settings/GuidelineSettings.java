package com.drivehub.kamera.settings;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Switch;
import com.drivehub.kamera.R;
import com.drivehub.kamera.steering.CameraGuidelines;
import com.drivehub.kamera.steering.GuidelinePolicy;

/** Parking preferences for both orthographic and orbit guidance. */
final class GuidelineSettings {
    private GuidelineSettings() {}
    static void bind(Dialog dialog,SharedPreferences prefs) {
        new GuidelineWidthControl(dialog.findViewById(R.id.guidelineWidthControl),
                UiPrefs.getParkingGuideWidthMode(prefs),UiPrefs.getParkingGuideCustomWidthMm(prefs),
                (mode,customMm)->prefs.edit().putString(UiPrefs.KEY_PARKING_GUIDE_WIDTH_MODE,mode.id)
                        .putInt(UiPrefs.KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM,customMm).apply());
        Switch limit=dialog.findViewById(R.id.switchGuidelineSpeedLimit);
        EditText speed=dialog.findViewById(R.id.etGuidelineSpeed);
        new GuidelineAppearanceControl(dialog.findViewById(R.id.guidelineAppearanceControl),
                UiPrefs.getParkingGuideGeometry(prefs),UiPrefs.getParkingGuideStyle(prefs),
                (geometry,style)->prefs.edit().putString(UiPrefs.KEY_PARKING_GUIDE_GEOMETRY,geometry.id)
                        .putString(UiPrefs.KEY_PARKING_GUIDE_STYLE,style.id).apply());
        bindReverseReach(dialog.findViewById(R.id.seekGuidelineReverseReach),
                dialog.findViewById(R.id.tvGuidelineReverseReach),prefs);
        limit.setChecked(UiPrefs.isParkingGuideSpeedLimitEnabled(prefs));
        speed.setText(String.valueOf(UiPrefs.getParkingGuideSpeedKmh(prefs)));
        enabled(speed,limit.isChecked());
        limit.setOnCheckedChangeListener((button,checked)->{
            prefs.edit().putBoolean(UiPrefs.KEY_PARKING_GUIDE_SPEED_LIMIT,checked).apply();
            enabled(speed,checked);
        });
        speed.addTextChangedListener(new SimpleTextWatcher(){
            @Override public void afterTextChanged(android.text.Editable text) {
                try {
                    int value=GuidelinePolicy.clampSpeedKmh(Integer.parseInt(text.toString().trim()));
                    prefs.edit().putInt(UiPrefs.KEY_PARKING_GUIDE_SPEED_KMH,value).apply();
                }catch(NumberFormatException ignored){ /* Keep the saved value during incomplete edits. */ }
            }
        });
        speed.setOnFocusChangeListener((view,focused)->{
            if(!focused)speed.setText(String.valueOf(UiPrefs.getParkingGuideSpeedKmh(prefs)));
        });
        speed.setOnEditorActionListener((view,action,event)->{
            if(action!=EditorInfo.IME_ACTION_DONE)return false;
            speed.clearFocus();return false;
        });

    }
    private static void bindReverseReach(SeekBar seek,TextView value,SharedPreferences prefs) {
        int min=CameraGuidelines.MIN_REVERSE_REACH_M;
        seek.setMax(CameraGuidelines.MAX_REVERSE_REACH_M-min);
        int reach=UiPrefs.getParkingGuideReverseReachM(prefs);
        seek.setProgress(reach-min);
        value.setText(value.getContext().getString(R.string.guidelines_reverse_reach_value,reach));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar bar,int progress,boolean fromUser) {
                value.setText(value.getContext().getString(R.string.guidelines_reverse_reach_value,progress+min));
                if(fromUser)prefs.edit().putInt(UiPrefs.KEY_PARKING_GUIDE_REVERSE_REACH_M,progress+min).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
    }
    private static void enabled(EditText speed,boolean enabled){speed.setEnabled(enabled);speed.setAlpha(enabled?1f:.45f);}
}
