package kr.noteblock.notevocal.dev;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** GETs files of the channel from its one fixed origin: no redirects, a size cap, plain names only. */
public final class HttpFetcher implements DevChannel.Fetcher {
    /** The only header the loader sets itself; the JDK's HTTP client adds its own standard ones (Host, Accept-Encoding is not sent). */
    public static final String USER_AGENT = "notevocal-dev-loader";
    private final String base;
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build();

    /** @param base the origin with a trailing slash; {@code https} unless {@code allowPlain} (test builds only) */
    public HttpFetcher(String base, boolean allowPlain) {
        URI u = URI.create(base);
        if (!base.endsWith("/") || !(u.getScheme().equals("https") || allowPlain && u.getScheme().equals("http"))) throw new IllegalArgumentException("the origin must be an https URL with a trailing slash");
        this.base = base;
    }

    @Override
    public String origin() {
        return base;
    }

    @Override
    public byte[] get(String name, int maxBytes) throws IOException {
        if (!name.matches("[A-Za-z0-9._+-]+")) throw new IOException("not a plain file name: " + name);
        try {
            HttpResponse<InputStream> r = client.send(HttpRequest.newBuilder(URI.create(base + name)).timeout(Duration.ofSeconds(60))
                .header("User-Agent", USER_AGENT).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = r.body()) {
                if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for " + name);
                byte[] data = in.readNBytes(maxBytes + 1);
                if (data.length > maxBytes) throw new IOException(name + " is larger than " + maxBytes + " bytes");
                return data;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
