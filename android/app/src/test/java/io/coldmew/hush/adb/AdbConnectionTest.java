package io.coldmew.hush.adb;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import org.junit.Test;

// adb over TCP: adbd checks the answer to its auth token with RSA_verify(NID_sha1, token), taking the
// token as a SHA-1 digest. So signing the digest of a message must give what SHA1withRSA gives for
// the message itself.
public class AdbConnectionTest {
    @Test public void tokenSignatureIsSha1WithRsaOfTheDigest() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        byte[] message = "adb auth token".getBytes(StandardCharsets.UTF_8);
        byte[] token = MessageDigest.getInstance("SHA-1").digest(message);
        byte[] sig = AdbConnection.signToken(kp.getPrivate(), token);
        Signature v = Signature.getInstance("SHA1withRSA");
        v.initVerify(kp.getPublic());
        v.update(message);
        assertTrue(v.verify(sig));
    }

    // A build that lets adb in without a key answers CNXN with CNXN at once: keyChecked() must say
    // so, as Hush then closes the port again.
    @Test public void noKeyAskedIsReported() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread adbd = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.getInputStream().read(new byte[4096]);
                    int cnxn = 0x4e584e43;
                    ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(cnxn).putInt(0x01000001).putInt(4096).putInt(0).putInt(0).putInt(~cnxn);
                    s.getOutputStream().write(b.array());
                    s.getInputStream().read();
                } catch (java.io.IOException ignored) {}
            });
            adbd.start();
            try (AdbConnection c = AdbConnection.open(null, "127.0.0.1", server.getLocalPort(), false)) {
                assertFalse(c.keyChecked());
            }
            adbd.join(5000);
        }
    }
}
