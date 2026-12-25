package com.drivehub.kamera.settings;

import android.content.SharedPreferences;
import android.view.View;
import android.widget.EditText;
import androidx.core.view.ViewCompat;
import com.drivehub.kamera.R;

/** Shared by settings and debug; save both measurements atomically. */
public final class TrailerGeometryControl {
    public static void bind(View root,SharedPreferences prefs) {
        View fields=root.findViewById(R.id.trailerGeometryFields);
        View expand=root.findViewById(R.id.trailerGeometryExpand),chevron=root.findViewById(R.id.trailerGeometryChevron);
        ViewCompat.setStateDescription(expand,root.getContext().getString(R.string.settings_options_collapsed));
        EditText hitch=root.findViewById(R.id.trailerHitchMm),drawbar=root.findViewById(R.id.trailerDrawbarMm);
        hitch.setText(String.format(java.util.Locale.ROOT,"%d",UiPrefs.getTrailerHitchMm(prefs)));
        drawbar.setText(String.format(java.util.Locale.ROOT,"%d",UiPrefs.getTrailerDrawbarMm(prefs)));
        expand.setOnClickListener(v->{
            boolean open=fields.getVisibility()!=View.VISIBLE;
            fields.setVisibility(open?View.VISIBLE:View.GONE);
            chevron.setRotation(open?180:0);
            ViewCompat.setStateDescription(expand,root.getContext().getString(open?R.string.settings_options_expanded:R.string.settings_options_collapsed));
        });
        root.findViewById(R.id.trailerGeometrySave).setOnClickListener(v->{
            int h=parse(hitch),b=parse(drawbar);
            boolean hOk=h>=0&&h<=1000,bOk=b>=500&&b<=12000;
            hitch.setError(hOk?null:root.getContext().getString(R.string.trailer_hitch_range));
            drawbar.setError(bOk?null:root.getContext().getString(R.string.trailer_drawbar_range));
            if(hOk&&bOk) {
                prefs.edit().putInt(UiPrefs.KEY_TRAILER_HITCH_MM,h).putInt(UiPrefs.KEY_TRAILER_DRAWBAR_MM,b).apply();
                hitch.clearFocus();drawbar.clearFocus();
                ((android.view.inputmethod.InputMethodManager)root.getContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
            }
        });
    }
    private static int parse(EditText field){try{return Integer.parseInt(field.getText().toString().trim());}catch(NumberFormatException e){return -1;}}
    private TrailerGeometryControl(){}
}
