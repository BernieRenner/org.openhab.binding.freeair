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

import static org.openhab.binding.freeair.internal.FreeairBindingConstants.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.MetricPrefix;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link FreeairHandler} is responsible for handling commands, which are
 * sent to one of the channels.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
public class FreeairHandler extends BaseThingHandler {

    // Format from API: "YYYY-MM-DD HH:MM:SS"
    private static final DateTimeFormatter CLOUD_TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    // Seconds until the first retry after a failure, the delay doubles with every further failure
    private static final int MIN_RETRY_DELAY = 30;
    // Seconds until the next attempt if the login was rejected, the cloud may block the login after too many attempts
    private static final int LOGIN_RETRY_DELAY = 3600;
    // Minimum time between two fetches that are caused by REFRESH commands, also the minimum polling interval
    private static final int MIN_REFRESH_INTERVAL = 60;
    // Milliseconds to wait for further commands, so that they can be sent together
    private static final int COMMAND_DELAY = 500;

    private final Logger logger = LoggerFactory.getLogger(FreeairHandler.class);

    private final Map<String, State> lastStates = new ConcurrentHashMap<>();

    // Held while sending settings, so that the latest ones are always sent last
    private final Object sendLock = new Object();

    // Protects the fields below. Do not use the cloud or the openHAB framework while holding it.
    private final Object lock = new Object();
    private FreeairConfiguration config = new FreeairConfiguration();
    private @Nullable FreeairApiClient apiClient;
    private @Nullable ScheduledFuture<?> pollingJob;
    private @Nullable ScheduledFuture<?> settingsJob;
    private @Nullable FreeairDeviceData deviceData;
    private @Nullable PendingSetting pendingComfortLevel;
    private @Nullable PendingSetting pendingOperationMode;
    private Instant nextRefresh = Instant.MIN;
    private int retryDelay = MIN_RETRY_DELAY;

    public FreeairHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        String channelId = channelUID.getId();

        if (command instanceof RefreshType) {
            refresh(channelId);
            return;
        }

