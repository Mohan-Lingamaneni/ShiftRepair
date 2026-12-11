package com.shiftrepair.application;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** JDK password derivation. Parameters are saved with each account for future upgrades. */
public final class PasswordHasher {
    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int MINIMUM_ITERATIONS = 600_000;
    private final int iterations;
    private final SecureRandom random = new SecureRandom();

    public record Credential(String algorithm, int iterations, byte[] salt, byte[] hash) {
        public Credential {
            Objects.requireNonNull(algorithm);
            if (!ALGORITHM.equals(algorithm) || iterations < MINIMUM_ITERATIONS
                    || salt == null || salt.length < 16 || hash == null || hash.length < 32)
                throw new IllegalArgumentException("Unsupported password credential");
            salt = salt.clone(); hash = hash.clone();
        }
        @Override public byte[] salt() { return salt.clone(); }
        @Override public byte[] hash() { return hash.clone(); }
    }

    public PasswordHasher() { this(MINIMUM_ITERATIONS); }
    public PasswordHasher(int iterations) {
        if (iterations < MINIMUM_ITERATIONS) throw new IllegalArgumentException("Password work factor is too low");
        this.iterations = iterations;
    }
    public Credential hash(char[] password) {
        requirePassword(password);
        byte[] salt = new byte[16]; random.nextBytes(salt);
        return new Credential(ALGORITHM, iterations, salt, derive(password, salt, iterations));
    }
    public boolean verify(char[] password, Credential credential) {
        Objects.requireNonNull(credential);
        if (password == null) return false;
        byte[] candidate = derive(password, credential.salt(), credential.iterations());
        try { return MessageDigest.isEqual(candidate, credential.hash()); }
        finally { Arrays.fill(candidate, (byte) 0); }
    }
    public static void requirePassword(char[] password) {
        if (password == null || password.length < 12 || password.length > 1024)
            throw new IllegalArgumentException("Password must contain 12 to 1024 characters");
    }
    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try { return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded(); }
        catch (Exception error) { throw new IllegalStateException("Password hashing is unavailable", error); }
        finally { spec.clearPassword(); }
    }
}
