package dev.devskipper;

import java.io.IOException;
import java.net.http.*;
import java.util.concurrent.*;

/** Read only a successful response and keep request deadlines in force through the last byte. */
record CloudResponse(int status, byte[] body) {
    static CloudResponse read(HttpClient client, HttpRequest request, int limit) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + request.timeout().orElseThrow().toNanos();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var stream = response.body()) {
            if (response.statusCode() != 200) return new CloudResponse(response.statusCode(), new byte[0]);
            // The input-stream handler returns as soon as headers arrive. Cancelling the reader
            // and closing the stream also releases an unfinished exchange on timeout or Ctrl+C.
            var read = new FutureTask<>(() -> stream.readNBytes(limit + 1));
            Thread.startVirtualThread(read);
            try {
                var bytes = read.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (bytes.length > limit) throw new Problem("Workspace response exceeds the size limit.");
                return new CloudResponse(response.statusCode(), bytes);
            } catch (TimeoutException e) {
                throw new HttpTimeoutException("Workspace response timed out.");
            } catch (ExecutionException e) {
                throw new IOException("Could not read the workspace response.", e.getCause());
            } finally {
                read.cancel(true);
            }
        }
    }
}
