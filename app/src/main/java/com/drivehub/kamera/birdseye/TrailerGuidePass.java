package com.drivehub.kamera.birdseye;

import com.drivehub.kamera.tow.*;

/** Independent of PDC enablement; reuses only the generic ground-band shader. */
final class TrailerGuidePass {
    private final PdcGroundPass ground=new PdcGroundPass();
    private TrailerEstimate.Frame cached;
    private RivelaScene cachedScene;
    private java.util.List<com.drivehub.kamera.rivela.PdcBars.Bar> bars;
    void draw(float[] mvp,RivelaScene scene,TrailerEstimate.Frame frame,boolean maskBody) {
        if(frame==null||!frame.active||!frame.valid)return;
        if(cached!=frame||cachedScene!=scene){cached=frame;cachedScene=scene;bars=TrailerPath.bars(frame,scene.car);}
        ground.draw(mvp,scene,bars,maskBody);
    }
    void close(){ground.close();}
}
