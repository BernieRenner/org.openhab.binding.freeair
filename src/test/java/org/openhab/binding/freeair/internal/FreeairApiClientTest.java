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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link FreeairApiClient}.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class FreeairApiClientTest {

    @Test
    void decodesErrorTexts() {
        assertEquals(Map.of("id_error_type", "1", "en", "Change the filter", "de", "Filter prüfen"),
                FreeairApiClient.parseQueryString("id_error_type=1&en=Change+the%20filter&de=Filter pr%C3%BCfen"));
    }

    @Test
    void keepsPercentSignsThatAreNotEscaped() {
        assertEquals(Map.of("en", "Filter is 95 % full", "de", "Filter zu 95% voll, 100 %"),
                FreeairApiClient.parseQueryString("en=Filter is 95 % full&de=Filter%20zu 95% voll, 100 %"));
    }
}
