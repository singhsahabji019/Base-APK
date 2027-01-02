package com.deltabasealerts.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Native Delta India/Testnet API transport. Credentials are encrypted with an
 * Android Keystore AES-GCM key and are never exposed to JavaScript or logs.
 */
public final class DeltaApiClient {
    public static final String DEMO = "demo";
    public static final String LIVE = "live";
    private static final String PREFS = "delta_secure_credentials";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String PREFIX = "delta_";
    private static final ExecutorService IO = Executors.newFixedThreadPool(3);
    // Keep public Demo catalogue reads independent of credentialed account/order requests.
    private static final ExecutorService PUBLIC_IO = Executors.newSingleThreadExecutor();

    public interface Callback { void onResult(String json, String error); }

    private DeltaApiClient() {}

    private static String baseUrl(String environment) {
        if (DEMO.equals(environment)) return "https://cdn-ind.testnet.deltaex.org";
        if (LIVE.equals(environment)) return "https://api.india.delta.exchange";
        throw new IllegalArgumentException("Unknown trading environment");
    }

    private static String alias(String environment) { return PREFIX + environment; }

    private static SecretKey getOrCreateKey(String environment) throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        String name = alias(environment);
        if (ks.containsAlias(name)) return ((KeyStore.SecretKeyEntry) ks.getEntry(name, null)).getSecretKey();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(name,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private static String encrypt(String environment, String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(environment));
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.encodeToString(combined, Base64.NO_WRAP);
    }

    private static String decrypt(String environment, String encoded) throws Exception {
        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length < 13) throw new IllegalArgumentException("Invalid encrypted credential");
        byte[] iv = new byte[12];
        byte[] encrypted = new byte[combined.length - 12];
        System.arraycopy(combined, 0, iv, 0, 12);
        System.arraycopy(combined, 12, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(environment), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    public static void saveCredentials(Context context, String environment, String apiKey, String apiSecret) throws Exception {
        validateEnvironment(environment);
        if (apiKey == null || apiKey.trim().isEmpty() || apiSecret == null || apiSecret.trim().isEmpty())
            throw new IllegalArgumentException("API key and secret are required");
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean saved = prefs.edit()
                .putString(environment + "_key", encrypt(environment, apiKey.trim()))
                .putString(environment + "_secret", encrypt(environment, apiSecret.trim()))
                .commit();
        if (!saved) throw new IllegalStateException("Could not save encrypted credentials");
    }

    public static void clearCredentials(Context context, String environment) {
        validateEnvironment(environment);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(environment + "_key").remove(environment + "_secret").apply();
    }

    public static boolean hasCredentials(Context context, String environment) {
        validateEnvironment(environment);
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.contains(environment + "_key") && p.contains(environment + "_secret");
    }

    private static void validateEnvironment(String environment) {
        if (!DEMO.equals(environment) && !LIVE.equals(environment))
            throw new IllegalArgumentException("Unknown trading environment");
    }

    private static String sign(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] bytes = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b & 0xff));
        return out.toString();
    }

    /** Executes a signed REST request. path must begin with /v2; query starts with ? or is empty. */
    public static String request(Context context, String environment, String method,
                                 String path, String query, String body) throws Exception {
        validateEnvironment(environment);
        if (path == null || !path.startsWith("/v2/") || path.contains("\n") || path.contains("\r"))
            throw new IllegalArgumentException("Invalid API path");
        String verb = method.toUpperCase(Locale.US);
        if (!verb.equals("GET") && !verb.equals("POST") && !verb.equals("PUT") && !verb.equals("DELETE"))
            throw new IllegalArgumentException("Unsupported HTTP method");
        String qs = query == null || query.isEmpty() ? "" : (query.startsWith("?") ? query : "?" + query);
        String payload = body == null ? "" : body;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String encKey = prefs.getString(environment + "_key", null);
        String encSecret = prefs.getString(environment + "_secret", null);
        if (encKey == null || encSecret == null) throw new IllegalStateException("API credentials are not configured");
        String apiKey = decrypt(environment, encKey);
        String apiSecret = decrypt(environment, encSecret);
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String signature = sign(apiSecret, verb + timestamp + path + qs + payload);
        URL url = new URL(baseUrl(environment) + path + qs);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod(verb);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "DeltaBaseAlerts-Android");
        connection.setRequestProperty("api-key", apiKey);
        connection.setRequestProperty("timestamp", timestamp);
        connection.setRequestProperty("signature", signature);
        if (!verb.equals("GET")) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = connection.getOutputStream()) { os.write(bytes); }
        }
        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 400 ? connection.getInputStream() : connection.getErrorStream();
        StringBuilder response = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) response.append(line);
            }
        }
        connection.disconnect();
        String result = response.toString();
        if (code < 200 || code >= 300) throw new IllegalStateException("Delta API HTTP " + code + ": " + result);
        JSONObject parsed = new JSONObject(result);
        if (!parsed.optBoolean("success", false)) throw new IllegalStateException("Delta API rejected request: " + result);
        return result;
    }


    /** Public market catalogue request. Product metadata is public and must not depend on trading credentials. */
    public static String requestPublic(String environment, String path) throws Exception {
        validateEnvironment(environment);
        if (path == null || !path.equals("/v2/products"))
            throw new IllegalArgumentException("Only the public products catalogue is allowed");
        String endpoint = baseUrl(environment) + path;
        Exception last = null;
        long started = System.currentTimeMillis();
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection)new URL(endpoint).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(12000);
                connection.setUseCaches(false);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("User-Agent", "DeltaBaseAlerts-Android/1.1.2");
                int code = connection.getResponseCode();
                InputStream stream = code >= 200 && code < 400 ? connection.getInputStream() : connection.getErrorStream();
                StringBuilder response = new StringBuilder();
                if (stream != null) {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) response.append(line);
                    }
                }
                String result = response.toString();
                if (code < 200 || code >= 300)
                    throw new IllegalStateException("Demo catalogue HTTP " + code + " from " + endpoint + " (attempt " + attempt + "/3): " + result);
                JSONObject parsed = new JSONObject(result);
                if (!parsed.optBoolean("success", false))
                    throw new IllegalStateException("Demo catalogue API success=false from " + endpoint + ": " + result);
                if (!(parsed.opt("result") instanceof org.json.JSONArray))
                    throw new IllegalStateException("Demo catalogue response has no result array from " + endpoint + ": " + result);
                return result;
            } catch (Exception e) {
                last = e;
                if (attempt < 3) {
                    try { Thread.sleep(attempt * 1500L); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        throw new IllegalStateException("Demo catalogue failed after 3 attempts in " +
                (System.currentTimeMillis() - started) + "ms: " +
                (last == null ? "unknown network error" : last.getMessage()), last);
    }

    public static void requestPublicAsync(String environment, String path, Callback callback) {
        PUBLIC_IO.execute(() -> {
            try {
                String result = requestPublic(environment, path);
                if (callback != null) callback.onResult(result, null);
            } catch (Exception e) {
                if (callback != null) callback.onResult(null, e.getMessage());
            }
        });
    }

    public static void requestAsync(Context context, String environment, String method,
                                    String path, String query, String body, Callback callback) {
        IO.execute(() -> {
            try {
                String result = request(context.getApplicationContext(), environment, method, path, query, body);
                if (callback != null) callback.onResult(result, null);
            } catch (Exception e) {
                if (callback != null) callback.onResult(null, e.getMessage());
            }
        });
    }
}
