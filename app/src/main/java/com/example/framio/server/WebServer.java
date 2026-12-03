package com.example.framio.server;

import android.content.Context;
import android.util.Log;

import com.example.framio.data.FrameBuffer;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD;

public class WebServer extends NanoHTTPD {

    private static final String TAG = "WebServer";
    public static final int HTTP_PORT = 8080;

    public interface WebServerListener {
        void onClientConnectedCountChanged(int count);
        void onError(String message);
    }

    private final Context context;
    private final FrameBuffer frameBuffer;
    private WebServerListener listener;
    private final AtomicInteger activeStreamingClients = new AtomicInteger(0);

    public WebServer(Context context, String hostname, int port, FrameBuffer frameBuffer) {
        super(requireHost(hostname), port);
        this.context = context.getApplicationContext();
        this.frameBuffer = frameBuffer;
    }

    private static String requireHost(String hostname) {
        if (hostname == null || hostname.trim().isEmpty()) {
            throw new IllegalArgumentException("A concrete local IPv4 address is required");
        }
        return hostname;
    }

    public void setListener(WebServerListener listener) {
        this.listener = listener;
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();
        Method method = session.getMethod();

        Log.d(TAG, "Request: " + method + " " + uri);

        if (Method.GET.equals(method)) {
            if ("/".equals(uri) || "/index.html".equals(uri)) {
                return handleRoot();
            } else if ("/video".equals(uri)) {
                return handleVideo();
            } else if ("/snapshot".equals(uri)) {
                return handleSnapshot();
            }
        }

        return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "404 Not Found");
    }

    private Response handleRoot() {
        try (InputStream is = context.getAssets().open("index.html")) {
            byte[] buffer = new byte[is.available()];
            int read = is.read(buffer);
            String html = new String(buffer, 0, read, StandardCharsets.UTF_8);
            return newFixedLengthResponse(Response.Status.OK, "text/html", html);
        } catch (Exception e) {
            Log.e(TAG, "Error loading index.html from assets", e);
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "500 Internal Server Error");
        }
    }

    private Response handleVideo() {
        if (activeStreamingClients.get() >= 1) {
            Log.w(TAG, "Rejected streaming request: limit of 1 active client reached");
            return newFixedLengthResponse(
                    Response.Status.SERVICE_UNAVAILABLE,
                    MIME_PLAINTEXT,
                    "503 Service Unavailable: Maximum 1 streaming client allowed"
            );
        }

        MjpegInputStream mjpegStream = new MjpegInputStream(frameBuffer, new MjpegInputStream.StreamListener() {
            @Override
            public void onClientConnected() {
                int count = activeStreamingClients.incrementAndGet();
                Log.i(TAG, "Streaming client connected. Active clients: " + count);
                if (listener != null) {
                    listener.onClientConnectedCountChanged(count);
                }
            }

            @Override
            public void onClientDisconnected() {
                int count = activeStreamingClients.decrementAndGet();
                if (count < 0) {
                    activeStreamingClients.set(0);
                    count = 0;
                }
                Log.i(TAG, "Streaming client disconnected. Active clients: " + count);
                if (listener != null) {
                    listener.onClientConnectedCountChanged(count);
                }
            }
        });

        Response response = newChunkedResponse(
                Response.Status.OK,
                "multipart/x-mixed-replace; boundary=" + MjpegInputStream.BOUNDARY,
                mjpegStream
        );
        response.addHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.addHeader("Pragma", "no-cache");
        response.addHeader("Expires", "0");
        return response;
    }

    private Response handleSnapshot() {
        FrameBuffer.Frame frame = frameBuffer.getLatestFrame();
        if (frame == null || frame.getData() == null) {
            return newFixedLengthResponse(
                    Response.Status.SERVICE_UNAVAILABLE,
                    MIME_PLAINTEXT,
                    "503 Service Unavailable: No snapshot frame available"
            );
        }

        byte[] jpegData = frame.getData();
        InputStream is = new ByteArrayInputStream(jpegData);
        Response response = newFixedLengthResponse(Response.Status.OK, "image/jpeg", is, jpegData.length);
        response.addHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.addHeader("Pragma", "no-cache");
        response.addHeader("Expires", "0");
        return response;
    }

    @Override
    public void stop() {
        activeStreamingClients.set(0);
        super.stop();
        Log.i(TAG, "HTTP Server stopped");
        if (listener != null) {
            listener.onClientConnectedCountChanged(0);
        }
    }

    public int getActiveStreamingClientsCount() {
        return activeStreamingClients.get();
    }
}
