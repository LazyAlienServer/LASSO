package org.las.sso.reference.revocation;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.las.sso.client.resource.LasSsoResourceCustody.Binding;
import org.las.sso.client.resource.LasSsoResourceCustody.Tokens;

final class ResourceTokenCipher {
    private static final int NONCE_LENGTH = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    ResourceTokenCipher(String encoded) {
        byte[] secret;
        try {
            secret = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid resource encryption key");
        }
        try {
            if (secret.length != 32)
                throw new IllegalArgumentException("Resource encryption requires 32 bytes");
            key = new SecretKeySpec(secret, "AES");
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    byte[] verifier() {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal("las-resource-custody/v1".getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Resource encryption key cannot be verified");
        }
    }

    static byte[] bindingKey(Binding binding) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            var fields =
                    new String[] {
                        binding.loginId(),
                        binding.issuer(),
                        binding.subject(),
                        binding.clientId(),
                        binding.sid(),
                        binding.epoch(),
                        binding.registrationId(),
                        binding.audience()
                    };
            for (var field : fields) digestField(hash, field);
            binding.scopes().stream().sorted().forEach(scope -> digestField(hash, scope));
            return hash.digest();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Resource binding cannot be derived");
        }
    }

    private static void digestField(MessageDigest hash, String value) {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) hash.update((byte) (bytes.length >>> shift));
        hash.update(bytes);
    }

    byte[] encrypt(byte[] binding, UUID version, Tokens tokens) {
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        byte[] plain = null;
        try {
            var buffer = new ByteArrayOutputStream();
            var data = new DataOutputStream(buffer);
            data.writeUTF(tokens.access());
            data.writeLong(tokens.accessExpiresAt().toEpochMilli());
            data.writeUTF(tokens.refresh() == null ? "" : tokens.refresh());
            data.writeLong(
                    tokens.refreshExpiresAt() == null
                            ? Long.MIN_VALUE
                            : tokens.refreshExpiresAt().toEpochMilli());
            plain = buffer.toByteArray();
            var encrypted = cipher(Cipher.ENCRYPT_MODE, binding, version, nonce).doFinal(plain);
            var output = Arrays.copyOf(nonce, nonce.length + encrypted.length);
            System.arraycopy(encrypted, 0, output, nonce.length, encrypted.length);
            return output;
        } catch (GeneralSecurityException | IOException exception) {
            throw new IllegalStateException("Resource credential encryption failed");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    Tokens decrypt(byte[] binding, UUID version, byte[] encrypted) {
        byte[] plain = null;
        try {
            var nonce = Arrays.copyOf(encrypted, NONCE_LENGTH);
            plain =
                    cipher(Cipher.DECRYPT_MODE, binding, version, nonce)
                            .doFinal(encrypted, NONCE_LENGTH, encrypted.length - NONCE_LENGTH);
            var data = new DataInputStream(new ByteArrayInputStream(plain));
            var access = data.readUTF();
            var expiry = Instant.ofEpochMilli(data.readLong());
            var refresh = data.readUTF();
            var refreshExpiry = data.readLong();
            return new Tokens(
                    access,
                    expiry,
                    refresh.isEmpty() ? null : refresh,
                    refreshExpiry == Long.MIN_VALUE ? null : Instant.ofEpochMilli(refreshExpiry));
        } catch (GeneralSecurityException | IOException | IllegalArgumentException exception) {
            throw new IllegalStateException("Resource credential decryption failed");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private Cipher cipher(int mode, byte[] binding, UUID version, byte[] nonce)
            throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(binding);
        cipher.updateAAD(version.toString().getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }
}
