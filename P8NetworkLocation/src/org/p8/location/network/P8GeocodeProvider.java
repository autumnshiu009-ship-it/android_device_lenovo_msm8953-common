package org.p8.location.network;

import android.annotation.NonNull;
import android.content.Context;
import android.location.Address;
import android.location.provider.ForwardGeocodeRequest;
import android.location.provider.GeocodeProviderBase;
import android.location.provider.ReverseGeocodeRequest;
import android.os.OutcomeReceiver;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class P8GeocodeProvider extends GeocodeProviderBase {
    private static final String TAG = "P8GeocodeProvider";
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final long CACHE_TTL_MS = 60L * 60L * 1000L;
    private static final int MAX_CACHE_ENTRIES = 64;

    private static final class CachedAddress {
        final Address address;
        final long expiresAtMs;

        CachedAddress(Address address, long expiresAtMs) {
            this.address = address;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final ExecutorService mExecutor = createExecutor();

    private static ExecutorService createExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                2, 2, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }
    private final ConcurrentHashMap<String, CachedAddress> mReverseCache =
            new ConcurrentHashMap<>();

    P8GeocodeProvider(@NonNull Context context) {
        super(context, TAG);
    }

    @Override
    public void onReverseGeocode(
            @NonNull ReverseGeocodeRequest request,
            @NonNull OutcomeReceiver<List<Address>, Throwable> callback) {
        mExecutor.execute(() -> {
            try {
                List<Address> results = doReverseGeocode(request);
                callback.onResult(results);
            } catch (Throwable t) {
                Log.w(TAG, "Reverse geocode failed: " + t.getMessage());
                callback.onError(t);
            }
        });
    }

    @Override
    public void onForwardGeocode(
            @NonNull ForwardGeocodeRequest request,
            @NonNull OutcomeReceiver<List<Address>, Throwable> callback) {
        mExecutor.execute(() -> {
            try {
                List<Address> results = doForwardGeocode(request);
                callback.onResult(results);
            } catch (Throwable t) {
                Log.w(TAG, "Forward geocode failed: " + t.getMessage());
                callback.onResult(Collections.emptyList());
            }
        });
    }

    void shutdown() {
        mExecutor.shutdownNow();
    }

    private List<Address> doReverseGeocode(ReverseGeocodeRequest request) throws Exception {
        double lat = request.getLatitude();
        double lon = request.getLongitude();
        Locale locale = request.getLocale();
        String lang = (locale != null && !TextUtils.isEmpty(locale.getLanguage()))
                ? locale.getLanguage()
                : "zh";

        // Quantize to ~550m grid for cache lookup
        String cacheKey = String.format(Locale.US, "%d_%d_%s",
                Math.round(lat * 200.0), Math.round(lon * 200.0), lang);
        long now = System.currentTimeMillis();
        CachedAddress cached = mReverseCache.get(cacheKey);
        if (cached != null && cached.expiresAtMs > now) {
            return Collections.singletonList(cached.address);
        }

        String urlStr = String.format(Locale.US,
                "https://api.bigdatacloud.net/data/reverse-geocode-client"
                        + "?latitude=%.6f&longitude=%.6f&localityLanguage=%s",
                lat, lon, URLEncoder.encode(lang, "UTF-8"));

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "P8NetworkLocation/1.0");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return Collections.emptyList();
            }
            byte[] data = AppleWlocClient.readAllBytes(conn.getInputStream(), 32768);
            JSONObject obj = new JSONObject(new String(data, StandardCharsets.UTF_8));

            Address addr = new Address(locale != null ? locale : Locale.SIMPLIFIED_CHINESE);
            addr.setLatitude(lat);
            addr.setLongitude(lon);

            String countryCode = obj.optString("countryCode", "");
            String countryName = obj.optString("countryName", "");
            String adminArea = obj.optString("principalSubdivision", "");
            String city = obj.optString("city", "");
            String locality = obj.optString("locality", "");
            String postcode = obj.optString("postcode", "");

            if (!TextUtils.isEmpty(countryCode)) {
                addr.setCountryCode(countryCode);
            }
            if (!TextUtils.isEmpty(countryName)) {
                addr.setCountryName(countryName);
            }
            if (!TextUtils.isEmpty(adminArea)) {
                addr.setAdminArea(adminArea);
            }
            // For Chinese addresses, city is e.g. "广州市" and locality is district e.g. "番禺区".
            if (!TextUtils.isEmpty(city)) {
                addr.setLocality(city);
                if (!TextUtils.isEmpty(locality) && !locality.equals(city)) {
                    addr.setSubLocality(locality);
                    addr.setSubAdminArea(locality);
                }
            } else if (!TextUtils.isEmpty(locality)) {
                addr.setLocality(locality);
            }
            if (!TextUtils.isEmpty(postcode)) {
                addr.setPostalCode(postcode);
            }

            StringBuilder line = new StringBuilder();
            if (!TextUtils.isEmpty(adminArea)) {
                line.append(adminArea);
            }
            if (!TextUtils.isEmpty(city) && !city.equals(adminArea)) {
                line.append(city);
            }
            if (!TextUtils.isEmpty(locality) && !locality.equals(city)) {
                line.append(locality);
            }
            if (line.length() == 0 && !TextUtils.isEmpty(countryName)) {
                line.append(countryName);
            }
            if (line.length() > 0) {
                addr.setAddressLine(0, line.toString());
            }

            if (mReverseCache.size() >= MAX_CACHE_ENTRIES) {
                mReverseCache.clear();
            }
            mReverseCache.put(cacheKey, new CachedAddress(addr, now + CACHE_TTL_MS));
            return Collections.singletonList(addr);
        } finally {
            conn.disconnect();
        }
    }

    private List<Address> doForwardGeocode(ForwardGeocodeRequest request) throws Exception {
        String query = request.getLocationName();
        if (TextUtils.isEmpty(query)) {
            return Collections.emptyList();
        }
        Locale locale = request.getLocale();
        String lang = (locale != null && !TextUtils.isEmpty(locale.getLanguage()))
                ? locale.getLanguage()
                : "zh-CN";
        int limit = Math.max(1, Math.min(5, request.getMaxResults()));

        String urlStr = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=" + limit
                + "&q=" + URLEncoder.encode(query, "UTF-8");

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "P8NetworkLocation/1.0 (Android 15)");
            conn.setRequestProperty("Accept-Language", lang);
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return Collections.emptyList();
            }
            byte[] data = AppleWlocClient.readAllBytes(conn.getInputStream(), 32768);
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            List<Address> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                double lat = Double.parseDouble(item.getString("lat"));
                double lon = Double.parseDouble(item.getString("lon"));
                Address addr = new Address(locale != null ? locale : Locale.SIMPLIFIED_CHINESE);
                addr.setLatitude(lat);
                addr.setLongitude(lon);
                String displayName = item.optString("display_name", "");
                if (!TextUtils.isEmpty(displayName)) {
                    addr.setAddressLine(0, displayName);
                }
                out.add(addr);
            }
            return out;
        } finally {
            conn.disconnect();
        }
    }
}
