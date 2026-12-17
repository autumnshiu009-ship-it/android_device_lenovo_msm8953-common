package org.p8.location.network;

import android.annotation.Nullable;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, dependency-free Wi-Fi positioning client using Apple China WLOC
 * (gs-loc-cn.apple.com, hosted on Alibaba/Amap CN CDN) with global Apple WLOC
 * and BigDataCloud IP geolocation fallback.
 */
final class AppleWlocClient {
    private static final String TAG = "P8NetworkLocation";
    private static final String WLOC_CN_URL = "https://gs-loc-cn.apple.com/clls/wloc";
    private static final String WLOC_GLOBAL_URL = "https://gs-loc.apple.com/clls/wloc";
    private static final String IP_FALLBACK_URL =
            "https://api.bigdatacloud.net/data/reverse-geocode-client?localityLanguage=zh";
    private static final String WLOC_USER_AGENT =
            "locationd/2890.16.16 CFNetwork/1474 Darwin/23.0.0";

    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final long AP_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final long NEGATIVE_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long IP_CACHE_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final int MAX_QUERY_BSSIDS = 16;

    static final class ObservedAp {
        final String bssid;
        final int rssi;

        ObservedAp(String bssid, int rssi) {
            this.bssid = bssid;
            this.rssi = rssi;
        }
    }

    static final class FixResult {
        final double latitude;
        final double longitude;
        final float accuracyMeters;
        final String source;

