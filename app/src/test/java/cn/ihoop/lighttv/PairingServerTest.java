package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

public final class PairingServerTest {
    @Test
    public void browserCanSubmitOneM3uToTheScannedAddress() throws Exception {
        AtomicReference<URI> received = new AtomicReference<>();
        PairingServer server = new PairingServer("127.0.0.1", received::set);
        server.start();
        try {
            String address = server.address();
            HttpURLConnection form = connection(address);
            assertEquals(200, form.getResponseCode());
            try (InputStream body = form.getInputStream()) {
                ByteArrayOutputStream page = new ByteArrayOutputStream();
                byte[] bytes = new byte[4096];
                for (int count; (count = body.read(bytes)) != -1;) page.write(bytes, 0, count);
                assertTrue(page.toString("UTF-8").contains("name='url'"));
            }
            form.disconnect();
            assertEquals(404, status(address + "wrong"));
            assertEquals(400, post(address, "file:///sdcard/list.m3u"));
            assertNull(received.get());
            String playlist = "https://tv.example/list.m3u?a=1&r2h-token=test%20key";
            assertTrue(postFromScanner(address, playlist).startsWith("HTTP/1.1 200"));
            assertEquals(URI.create(playlist), received.get());
            assertEquals(410, post(address, "https://other.example/list.m3u"));
            assertEquals(URI.create(playlist), received.get());
        } finally {
            server.stop();
        }
    }

    private static String postFromScanner(String address, String url) throws Exception {
        URI destination = URI.create(address);
        byte[] body = ("url=" + URLEncoder.encode(url, "UTF-8")).getBytes(StandardCharsets.UTF_8);
        String headers = "POST " + destination.getRawPath() + " HTTP/1.1\r\n"
                + "Host: " + destination.getRawAuthority() + "\r\n"
                + "Origin: null\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        try (Socket socket = new Socket(destination.getHost(), destination.getPort())) {
            socket.setSoTimeout(2500);
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(body);
            return new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }

    private static HttpURLConnection connection(String address) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(2500);
        return connection;
    }

    private static int status(String address) throws Exception {
        HttpURLConnection connection = connection(address);
        try {
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private static int post(String address, String url) throws Exception {
        HttpURLConnection request = connection(address);
        try {
            byte[] body = ("url=" + URLEncoder.encode(url, "UTF-8"))
                    .getBytes(StandardCharsets.UTF_8);
            request.setDoOutput(true);
            request.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            request.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = request.getOutputStream()) {
                out.write(body);
            }
            return request.getResponseCode();
        } finally {
            request.disconnect();
        }
    }
}
