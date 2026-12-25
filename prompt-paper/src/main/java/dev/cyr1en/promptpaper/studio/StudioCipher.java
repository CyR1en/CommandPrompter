package dev.cyr1en.promptpaper.studio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KDF;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.HKDFParameterSpec;

/** One ephemeral P-256 exchange per invitation. Only used by the session's serial worker. */
final class StudioCipher {
  static final int PUBLIC_KEY_BYTES = 91;
  private final KeyPair keys;
  private final byte[] fingerprint;
  private SecretKey sendKey;
  private SecretKey receiveKey;
  private long sent;
  private long received;

  StudioCipher() throws GeneralSecurityException {
    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    keys = generator.generateKeyPair();
    fingerprint = Arrays.copyOf(sha256(publicKey()), 24);
  }

  String invitation() {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fingerprint);
  }

  byte[] room() throws GeneralSecurityException {
    return sha256(fingerprint);
  }

  byte[] publicKey() {
    return keys.getPublic().getEncoded();
  }

  void accept(byte[] peer) throws GeneralSecurityException {
    if (sendKey != null || peer.length != PUBLIC_KEY_BYTES) {
      throw new GeneralSecurityException("Invalid key exchange");
    }
    var publicKey = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peer));
    var agreement = KeyAgreement.getInstance("ECDH");
    agreement.init(keys.getPrivate());
    agreement.doPhase(publicKey, true);
    byte[] shared = agreement.generateSecret();
    try {
      var transcript = MessageDigest.getInstance("SHA-256");
      transcript.update(publicKey());
      var salt = transcript.digest(peer);
      sendKey = derive(shared, salt, "plugin");
      receiveKey = derive(shared, salt, "browser");
    } finally {
      Arrays.fill(shared, (byte) 0);
    }
  }

  byte[] encrypt(String text) throws GeneralSecurityException {
    return crypt(Cipher.ENCRYPT_MODE, sendKey, sent++, text.getBytes(StandardCharsets.UTF_8));
  }

  String decrypt(byte[] frame)
      throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
    var bytes = crypt(Cipher.DECRYPT_MODE, receiveKey, received++, frame);
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  }

  private static byte[] crypt(int mode, SecretKey key, long counter, byte[] bytes)
      throws GeneralSecurityException {
    if (key == null || counter < 0) throw new GeneralSecurityException("Invalid session state");
    // WebSocket preserves order. A replay, skipped frame or cross-direction copy fails the tag.
    var iv = ByteBuffer.allocate(12).putLong(4, counter).array();
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(mode, key, new GCMParameterSpec(128, iv));
    return cipher.doFinal(bytes);
  }

  private static byte[] sha256(byte[] bytes) throws GeneralSecurityException {
    return MessageDigest.getInstance("SHA-256").digest(bytes);
  }

  private static SecretKey derive(byte[] secret, byte[] salt, String role)
      throws GeneralSecurityException {
    var info = ("cmdp-studio/v1/" + role).getBytes(StandardCharsets.US_ASCII);
    return KDF.getInstance("HKDF-SHA256")
        .deriveKey(
            "AES", HKDFParameterSpec.ofExtract().addIKM(secret).addSalt(salt).thenExpand(info, 32));
  }
}