        FixResult(double latitude, double longitude, float accuracyMeters, String source) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.accuracyMeters = accuracyMeters;
            this.source = source;
        }
    }

    private static final class CachedAp {
        final boolean valid;
        final double lat;
        final double lon;
        final float accMeters;
        final long expiresAtMs;

        CachedAp(boolean valid, double lat, double lon, float accMeters, long expiresAtMs) {
            this.valid = valid;
            this.lat = lat;
            this.lon = lon;
            this.accMeters = accMeters;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class WlocQueryResult {
        final boolean reachable;
        final Map<String, CachedAp> entries;

        WlocQueryResult(boolean reachable, Map<String, CachedAp> entries) {
            this.reachable = reachable;
            this.entries = entries;
        }
    }

    private final ConcurrentHashMap<String, CachedAp> mApCache = new ConcurrentHashMap<>();
    private volatile FixResult mCachedIpFix;
    private volatile long mCachedIpExpiresAtMs;

    @Nullable
    FixResult locate(List<ObservedAp> observedAps) {
        long now = System.currentTimeMillis();
        List<ObservedAp> uniqueAps = deduplicateAndSort(observedAps);

        if (!uniqueAps.isEmpty()) {
            List<String> uncached = new ArrayList<>();
            for (ObservedAp ap : uniqueAps) {
                CachedAp cached = mApCache.get(ap.bssid);
                if (cached == null || cached.expiresAtMs <= now) {
                    uncached.add(ap.bssid);
                }
            }

            if (!uncached.isEmpty()) {
                queryAndCache(uncached, now);
            }

            FixResult wifiFix = computeWeightedFix(uniqueAps, now);
            if (wifiFix != null) {
                return wifiFix;
            }
        }

        return queryIpFallback(now);
    }

    private void queryAndCache(List<String> bssids, long now) {
        if (mApCache.size() > MAX_CACHE_ENTRIES) {
            pruneCache(now);
        }

        WlocQueryResult cnResult = queryWlocEndpoint(WLOC_CN_URL, bssids, now);
        boolean reachable = cnResult.reachable;
        Map<String, CachedAp> results = cnResult.entries;
        if (results.isEmpty()) {
            WlocQueryResult globalResult = queryWlocEndpoint(WLOC_GLOBAL_URL, bssids, now);
            reachable |= globalResult.reachable;
            if (!globalResult.entries.isEmpty()) {
                results = globalResult.entries;
            }
        }

        int foundValid = 0;
        for (Map.Entry<String, CachedAp> entry : results.entrySet()) {
            mApCache.put(entry.getKey(), entry.getValue());
            if (entry.getValue().valid) {
                foundValid++;
            }
        }
        // Only negative-cache missing BSSIDs when at least one endpoint actually responded HTTP 200;
        // transient offline/DNS/timeout errors must not lock out nearby APs for 30 minutes.
        if (reachable) {
            for (String mac : bssids) {
                if (!results.containsKey(mac)) {
                    mApCache.put(mac, new CachedAp(false, 0, 0, 0, now + NEGATIVE_CACHE_TTL_MS));
                }
            }
        }
        Log.d(TAG, "WLOC queried " + bssids.size() + " BSSIDs -> " + foundValid
                + " located (reachable=" + reachable + ")");
    }

    private WlocQueryResult queryWlocEndpoint(
            String endpointUrl, List<String> bssids, long now) {
        ConcurrentHashMap<String, CachedAp> out = new ConcurrentHashMap<>();
        boolean reachable = false;
        HttpURLConnection conn = null;
        try {
            byte[] payload = buildWlocRequest(bssids);
            conn = (HttpURLConnection) new URL(endpointUrl).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", WLOC_USER_AGENT);
            conn.setFixedLengthStreamingMode(payload.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "WLOC " + endpointUrl + " HTTP " + code);
                return new WlocQueryResult(false, out);
            }
            reachable = true;

            byte[] resp = readAllBytes(conn.getInputStream(), 131072);
            if (resp.length <= 10) {
                return new WlocQueryResult(true, out);
            }
            parseWlocResponse(resp, 10, resp.length, now, out);
        } catch (IOException e) {
            Log.w(TAG, "WLOC request failed (" + endpointUrl + "): " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return new WlocQueryResult(reachable, out);
    }

    @Nullable
    private FixResult computeWeightedFix(List<ObservedAp> observedAps, long now) {
        List<double[]> candidates = new ArrayList<>(); // {lat, lon, acc, rssi}
        for (ObservedAp ap : observedAps) {
            CachedAp c = mApCache.get(ap.bssid);
            if (c != null && c.valid && c.expiresAtMs > now) {
                candidates.add(new double[] {c.lat, c.lon, c.accMeters, ap.rssi});
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }

        // Outlier rejection if we have >= 3 APs (guards against moved routers).
        List<double[]> filtered = candidates;
        if (candidates.size() >= 3) {
            List<Double> lats = new ArrayList<>(candidates.size());
            List<Double> lons = new ArrayList<>(candidates.size());
            for (double[] c : candidates) {
                lats.add(c[0]);
                lons.add(c[1]);
            }
            Collections.sort(lats);
            Collections.sort(lons);
            double medLat = lats.get(lats.size() / 2);
            double medLon = lons.get(lons.size() / 2);
            List<double[]> inliers = new ArrayList<>();
            for (double[] c : candidates) {
                if (approxDistanceMeters(medLat, medLon, c[0], c[1]) <= 600.0) {
                    inliers.add(c);
                }
            }
            if (!inliers.isEmpty()) {
                filtered = inliers;
            }
        }

        double sumW = 0.0;
        double sumLat = 0.0;
        double sumLon = 0.0;
        double sumAccW = 0.0;
        for (double[] c : filtered) {
            double acc = Math.max(15.0, Math.min(500.0, c[2]));
            double rssi = Math.max(-100.0, Math.min(-30.0, c[3]));
            double signalWeight = Math.pow(10.0, (rssi + 100.0) / 25.0);
            double w = signalWeight / (acc * acc);
            sumW += w;
            sumLat += c[0] * w;
            sumLon += c[1] * w;
            sumAccW += acc * w;
        }
        if (sumW <= 0.0) {
            return null;
        }
        double lat = sumLat / sumW;
        double lon = sumLon / sumW;
        float acc = (float) Math.max(15.0, Math.min(500.0, sumAccW / sumW));
        return new FixResult(lat, lon, acc, "wloc-cn(" + filtered.size() + "ap)");
    }

    @Nullable
    private FixResult queryIpFallback(long now) {
        FixResult cached = mCachedIpFix;
        if (cached != null && mCachedIpExpiresAtMs > now) {
            return cached;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(IP_FALLBACK_URL).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "P8NetworkLocation/1.0");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            byte[] data = readAllBytes(conn.getInputStream(), 32768);
            JSONObject obj = new JSONObject(new String(data, StandardCharsets.UTF_8));
            double lat = obj.optDouble("latitude", Double.NaN);
            double lon = obj.optDouble("longitude", Double.NaN);
            if (!Double.isNaN(lat) && !Double.isNaN(lon)
                    && Math.abs(lat) <= 90.0 && Math.abs(lon) <= 180.0
                    && (Math.abs(lat) > 0.001 || Math.abs(lon) > 0.001)) {
                FixResult fix = new FixResult(lat, lon, 3000.0f, "ip-geo");
                mCachedIpFix = fix;
                mCachedIpExpiresAtMs = now + IP_CACHE_TTL_MS;
                Log.d(TAG, "IP fallback fix acquired (acc=3000m)");
                return fix;
            }
        } catch (Exception e) {
            Log.w(TAG, "IP fallback failed: " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private void pruneCache(long now) {
        for (Map.Entry<String, CachedAp> entry : mApCache.entrySet()) {
            if (entry.getValue().expiresAtMs <= now) {
                mApCache.remove(entry.getKey());
            }
        }
        if (mApCache.size() > MAX_CACHE_ENTRIES) {
            mApCache.clear();
        }
    }

    private static List<ObservedAp> deduplicateAndSort(List<ObservedAp> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        ConcurrentHashMap<String, Integer> bestRssi = new ConcurrentHashMap<>();
        for (ObservedAp ap : raw) {
            String norm = normalizeBssid(ap.bssid);
            if (norm == null) {
                continue;
            }
            Integer prev = bestRssi.get(norm);
            if (prev == null || ap.rssi > prev) {
                bestRssi.put(norm, ap.rssi);
            }
        }
        List<ObservedAp> list = new ArrayList<>(bestRssi.size());
        for (Map.Entry<String, Integer> e : bestRssi.entrySet()) {
            list.add(new ObservedAp(e.getKey(), e.getValue()));
        }
        list.sort((a, b) -> Integer.compare(b.rssi, a.rssi));
        if (list.size() > MAX_QUERY_BSSIDS) {
            return list.subList(0, MAX_QUERY_BSSIDS);
        }
        return list;
    }

    /**
     * Normalizes a MAC address (including Apple CN's zero-stripped form like "40:31:3c:1d:44:a")
     * into canonical lowercase "40:31:3c:1d:44:0a", rejecting invalid/placeholder MACs.
     */
    @Nullable
    static String normalizeBssid(@Nullable String bssid) {
        if (bssid == null) {
            return null;
        }
        String[] parts = bssid.trim().toLowerCase(Locale.US).split(":");
        if (parts.length != 6) {
            return null;
        }
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 6; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 2) {
                return null;
            }
            for (int j = 0; j < p.length(); j++) {
                char ch = p.charAt(j);
                if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'))) {
                    return null;
                }
            }
            if (i > 0) {
                sb.append(':');
            }
            if (p.length() == 1) {
                sb.append('0');
            }
            sb.append(p);
        }
        String norm = sb.toString();
        if ("00:00:00:00:00:00".equals(norm) || "02:00:00:00:00:00".equals(norm)
                || "ff:ff:ff:ff:ff:ff".equals(norm)) {
            return null;
        }
        return norm;
    }

    private static byte[] buildWlocRequest(List<String> bssids) throws IOException {
        ByteArrayOutputStream pb = new ByteArrayOutputStream();
        for (String bssid : bssids) {
            byte[] macBytes = bssid.getBytes(StandardCharsets.US_ASCII);
            ByteArrayOutputStream dev = new ByteArrayOutputStream();
            writePbBytes(dev, 1, macBytes);
            writePbBytes(pb, 2, dev.toByteArray());
        }
        writePbVarint(pb, 3, 0);
        writePbVarint(pb, 4, 1); // return concise result set
        byte[] body = pb.toByteArray();

        ByteArrayOutputStream out = new ByteArrayOutputStream(64 + body.length);
        out.write(0x00);
        out.write(0x01);
        writeBe16String(out, "en_US");
        writeBe16String(out, "com.apple.locationd");
        writeBe16String(out, "17.0.0.21A329");
        out.write(new byte[] {0x00, 0x00, 0x00, 0x01, 0x00, 0x00});
        out.write((body.length >> 8) & 0xFF);
        out.write(body.length & 0xFF);
        out.write(body);
        return out.toByteArray();
    }

    private static void writeBe16String(ByteArrayOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.write(b);
    }

    private static void writePbVarint(ByteArrayOutputStream out, int fieldNum, long value) {
        writeRawVarint(out, ((long) fieldNum << 3) | 0L);
        writeRawVarint(out, value);
    }

    private static void writePbBytes(ByteArrayOutputStream out, int fieldNum, byte[] data)
            throws IOException {
        writeRawVarint(out, ((long) fieldNum << 3) | 2L);
        writeRawVarint(out, data.length);
        out.write(data);
    }

    private static void writeRawVarint(ByteArrayOutputStream out, long v) {
        long val = v;
        while ((val & ~0x7FL) != 0L) {
            out.write((int) ((val & 0x7FL) | 0x80L));
            val >>>= 7;
        }
        out.write((int) val);
    }

    private static void parseWlocResponse(
            byte[] buf, int start, int end, long now, Map<String, CachedAp> out) {
        int pos = start;
        while (pos < end) {
            long tag = readVarint(buf, pos, end);
            if (tag < 0) {
                break;
            }
            pos = skipVarint(buf, pos, end);
            int fieldNum = (int) (tag >>> 3);
            int wireType = (int) (tag & 7L);
            if (wireType == 0) {
                pos = skipVarint(buf, pos, end);
            } else if (wireType == 2) {
                long len = readVarint(buf, pos, end);
                if (len < 0) {
                    break;
                }
                pos = skipVarint(buf, pos, end);
                int subEnd = (int) Math.min(end, pos + len);
                if (fieldNum == 2 && subEnd > pos) {
                    parseWifiDevice(buf, pos, subEnd, now, out);
                }
                pos = subEnd;
            } else if (wireType == 5) {
                pos += 4;
            } else if (wireType == 1) {
                pos += 8;
            } else {
                break;
            }
        }
    }

    private static void parseWifiDevice(
            byte[] buf, int start, int end, long now, Map<String, CachedAp> out) {
        String bssid = null;
        int locStart = -1;
        int locEnd = -1;
        int pos = start;
        while (pos < end) {
            long tag = readVarint(buf, pos, end);
            if (tag < 0) {
                break;
            }
            pos = skipVarint(buf, pos, end);
            int fieldNum = (int) (tag >>> 3);
            int wireType = (int) (tag & 7L);
            if (wireType == 0) {
                pos = skipVarint(buf, pos, end);
            } else if (wireType == 2) {
                long len = readVarint(buf, pos, end);
                if (len < 0) {
                    break;
                }
                pos = skipVarint(buf, pos, end);
                int subEnd = (int) Math.min(end, pos + len);
                if (fieldNum == 1) {
                    bssid = normalizeBssid(
                            new String(buf, pos, subEnd - pos, StandardCharsets.US_ASCII));
                } else if (fieldNum == 2) {
                    locStart = pos;
                    locEnd = subEnd;
                }
                pos = subEnd;
            } else if (wireType == 5) {
                pos += 4;
            } else if (wireType == 1) {
                pos += 8;
            } else {
                break;
            }
        }
        if (bssid == null || locStart < 0) {
            return;
        }

        long rawLat = Long.MIN_VALUE;
        long rawLon = Long.MIN_VALUE;
        long rawAcc = -1;
        pos = locStart;
        while (pos < locEnd) {
            long tag = readVarint(buf, pos, locEnd);
            if (tag < 0) {
                break;
            }
            pos = skipVarint(buf, pos, locEnd);
            int fieldNum = (int) (tag >>> 3);
            int wireType = (int) (tag & 7L);
            if (wireType == 0) {
                long v = readVarint(buf, pos, locEnd);
                pos = skipVarint(buf, pos, locEnd);
                if (fieldNum == 1) {
                    rawLat = v;
                } else if (fieldNum == 2) {
                    rawLon = v;
                } else if (fieldNum == 3) {
                    rawAcc = v;
                }
            } else if (wireType == 2) {
                long len = readVarint(buf, pos, locEnd);
                if (len < 0) {
                    break;
                }
                pos = (int) Math.min(locEnd, skipVarint(buf, pos, locEnd) + len);
            } else if (wireType == 5) {
                pos += 4;
            } else if (wireType == 1) {
                pos += 8;
            } else {
                break;
            }
        }

        if (rawLat == Long.MIN_VALUE || rawLon == Long.MIN_VALUE) {
            return;
        }
        double lat = rawLat / 1e8;
        double lon = rawLon / 1e8;
        boolean valid = (rawLat != -18000000000L)
                && lat >= -90.0 && lat <= 90.0
                && lon >= -180.0 && lon <= 180.0
                && (Math.abs(lat) > 0.001 || Math.abs(lon) > 0.001)
                && rawAcc >= 0 && rawAcc <= 2000;
        if (valid) {
            float acc = rawAcc > 0 ? (float) rawAcc : 50.0f;
            out.put(bssid, new CachedAp(true, lat, lon, acc, now + AP_CACHE_TTL_MS));
        } else {
            out.put(bssid, new CachedAp(false, 0, 0, 0, now + NEGATIVE_CACHE_TTL_MS));
        }
    }

    private static long readVarint(byte[] buf, int pos, int end) {
        long result = 0;
        int shift = 0;
        while (pos < end && shift < 64) {
            int b = buf[pos++] & 0xFF;
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        return -1;
    }

    private static int skipVarint(byte[] buf, int pos, int end) {
        int shift = 0;
        while (pos < end && shift < 64) {
            int b = buf[pos++] & 0xFF;
            if ((b & 0x80) == 0) {
                return pos;
            }
            shift += 7;
        }
        return end;
    }

    private static double approxDistanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) * 0.5));
        return Math.hypot(dLat, dLon) * 6371000.0;
    }

    static byte[] readAllBytes(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            if (total + n > maxBytes) {
                out.write(buf, 0, maxBytes - total);
                break;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }
}
