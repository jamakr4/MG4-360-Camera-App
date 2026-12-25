package com.drivehub.kamera.birdseye;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/** Static 4-pixel mesh, rebuilt only for calibration/view changes, never per frame. */
public final class BirdseyeMesh {
    public static final float CAR_WIDTH = (float)com.drivehub.kamera.steering.VehicleGeometry.MG4.widthMm,
            CAR_LENGTH = (float)com.drivehub.kamera.steering.VehicleGeometry.MG4.lengthMm, MARGIN = 1500;
    public static final float GROUND_HEIGHT = CAR_LENGTH + 2*MARGIN;
    public static final float GROUND_WIDTH = GROUND_HEIGHT * 450/640;
    public static final int FLOATS = 14, COLS = 113, ROWS = 160;
    public final FloatBuffer vertices;
    public final ShortBuffer indices;
    /** Grid columns: COLS for the panel's shape, more for a wider (full-screen) view. */
    public final int cols;
    public final int indexCount;
    /** Shape (width / height) of the 2D panel the ground grid normally fills. */
    public static final float PANEL_ASPECT = 450f/640;
    /** Highest column count unsigned-short indices can address with ROWS+1 rows. */
    static final int MAX_COLS = 65535/(ROWS+1)-1;
    public final int coveredVertices;
    public final float groundWidth,groundHeight;
    /** How far (mm, + toward the rear) the view centre sits behind the car centre; 0 except in the reversing high view. */
    public final float centerOffset;

