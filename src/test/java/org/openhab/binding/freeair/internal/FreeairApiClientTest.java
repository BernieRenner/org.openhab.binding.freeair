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

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * Tests {@link FreeairApiClient} against a local HTTP server.
 *
 * @author Bernie Renner - Initial contribution
 */
@NonNullByDefault
class FreeairApiClientTest {

    private static final String PASSWORD = "p&ss w+rd";
    private static final String LOGIN = "POST /api/login.php serialnumber=12345&serial_password=p%26ss+w%2Brd";
    private static final String VALUES = "GET /api/values.php?serialnumber=12345 ";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private final FreeairApiClient client;

    private volatile String loginResponse = "{\"showLogout\":true,\"serverMessage\":\"\"}";
    private volatile String valuesResponse;
    private volatile int validSession = 1;
    private volatile int sessions;
    private volatile boolean errorTextAvailable = true;

    FreeairApiClientTest() throws IOException, GeneralSecurityException {
        valuesResponse = values(new TestData());
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        client = new FreeairApiClient("12345", PASSWORD,
                "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/api/");
    }

    /** The cloud also sends daily (type 2) and monthly (type 3) logs. */
    private static String values(TestData current) throws GeneralSecurityException {
        String entry = "{\"log\":\"%s\",\"timestamp\":\"%s\",\"type\":%d,\"versionCC3200\":\"2x22x0\",\"versionMain\":\"2x14x0\"}";
        return "[" + entry.formatted("AAAA", "2026-01-07 15:00:00", 2) + ","
                + entry.formatted(current.encrypt(PASSWORD, TestData.AES_256_VERSION), "2026-01-07 20:37:26", 1) + ","
                + entry.formatted("AAAA", "2026-01-01 15:00:00", 3) + "]";
    }

    @BeforeEach
    void startServer() {
        server.createContext("/api/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getPath();
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body);

            int status = 200;
            String response = "";
            if (path.endsWith("login.php")) {
                response = loginResponse;
                exchange.getResponseHeaders().add("Set-Cookie", "PHPSESSID=" + ++sessions + "; path=/");
            } else if (!("PHPSESSID=" + validSession).equals(exchange.getRequestHeaders().getFirst("Cookie"))) {
                status = 401;
            } else if (path.endsWith("values.php")) {
                response = valuesResponse;
            } else if (path.endsWith("error.php")) {
                status = errorTextAvailable ? 200 : 500;
                response = """
                        {"id_error_type":5,
                        "en":{"short":"E","long":"Sensor at 95 %","part2":"(Device is off)","pre":"ERROR:"},
                        "de":{"short":"F","long":"Sensor bei 95 %","part2":null,"pre":null}}""";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private FreeairDeviceData fetchData() throws FreeairCommunicationException {
        FreeairDeviceData data = client.fetchData();
        assertNotNull(data);
        return data;
    }

    private String fetchFailure() {
        String message = assertThrows(FreeairCommunicationException.class, client::fetchData).getMessage();
        return message == null ? "" : message;
    }

    @Test
    void logsInOnceAndFetchesCurrentData() throws FreeairCommunicationException {
        FreeairDeviceData data = fetchData();
        fetchData();

        assertEquals(22, data.getTempExtract());
        assertEquals("2026-01-07 20:37:26", data.getTimestamp());
        assertEquals("2.22.0", data.getVersion());
        assertEquals("2.14.0", data.getVersionFa100());
        assertEquals(List.of(LOGIN, VALUES, VALUES), requests);
    }

    @Test
    void logsInAgainIfSessionHasExpired() throws FreeairCommunicationException {
        fetchData();
        validSession = 2;
        fetchData();
        validSession = 3;
        client.sendControlCommand(2, 1);

        String control = "POST /api/button.php serialnumber=12345&CL=2&OM=1";
        assertEquals(List.of(LOGIN, VALUES, VALUES, LOGIN, VALUES, control, LOGIN, control), requests);
    }

    @Test
    void doesNotRepeatLoginIfNewSessionIsRejected() {
        validSession = -1;

        assertEquals("Request /api/values.php failed with status: 401", fetchFailure());
        assertEquals(List.of(LOGIN, VALUES), requests);
    }

    @Test
    void reportsRejectedLogin() {
        loginResponse = "{\"showLogout\":false,\"serverMessage\":\"Wrong password\"}";
        assertThrows(FreeairLoginException.class, client::fetchData);
        assertEquals("Login failed: Wrong password", fetchFailure());

        loginResponse = "{}";
        assertEquals("Login failed: please check serial number and password", fetchFailure());
        assertEquals(List.of(LOGIN, LOGIN, LOGIN), requests);
    }

    @Test
    void reportsUnexpectedResponses() {
        valuesResponse = "<html></html>";
        assertEquals("The cloud sent an unexpected response", fetchFailure());
        validSession = 2;
        valuesResponse = "";
        assertEquals("The cloud sent an unexpected response", fetchFailure());
        validSession = 3;
        valuesResponse = "[]";
        assertEquals("The cloud has no current data for this device", fetchFailure());
        valuesResponse = "[{\"type\":1}]";
        assertEquals("The cloud sent incomplete device data", fetchFailure());
    }

    @Test
    void sendsBothControlValues() throws FreeairCommunicationException {
        client.sendControlCommand(5, 2);

        assertEquals(List.of(LOGIN, "POST /api/button.php serialnumber=12345&CL=5&OM=2"), requests);
    }

    @Test
    void rejectsInvalidControlValues() {
        assertThrows(IllegalArgumentException.class, () -> client.sendControlCommand(0, 1));
        assertThrows(IllegalArgumentException.class, () -> client.sendControlCommand(6, 1));
        assertThrows(IllegalArgumentException.class, () -> client.sendControlCommand(3, 0));
        // service mode
        assertThrows(IllegalArgumentException.class, () -> client.sendControlCommand(3, 5));
        assertEquals(List.of(), requests);
    }

    @Test
    void fetchesErrorText() throws FreeairCommunicationException, GeneralSecurityException {
        valuesResponse = values(new TestData().set(24, 5));
        FreeairDeviceData data = fetchData();

        assertEquals("GET /api/error.php?errId=5&serialnumber=12345&device=1 ", requests.get(2));
        assertEquals("ERROR: Sensor at 95 % (Device is off)", data.getErrorText());
        assertEquals("ERROR: Sensor at 95 % (Device is off)", data.getErrorTextEn());
        assertEquals("Sensor bei 95 %", data.getErrorTextDe());
    }

    @Test
    void deviceDataIsValidWithoutErrorText() throws FreeairCommunicationException, GeneralSecurityException {
        errorTextAvailable = false;
        valuesResponse = values(new TestData().set(24, 5));
        FreeairDeviceData data = fetchData();

        assertEquals(5, data.getErrorState());
        assertNull(data.getErrorText());
    }
}
