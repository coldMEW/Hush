package io.coldmew.hush.adb;

import static org.junit.Assert.assertTrue;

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
}