    /** Field of view of the wide 2D view, and of the higher one the parking guide uses. Wide matches the
     *  OEM top view: the car fills about 40 % of the height (owner comparison 2026-12-09). High was 3
     *  (21.9 m on 720 px, ~30 mm per pixel): too coarse and smeared to draw a target on (owner, 2026-12-10).
     *  2 (14.6 m) was still wider than the OEM view (~10.5 m); High now matches Wide (owner, 2026-12-11). */
    public static final float WIDE_SCALE=1.5f,HIGH_SCALE=1.5f;
    /** Share of the high view's height the reversing variant moves its centre rearward: the car sits at
     *  one third from the top, leaving two thirds of the screen behind it. ponytail: owner-tuned starting value. */
    public static final float REAR_SHIFT=1f/6;
    public BirdseyeMesh(BirdseyeCalibration calibration) {
        this(calibration,null,1);
    }
    /** Same Rivela bowl surface as 3D, resampled into a fixed top-view grid at WIDE_SCALE times the normal field of view. */
    public BirdseyeMesh(RivelaScene wideScene) {this(wideScene.calibration,wideScene,WIDE_SCALE);}
    /** The same bowl at scale times the normal field of view. */
    public BirdseyeMesh(RivelaScene wideScene,float scale) {this(wideScene.calibration,wideScene,scale,0);}
    /** The same bowl, with the view centre shift times the view height behind the car. */
    public BirdseyeMesh(RivelaScene wideScene,float scale,float shift) {this(wideScene.calibration,wideScene,scale,shift);}
    /** The normal (bowl null) or wide view at scale times the normal height, widened to fill a view of shape aspect
     *  (width / height): full screen keeps the panel's metres per pixel vertically and shows more ground beside the car. */
    public static BirdseyeMesh widened(BirdseyeCalibration calibration,RivelaScene bowl,float scale,float aspect) {
        return widened(calibration,bowl,scale,0,aspect);
    }
    /** As above, with the view centre shift times the view height behind the car. */
    public static BirdseyeMesh widened(BirdseyeCalibration calibration,RivelaScene bowl,float scale,float shift,float aspect) {
        return new BirdseyeMesh(calibration,bowl,scale,shift,aspect);
    }
    static int columns(float aspect) {
        return Math.max(COLS,Math.min(MAX_COLS,Math.round(COLS*aspect/PANEL_ASPECT)));
    }
    private BirdseyeMesh(BirdseyeCalibration calibration,RivelaScene wideScene,float scale) {this(calibration,wideScene,scale,0);}
    private BirdseyeMesh(BirdseyeCalibration calibration,RivelaScene wideScene,float scale,float shift) {
        this(calibration,wideScene,scale,shift,PANEL_ASPECT);
    }
    private BirdseyeMesh(BirdseyeCalibration calibration,RivelaScene wideScene,float scale,float shift,float aspect) {
        cols=aspect==PANEL_ASPECT?COLS:columns(aspect);indexCount=cols*ROWS*6;
        groundHeight=GROUND_HEIGHT*scale;groundWidth=aspect==PANEL_ASPECT?GROUND_WIDTH*scale:groundHeight*aspect;
        centerOffset=groundHeight*shift;
        vertices = ByteBuffer.allocateDirect((cols+1)*(ROWS+1)*FLOATS*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        indices = ByteBuffer.allocateDirect(indexCount*2).order(ByteOrder.nativeOrder()).asShortBuffer();
        int covered = 0;
        for (int row = 0; row <= ROWS; row++) for (int col = 0; col <= cols; col++) {
            float nx = 2f*col/cols-1, ny = 1-2f*row/ROWS;
            double x = calibration.centerX + nx*groundWidth/2, y = calibration.centerY + centerOffset - ny*groundHeight/2;
            double z=wideScene==null?0:com.drivehub.kamera.rivela.Bowl.surfaceZ(wideScene.car,x,y,
                    RivelaScene.GUIDANCE_FLAT_MM,com.drivehub.kamera.rivela.Bowl.CURVE_MM);
            double[] preference=wideScene==null?null:com.drivehub.kamera.rivela.Bowl.preference(wideScene.car,x,y,
                    wideScene.car.front(),wideScene.car.rear(),wideScene.car.width/2);
            vertices.put(nx).put(ny);
            double weight = 0;
            for (int camera = 0; camera < 4; camera++) {
                double u,v,w;
                if(wideScene==null) {
                    BirdseyeCalibration.Projection p=calibration.project(camera,x,y);u=p.u;v=p.v;w=p.weight;
                }else {
                    double[] p=new double[3];com.drivehub.kamera.rivela.FisheyeCamera cam=wideScene.camera(camera);
                    cam.projectWorld(x,y,z,p);u=p[0];v=p[1];
                    w=cam.validity(p,com.drivehub.kamera.rivela.Bowl.MAX_THETA_DEG)*(preference[camera]+.002);
                }
                vertices.put((float)Math.max(-10000, Math.min(10000, u)));
                vertices.put((float)Math.max(-10000, Math.min(10000, v))).put((float)w);
                weight += w;
            }
            if (weight > 1e-8 && (Math.abs(x-calibration.centerX) > CAR_WIDTH/2
                    || Math.abs(y-calibration.centerY) > CAR_LENGTH/2)) covered++;
        }
        fillIndices(indices,cols);
        coveredVertices = covered;
        if (covered == 0) throw new IllegalArgumentException("Calibration has no ground coverage");
        vertices.position(0); indices.position(0);
    }

    private BirdseyeMesh(FloatBuffer vertices,int coveredVertices,float groundWidth,float groundHeight) {
        this.vertices=vertices;this.coveredVertices=coveredVertices;cols=COLS;indexCount=COLS*ROWS*6;
        this.groundWidth=groundWidth;this.groundHeight=groundHeight;centerOffset=0;
        indices = ByteBuffer.allocateDirect(indexCount*2).order(ByteOrder.nativeOrder()).asShortBuffer();
        fillIndices(indices,COLS);indices.position(0);
    }

    private static void fillIndices(ShortBuffer indices,int cols) {
        for (int row = 0; row < ROWS; row++) for (int col = 0; col < cols; col++) {
            int a = row*(cols+1)+col, b = a+cols+1;
            indices.put((short)a).put((short)b).put((short)(a+1));
            indices.put((short)(a+1)).put((short)b).put((short)(b+1));
        }
    }

    static final int VERTEX_FLOATS=(COLS+1)*(ROWS+1)*FLOATS;

    /** Disk-cache form: the vertex grid only; indices are deterministic and rebuilt. */
    void write(DataOutputStream out) throws IOException {
        if(cols!=COLS)throw new IOException("Only panel-shaped meshes are cached");
        out.writeFloat(groundWidth);out.writeFloat(groundHeight);out.writeInt(coveredVertices);
        FloatBuffer source=vertices.duplicate();source.position(0);
        ByteBuffer bytes=ByteBuffer.allocate(VERTEX_FLOATS*4).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asFloatBuffer().put(source);
        out.write(bytes.array());
    }

    /** Rejects anything that the computing constructor could not have produced. */
    static BirdseyeMesh read(DataInputStream in) throws IOException {
        float width=in.readFloat(),height=in.readFloat();int covered=in.readInt();
        if(!(width>0)||!(height>0)||!Float.isFinite(width)||!Float.isFinite(height)
                ||covered<=0||covered>(COLS+1)*(ROWS+1))throw new IOException("Invalid cached mesh header");
        byte[] raw=new byte[VERTEX_FLOATS*4];in.readFully(raw);
        FloatBuffer source=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        FloatBuffer vertices=ByteBuffer.allocateDirect(raw.length).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for(int i=0;i<VERTEX_FLOATS;i++) {
            float f=source.get(i);
            if(!Float.isFinite(f))throw new IOException("Non-finite cached vertex");
            vertices.put(f);
        }
        vertices.position(0);
        return new BirdseyeMesh(vertices,covered,width,height);
    }
}
