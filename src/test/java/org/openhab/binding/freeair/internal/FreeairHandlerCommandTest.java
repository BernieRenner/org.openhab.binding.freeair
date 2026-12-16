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

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;

/**
 * Tests the commands, polls and retries of {@link FreeairHandler} with a mocked API client.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class FreeairHandlerCommandTest {

    private static final int TIMEOUT = 5000;
    /** Longer than the delay before commands are sent and polls caused by REFRESH are started. */
    private static final int SETTLE_TIME = 1500;

    private static final int COMFORT = 1;
    private static final int SLEEP = 2;
    private static final int TURBO = 3;
    private static final int SERVICE = 5;

    private final Thing thing = ThingBuilder.create(THING_TYPE_DEVICE, new ThingUID(THING_TYPE_DEVICE, "test"))
            .withConfiguration(new Configuration(Map.of("serialNumber", "12345", "password", "secret"))).build();
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final FreeairApiClient client = mock(FreeairApiClient.class);
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final FreeairHandler handler = new FreeairHandler(thing) {
        @Override
        FreeairApiClient createApiClient(FreeairConfiguration config) {
            return client;
        }
    };

    @BeforeEach
    void setUp() throws FreeairCommunicationException {
        doAnswer(invocation -> {
            states.put(invocation.<ChannelUID> getArgument(0).getId(), invocation.getArgument(1));
            return null;
        }).when(callback).stateUpdated(any(), any());
        handler.setCallback(callback);
        when(client.fetchData()).thenReturn(data(3, COMFORT, -5));
    }

    @AfterEach
    void tearDown() {
        handler.dispose();
    }

    private static FreeairDeviceData data(int comfortLevel, int operationMode, int minutesFromNow) {
        FreeairDeviceData data = new FreeairDeviceData();
        data.setComfortLevel(comfortLevel);
        data.setOperationMode(operationMode);
        data.setTimestamp(LocalDateTime.now(CLOUD_TIME_ZONE).plusMinutes(minutesFromNow)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return data;
    }

    private void initialize() {
        handler.initialize();
        verifyStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    private void command(String channel, Command command) {
        handler.handleCommand(new ChannelUID(thing.getUID(), channel), command);
    }

    private void verifyStatus(ThingStatus status, ThingStatusDetail detail) {
        verify(callback, timeout(TIMEOUT)).statusUpdated(eq(thing),
                argThat(info -> info.getStatus() == status && info.getStatusDetail() == detail));
    }

    private void verifySent(int comfortLevel, int operationMode) throws FreeairCommunicationException {
        verify(client, timeout(TIMEOUT)).sendControlCommand(comfortLevel, operationMode);
    }

    private static void settle() throws InterruptedException {
        Thread.sleep(SETTLE_TIME);
    }

    private void assertSettings(int comfortLevel, String operationMode) {
        assertEquals(new DecimalType(comfortLevel), states.get(CHANNEL_COMFORT_LEVEL));
        assertEquals(new StringType(operationMode), states.get(CHANNEL_OPERATION_MODE));
    }

    @Test
    void keepsNewSettingUntilDeviceConfirmsIt() throws Exception {
        initialize();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(5));
        verifySent(5, COMFORT);
        settle();
        assertSettings(5, "comfort");

        // The cloud still has the report from before the command, then the device sends one with the old setting
        handler.processData(data(3, COMFORT, -5));
        assertSettings(5, "comfort");
        handler.processData(data(3, COMFORT, 3));
        assertSettings(5, "comfort");

        // The device confirms the setting and is changed at the device afterwards
        handler.processData(data(5, COMFORT, 5));
        assertSettings(5, "comfort");
        handler.processData(data(2, SLEEP, 6));
        assertSettings(2, "sleep");
    }

    @Test
    void showsActualSettingIfDeviceDoesNotAdoptTheNewOne() throws Exception {
        initialize();
        command(CHANNEL_OPERATION_MODE, new StringType("turbo"));
        verifySent(3, TURBO);
        settle();

        handler.processData(data(3, COMFORT, 3));
        assertSettings(3, "turbo");
        handler.processData(data(3, COMFORT, 28));
        assertSettings(3, "comfort");
    }

    @Test
    void secondCommandDoesNotRevertTheFirst() throws Exception {
        initialize();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(5));
        verifySent(5, COMFORT);
        handler.processData(data(3, COMFORT, -5));

        command(CHANNEL_OPERATION_MODE, new StringType("sleep"));
        verifySent(5, SLEEP);
        settle();
        assertSettings(5, "sleep");
    }

    @Test
    void sendsCommandsInQuickSuccessionTogether() throws Exception {
        initialize();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(1));
        Thread.sleep(50);
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(2));
        Thread.sleep(50);
        command(CHANNEL_OPERATION_MODE, new StringType("sleep"));
        settle();

        verify(client).sendControlCommand(2, SLEEP);
        verify(client, times(1)).sendControlCommand(anyInt(), anyInt());
    }

    @Test
    void sendsLatestSettingLastIfCloudIsSlow() throws Exception {
        CountDownLatch cloud = new CountDownLatch(1);
        doAnswer(invocation -> {
            cloud.await();
            return null;
        }).when(client).sendControlCommand(1, COMFORT);
        initialize();

        command(CHANNEL_COMFORT_LEVEL, new DecimalType(1));
        verifySent(1, COMFORT);
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(2));
        settle();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(4));
        settle();
        cloud.countDown();
        verifySent(4, COMFORT);
        settle();

        verify(client, never()).sendControlCommand(2, COMFORT);
        assertSettings(4, "comfort");
    }

    @Test
    void doesNotSendServiceMode() throws Exception {
        when(client.fetchData()).thenReturn(data(3, SERVICE, -5));
        initialize();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(5));
        settle();

        verify(client, never()).sendControlCommand(anyInt(), anyInt());
        assertSettings(3, "service");

        command(CHANNEL_OPERATION_MODE, new StringType("comfort"));
        verifySent(3, COMFORT);
    }

    @Test
    void rejectsInvalidCommands() throws Exception {
        initialize();
        settle();
        states.clear();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(0));
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(6));
        command(CHANNEL_OPERATION_MODE, new StringType("service"));
        settle();

        verify(client, never()).sendControlCommand(anyInt(), anyInt());
        // resets the items, which can already show the invalid value
        assertSettings(3, "comfort");
    }

    @Test
    void showsActualSettingIfCommandFails() throws Exception {
        doThrow(new FreeairCommunicationException("Cloud not available")).when(client).sendControlCommand(5, COMFORT);
        initialize();
        command(CHANNEL_COMFORT_LEVEL, new DecimalType(5));
        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        settle();
        assertSettings(3, "comfort");

        command(CHANNEL_OPERATION_MODE, new StringType("sleep"));
        verifySent(3, SLEEP);
    }

    @Test
    void fetchesUnknownSettingBeforeSending() throws Exception {
        when(client.fetchData()).thenThrow(new FreeairCommunicationException("Cloud not available"))
                .thenReturn(data(4, SLEEP, -5));
        handler.initialize();
        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);

        command(CHANNEL_COMFORT_LEVEL, new DecimalType(5));
        verifySent(5, SLEEP);
    }

    @Test
    void refreshOfAllChannelsDoesNotCauseMoreFetches() throws Exception {
        List<String> channels = List.of(CHANNEL_COMFORT_LEVEL, CHANNEL_OPERATION_MODE, CHANNEL_RSSI,
                CHANNEL_LAST_FETCHED);
        initialize();
        settle();
        Map<String, State> published = Map.copyOf(states);
        states.clear();
        for (String channel : channels) {
            command(channel, RefreshType.REFRESH);
        }

        for (String channel : channels) {
            assertEquals(published.get(channel), states.get(channel));
        }
        settle();
        verify(client, times(1)).fetchData();
    }

    @Test
    void reportsRejectedLoginAsConfigurationError() throws Exception {
        when(client.fetchData()).thenThrow(new FreeairLoginException("Wrong password"));
        handler.initialize();
        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR);

        command(CHANNEL_RSSI, RefreshType.REFRESH);
        settle();
        verify(client, times(1)).fetchData();
    }

    @Test
    void ignoresResultAfterDispose() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        when(client.fetchData()).thenAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(TIMEOUT);
                return data(3, COMFORT, -5);
            } catch (InterruptedException e) {
                throw new FreeairCommunicationException("Interrupted", e);
            }
        });
        handler.initialize();
        started.await();
        handler.dispose();
        settle();

        verify(callback, never()).statusUpdated(any(), argThat(info -> info.getStatus() != ThingStatus.UNKNOWN));
        assertEquals(Map.of(), states);
    }

    @Test
    void retriesWithIncreasingDelay() throws Exception {
        initialize();
        settle();
        FreeairCommunicationException failure = new FreeairCommunicationException("Cloud not available");
        for (long delay : new long[] { 30, 60, 120, 240, 480, 600, 600 }) {
            assertEquals(delay, handler.handleFailure(client, "Test", failure));
        }
        assertEquals(600, handler.handleFailure(client, "Test", new IllegalStateException()));
        // The cloud may block the login after too many attempts
        assertEquals(3600, handler.handleFailure(client, "Test", new FreeairLoginException("Wrong password")));
    }

    @Test
    void startsWithShortestDelayAfterSuccess() throws Exception {
        initialize();
        settle();
        FreeairCommunicationException failure = new FreeairCommunicationException("Cloud not available");
        handler.handleFailure(client, "Test", failure);
        assertEquals(60, handler.handleFailure(client, "Test", failure));
        handler.dispose();

        reset(callback);
        initialize();
        assertEquals(30, handler.handleFailure(client, "Test", failure));
    }
}
