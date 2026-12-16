/*
 * Copyright (c) 2010-2025 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.freeair.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Builds encrypted cloud responses with made-up device data.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class TestResponse {

    static final String AES_128_VERSION = "2x13";
    static final String AES_256_VERSION = "2x22";

    private final byte[] data = new byte[48];

    TestResponse() {
        temperatures(20, 0, 22);
        fanSpeed(5);
    }

    /** Sets a byte of the decrypted device data. */
    TestResponse set(int position, int value) {
        data[position] = (byte) value;
        return this;
    }

    TestResponse temperatures(double supply, double outdoor, double extract) {
        temperature(2, 29, supply);
        temperature(3, 32, outdoor);
        temperature(5, 30, extract);
        return this;
    }

    /** Sets the fan speed level, level 3 and above correspond to level * 10 m³/h. */
    TestResponse fanSpeed(int level) {
        return set(38, level);
    }

    /** 11 bit signed in 1/8 °C: the low 7 bits have their own byte, the high 4 bits share one with other values. */
    private void temperature(int lowPosition, int highPosition, double value) {
        int raw = (int) Math.round(value * 8) & 0x7FF;
        data[lowPosition] = (byte) (raw & 0x7F);
        data[highPosition] = (byte) ((data[highPosition] & 0xF0) | (raw >> 7));
    }

    String encrypt(String password, String version) throws GeneralSecurityException {
        boolean aes128 = AES_128_VERSION.equals(version);
        String key = (password + "0".repeat(32)).substring(0, aes128 ? 16 : 32);
        byte[] iv = new byte[16];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) (aes128 ? i : '0' + i % 10);
        }

        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec(iv));
        String encrypted = Base64.getEncoder().encodeToString(cipher.doFinal(data));
        return String.join("timestamp", encrypted, "2026-01-07 20:37:26", version, "1x0", "");
    }
}
