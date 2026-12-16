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

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A setting that has been changed by a command, but is not confirmed by the device yet.
 *
 * The device only contacts the cloud from time to time, for example every 25 minutes. It picks up the command then, but
 * this first report still has the old setting. The next one follows a few minutes later and has the new setting.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class PendingSetting {

    /** Time from the first report after the command until the device must have adopted the setting. */
    static final Duration REACTION_TIME = Duration.ofMinutes(10);

    /** Time after which the setting is given up, even if the device has not sent any report. */
    static final Duration TIME_LIMIT = Duration.ofHours(2);

    final int value;

    private @Nullable Instant sent;
    private @Nullable Instant firstReport;

    PendingSetting(int value) {
        this.value = value;
    }

    boolean isSent() {
        return sent != null;
    }

    void setSent(Instant sent) {
        this.sent = sent;
        firstReport = null;
    }

    /**
     * Check the setting against a report of the device.
     *
     * @param reportedValue the value in the latest report
     * @param reportTime when the device sent the report, null if unknown
     * @return false if the device has confirmed the setting or will not adopt it anymore
     */
    boolean isPending(int reportedValue, @Nullable Instant reportTime, Instant now) {
        Instant sent = this.sent;
        if (sent == null) {
            return true;
        }

        // An older report says nothing about the command, even if it happens to have the same value
        if (reportTime != null && reportTime.isAfter(sent)) {
            if (reportedValue == value) {
                return false;
            }
            Instant firstReport = this.firstReport;
            if (firstReport == null) {
                this.firstReport = reportTime;
            } else if (!reportTime.isBefore(firstReport.plus(REACTION_TIME))) {
                return false;
            }
        }
        return now.isBefore(sent.plus(TIME_LIMIT));
    }
}
