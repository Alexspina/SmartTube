package com.alexspina.ambratube.parental;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/**
 * Persistent storage for AmbraTube Parental Control policy, hashed parent PIN,
 * daily watch-time counters, temporary unlock window, and remote sync URL.
 */
public class ParentalConfigData {
    private static final String PREFS_NAME = "ambratube_parental_prefs";
    private static final String KEY_POLICY_JSON = "policy_json";
    private static final String KEY_PIN_HASH = "pin_hash";
    private static final String KEY_PIN_SALT = "pin_salt";
    private static final String KEY_WATCHED_SECONDS_TODAY = "watched_seconds_today";
    private static final String KEY_WATCHED_DATE = "watched_date";
    private static final String KEY_BONUS_MINUTES_TODAY = "bonus_minutes_today";
    private static final String KEY_TEMP_UNLOCK_UNTIL_MS = "temp_unlock_until_ms";
    private static final String KEY_REMOTE_URL = "remote_config_url";
    private static final String KEY_AUTO_SYNC = "auto_sync_startup";

    @SuppressLint("StaticFieldLeak")
    private static ParentalConfigData sInstance;

    private final SharedPreferences mPrefs;
    private ParentalPolicy mPolicy;

    private ParentalConfigData(Context context) {
        this(context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
    }

    ParentalConfigData(SharedPreferences prefs) {
        mPrefs = prefs;
        loadPolicy();
    }

    static ParentalConfigData createForTest(SharedPreferences prefs) {
        return new ParentalConfigData(prefs);
    }

    public static synchronized ParentalConfigData instance(Context context) {
        if (sInstance == null) {
            sInstance = new ParentalConfigData(context);
        }
        return sInstance;
    }

    public synchronized ParentalPolicy getPolicy() {
        return mPolicy.copy();
    }

    public synchronized void setPolicy(ParentalPolicy policy) {
        mPolicy = policy != null ? policy.copy() : new ParentalPolicy();
        mPrefs.edit().putString(KEY_POLICY_JSON, ParentalPolicyJson.toJson(mPolicy)).apply();
    }

    private void loadPolicy() {
        String json = mPrefs.getString(KEY_POLICY_JSON, null);
        if (json == null || json.trim().isEmpty()) {
            mPolicy = new ParentalPolicy();
            return;
        }
        try {
            mPolicy = ParentalPolicyJson.fromJson(json);
        } catch (IllegalArgumentException e) {
            mPolicy = new ParentalPolicy();
        }
    }

    // ---- Parent PIN (SHA-256 + 16-byte random salt, never exported) ----

    public synchronized boolean hasPin() {
        String hash = mPrefs.getString(KEY_PIN_HASH, null);
        return hash != null && !hash.isEmpty();
    }

    public synchronized void setPin(String rawPin) {
        if (rawPin == null || rawPin.trim().isEmpty()) {
            clearPin();
            return;
        }
        byte[] saltBytes = new byte[16];
        new SecureRandom().nextBytes(saltBytes);
        String saltHex = toHex(saltBytes);
        String hashHex = sha256Hex(saltHex + ":" + rawPin.trim());
        mPrefs.edit()
                .putString(KEY_PIN_SALT, saltHex)
                .putString(KEY_PIN_HASH, hashHex)
                .apply();
    }

    public synchronized void clearPin() {
        mPrefs.edit()
                .remove(KEY_PIN_SALT)
                .remove(KEY_PIN_HASH)
                .apply();
    }

    public synchronized boolean verifyPin(String candidate) {
        if (!hasPin()) {
            return true;
        }
        if (candidate == null) {
            return false;
        }
        String saltHex = mPrefs.getString(KEY_PIN_SALT, "");
        String expectedHash = mPrefs.getString(KEY_PIN_HASH, "");
        String actualHash = sha256Hex(saltHex + ":" + candidate.trim());
        return constantTimeEquals(expectedHash, actualHash);
    }

    // ---- Daily Watch Time & Temporary Unlock ----

    public synchronized void ensureDateCurrent(Calendar now) {
        String today = formatDate(now);
        String storedDate = mPrefs.getString(KEY_WATCHED_DATE, null);
        if (!today.equals(storedDate)) {
            mPrefs.edit()
                    .putString(KEY_WATCHED_DATE, today)
                    .putInt(KEY_WATCHED_SECONDS_TODAY, 0)
                    .putInt(KEY_BONUS_MINUTES_TODAY, 0)
                    .apply();
        }
    }

    public synchronized int getWatchedSecondsToday(Calendar now) {
        ensureDateCurrent(now);
        return Math.max(0, mPrefs.getInt(KEY_WATCHED_SECONDS_TODAY, 0));
    }

    public synchronized int getBonusMinutesToday(Calendar now) {
        ensureDateCurrent(now);
        return Math.max(0, mPrefs.getInt(KEY_BONUS_MINUTES_TODAY, 0));
    }

    public synchronized void addWatchedSeconds(int deltaSeconds, Calendar now) {
        if (deltaSeconds <= 0) {
            return;
        }
        ensureDateCurrent(now);
        int current = Math.max(0, mPrefs.getInt(KEY_WATCHED_SECONDS_TODAY, 0));
        mPrefs.edit().putInt(KEY_WATCHED_SECONDS_TODAY, current + deltaSeconds).apply();
    }

    public synchronized void addBonusMinutes(int extraMinutes, Calendar now) {
        if (extraMinutes <= 0) {
            return;
        }
        ensureDateCurrent(now);
        int currentBonus = Math.max(0, mPrefs.getInt(KEY_BONUS_MINUTES_TODAY, 0));
        long unlockUntil = now.getTimeInMillis() + extraMinutes * 60_000L;
        mPrefs.edit()
                .putInt(KEY_BONUS_MINUTES_TODAY, currentBonus + extraMinutes)
                .putLong(KEY_TEMP_UNLOCK_UNTIL_MS, unlockUntil)
                .apply();
    }

    public synchronized void resetWatchTimeToday(Calendar now) {
        String today = formatDate(now);
        mPrefs.edit()
                .putString(KEY_WATCHED_DATE, today)
                .putInt(KEY_WATCHED_SECONDS_TODAY, 0)
                .putInt(KEY_BONUS_MINUTES_TODAY, 0)
                .remove(KEY_TEMP_UNLOCK_UNTIL_MS)
                .apply();
    }

    public synchronized long getTempUnlockUntilMs() {
        return mPrefs.getLong(KEY_TEMP_UNLOCK_UNTIL_MS, 0L);
    }

    /**
     * @return remaining seconds today, or {@code -1} if daily limit is disabled.
     */
    public synchronized int getRemainingSecondsToday(Calendar now) {
        if (mPolicy.dailyLimitMinutes <= 0) {
            return -1;
        }
        ensureDateCurrent(now);
        int totalAllowed = (mPolicy.dailyLimitMinutes + getBonusMinutesToday(now)) * 60;
        int watched = getWatchedSecondsToday(now);
        return Math.max(0, totalAllowed - watched);
    }

    // ---- Remote Sync Settings ----

    public synchronized String getRemoteConfigUrl() {
        return mPrefs.getString(KEY_REMOTE_URL, "");
    }

    public synchronized void setRemoteConfigUrl(String url) {
        mPrefs.edit().putString(KEY_REMOTE_URL, url != null ? url.trim() : "").apply();
    }

    public synchronized boolean isAutoSyncOnStartup() {
        return mPrefs.getBoolean(KEY_AUTO_SYNC, false);
    }

    public synchronized void setAutoSyncOnStartup(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_AUTO_SYNC, enabled).apply();
    }

    private static String formatDate(Calendar cal) {
        Calendar c = cal != null ? cal : Calendar.getInstance();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(c.getTimeZone());
        return fmt.format(c.getTime());
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(Charset.forName("UTF-8")));
            return toHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }
}
