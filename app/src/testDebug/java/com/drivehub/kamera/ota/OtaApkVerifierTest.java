package com.drivehub.kamera.ota;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.Test;

public class OtaApkVerifierTest {
    @Test public void theInstalledBytesAreTheBytesHashed() throws Exception {
        byte[] apk = new byte[20_000];
        for (int i = 0; i < apk.length; i++) apk[i] = (byte) i;
        ByteArrayOutputStream session = new ByteArrayOutputStream();
        String written = OtaApkVerifier.computeSha256(new ByteArrayInputStream(apk), session);
        assertArrayEquals(apk, session.toByteArray());
        assertEquals(OtaApkVerifier.computeSha256(new ByteArrayInputStream(apk), null), written);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                OtaApkVerifier.computeSha256(new ByteArrayInputStream(new byte[0]), null));
    }
}
