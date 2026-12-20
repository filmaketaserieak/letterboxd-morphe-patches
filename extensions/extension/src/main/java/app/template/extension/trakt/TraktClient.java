package app.template.extension.trakt;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Minimal Trakt API v2 client: OAuth device flow, token refresh, and the {@code /sync} history and watchlist calls.
 * OAuth requests use auth.trakt.tv; API requests use api.trakt.tv.
 * Every call blocks, so callers run it off the main thread.
 */
public final class TraktClient {
    private static final String BASE = "https://api.trakt.tv";
    private static final String AUTH = "https://auth.trakt.tv";
    private static final String USER_AGENT = "letterboxd-morphe-patches";

    private TraktClient() {}

    public static final class DeviceCode {
        public final String deviceCode, userCode, verificationUrl;
        public final int expiresIn, interval;

        DeviceCode(String deviceCode, String userCode, String verificationUrl, int expiresIn, int interval) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUrl = verificationUrl;
            this.expiresIn = expiresIn;
            this.interval = interval;
        }
    }

    public static final class Token {
        public final String accessToken, refreshToken;
        /** Epoch seconds. */
        public final long expiresAt;

        Token(String accessToken, String refreshToken, long expiresAt) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresAt = expiresAt;
        }
    }

    public static final class Response {
        public final int status;
        public final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    /** A terminal answer from Trakt while authorizing: denied, expired, wrong credentials. */
    public static final class ApiException extends Exception {
        public final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** Starts Trakt's device flow. The device flow uses the Client ID; a Client Secret is
     * only sent later when an older Trakt app has one. */
    public static DeviceCode deviceCode(String clientId) throws IOException, ApiException {
        Response response = postAuth("/oauth/device/code", body("client_id", clientId), clientId, null);
        if (!response.ok()) {
            throw new ApiException(response.status, response.status == 403 || response.status == 401
                    ? "Trakt rejected this Client ID." : "Trakt couldn't start the connection. Try again.");
        }
        try {
            JSONObject json = new JSONObject(response.body);
            return new DeviceCode(json.getString("device_code"), json.getString("user_code"),
                    json.optString("verification_url", AUTH + "/activate"),
                    json.optInt("expires_in", 600), Math.max(1, json.optInt("interval", 5)));
        } catch (Exception e) {
            throw new ApiException(response.status, "Trakt sent an unexpected answer. Try again.");
        }
    }

    /**
     * One poll of the device flow. The Client Secret is omitted for newer apps that do not have one.
     * Returns null while the user hasn't approved yet; throws for terminal errors. A 429 means "slow down".
     */
    public static Token pollToken(String clientId, String clientSecret, String deviceCode)
            throws IOException, ApiException {
        Response response = postAuth("/oauth/device/token", body("code", deviceCode,
                "client_id", clientId, "client_secret", clientSecret), clientId, null);
        switch (response.status) {
            case 200: return token(response);
            case 400: return null;
            case 429: throw new ApiException(429, "slow down");
            case 404: case 410: throw new ApiException(response.status, "The code expired. Start again.");
            case 409: throw new ApiException(response.status, "That code was already used. Start again.");
            case 418: throw new ApiException(response.status, "Trakt access was denied.");
            case 401: case 403: throw new ApiException(response.status, "Trakt rejected this Client ID or secret.");
            default: throw new ApiException(response.status, "Trakt couldn't finish connecting. Try again.");
        }
    }

    /** Exchanges the refresh token. Trakt issues a new refresh token each time; the old one dies. */
    public static Token refresh(String clientId, String clientSecret, String refreshToken)
            throws IOException, ApiException {
        Response response = postAuth("/oauth/token", body("refresh_token", refreshToken,
                "client_id", clientId, "client_secret", clientSecret,
                "redirect_uri", "urn:ietf:wg:oauth:2.0:oob", "grant_type", "refresh_token"),
                clientId, null);
        if (response.ok()) return token(response);
        throw new ApiException(response.status, "Trakt refused to renew the sign-in.");
    }

    /** Best effort: signs the token out on Trakt's side when the user disconnects. */
    public static void revoke(String clientId, String clientSecret, String accessToken) {
        try {
            postAuth("/oauth/revoke", body("token", accessToken,
                    "client_id", clientId, "client_secret", clientSecret), clientId, null);
        } catch (Exception ignored) {
        }
    }

    /** The Trakt username for the signed-in account, or null if it can't be read. */
    public static String username(String clientId, String accessToken) {
        try {
            Response response = request("GET", "/users/settings", null, clientId, accessToken);
            if (!response.ok()) return null;
            JSONObject user = new JSONObject(response.body).optJSONObject("user");
            String name = user == null ? "" : user.optString("username", "");
            return name.isEmpty() ? null : name;
        } catch (Exception e) {
            return null;
        }
    }

    public static final String HISTORY = "/sync/history";
    public static final String WATCHLIST = "/sync/watchlist";
    public static final String WATCHLIST_REMOVE = "/sync/watchlist/remove";

    /** {@code POST} one of {@link #HISTORY}, {@link #WATCHLIST} or {@link #WATCHLIST_REMOVE}. */
    public static Response sync(String path, String clientId, String accessToken, JSONObject body)
            throws IOException {
        return post(path, body, clientId, accessToken);
    }

    private static JSONObject body(String... pairs) {
        try {
            JSONObject json = new JSONObject();
            // Optional credentials are omitted when an app doesn't have them.
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                if (pairs[i + 1] != null && !pairs[i + 1].isEmpty()) json.put(pairs[i], pairs[i + 1]);
            }
            return json;
        } catch (org.json.JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Token token(Response response) throws ApiException {
        try {
            JSONObject json = new JSONObject(response.body);
            long created = json.optLong("created_at", System.currentTimeMillis() / 1000L);
            return new Token(json.getString("access_token"), json.getString("refresh_token"),
                    created + json.optLong("expires_in", 7_776_000L));
        } catch (Exception e) {
            throw new ApiException(response.status, "Trakt sent an unexpected answer. Try again.");
        }
    }

    private static Response post(String path, JSONObject body, String clientId, String accessToken)
            throws IOException {
        return request(BASE, "POST", path, body, clientId, accessToken);
    }

    private static Response postAuth(String path, JSONObject body, String clientId, String accessToken)
            throws IOException {
        return request(AUTH, "POST", path, body, clientId, accessToken);
    }

    private static Response request(String method, String path, JSONObject body, String clientId,
                                    String accessToken) throws IOException {
        return request(BASE, method, path, body, clientId, accessToken);
    }

    private static Response request(String host, String method, String path, JSONObject body, String clientId,
                                    String accessToken) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(host + path).openConnection();
        try {
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(15_000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("trakt-api-version", "2");
            connection.setRequestProperty("trakt-api-key", clientId);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            if (accessToken != null) connection.setRequestProperty("Authorization", "Bearer " + accessToken);
            if (body != null) {
                connection.setDoOutput(true);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = in == null ? "" : new String(in.readNBytes(256 * 1024), StandardCharsets.UTF_8);
            return new Response(status, text);
        } finally {
            connection.disconnect();
        }
    }
}
