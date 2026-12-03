package com.trading.view.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;

class AesGcmEncryptorTest {

	private static final String KEY_A = Base64.getEncoder().encodeToString(new byte[32]);
	private static final String KEY_B = Base64.getEncoder().encodeToString("another-32-byte-key-for-tests!!!".getBytes());

	@Test
	void roundTripWithRandomIv() {
		AesGcmEncryptor enc = new AesGcmEncryptor(KEY_A);
		String c1 = enc.encrypt("my-api-secret");
		String c2 = enc.encrypt("my-api-secret");
		assertThat(c1).isNotEqualTo(c2); // IV 랜덤
		assertThat(enc.decrypt(c1)).isEqualTo("my-api-secret");
	}

	@Test
	void wrongKeyFailsAuthentication() {
		String cipher = new AesGcmEncryptor(KEY_A).encrypt("secret");
		assertThatThrownBy(() -> new AesGcmEncryptor(KEY_B).decrypt(cipher)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void rejectsMissingOrShortKey() {
		assertThatThrownBy(() -> new AesGcmEncryptor("")).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new AesGcmEncryptor(Base64.getEncoder().encodeToString(new byte[16])))
				.isInstanceOf(IllegalStateException.class);
	}
}
