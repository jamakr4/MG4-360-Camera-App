package com.drivehub.kamera.parking;

import com.drivehub.kamera.helper.vehiclesensors.SystemPropertiesHelper;
import java.util.function.Function;

/**
 * Front PDC from arcsoft.avm system properties, if the AVM publishes them like the rear
 * ones. The names mirror the rear ones and are a guess; the probe lists every
 * arcsoft.avm.* property to confirm or correct them.
 */
final class PropertyFrontSource implements PdcReader.FrontSource {
    static final String SECTORS = "arcsoft.avm.mPdcFrontObsShow";
    static final String CLOSEST_CM = "arcsoft.avm.mFrontObsClosestDistance";
    private final Function<String, String> properties;

    PropertyFrontSource() {
        this(SystemPropertiesHelper::getString);
    }

    PropertyFrontSource(Function<String, String> properties) {
        this.properties = properties;
    }

    @Override public int[] read() {
        String sectors = properties.apply(SECTORS);
        if (sectors == null || sectors.trim().isEmpty())
            return null;
        int[] levels = SystemPropertyPdcSource.parseSectors(sectors);
        if (levels[0] < 0 && levels[1] < 0 && levels[2] < 0 && levels[3] < 0)
            return null;
        return new int[] { levels[0], levels[1], levels[2], levels[3],
                SystemPropertyPdcSource.parseInt(properties.apply(CLOSEST_CM)) };
    }

    @Override public String diagnostic() {
        return "props " + SECTORS;
    }

    @Override public void close() {
        // Nothing held.
    }
}
