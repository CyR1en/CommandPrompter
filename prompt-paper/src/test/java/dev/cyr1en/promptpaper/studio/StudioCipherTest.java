package dev.cyr1en.promptpaper.studio;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KDF;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.HKDFParameterSpec;
import org.junit.jupiter.api.Test;

class StudioCipherTest {
  @Test
  void authenticatesThePeerAndSeparatesBothStreams() throws Exception {
    var host = new StudioCipher();
    var sha = MessageDigest.getInstance("SHA-256");
    var fingerprint = Arrays.copyOf(sha.digest(host.publicKey()), 24);
    assertArrayEquals(fingerprint, Base64.getUrlDecoder().decode(host.invitation()));
    assertArrayEquals(sha.digest(fingerprint), host.room());
    assertNotEquals(host.invitation(), new StudioCipher().invitation());

    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    var browser = generator.generateKeyPair();
    var other = browser.getPublic().getEncoded();
    host.accept(other);
    assertThrows(GeneralSecurityException.class, () -> host.accept(other));
    var ecdh = KeyAgreement.getInstance("ECDH");
    ecdh.init(browser.getPrivate());
    ecdh.doPhase(
        KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(host.publicKey())),
        true);
    byte[] secret = ecdh.generateSecret();
    sha.update(host.publicKey());
    byte[] salt = sha.digest(other);
    var kdf = KDF.getInstance("HKDF-SHA256");
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    var browserKey =
        kdf.deriveKey(
            "AES",
            HKDFParameterSpec.ofExtract()
                .addIKM(secret)
                .addSalt(salt)
                .thenExpand("cmdp-studio/v1/browser".getBytes(StandardCharsets.UTF_8), 32));
    var pluginKey =
        kdf.deriveKey(
            "AES",
            HKDFParameterSpec.ofExtract()
                .addIKM(secret)
                .addSalt(salt)
                .thenExpand("cmdp-studio/v1/plugin".getBytes(StandardCharsets.UTF_8), 32));
    var iv = new GCMParameterSpec(128, new byte[12]);
    cipher.init(Cipher.ENCRYPT_MODE, browserKey, iv);
    byte[] hello = cipher.doFinal("hello".getBytes(StandardCharsets.UTF_8));
    assertEquals("hello", host.decrypt(hello));
    assertThrows(AEADBadTagException.class, () -> host.decrypt(hello));
    for (int i = 0; i < 3; i++) {
      var frame = host.encrypt("private");
      cipher.init(
          Cipher.DECRYPT_MODE,
          pluginKey,
          new GCMParameterSpec(128, ByteBuffer.allocate(12).putLong(4, i).array()));
      assertEquals("private", new String(cipher.doFinal(frame), StandardCharsets.UTF_8));
      frame[0] ^= 1;
      assertThrows(AEADBadTagException.class, () -> cipher.doFinal(frame));
    }
  }

  @Test
  void rejectsInvalidKeysAndInsecureOrAmbiguousEndpoints() throws Exception {
    var host = new StudioCipher();
    assertThrows(GeneralSecurityException.class, () -> host.accept(new byte[91]));
    assertThrows(GeneralSecurityException.class, () -> host.accept(new byte[0]));
    for (var value :
        List.of(
            "http://example.org",
            "https://user:pass@example.org",
            "https://example.org/live",
            "ws://127.0.0.1",
            "http://127.0.0.1.evil.com",
            "https://example.org?target=a",
            "https://example.org#bad")) {
      assertThrows(IllegalArgumentException.class, () -> StudioBridge.origin(value));
    }
    for (var value :
        List.of(
            "https://cmdp.cyr1en.dev",
            "https://editor.example.org:8443",
            "http://127.0.0.1:8080")) {
      assertEquals(value, StudioBridge.origin(value).toString());
    }
  }
}