        switch (channelId) {
            case CHANNEL_COMFORT_LEVEL:
                if (command instanceof DecimalType level && level.intValue() >= 1 && level.intValue() <= 5) {
                    changeSettings(new PendingSetting(level.intValue()), null);
                } else {
                    logger.warn("Invalid comfort level: {}", command);
                    changeSettings(null, null);
                }
                break;

            case CHANNEL_OPERATION_MODE:
                Integer modeCode = OPERATION_MODE_SELECTION.get(command.toString());
                if (modeCode != null) {
                    changeSettings(null, new PendingSetting(modeCode));
                } else {
                    logger.warn("Invalid operation mode: {}", command);
                    changeSettings(null, null);
                }
                break;

            default:
                logger.debug("Channel {} does not support commands", channelId);
        }
    }

    @Override
    public void initialize() {
        FreeairConfiguration newConfig = getConfigAs(FreeairConfiguration.class);

        if (newConfig.serialNumber.isEmpty()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Serial number is required");
            return;
        }

        if (newConfig.password.isEmpty()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Password is required");
            return;
        }

        updateStatus(ThingStatus.UNKNOWN);

        FreeairApiClient client = createApiClient(newConfig);
        synchronized (lock) {
            config = newConfig;
            apiClient = client;
            nextRefresh = Instant.MIN;
            retryDelay = MIN_RETRY_DELAY;
        }
        schedulePoll(client, 0);
    }

    FreeairApiClient createApiClient(FreeairConfiguration config) {
        return new FreeairApiClient(config.serialNumber, config.password);
    }

    @Override
    public void dispose() {
        synchronized (lock) {
            // Running jobs see that their client is no longer the current one and do not schedule new jobs
            apiClient = null;
            ScheduledFuture<?> job = pollingJob;
            if (job != null) {
                job.cancel(true);
                pollingJob = null;
            }
            job = settingsJob;
            if (job != null) {
                // Do not interrupt a command that is being sent
                job.cancel(false);
                settingsJob = null;
            }
            deviceData = null;
            pendingComfortLevel = null;
            pendingOperationMode = null;
        }
        lastStates.clear();
        super.dispose();
    }

    private boolean isCurrent(FreeairApiClient client) {
        synchronized (lock) {
            return client == apiClient;
        }
    }

    /** Schedule the next poll, this replaces the poll that is currently scheduled. */
    private void schedulePoll(FreeairApiClient client, long delay) {
        synchronized (lock) {
            if (client != apiClient) {
                return;
            }
            ScheduledFuture<?> job = pollingJob;
            if (job != null) {
                job.cancel(false);
            }
            pollingJob = scheduler.schedule(() -> poll(client), delay, TimeUnit.SECONDS);
        }
    }

    private void poll(FreeairApiClient client) {
        synchronized (lock) {
            nextRefresh = Instant.now().plusSeconds(MIN_REFRESH_INTERVAL);
        }

        long delay;
        try {
            fetchData(client);
            delay = getRefreshInterval();
        } catch (FreeairCommunicationException | RuntimeException e) {
            delay = handleFailure(client, "Failed to poll device", e);
        }
        schedulePoll(client, delay);
    }

    /**
     * Publish the last known state of a channel and fetch new data, unless this was done a moment ago.
     * openHAB sends a REFRESH command for every linked channel, so one fetch has to serve all of them.
     */
    private void refresh(String channelId) {
        State state = lastStates.get(channelId);
        if (state != null) {
            updateState(channelId, state);
        }

        synchronized (lock) {
            FreeairApiClient client = apiClient;
            ScheduledFuture<?> job = pollingJob;
            if (client != null && job != null && job.getDelay(TimeUnit.SECONDS) > 1
                    && !Instant.now().isBefore(nextRefresh)) {
                schedulePoll(client, 1);
            }
        }
    }

    private FreeairDeviceData fetchData(FreeairApiClient client) throws FreeairCommunicationException {
        FreeairDeviceData data = client.fetchData();
        if (data == null) {
            throw new FreeairCommunicationException("Failed to parse device data");
        }
        if (isCurrent(client)) {
            synchronized (lock) {
                retryDelay = MIN_RETRY_DELAY;
            }
            processData(data);
        }
        return data;
    }

    private int getRefreshInterval() {
        synchronized (lock) {
            return Math.max(MIN_REFRESH_INTERVAL, config.refreshInterval);
        }
    }

    /**
     * Set the Thing OFFLINE after a failure.
     *
     * @return the time in seconds until the next attempt
     */
    long handleFailure(FreeairApiClient client, String message, Exception e) {
        int interval = getRefreshInterval();
        if (!isCurrent(client)) {
            return interval;
        }

        if (e instanceof FreeairLoginException) {
            logger.warn("{}: {}", message, e.getMessage());
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, e.getMessage());
            int delay = Math.max(LOGIN_RETRY_DELAY, interval);
            synchronized (lock) {
                nextRefresh = Instant.now().plusSeconds(delay);
            }
            return delay;
        }

        if (e instanceof FreeairCommunicationException) {
            logger.warn("{}: {}", message, e.getMessage());
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, e.getMessage());
        } else {
            logger.warn("{}", message, e);
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "Unexpected error: " + e);
        }
        synchronized (lock) {
            int delay = Math.min(retryDelay, interval);
            retryDelay = Math.min(2 * delay, interval);
            return delay;
        }
    }

    /**
     * Change the settings that are not null. They are sent a moment later, together with other changes.
     * If there is nothing to change, this resets the items to the current settings.
     */
    private void changeSettings(@Nullable PendingSetting comfortLevel, @Nullable PendingSetting operationMode) {
        synchronized (lock) {
            FreeairApiClient client = apiClient;
            if (client == null) {
                logger.warn("Cannot handle command - API client not initialized");
                return;
            }

            if (comfortLevel != null) {
                pendingComfortLevel = comfortLevel;
            }
            if (operationMode != null) {
                pendingOperationMode = operationMode;
            }

            ScheduledFuture<?> job = settingsJob;
            if (job != null) {
                job.cancel(false);
            }
            settingsJob = scheduler.schedule(() -> sendSettings(client), COMMAND_DELAY, TimeUnit.MILLISECONDS);
        }
    }

    private void sendSettings(FreeairApiClient client) {
        synchronized (sendLock) {
            PendingSetting comfortLevel;
            PendingSetting operationMode;
            FreeairDeviceData data;
            synchronized (lock) {
                if (client != apiClient) {
                    return;
                }
                comfortLevel = pendingComfortLevel;
                operationMode = pendingOperationMode;
                data = deviceData;
            }

            if ((comfortLevel != null && !comfortLevel.isSent())
                    || (operationMode != null && !operationMode.isSent())) {
                try {
                    // The cloud only accepts both settings together, so the current ones must be known
                    if (data == null && (comfortLevel == null || operationMode == null)) {
                        data = fetchData(client);
                    }
                    sendSettings(client, comfortLevel, operationMode, data);
                } catch (FreeairCommunicationException | RuntimeException e) {
                    schedulePoll(client, handleFailure(client, "Failed to send command to device", e));
                }
                discardUnsent(comfortLevel, operationMode);
            }
        }

        if (isCurrent(client)) {
            publishSettings();
        }
    }

    private void sendSettings(FreeairApiClient client, @Nullable PendingSetting comfortLevel,
            @Nullable PendingSetting operationMode, @Nullable FreeairDeviceData data)
            throws FreeairCommunicationException {
        int level = comfortLevel != null ? comfortLevel.value : data != null ? data.getComfortLevel() : 0;
        int mode = operationMode != null ? operationMode.value : data != null ? getOperationMode(data) : 0;
        if (!OPERATION_MODE_SELECTION.containsValue(mode)) {
            // Sending this mode would keep the device in it, and any other mode would end it unexpectedly
            logger.warn("Cannot change the comfort level while the device is in operation mode '{}'",
                    OPERATION_MODE_MAP.get(mode));
            return;
        }

        Instant now = Instant.now();
        client.sendControlCommand(level, mode);
        synchronized (lock) {
            if (comfortLevel != null) {
                comfortLevel.setSent(now);
            }
            if (operationMode != null) {
                operationMode.setSent(now);
            }
        }
    }

    /** Discard settings that could not be sent, unless they have been replaced by a newer command. */
    private void discardUnsent(@Nullable PendingSetting comfortLevel, @Nullable PendingSetting operationMode) {
        synchronized (lock) {
            if (comfortLevel != null && !comfortLevel.isSent() && comfortLevel == pendingComfortLevel) {
                pendingComfortLevel = null;
            }
            if (operationMode != null && !operationMode.isSent() && operationMode == pendingOperationMode) {
                pendingOperationMode = null;
            }
        }
    }

    /** Publish the settings that the device has or will have as soon as it has received the last command. */
    private void publishSettings() {
        int level;
        int mode;
        synchronized (lock) {
            FreeairDeviceData data = deviceData;
            if (data == null) {
                return;
            }
            PendingSetting comfortLevel = pendingComfortLevel;
            PendingSetting operationMode = pendingOperationMode;
            level = comfortLevel != null ? comfortLevel.value : data.getComfortLevel();
            mode = operationMode != null ? operationMode.value : getOperationMode(data);
        }
        updateState(CHANNEL_COMFORT_LEVEL, new DecimalType(level));
        updateState(CHANNEL_OPERATION_MODE, new StringType(OPERATION_MODE_MAP.getOrDefault(mode, "unknown")));
    }

    /** The device uses the codes 0 and 1 for the comfort mode, commands only use 1. */
    private static int getOperationMode(FreeairDeviceData data) {
        return data.getOperationMode() == 0 ? 1 : data.getOperationMode();
    }

    private @Nullable PendingSetting checkPending(String name, @Nullable PendingSetting setting, int reportedValue,
            @Nullable Instant reportTime) {
        if (setting == null || setting.isPending(reportedValue, reportTime, Instant.now())) {
            return setting;
        }
        if (setting.value == reportedValue) {
            logger.debug("The device has confirmed {} {}", name, reportedValue);
        } else {
            logger.warn("The device has not adopted {} {}, it still reports {}", name, setting.value, reportedValue);
        }
        return null;
    }

    /** Remember the state for REFRESH commands. */
    @Override
    protected void updateState(String channelId, State state) {
        lastStates.put(channelId, state);
        super.updateState(channelId, state);
    }

    /**
     * Publish the device data. The cloud keeps sending the last known data if the device is switched off or has no
     * connection, so the Thing is only ONLINE if the data is recent.
     */
    void processData(FreeairDeviceData data) {
        ZonedDateTime lastUpdated = parseCloudTimestamp(data.getTimestamp());
        Instant reportTime = lastUpdated == null ? null : lastUpdated.toInstant();
        int maxDataAge;
        synchronized (lock) {
            deviceData = data;
            maxDataAge = config.maxDataAge;
            pendingComfortLevel = checkPending("comfort level", pendingComfortLevel, data.getComfortLevel(),
                    reportTime);
            pendingOperationMode = checkPending("operation mode", pendingOperationMode, getOperationMode(data),
                    reportTime);
        }

        updateChannels(data);
        updateProperties(data);

        if (reportTime != null && isOutdated(reportTime, Instant.now(), maxDataAge)) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "The device has not sent data to the cloud since " + data.getTimestamp());
        } else {
            updateStatus(ThingStatus.ONLINE);
        }
    }

    static boolean isOutdated(Instant lastUpdated, Instant now, int maxDataAgeMinutes) {
        return maxDataAgeMinutes > 0
                && Duration.between(lastUpdated, now).compareTo(Duration.ofMinutes(maxDataAgeMinutes)) > 0;
    }

    private @Nullable ZonedDateTime parseCloudTimestamp(String timestamp) {
        try {
            return LocalDateTime.parse(timestamp, CLOUD_TIMESTAMP_FORMAT).atZone(CLOUD_TIME_ZONE);
        } catch (DateTimeParseException e) {
            logger.debug("Failed to parse cloud timestamp '{}': {}", timestamp, e.getMessage());
            return null;
        }
    }

    private void updateChannels(FreeairDeviceData data) {
        // Temperature channels
        updateState(CHANNEL_TEMP_OUTDOOR, new QuantityType<>(data.getTempOutdoor(), SIUnits.CELSIUS));
        updateState(CHANNEL_TEMP_SUPPLY, new QuantityType<>(data.getTempSupply(), SIUnits.CELSIUS));
        updateState(CHANNEL_TEMP_EXTRACT, new QuantityType<>(data.getTempExtract(), SIUnits.CELSIUS));
        updateState(CHANNEL_TEMP_EXHAUST, new QuantityType<>(data.getTempExhaust(), SIUnits.CELSIUS));
        updateState(CHANNEL_TEMP_VIRT_SUP_EXIT, new QuantityType<>(data.getTempVirtSupExit(), SIUnits.CELSIUS));

        // Humidity channels
        updateState(CHANNEL_HUMIDITY_OUTDOOR, new QuantityType<>(data.getHumidityOutdoor(), Units.PERCENT));
        updateState(CHANNEL_HUMIDITY_EXTRACT, new QuantityType<>(data.getHumidityExtract(), Units.PERCENT));

        // Air quality channels
        updateState(CHANNEL_CO2_EXTRACT, new QuantityType<>(data.getCo2Extract(), Units.PARTS_PER_MILLION));
        updateState(CHANNEL_AIR_PRESSURE, new QuantityType<>(data.getAirPressure(), MetricPrefix.HECTO(SIUnits.PASCAL)));

        // Fan/Ventilation channels
        updateState(CHANNEL_FAN_SPEED, new DecimalType(data.getFanSpeed()));
        updateState(CHANNEL_FAN_SPEED_SUPPLY, new DecimalType(data.getFanSpeedSupply()));
        updateState(CHANNEL_FAN_SPEED_EXTRACT, new DecimalType(data.getFanSpeedExtract()));
        updateState(CHANNEL_AIR_FLOW, new QuantityType<>(data.getAirFlow(), Units.CUBICMETRE_PER_HOUR));
        updateState(CHANNEL_AIR_FLOW_AVG, new QuantityType<>(data.getAirFlowAvg(), Units.CUBICMETRE_PER_HOUR));

        // Vent position channels
        updateState(CHANNEL_VENT_POS_EXTRACT, new DecimalType(data.getVentPosExtract()));
        updateState(CHANNEL_VENT_POS_BATH, new DecimalType(data.getVentPosBath()));
        updateState(CHANNEL_VENT_POS_SUPPLY, new DecimalType(data.getVentPosSupply()));
        updateState(CHANNEL_VENT_POS_BYPASS, new DecimalType(data.getVentPosBypass()));

        // Filter status channels
        updateState(CHANNEL_FILTER_SUPPLY_FULL, OnOffType.from(data.isFilterSupplyFull()));
        updateState(CHANNEL_FILTER_EXTRACT_FULL, OnOffType.from(data.isFilterExtractFull()));

        updateFilterStatus(CHANNEL_FILTER_STATUS_SUPPLY, CHANNEL_FILTER_STATUS_SUPPLY_DESC,
                data.getFilterStatusSupply());
        updateFilterStatus(CHANNEL_FILTER_STATUS_EXTRACT, CHANNEL_FILTER_STATUS_EXTRACT_DESC,
                data.getFilterStatusExtract());

        updateState(CHANNEL_FILTER_HOURS, new QuantityType<>(data.getFilterHours(), Units.HOUR));

        // Control/Status channels
        publishSettings();
        updateState(CHANNEL_CONTROL_AUTO, new StringType(data.getControlAutoString()));

        // Feature channels
        updateState(CHANNEL_HUMIDITY_REDUCTION_MODE, OnOffType.from(data.isHumidityReductionMode()));
        updateState(CHANNEL_SUMMER_COOLING, OnOffType.from(data.isSummerCooling()));
        updateState(CHANNEL_DEICING, OnOffType.from(data.isDeicing()));

        // Diagnostic channels
        updateState(CHANNEL_ERROR_STATE, new DecimalType(data.getErrorState()));
        String errorText = data.getErrorText();
        if (errorText == null || errorText.isEmpty()) {
            errorText = data.getErrorTextEn();
        }
        if (errorText == null || errorText.isEmpty()) {
            errorText = data.getErrorState() == 0 ? "OK" : "Error " + data.getErrorState();
        }
        updateState(CHANNEL_ERROR_TEXT, new StringType(errorText));
        updateState(CHANNEL_OPERATING_HOURS, new QuantityType<>(data.getOperatingHours(), Units.HOUR));
        updateState(CHANNEL_RSSI, new DecimalType(data.getRssi()));

        // Timestamp channels
        // Last updated (from cloud) - parse the timestamp from device data
        ZonedDateTime lastUpdated = parseCloudTimestamp(data.getTimestamp());
        if (lastUpdated != null) {
            updateTimestamp(CHANNEL_LAST_UPDATED, CHANNEL_LEGACY_LAST_UPDATED, new DateTimeType(lastUpdated));
        }

        // Last fetched (local time when we fetched)
        updateTimestamp(CHANNEL_LAST_FETCHED, CHANNEL_LEGACY_LAST_FETCHED, new DateTimeType(ZonedDateTime.now()));

        // Efficiency channels
        updateState(CHANNEL_ENERGY_SAVINGS, new QuantityType<>(data.getEnergySavings(), Units.WATT));
        updateState(CHANNEL_HEAT_RECOVERY, new QuantityType<>(data.getHeatRecovery(), Units.PERCENT));
    }

    private void updateTimestamp(String channelId, String legacyChannelId, DateTimeType timestamp) {
        updateState(channelId, timestamp);
        if (getThing().getChannel(legacyChannelId) != null) {
            updateState(legacyChannelId, timestamp);
        }
    }

    /**
     * Update the status and description channel of a filter. Both are UNDEF if the status cannot be determined,
     * e.g. because the fan is off.
     */
    private void updateFilterStatus(String statusChannel, String descriptionChannel, @Nullable Integer status) {
        if (status == null) {
            updateState(statusChannel, UnDefType.UNDEF);
            updateState(descriptionChannel, UnDefType.UNDEF);
        } else {
            updateState(statusChannel, isStringChannel(statusChannel)
                    ? new StringType(LEGACY_FILTER_STATUS_MAP.getOrDefault(status, "unknown"))
                    : new DecimalType(status));
            updateState(descriptionChannel,
                    new StringType(FILTER_STATUS_DESCRIPTION_MAP.getOrDefault(status, "Unknown")));
        }
    }

    /** Things that were created with the unreleased version 5.1.1 have the filter status as a text. */
    private boolean isStringChannel(String channelId) {
        Channel channel = getThing().getChannel(channelId);
        return channel != null && CoreItemFactory.STRING.equals(channel.getAcceptedItemType());
    }

    private void updateProperties(FreeairDeviceData data) {
        Map<String, String> properties = Map.of(
                Thing.PROPERTY_FIRMWARE_VERSION, data.getVersion(),
                "versionFa100", data.getVersionFa100(),
                "boardVersion", String.valueOf(data.getBoardVersion()));

        updateProperties(properties);
    }
}
