package com.desmond.cloudcore;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.json.JSONException;
import org.json.JSONObject;

final class CloudClient implements TrialRunner.Cloud {
    private static final int MAX_RESPONSE = 64 * 1024;
    private final String origin, token;
    private final ScheduledExecutorService timer;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile HttpsURLConnection activeConnection;

    CloudClient(String origin, String token, ScheduledExecutorService timer) {
        this.origin = origin;
        this.token = token;
        this.timer = timer;
    }

    void cancel() {
        cancelled.set(true);
        HttpsURLConnection connection = activeConnection;
        if (connection != null) timer.execute(connection::disconnect);
    }

    static URI endpoint(String origin) {
        URI uri = URI.create(origin);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (!uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Expected HTTPS origin");
        }
        return uri.resolve("/v1/recognize");
    }

    @Override public TrialRunner.CloudReply recognize(PcmClip clip, TrialRunner.Variant variant)
            throws TrialRunner.CloudFailure {
        if (!token.matches("[0-9a-f]{64}") || cancelled.get()) throw failure(TrialRunner.Error.CONFIG);
        URL url;
        try {
            url = endpoint(origin).toURL();
        } catch (IOException | IllegalArgumentException ex) {
            throw failure(TrialRunner.Error.CONFIG);
        }
        HttpsURLConnection connection = null;
        ScheduledFuture<?> deadline = null;
        var timedOut = new AtomicBoolean();
        byte[] response = null;
        try {
            HttpsURLConnection request = (HttpsURLConnection) url.openConnection();
            connection = request;
            activeConnection = request;
            deadline = timer.schedule(() -> {
                timedOut.set(true);
                request.disconnect();
            }, 20, TimeUnit.SECONDS);
            request.setConnectTimeout(5_000);
            request.setReadTimeout(15_000);
            request.setInstanceFollowRedirects(false);
            request.setUseCaches(false);
            request.setRequestMethod("POST");
            request.setRequestProperty("Authorization", "Bearer " + token);
            request.setRequestProperty("Content-Type", "application/octet-stream");
            request.setRequestProperty("Accept-Encoding", "identity");
            request.setRequestProperty("Connection", "close");
            request.setRequestProperty("X-Lab-Variant", variant.wire);
            request.setFixedLengthStreamingMode(clip.length);
            request.setDoOutput(true);
            if (cancelled.get()) throw failure(TrialRunner.Error.OFFLINE);
            try (var stream = request.getOutputStream()) {
                for (int start = 0; start < clip.length; start += 8192) {
                    if (timedOut.get()) throw failure(TrialRunner.Error.TIMEOUT);
                    if (cancelled.get()) throw failure(TrialRunner.Error.OFFLINE);
                    stream.write(clip.pcm, start, Math.min(8192, clip.length - start));
                }
            }
            int status = request.getResponseCode();
            if (status != 200) throw failure(statusError(status));
            int length = request.getContentLength();
            if (length == 0 || length > MAX_RESPONSE) throw failure(TrialRunner.Error.RESPONSE);
            response = new byte[length < 0 ? MAX_RESPONSE + 1 : length];
            int read;
            try (var stream = request.getInputStream()) {
                read = readResponse(stream, response, length);
            }
            if (timedOut.get()) throw failure(TrialRunner.Error.TIMEOUT);
            return reply(new JSONObject(new String(response, 0, read, StandardCharsets.UTF_8)), variant);
        } catch (SocketTimeoutException e) {
            throw failure(TrialRunner.Error.TIMEOUT);
        } catch (JSONException | EOFException e) {
            throw failure(TrialRunner.Error.RESPONSE);
        } catch (SSLException e) {
            throw failure(TrialRunner.Error.CONFIG);
        } catch (IOException e) {
            throw failure(timedOut.get() ? TrialRunner.Error.TIMEOUT : TrialRunner.Error.OFFLINE);
        } finally {
            if (deadline != null) deadline.cancel(false);
            if (connection != null) connection.disconnect();
            activeConnection = null;
            if (response != null) Arrays.fill(response, (byte) 0);
        }
    }

    static int readResponse(InputStream stream, byte[] buffer, int length)
            throws IOException, TrialRunner.CloudFailure {
        int read = 0;
        while (read < buffer.length) {
            int count = stream.read(buffer, read, buffer.length - read);
            if (count < 0) break;
            if (count == 0) throw new EOFException();
            read += count;
        }
        if (read == 0 || read > MAX_RESPONSE || (length >= 0 && read != length)) {
            throw failure(TrialRunner.Error.RESPONSE);
        }
        return read;
    }

    private static TrialRunner.CloudReply reply(JSONObject json, TrialRunner.Variant variant)
            throws JSONException, TrialRunner.CloudFailure {
        Object textValue = json.get("text");
        Object mock = json.get("mock");
        if (!(textValue instanceof String text) || text.length() > 4096 || !(mock instanceof Boolean)
                || !variant.wire.equals(json.getString("variant"))) throw failure(TrialRunner.Error.RESPONSE);
        long provider = json.getLong("provider_ms"), gateway = json.getLong("gateway_ms");
        long estimate = json.getLong("estimated_micros"), reserved = json.getLong("reserved_total_micros");
        if (provider < 0 || gateway < provider || gateway > 60_000 || estimate < 0 || reserved < 0
                || reserved > 5_000_000) throw failure(TrialRunner.Error.RESPONSE);
        return new TrialRunner.CloudReply(text, (Boolean) mock, provider, gateway, estimate,
                "provider_duration".equals(json.getString("estimate_basis")), reserved);
    }

    static TrialRunner.Error statusError(int status) {
        return switch (status) {
            case 401, 403 -> TrialRunner.Error.AUTH;
            case 402 -> TrialRunner.Error.BUDGET;
            case 408, 504 -> TrialRunner.Error.TIMEOUT;
            case 429 -> TrialRunner.Error.RATE;
            default -> TrialRunner.Error.API;
        };
    }

    private static TrialRunner.CloudFailure failure(TrialRunner.Error error) {
        return new TrialRunner.CloudFailure(error);
    }
}
