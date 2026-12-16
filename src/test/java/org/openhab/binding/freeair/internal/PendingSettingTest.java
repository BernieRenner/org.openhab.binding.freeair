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

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link PendingSetting}.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class PendingSettingTest {

    private static final int OLD = 3;
    private static final int NEW = 5;
    private static final Instant SENT = Instant.parse("2026-01-07T20:00:00Z");

    private final PendingSetting setting = new PendingSetting(NEW);

    /** A report of the device that is fetched one minute later. */
    private boolean isPendingAfterReport(int value, int minutesAfterCommand) {
        Instant reportTime = SENT.plusSeconds(60 * minutesAfterCommand);
        return setting.isPending(value, reportTime, reportTime.plusSeconds(60));
    }

    @Test
    void isPendingUntilSent() {
        assertFalse(setting.isSent());
        assertTrue(setting.isPending(NEW, SENT, SENT.plusSeconds(1000000)));

        setting.setSent(SENT);
        assertTrue(setting.isSent());
    }

    @Test
    void isConfirmedByReportWithNewValue() {
        setting.setSent(SENT);

        // The first report after the command still has the old value
        assertTrue(isPendingAfterReport(OLD, 3));
        assertFalse(isPendingAfterReport(NEW, 5));
    }

    @Test
    void ignoresReportsFromBeforeTheCommand() {
        setting.setSent(SENT);

        assertTrue(isPendingAfterReport(NEW, -1));
        assertTrue(isPendingAfterReport(OLD, -20));
        assertTrue(isPendingAfterReport(OLD, -1));
    }

    @Test
    void waitsForDevicesThatRarelySendReports() {
        setting.setSent(SENT);

        assertTrue(isPendingAfterReport(OLD, -1));
        assertTrue(isPendingAfterReport(OLD, 55));
        assertFalse(isPendingAfterReport(NEW, 57));
    }

    @Test
    void givesUpIfDeviceKeepsOldValue() {
        setting.setSent(SENT);

        assertTrue(isPendingAfterReport(OLD, 20));
        assertTrue(isPendingAfterReport(OLD, 29));
        assertFalse(isPendingAfterReport(OLD, 30));
    }

    @Test
    void startsAgainIfSentAgain() {
        setting.setSent(SENT);
        assertTrue(isPendingAfterReport(OLD, 20));

        setting.setSent(SENT.plusSeconds(60 * 25));
        assertTrue(isPendingAfterReport(OLD, 45));
        assertFalse(isPendingAfterReport(OLD, 55));
    }

    @Test
    void givesUpAfterTimeLimit() {
        setting.setSent(SENT);

        assertTrue(setting.isPending(OLD, null, SENT.plusSeconds(7199)));
        assertFalse(setting.isPending(OLD, null, SENT.plusSeconds(7200)));
        assertFalse(setting.isPending(OLD, SENT.minusSeconds(60), SENT.plusSeconds(7200)));
    }
}
