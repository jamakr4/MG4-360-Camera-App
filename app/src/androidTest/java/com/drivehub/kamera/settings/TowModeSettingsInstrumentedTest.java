package com.drivehub.kamera.settings;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.R;
import com.drivehub.kamera.tow.TowMode;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TowModeSettingsInstrumentedTest {
    @Test public void geometryIsCollapsedAndValidatesAndPersistsOnlyExtraHitchOverhang() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            SharedPreferences prefs=context.getSharedPreferences("trailer_geometry_test",Context.MODE_PRIVATE);
            prefs.edit().clear().commit();Dialog dialog=fixture(context,prefs);
            try {
                assertEquals(View.GONE,dialog.findViewById(R.id.trailerGeometryFields).getVisibility());
                dialog.findViewById(R.id.trailerGeometryExpand).performClick();
                assertEquals(View.VISIBLE,dialog.findViewById(R.id.trailerGeometryFields).getVisibility());
                android.widget.EditText hitch=dialog.findViewById(R.id.trailerHitchMm),b=dialog.findViewById(R.id.trailerDrawbarMm);
                assertEquals("90",hitch.getText().toString());assertEquals("2150",b.getText().toString());
                hitch.setText("120");b.setText("0");dialog.findViewById(R.id.trailerGeometrySave).performClick();
                assertNotNull(b.getError());assertEquals(90,UiPrefs.getTrailerHitchMm(prefs));
                b.setText("3000");dialog.findViewById(R.id.trailerGeometrySave).performClick();
                assertEquals(120,UiPrefs.getTrailerHitchMm(prefs));assertEquals(3000,UiPrefs.getTrailerDrawbarMm(prefs));
                assertEquals(.861,new com.drivehub.kamera.tow.TrailerModel(UiPrefs.getTrailerHitchMm(prefs)/1000.,3).a,1e-12);
            }finally{dialog.dismiss();prefs.edit().clear().commit();}
        });
    }
    @Test public void everySelectedSegmentHasVisibleFillAndContrastingText() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            SharedPreferences prefs=context.getSharedPreferences("tow_settings_test",Context.MODE_PRIVATE);
            Dialog dialog=fixture(context,prefs);
            try {
                SegmentedControl group=dialog.findViewById(R.id.segParkingTowMode);
                int size=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);
                group.measure(size,size);group.layout(0,0,group.getMeasuredWidth(),group.getMeasuredHeight());
                for(int id:new int[]{R.id.segParkingTowOn,R.id.segParkingTowOff,R.id.segParkingTowAuto}) {
                    group.findViewById(id).performClick();
                    android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(group.getWidth(),group.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                    group.draw(new android.graphics.Canvas(image));
                    for(int i=0;i<group.getChildCount();i++) {
                        TextView button=(TextView)group.getChildAt(i);
                        int background=image.getPixel(button.getLeft()+4,button.getTop()+button.getHeight()/2);
                        if(button.getId()==id) {
                            assertTrue(button.isSelected());
                            assertEquals(context.getColor(R.color.settings_accent),background);
                            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(button.getCurrentTextColor(),background)>=4.5);
                        } else {
                            assertFalse(button.isSelected());
                            assertNotEquals(context.getColor(R.color.settings_accent),background);
                        }
                    }
                    if(id==R.id.segParkingTowOn&&"true".equals(InstrumentationRegistry.getArguments().getString("towUiPreview"))) {
                        try(java.io.FileOutputStream output=new java.io.FileOutputStream(new java.io.File(context.getFilesDir(),"tow-settings-selection.png"))) {
                            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output);
                        } catch(java.io.IOException error) {throw new AssertionError(error);}
                    }
                    image.recycle();
                }
            } finally {dialog.dismiss();prefs.edit().clear().commit();}
        });
    }
    private Dialog fixture(Context context,SharedPreferences prefs) {
        Dialog dialog=new Dialog(new ContextThemeWrapper(context,R.style.Theme_DrivehubKamera));
        dialog.setContentView(R.layout.dialog_settings_section_parking);
        TowModeSettings.bind(dialog,prefs);return dialog;
    }
    @Test public void defaultAutoSelectionsPersistAndAutoExplainsUnavailableStatus() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            SharedPreferences prefs=context.getSharedPreferences("tow_settings_test",Context.MODE_PRIVATE);
            prefs.edit().clear().commit();
            Dialog dialog=fixture(context,prefs);
            try {
                SegmentedControl group=dialog.findViewById(R.id.segParkingTowMode);
                assertEquals(R.id.segParkingTowAuto,group.getCheckedId());
                assertSame(TowMode.Mode.AUTO,UiPrefs.getParkingTowMode(prefs));
                dialog.findViewById(R.id.segParkingTowOn).performClick();
                assertSame(TowMode.Mode.ON,UiPrefs.getParkingTowMode(prefs));
                Dialog reopened=fixture(context,prefs);
                assertEquals(R.id.segParkingTowOn,((SegmentedControl)reopened.findViewById(R.id.segParkingTowMode)).getCheckedId());
                reopened.findViewById(R.id.segParkingTowAuto).performClick();
                assertSame(TowMode.Mode.AUTO,UiPrefs.getParkingTowMode(prefs));
                TextView status=reopened.findViewById(R.id.tvParkingTowModeStatus);
                assertEquals(View.VISIBLE,status.getVisibility());
                assertEquals(context.getString(R.string.tow_mode_vehicle_unknown),status.getText().toString());
                reopened.findViewById(R.id.segParkingTowOff).performClick();
                assertSame(TowMode.Mode.OFF,UiPrefs.getParkingTowMode(prefs));
                assertEquals(View.GONE,status.getVisibility());reopened.dismiss();
            } finally { dialog.dismiss();prefs.edit().clear().commit(); }
        });
    }
}
