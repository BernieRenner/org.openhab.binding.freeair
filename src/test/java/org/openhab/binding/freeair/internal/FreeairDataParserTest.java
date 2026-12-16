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

import static org.junit.jupiter.api.Assertions.*;
import static org.openhab.binding.freeair.internal.TestData.*;

import java.security.GeneralSecurityException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link FreeairDataParser}.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class FreeairDataParserTest {

    private static final String PASSWORD = "secret";

    private static @Nullable FreeairDeviceData parse(TestData testData, String version)
            throws GeneralSecurityException {
        return parse(PASSWORD, testData, version);
    }

    private static @Nullable FreeairDeviceData parse(String password, TestData testData, String version)
            throws GeneralSecurityException {
        return new FreeairDataParser(password).parse(testData.encrypt(PASSWORD, version), "2026-01-07 20:37:26", version,
                "2x14x0");
    }

    @ParameterizedTest
    @ValueSource(strings = { AES_128_VERSION, AES_256_VERSION })
    void decodesDeviceData(String version) throws GeneralSecurityException {
        FreeairDeviceData data = parse(new TestData().temperatures(14.875, -4.125, 15.625).set(0, 79).set(1, 42),
                version);

        assertNotNull(data);
        assertEquals(14.875, data.getTempSupply());
        assertEquals(-4.125, data.getTempOutdoor());
        assertEquals(15.625, data.getTempExtract());
        assertEquals(79, data.getHumidityOutdoor());
        assertEquals(42, data.getHumidityExtract());
        assertEquals(50, data.getAirFlow());
        assertEquals("2026-01-07 20:37:26", data.getTimestamp());
        assertEquals(version.replace('x', '.'), data.getVersion());
        assertEquals("2.14.0", data.getVersionFa100());
    }

    @ParameterizedTest
    @CsvSource({ AES_256_VERSION + ", -61", AES_128_VERSION + ", -70" })
    void readsRssiDependingOnFirmware(String version, int expected) throws GeneralSecurityException {
        FreeairDeviceData data = parse(new TestData().set(43, -61).set(47, -70), version);

        assertNotNull(data);
        assertEquals(expected, data.getRssi());
    }

    @ParameterizedTest
    @ValueSource(strings = { AES_128_VERSION, AES_256_VERSION })
    void rejectsDataDecryptedWithWrongPassword(String version) throws GeneralSecurityException {
        assertNull(parse("wrong", new TestData(), version));
    }

    @Test
    void rejectsImplausibleValues() throws GeneralSecurityException {
        assertNotNull(parse(new TestData().temperatures(100, -50, 22).set(0, 100).set(1, 0), AES_256_VERSION));

        assertNull(parse(new TestData().temperatures(100.125, 0, 22), AES_256_VERSION));
        assertNull(parse(new TestData().temperatures(20, -50.125, 22), AES_256_VERSION));
        assertNull(parse(new TestData().set(0, 101), AES_256_VERSION));
        assertNull(parse(new TestData().set(1, 101), AES_256_VERSION));
    }

    @Test
    void filterStatusIsUnknownWhileFanIsOff() throws GeneralSecurityException {
        FreeairDeviceData data = parse(new TestData().fanSpeed(0), AES_256_VERSION);

        assertNotNull(data);
        assertNull(data.getFilterStatusSupply());
        assertNull(data.getFilterStatusExtract());
    }

    @ParameterizedTest(name = "supply {1}, outdoor {2}, extract {3}: {4} W, {5} %")
    @CsvSource({ //
            "20, 14.875, -4.125, 15.625, 127, 96", // winter
            "50, 22, 0, 22, 367, 100", // must not be rounded up to 101 %
            "50, 0, 0, 22, 0, 0", // bypass, no recovery
            "50, 24, 30, 22, 100, 75", // summer, supply air is cooled
            "50, 23, 35, 22, 200, 92", //
            "50, 21, 20.125, 22, 0, 100", // difference too small in winter
            "50, 21, 23.875, 22, 0, 100", // difference too small in summer
            "0, 20, 0, 22, 0, 100" // fan is off
    })
    void calculatesEfficiency(int airFlow, double supply, double outdoor, double extract, int expectedSavings,
            int expectedRecovery) {
        assertEquals(expectedSavings, FreeairDataParser.calculateEnergySavings(airFlow, supply, outdoor, extract));
        assertEquals(expectedRecovery, FreeairDataParser.calculateHeatRecovery(airFlow, supply, outdoor, extract));
    }
}
