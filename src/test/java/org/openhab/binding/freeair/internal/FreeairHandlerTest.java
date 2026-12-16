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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.freeair.internal.FreeairBindingConstants.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatcher;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests for {@link FreeairHandler}.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class FreeairHandlerTest {

    private final Thing thing = ThingBuilder.create(THING_TYPE_DEVICE, new ThingUID(THING_TYPE_DEVICE, "test")).build();
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final FreeairHandler handler = new FreeairHandler(thing);

    FreeairHandlerTest() {
        handler.setCallback(callback);
    }

    private void verifyState(String channel, State state) {
        verify(callback).stateUpdated(new ChannelUID(thing.getUID(), channel), state);
    }

    @Test
    void publishesFilterStatus() {
        FreeairDeviceData data = new FreeairDeviceData();
        data.setFilterStatusSupply(3);
        data.setFilterStatusExtract(1);
        handler.processData(data);

        verifyState(CHANNEL_FILTER_STATUS_SUPPLY, new DecimalType(3));
        verifyState(CHANNEL_FILTER_STATUS_SUPPLY_DESC, new StringType(FILTER_STATUS_DESCRIPTION_MAP.get(3)));
        verifyState(CHANNEL_FILTER_STATUS_EXTRACT, new DecimalType(1));
        verifyState(CHANNEL_FILTER_STATUS_EXTRACT_DESC, new StringType(FILTER_STATUS_DESCRIPTION_MAP.get(1)));
    }

    @Test
    void resetsFilterStatusThatCannotBeDetermined() {
        handler.processData(new FreeairDeviceData());

        verifyState(CHANNEL_FILTER_STATUS_SUPPLY, UnDefType.UNDEF);
        verifyState(CHANNEL_FILTER_STATUS_SUPPLY_DESC, UnDefType.UNDEF);
        verifyState(CHANNEL_FILTER_STATUS_EXTRACT, UnDefType.UNDEF);
        verifyState(CHANNEL_FILTER_STATUS_EXTRACT_DESC, UnDefType.UNDEF);
    }

    @Test
    void servesChannelsOfVersion511() {
        ThingUID uid = new ThingUID(THING_TYPE_DEVICE, "legacy");
        Thing legacyThing = ThingBuilder.create(THING_TYPE_DEVICE, uid)
                .withChannels(channel(uid, CHANNEL_LEGACY_LAST_UPDATED, CoreItemFactory.DATETIME),
                        channel(uid, CHANNEL_LEGACY_LAST_FETCHED, CoreItemFactory.DATETIME),
                        channel(uid, CHANNEL_FILTER_STATUS_SUPPLY, CoreItemFactory.STRING),
                        channel(uid, CHANNEL_FILTER_STATUS_EXTRACT, CoreItemFactory.STRING))
                .build();
        FreeairHandler legacyHandler = new FreeairHandler(legacyThing);
        legacyHandler.setCallback(callback);

        FreeairDeviceData data = new FreeairDeviceData();
        data.setTimestamp("2026-01-07 20:37:26");
        data.setFilterStatusSupply(3);
        legacyHandler.processData(data);

        verifyInstant(new ChannelUID(uid, CHANNEL_LEGACY_LAST_UPDATED), "2026-01-07T19:37:26Z");
        verify(callback).stateUpdated(eq(new ChannelUID(uid, CHANNEL_LEGACY_LAST_FETCHED)), isA(DateTimeType.class));
        verify(callback).stateUpdated(new ChannelUID(uid, CHANNEL_FILTER_STATUS_SUPPLY), new StringType("high"));
        verify(callback).stateUpdated(new ChannelUID(uid, CHANNEL_FILTER_STATUS_EXTRACT), UnDefType.UNDEF);
    }

    private static Channel channel(ThingUID uid, String id, String itemType) {
        return ChannelBuilder.create(new ChannelUID(uid, id), itemType).build();
    }

    @Test
    void doesNotPublishChannelsOfVersion511ForOtherThings() {
        FreeairDeviceData data = new FreeairDeviceData();
        data.setTimestamp("2026-01-07 20:37:26");
        handler.processData(data);

        verify(callback, never()).stateUpdated(eq(new ChannelUID(thing.getUID(), CHANNEL_LEGACY_LAST_UPDATED)), any());
        verify(callback, never()).stateUpdated(eq(new ChannelUID(thing.getUID(), CHANNEL_LEGACY_LAST_FETCHED)), any());
    }

    @Test
    void interpretsCloudTimestampAsGermanTime() {
        FreeairDeviceData data = new FreeairDeviceData();
        data.setTimestamp("2026-01-07 20:37:26");
        handler.processData(data);
        data.setTimestamp("2026-07-07 20:37:26");
        handler.processData(data);

        verifyInstant("2026-01-07T19:37:26Z");
        verifyInstant("2026-07-07T18:37:26Z");
    }

    @Test
    void isOnlineWithRecentData() {
        processDataWithAge(Duration.ofMinutes(60));

        verify(callback).statusUpdated(eq(thing), argThat(info -> info.getStatus() == ThingStatus.ONLINE));
    }

    @Test
    void isOfflineWithOutdatedData() {
        processDataWithAge(Duration.ofHours(4));

        verify(callback).statusUpdated(eq(thing), argThat(info -> info.getStatus() == ThingStatus.OFFLINE
                && info.getStatusDetail() == ThingStatusDetail.COMMUNICATION_ERROR));
        verify(callback, never()).statusUpdated(any(), argThat(info -> info.getStatus() == ThingStatus.ONLINE));
        // The last known values are still published
        verifyState(CHANNEL_COMFORT_LEVEL, new DecimalType(4));
    }

    private void processDataWithAge(Duration age) {
        FreeairDeviceData data = new FreeairDeviceData();
        data.setComfortLevel(4);
        data.setTimestamp(LocalDateTime.now(CLOUD_TIME_ZONE).minus(age)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        handler.processData(data);
    }

    @Test
    void detectsOutdatedData() {
        Instant now = Instant.parse("2026-01-07T20:00:00Z");

        assertFalse(FreeairHandler.isOutdated(now.minusSeconds(7200), now, 120));
        assertTrue(FreeairHandler.isOutdated(now.minusSeconds(7201), now, 120));
        assertFalse(FreeairHandler.isOutdated(now.plusSeconds(60), now, 120));
        assertFalse(FreeairHandler.isOutdated(now.minusSeconds(1000000), now, 0));
    }

    private void verifyInstant(String expected) {
        verifyInstant(new ChannelUID(thing.getUID(), CHANNEL_LAST_UPDATED), expected);
    }

    private void verifyInstant(ChannelUID channel, String expected) {
        ArgumentMatcher<State> matcher = state -> state instanceof DateTimeType dateTime
                && dateTime.getInstant().equals(Instant.parse(expected));
        verify(callback).stateUpdated(eq(channel), argThat(matcher));
    }
}
