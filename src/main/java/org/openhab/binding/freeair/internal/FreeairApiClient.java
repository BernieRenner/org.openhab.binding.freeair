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

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;

/**
 * The {@link FreeairApiClient} handles communication with the FreeAir Connect cloud API.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
public class FreeairApiClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final Logger logger = LoggerFactory.getLogger(FreeairApiClient.class);
    private final Gson gson = new Gson();

    private final String serialNumber;
    private final String password;
    private final String apiUrl;
    private final HttpClient httpClient;
    private final FreeairDataParser dataParser;

    private @Nullable FreeairDeviceData lastData;
    private boolean loggedIn = false;

    public FreeairApiClient(String serialNumber, String password) {
        this(serialNumber, password, API_URL);
    }

    FreeairApiClient(String serialNumber, String password, String apiUrl) {
        this.serialNumber = serialNumber;
        this.password = password;
        this.apiUrl = apiUrl;
        this.dataParser = new FreeairDataParser(password);

        // Create HTTP client with cookie support for session management
        CookieManager cookieManager = new CookieManager();
        cookieManager.setCookiePolicy(CookiePolicy.ACCEPT_ALL);

        this.httpClient = HttpClient.newBuilder()
                .cookieHandler(cookieManager)
                .connectTimeout(TIMEOUT)
                .build();
    }

    /**
     * Login to the FreeAir Connect API.
     */
    private void login() throws FreeairCommunicationException {
        loggedIn = false;
        HttpResponse<String> response = send(
                post(LOGIN_PATH, "serialnumber=" + encode(serialNumber) + "&serial_password=" + encode(password)));
        if (response.statusCode() != 200) {
            throw new FreeairCommunicationException("Login failed with status: " + response.statusCode());
        }

        LoginResponse login = parseJson(response.body(), LoginResponse.class);
        if (!login.showLogout) {
            String message = login.serverMessage;
            throw new FreeairCommunicationException("Login failed: "
                    + (message == null || message.isBlank() ? "please check serial number and password" : message));
        }

        loggedIn = true;
        logger.debug("Successfully logged in to FreeAir Connect for serial {}", serialNumber);
    }

    /**
     * Fetch data from the FreeAir device.
     * This will login first if necessary.
     */
    public @Nullable FreeairDeviceData fetchData() throws FreeairCommunicationException {
        String body = sendAuthenticated(get(VALUES_PATH + "?serialnumber=" + encode(serialNumber)));
        logger.trace("Response length: {} chars", body.length());

        // The response also contains the daily and monthly logs, only one entry has the current values
        LogEntry entry = Stream.of(parseJson(body, LogEntry[].class)).filter(Objects::nonNull)
                .filter(e -> e.type == LogEntry.TYPE_CURRENT).findFirst()
                .orElseThrow(() -> new FreeairCommunicationException("The cloud has no current data for this device"));

        String log = entry.log;
        String timestamp = entry.timestamp;
        String version = entry.version;
        String versionFa100 = entry.versionFa100;
        if (log == null || timestamp == null || version == null) {
            throw new FreeairCommunicationException("The cloud sent incomplete device data");
        }

        FreeairDeviceData data = dataParser.parse(log, timestamp, version, versionFa100 == null ? "" : versionFa100);
        if (data != null) {
            lastData = data;

            // Fetch error text if there's an error
            int errorState = data.getErrorState();
            if (errorState != 0 && errorState != 22) {
                fetchErrorText(data);
            }
        }
        return data;
    }

    /**
     * Fetch error text from the API when device is in error state and store it in the device data.
     * The device data is still valid if there is no text, so this only logs problems.
     */
    private void fetchErrorText(FreeairDeviceData data) {
        try {
            ErrorResponse error = parseJson(sendAuthenticated(get(ERROR_PATH + "?errId=" + data.getErrorState()
                    + "&serialnumber=" + encode(serialNumber) + "&device=1")), ErrorResponse.class);

            String textEn = ErrorText.format(error.en);
            String textDe = ErrorText.format(error.de);
            data.setErrorTextEn(textEn);
            data.setErrorTextDe(textDe);
            data.setErrorText(textEn.isEmpty() ? textDe : textEn);
        } catch (FreeairCommunicationException e) {
            logger.warn("Failed to fetch error text: {}", e.getMessage());
        }
    }

    /**
     * Set the comfort level (1-5).
     */
    public void setComfortLevel(int comfortLevel) throws FreeairCommunicationException {
        if (comfortLevel < 1 || comfortLevel > 5) {
            throw new IllegalArgumentException("Comfort level must be between 1 and 5");
        }

        FreeairDeviceData data = lastData;
        int operationMode = (data != null) ? data.getOperationMode() : 1;
        if (operationMode == 0) {
            operationMode = 1;
        }

        sendControlCommand(comfortLevel, operationMode);
    }

    /**
     * Set the operation mode (1=comfort, 2=sleep, 3=turbo, 4=turbo_cool).
     */
    public void setOperationMode(int operationMode) throws FreeairCommunicationException {
        if (operationMode < 1 || operationMode > 4) {
            throw new IllegalArgumentException("Operation mode must be between 1 and 4");
        }

        FreeairDeviceData data = lastData;
        int comfortLevel = (data != null) ? data.getComfortLevel() : 3;

        sendControlCommand(comfortLevel, operationMode);
    }

    /**
     * Send a control command to set comfort level and operation mode.
     */
    private void sendControlCommand(int comfortLevel, int operationMode) throws FreeairCommunicationException {
        sendAuthenticated(post(CONTROL_PATH,
                "serialnumber=" + encode(serialNumber) + "&CL=" + comfortLevel + "&OM=" + operationMode));
        logger.debug("Successfully sent control command: comfortLevel={}, operationMode={}", comfortLevel,
                operationMode);
    }

    /**
     * Get the last fetched data (may be null if never fetched or fetch failed).
     */
    public @Nullable FreeairDeviceData getLastData() {
        return lastData;
    }

    private HttpRequest get(String path) {
        return HttpRequest.newBuilder(URI.create(apiUrl + path)).timeout(TIMEOUT).build();
    }

    private HttpRequest post(String path, String form) {
        return HttpRequest.newBuilder(URI.create(apiUrl + path)).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * Send a request that needs a session and return the response body.
     * This performs a login if there is no session yet or if it has expired.
     */
    private String sendAuthenticated(HttpRequest request) throws FreeairCommunicationException {
        boolean newSession = !loggedIn;
        if (newSession) {
            login();
        }

        HttpResponse<String> response = send(request);
        if (!newSession && (response.statusCode() == 401 || response.statusCode() == 403)) {
            logger.debug("Session expired, re-authenticating...");
            login();
            response = send(request);
        }

        if (response.statusCode() != 200) {
            loggedIn = false;
            throw new FreeairCommunicationException(
                    "Request " + request.uri().getPath() + " failed with status: " + response.statusCode());
        }
        return response.body();
    }

    private HttpResponse<String> send(HttpRequest request) throws FreeairCommunicationException {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            loggedIn = false;
            // Some exceptions, e.g. ConnectException, have no message
            String message = e.getMessage();
            throw new FreeairCommunicationException(
                    "Request " + request.uri().getPath() + " failed: " + (message == null ? e.toString() : message), e);
        } catch (InterruptedException e) {
            loggedIn = false;
            Thread.currentThread().interrupt();
            throw new FreeairCommunicationException("Request " + request.uri().getPath() + " was interrupted", e);
        }
    }

    private <T> T parseJson(String json, Class<T> type) throws FreeairCommunicationException {
        try {
            T result = gson.fromJson(json, type);
            if (result != null) {
                return result;
            }
        } catch (JsonParseException e) {
            logger.debug("Invalid JSON from the cloud: {}", e.getMessage());
        }
        loggedIn = false;
        throw new FreeairCommunicationException("The cloud sent an unexpected response");
    }

    private static class LoginResponse {
        // The web application shows the logout button after a successful login
        boolean showLogout;
        @Nullable
        String serverMessage;
    }

    private static class LogEntry {
        static final int TYPE_CURRENT = 1;

        int type;
        @Nullable
        String log;
        @Nullable
        String timestamp;
        @Nullable
        @SerializedName("versionCC3200")
        String version;
        @Nullable
        @SerializedName("versionMain")
        String versionFa100;
    }

    private static class ErrorResponse {
        @Nullable
        ErrorText en;
        @Nullable
        ErrorText de;
    }

    private static class ErrorText {
        @Nullable
        String pre;
        @Nullable
        @SerializedName("long")
        String text;
        @Nullable
        String part2;

        static String format(@Nullable ErrorText error) {
            return error == null ? ""
                    : Stream.of(error.pre, error.text, error.part2).filter(s -> s != null && !s.isBlank())
                            .collect(Collectors.joining(" "));
        }
    }
}
