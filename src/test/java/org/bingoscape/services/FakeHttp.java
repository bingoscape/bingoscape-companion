package org.bingoscape.services;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * An in-process stand-in for the BingoScape server: an OkHttp interceptor that records each request and
 * answers with a canned status and body (or a network failure), so no socket is opened.
 */
final class FakeHttp implements Interceptor {
    final List<Request> requests = new ArrayList<>();
    final List<String> requestBodies = new ArrayList<>();
    private int status = 200;
    private String body = "";
    private byte[] bytes;
    private String contentType = "application/json";
    private String retryAfter;
    private IOException failure;
    // Answers for one path, used in order before the default answer
    private java.util.function.Function<Request, Object[]> responder;
    private final Map<String, Deque<int[]>> queuedStatus = new HashMap<>();
    private final Map<String, Deque<String>> queuedBody = new HashMap<>();

    FakeHttp respond(int status, String body) {
        this.status = status;
        this.body = body;
        this.bytes = null;
        this.failure = null;
        return this;
    }

    /** Answers every request with these bytes (an image, say) and this content type. */
    FakeHttp respondBytes(int status, byte[] bytes, String contentType) {
        this.status = status;
        this.bytes = bytes;
        this.contentType = contentType;
        this.failure = null;
        return this;
    }

    /** Answers the next request to {@code path} with this status and body (then the next queued one, then the default). */
    synchronized FakeHttp enqueue(String path, int status, String body) {
        queuedStatus.computeIfAbsent(path, p -> new ArrayDeque<>()).add(new int[]{status});
        queuedBody.computeIfAbsent(path, p -> new ArrayDeque<>()).add(body);
        return this;
    }

    /** Answers requests it returns non-null for ({status, body}) before anything queued. */
    synchronized FakeHttp responder(java.util.function.Function<Request, Object[]> responder) {
        this.responder = responder;
        return this;
    }

    synchronized long countRequests(String path) {
        return requests.stream().filter(r -> r.url().encodedPath().equals(path)).count();
    }

    synchronized List<Request> requestsTo(String path) {
        List<Request> matching = new ArrayList<>();
        for (Request r : requests) {
            if (r.url().encodedPath().equals(path)) {
                matching.add(r);
            }
        }
        return matching;
    }

    FakeHttp contentType(String contentType) {
        this.contentType = contentType;
        return this;
    }

    FakeHttp retryAfter(String seconds) {
        this.retryAfter = seconds;
        return this;
    }

    FakeHttp fail(IOException failure) {
        this.failure = failure;
        return this;
    }

    OkHttpClient client() {
        return new OkHttpClient.Builder().addInterceptor(this).build();
    }

    Request lastRequest() {
        return requests.get(requests.size() - 1);
    }

    String lastRequestBody() {
        return requestBodies.get(requestBodies.size() - 1);
    }

    @Override
    public synchronized Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        requests.add(request);
        Buffer buffer = new Buffer();
        if (request.body() != null) {
            request.body().writeTo(buffer);
        }
        requestBodies.add(buffer.readUtf8());
        if (failure != null) {
            throw failure;
        }
        int answerStatus = status;
        String answerBody = body;
        Deque<int[]> statuses = queuedStatus.get(request.url().encodedPath());
        Object[] custom = responder == null ? null : responder.apply(request);
        if (custom != null) {
            answerStatus = (Integer) custom[0];
            answerBody = (String) custom[1];
        } else if (statuses != null && !statuses.isEmpty()) {
            answerStatus = statuses.poll()[0];
            answerBody = queuedBody.get(request.url().encodedPath()).poll();
        }
        Response.Builder response = new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(answerStatus)
                .message("HTTP " + answerStatus)
                .body(bytes != null && custom == null
                        ? ResponseBody.create(MediaType.parse(contentType), bytes)
                        : ResponseBody.create(MediaType.parse(contentType), answerBody));
        if (retryAfter != null) {
            response.header("Retry-After", retryAfter);
        }
        return response.build();
    }

    /** Waits for an async callback. */
    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS);
    }
}
