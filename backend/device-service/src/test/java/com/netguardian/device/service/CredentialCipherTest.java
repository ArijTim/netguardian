package com.netguardian.device.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class CredentialCipherTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private final CredentialCipher cipher = new CredentialCipher(KEY);

    @Test
    void roundTrip() {
        byte[] ct = cipher.encrypt("public-ro-community", "cred-1");
        assertThat(new String(ct)).doesNotContain("public-ro-community");
        assertThat(cipher.decrypt(ct, "cred-1")).isEqualTo("public-ro-community");
    }

    @Test
    void sameInputGivesDifferentCiphertexts() {
        assertThat(cipher.encrypt("x", "a")).isNotEqualTo(cipher.encrypt("x", "a")); // random IV
    }

    @Test
    void ciphertextIsBoundToItsCredential() {
        byte[] ct = cipher.encrypt("secret-key-1", "cred-1");
        assertThatThrownBy(() -> cipher.decrypt(ct, "cred-2")).hasMessageContaining("could not be decrypted");
    }

    @Test
    void tamperingIsDetected() {
        byte[] ct = cipher.encrypt("secret-key-1", "cred-1");
        ct[ct.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(ct, "cred-1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongKeyFails() {
        byte[] ct = cipher.encrypt("secret-key-1", "cred-1");
        byte[] other = new byte[32];
        other[0] = 1;
        var c2 = new CredentialCipher(Base64.getEncoder().encodeToString(other));
        assertThatThrownBy(() -> c2.decrypt(ct, "cred-1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keyMustBe32Bytes() {
        assertThatThrownBy(() -> new CredentialCipher(Base64.getEncoder().encodeToString(new byte[16]))).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new CredentialCipher("")).hasMessageContaining("not set");
        assertThatThrownBy(() -> new CredentialCipher("%%%")).hasMessageContaining("base64");
    }

    @Test
    void nullStaysNull() {
        assertThat(cipher.encrypt(null, "a")).isNull();
        assertThat(cipher.decrypt(null, "a")).isNull();
    }
}
