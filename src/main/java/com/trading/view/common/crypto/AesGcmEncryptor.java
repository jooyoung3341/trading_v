package com.trading.view.common.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * API Key/Secret, TOTP 시크릿 암호화. 출력 포맷: Base64(iv[12] ‖ ciphertext ‖ tag[16])
 * 마스터 키는 환경변수 TV_MASTER_KEY(Base64, 32바이트)로만 주입하며 DB 에 저장하지 않는다.
 */
@Component
public class AesGcmEncryptor {

	private static final int IV_LENGTH = 12;
	private static final int TAG_BITS = 128;

	private final SecretKeySpec key;
	private final SecureRandom random = new SecureRandom();

	public AesGcmEncryptor(@Value("${tv.security.master-key:}") String base64Key) {
		if (base64Key == null || base64Key.isBlank()) {
			throw new IllegalStateException("tv.security.master-key(TV_MASTER_KEY) 가 설정되지 않았습니다");
		}
		byte[] raw = Base64.getDecoder().decode(base64Key);
		if (raw.length != 32) {
			throw new IllegalStateException("마스터 키는 32바이트(AES-256)여야 합니다. 현재: " + raw.length);
		}
		this.key = new SecretKeySpec(raw, "AES");
	}

	public String encrypt(String plain) {
		try {
			byte[] iv = new byte[IV_LENGTH];
			random.nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
			byte[] enc = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
			return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + enc.length).put(iv).put(enc).array());
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("암호화 실패", e);
		}
	}

	public String decrypt(String encoded) {
		try {
			byte[] all = Base64.getDecoder().decode(encoded);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH));
			return new String(cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH), StandardCharsets.UTF_8);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("복호화 실패 (마스터 키 불일치 가능)", e);
		}
	}
}
