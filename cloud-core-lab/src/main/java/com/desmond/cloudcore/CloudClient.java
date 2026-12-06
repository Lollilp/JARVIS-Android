package com.desmond.cloudcore;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.ByteArrayInputStream;
import android.util.JsonReader;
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
import java.util.function.BooleanSupplier;

final class CloudClient implements CloudVerification.Transport {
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
        return uri.resolve("/v1/verify");
    }

    @Override public CloudVerification.Reply verify(PcmClip clip, CloudVerification.Request requestId,
                                                    long timeoutMs, BooleanSupplier stopped) throws TrialRunner.CloudFailure {
        if (!token.matches("[0-9a-f]{64}")) throw failure(TrialRunner.Error.CONFIG);
        if (timeoutMs <= 0) throw failure(TrialRunner.Error.TIMEOUT);
        if (cancelled.get() || stopped.getAsBoolean()) throw failure(TrialRunner.Error.OFFLINE);
        int limit = (int) Math.min(timeoutMs, CloudVerification.NETWORK_LIMIT_MS);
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
            }, limit, TimeUnit.MILLISECONDS);
            request.setConnectTimeout(Math.min(5_000, limit));
            request.setReadTimeout(limit);
            request.setInstanceFollowRedirects(false);
            request.setUseCaches(false);
            request.setRequestMethod("POST");
            request.setRequestProperty("Authorization", "Bearer " + token);
            request.setRequestProperty("Content-Type", "application/octet-stream");
            request.setRequestProperty("Accept-Encoding", "identity");
            request.setRequestProperty("Connection", "close");
            request.setRequestProperty("X-Lab-Variant", TrialRunner.Variant.NONE.wire);
            request.setRequestProperty("X-Lab-Protocol", Integer.toString(CloudVerification.VERSION));
            request.setRequestProperty("X-Lab-Request-ID", requestId.id().toString());
            request.setFixedLengthStreamingMode(clip.length);
            request.setDoOutput(true);
            if (cancelled.get() || stopped.getAsBoolean()) throw failure(TrialRunner.Error.OFFLINE);
            try (var stream = request.getOutputStream()) {
                for (int start = 0; start < clip.length; start += 8192) {
                    if (timedOut.get()) throw failure(TrialRunner.Error.TIMEOUT);
                    if (cancelled.get() || stopped.getAsBoolean()) throw failure(TrialRunner.Error.OFFLINE);
                    clip.writeChunk(stream, start, 8192);
                }
            }
            int status = request.getResponseCode();
            if (status != 200) throw failure(statusError(status));
            if (!"application/json".equalsIgnoreCase(request.getContentType())) throw failure(TrialRunner.Error.RESPONSE);
            int length = request.getContentLength();
            if (length == 0 || length > MAX_RESPONSE) throw failure(TrialRunner.Error.RESPONSE);
            response = new byte[length < 0 ? MAX_RESPONSE + 1 : length];
            int read;
            try (var stream = request.getInputStream()) {
                read = readResponse(stream, response, length);
            }
            if (timedOut.get()) throw failure(TrialRunner.Error.TIMEOUT);
            if (cancelled.get() || stopped.getAsBoolean()) throw failure(TrialRunner.Error.OFFLINE);
            try (var reader = new JsonReader(new InputStreamReader(
                    new ByteArrayInputStream(response, 0, read), StandardCharsets.UTF_8.newDecoder()))) {
                return CloudVerification.readReply(reader);
            } catch (IOException | IllegalStateException invalid) {
                throw failure(TrialRunner.Error.RESPONSE);
            }
        } catch (SocketTimeoutException e) {
            throw failure(TrialRunner.Error.TIMEOUT);
        } catch (EOFException e) {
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

    static TrialRunner.Error statusError(int status) {
        return switch (status) {
            case 401, 403 -> TrialRunner.Error.AUTH;
            case 402 -> TrialRunner.Error.BUDGET;
            case 404 -> TrialRunner.Error.PROTOCOL_UNAVAILABLE;
            case 409 -> TrialRunner.Error.DUPLICATE;
            case 408, 504 -> TrialRunner.Error.TIMEOUT;
            case 429 -> TrialRunner.Error.RATE;
            default -> TrialRunner.Error.API;
        };
    }

    private static TrialRunner.CloudFailure failure(TrialRunner.Error error) {
        return new TrialRunner.CloudFailure(error);
    }
}
