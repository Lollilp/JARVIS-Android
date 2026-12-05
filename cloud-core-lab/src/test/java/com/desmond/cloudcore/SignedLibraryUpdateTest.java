package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class SignedLibraryUpdateTest {
    @Test public void validatesSignatureDigestAndVersionBeforeActivatingAndCanRollback() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var wrongKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var slots = new SignedLibraryUpdate.Slots(key.getPublic(), new IntentEngine(2, List.of()));
        byte[] json = body(3);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(json);
        byte[] signature = sign(key, 3, json, digest);

        assertThrows(GeneralSecurityException.class, () -> slots.install(3, json, digest, sign(wrongKey, 3, json, digest)));
        byte[] changed = json.clone();
        changed[0] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> slots.install(3, changed, digest, signature));
        assertThrows(GeneralSecurityException.class, () -> slots.install(4, json, digest, sign(key, 4, json, digest)));
        assertEquals(2, slots.active().libraryVersion);
        assertEquals(2, slots.highWater());

        slots.install(3, json, digest, signature);
        assertEquals(3, slots.active().libraryVersion);
        assertEquals(IntentEngine.Intent.SMART_INBOX,
                slots.active().evaluate("Джарвис, сообщения", 85)[0].decision().intent());
        assertTrue(slots.rollback());
        assertEquals(2, slots.active().libraryVersion);
        assertEquals(3, slots.highWater());
        assertFalse(slots.rollback());
        assertThrows(GeneralSecurityException.class, () -> slots.install(3, json, digest, signature));
    }

    private static byte[] body(int version) {
        return String.format(java.util.Locale.ROOT,
                """
                {"schemaVersion":1,"libraryVersion":%d,"commands":[{
                  "id":"SMART_INBOX","strict":["сообщения"],"morphology":[],"synonyms":[],
                  "alternatives":[],"phonetic":[],"fuzzy":[]
                }]}
                """, version).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sign(KeyPair key, int version, byte[] json, byte[] digest) throws Exception {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(SignedLibraryUpdate.manifest(version, json.length, digest));
        return signer.sign();
    }
}
