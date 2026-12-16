package app.template.extension.trakt;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The user's own Trakt API app (client id and secret) and the OAuth tokens issued for it, encrypted
 * with a device-bound key. The ciphertext lives outside Android's automatic backups and is never part
 * of the Mods backup.
 */
public final class TraktStore {
    private static final String ALIAS = "morphe_trakt_v1";
    private static final int IV_BYTES = 12;

    private static Credentials cached;
    private static boolean loaded;

    private TraktStore() {}

    public static final class Credentials {
        public final String clientId, clientSecret, accessToken, refreshToken, username;
        /** Epoch seconds when {@link #accessToken} stops working. */
        public final long expiresAt;

        Credentials(String clientId, String clientSecret, String accessToken, String refreshToken,
                    long expiresAt, String username) {
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresAt = expiresAt;
            this.username = username;
        }

        public static Credentials create(String clientId, String clientSecret, TraktClient.Token token,
                                         String username) {
            return new Credentials(clientId, clientSecret, token.accessToken, token.refreshToken,
                    token.expiresAt, username);
        }

        Credentials withToken(TraktClient.Token token) {
            return new Credentials(clientId, clientSecret, token.accessToken, token.refreshToken,
                    token.expiresAt, username);
        }

        boolean expiresWithin(long seconds) {
            return expiresAt - System.currentTimeMillis() / 1000L < seconds;
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("clientId", clientId).put("clientSecret", clientSecret == null ? "" : clientSecret)
                    .put("accessToken", accessToken).put("refreshToken", refreshToken)
                    .put("expiresAt", expiresAt).put("username", username == null ? "" : username);
        }

        static Credentials fromJson(JSONObject json) {
            // Apps created recently have no client secret, so only the Client ID and tokens are required.
            String id = json.optString("clientId", ""), secret = json.optString("clientSecret", "");
            String access = json.optString("accessToken", ""), refresh = json.optString("refreshToken", "");
            if (id.isEmpty() || access.isEmpty() || refresh.isEmpty()) return null;
            String name = json.optString("username", "");
            return new Credentials(id, secret, access, refresh, json.optLong("expiresAt", 0),
                    name.isEmpty() ? null : name);
        }
    }

    public static synchronized Credentials get(Context context) {
        if (loaded) return cached;
        cached = read(context);
        loaded = true;
        return cached;
    }

    public static synchronized void save(Context context, Credentials credentials) throws Exception {
        write(context, credentials);
        cached = credentials;
        loaded = true;
    }

    public static synchronized void remove(Context context) {
        file(context).delete();
        try {
            keys().deleteEntry(ALIAS);
        } catch (Exception ignored) {
            // Removing the ciphertext alone already removes the stored credentials.
        }
        cached = null;
        loaded = true;
    }

    private static Credentials read(Context context) {
        try {
            byte[] data = file(context).readFully();
            SecretKey key = (SecretKey) keys().getKey(ALIAS, null);
            if (key == null || data.length <= IV_BYTES + 16) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(data, IV_BYTES, data.length - IV_BYTES);
            try {
                return Credentials.fromJson(new JSONObject(new String(plain, StandardCharsets.UTF_8)));
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (Exception unavailable) {
            return null;
        }
    }

    private static void write(Context context, Credentials credentials) throws Exception {
        SecretKey key = (SecretKey) keys().getKey(ALIAS, null);
        if (key == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            key = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] plain = credentials.toJson().toString().getBytes(StandardCharsets.UTF_8), encrypted;
        try {
            encrypted = cipher.doFinal(plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
        byte[] iv = cipher.getIV();
        if (iv.length != IV_BYTES) throw new IllegalStateException();
        AtomicFile file = file(context);
        FileOutputStream out = file.startWrite();
        try {
            out.write(iv);
            out.write(encrypted);
            file.finishWrite(out);
        } catch (Exception e) {
            file.failWrite(out);
            throw e;
        }
    }

    private static KeyStore keys() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), ALIAS));
    }
}
