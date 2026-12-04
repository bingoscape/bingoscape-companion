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
import java.util.ArrayList;
import java.util.List;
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
    private String contentType = "application/json";
    private String retryAfter;
    private IOException failure;

    FakeHttp respond(int status, String body) {
        this.status = status;
        this.body = body;
        this.failure = null;
        return this;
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
        Response.Builder response = new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("HTTP " + status)
                .body(ResponseBody.create(MediaType.parse(contentType), body));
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
