package com.alexspina.ambratube.parental;

import android.content.SharedPreferences;

import com.alexspina.ambratube.parental.ParentalFilterEngine.BlockReason;
import com.alexspina.ambratube.parental.ParentalFilterEngine.Decision;
import com.alexspina.ambratube.parental.ParentalFilterEngine.VideoSnapshot;
import com.alexspina.ambratube.parental.ParentalPolicy.Profile;

import org.junit.Before;
import org.junit.Test;

import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ParentalFilterEngineTest {
    private ParentalConfigData mConfig;

    @Before
    public void setUp() {
        mConfig = ParentalConfigData.createForTest(new InMemorySharedPreferences());
        mConfig.clearPin();
        mConfig.setPolicy(new ParentalPolicy());
        mConfig.resetWatchTimeToday(calendarAt(2026, Calendar.DECEMBER, 1, 14, 0));
    }

    @Test
    public void testProfileOffAllowsEverything() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.OFF);
        policy.dailyLimitMinutes = 1;

        VideoSnapshot shorts = new VideoSnapshot("nsfw skibidi", "UCbad", "BadChannel", true, true, false, false);
        Decision d = ParentalFilterEngine.evaluatePlayback(policy, shorts, 9999, 0, 0L, calendarAt(2026, Calendar.DECEMBER, 1, 23, 0));
        assertTrue(d.allowed);
        assertTrue(ParentalFilterEngine.evaluateSearch(policy, "nsfw").allowed);
    }

    @Test
    public void testKidsProfileBlocksShortsLiveAndKeywords() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.KIDS);
        policy.addBlockedKeyword("minecraft horror");

        VideoSnapshot shorts = new VideoSnapshot("Cartoons", "UC1", "KidsTV", true, false, false, false);
        assertEquals(BlockReason.SHORTS_BLOCKED, ParentalFilterEngine.evaluateVideo(policy, shorts).reason);

        VideoSnapshot live = new VideoSnapshot("Cartoons Live", "UC1", "KidsTV", false, true, false, false);
        assertEquals(BlockReason.LIVE_BLOCKED, ParentalFilterEngine.evaluateVideo(policy, live).reason);

        VideoSnapshot customKw = new VideoSnapshot("Playing Minecraft Horror Map", "UC1", "Gamer", false, false, false, false);
        assertEquals(BlockReason.KEYWORD_BLOCKED, ParentalFilterEngine.evaluateVideo(policy, customKw).reason);

        VideoSnapshot presetKw = new VideoSnapshot("Funny Skibidi compilation", "UC2", "Meme", false, false, false, false);
        assertEquals(BlockReason.KEYWORD_BLOCKED, ParentalFilterEngine.evaluateVideo(policy, presetKw).reason);

        // Benign title should not false-match short tokens like "xxx"
        VideoSnapshot safe = new VideoSnapshot("Learn Mathematics & Science for Kids", "UC3", "EduChannel", false, false, false, false);
        assertTrue(ParentalFilterEngine.evaluateVideo(policy, safe).allowed);
    }

    @Test
    public void testWhitelistProfileByIdAndName() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.WHITELIST);
        policy.blockShorts = false;
        policy.addApprovedChannel("UC_PEPPA_123", "Peppa Pig Official");
        policy.addApprovedChannel(null, "Rai Yoyo");

        VideoSnapshot byId = new VideoSnapshot("Episode 1", "UC_PEPPA_123", "Some Localized Name", false, false, false, false);
        assertTrue(ParentalFilterEngine.evaluateVideo(policy, byId).allowed);

        VideoSnapshot byNameCaseInsensitive = new VideoSnapshot("La Pimpa", null, "rai yoyo", false, false, false, false);
        assertTrue(ParentalFilterEngine.evaluateVideo(policy, byNameCaseInsensitive).allowed);

        VideoSnapshot unapproved = new VideoSnapshot("Random Video", "UC_UNKNOWN", "Random Creator", false, false, false, false);
        assertEquals(BlockReason.NOT_IN_WHITELIST, ParentalFilterEngine.evaluateVideo(policy, unapproved).reason);
    }

    @Test
    public void testBlockedChannelOverridesNormalVideos() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.TEEN);
        policy.addBlockedChannel("UC_TOXIC", "Toxic Channel");

        VideoSnapshot blocked = new VideoSnapshot("Normal looking title", "UC_TOXIC", "Toxic Channel", false, false, false, false);
        assertEquals(BlockReason.CHANNEL_BLOCKED, ParentalFilterEngine.evaluateVideo(policy, blocked).reason);
    }

    @Test
    public void testSearchDisableAndKeywordBlock() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.TEEN);
        policy.addBlockedKeyword("slenderman");

        assertEquals(BlockReason.SEARCH_KEYWORD_BLOCKED, ParentalFilterEngine.evaluateSearch(policy, "scary Slenderman video").reason);
        assertTrue(ParentalFilterEngine.evaluateSearch(policy, "documentario spazio").allowed);

        policy.disableSearch = true;
        assertEquals(BlockReason.SEARCH_DISABLED, ParentalFilterEngine.evaluateSearch(policy, "documentario spazio").reason);
    }

    @Test
    public void testDailyLimitMidnightResetAndTimeWindow() {
        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.KIDS);
        policy.dailyLimitMinutes = 30;
        policy.allowedStartHour = 8;
        policy.allowedEndHour = 21;

        Calendar day1At10 = calendarAt(2026, Calendar.DECEMBER, 1, 10, 0);
        Calendar day1At22 = calendarAt(2026, Calendar.DECEMBER, 1, 22, 0);
        Calendar day2At10 = calendarAt(2026, Calendar.DECEMBER, 2, 10, 0);

        mConfig.setPolicy(policy);
        mConfig.resetWatchTimeToday(day1At10);
        mConfig.addWatchedSeconds(29 * 60, day1At10);
        assertEquals(60, mConfig.getRemainingSecondsToday(day1At10));
        assertTrue(ParentalFilterEngine.evaluateTime(policy, mConfig.getWatchedSecondsToday(day1At10), 0, 0L, day1At10).allowed);

        mConfig.addWatchedSeconds(60, day1At10);
        assertEquals(0, mConfig.getRemainingSecondsToday(day1At10));
        assertEquals(BlockReason.TIME_LIMIT,
                ParentalFilterEngine.evaluateTime(policy, mConfig.getWatchedSecondsToday(day1At10), 0, 0L, day1At10).reason);

        // +15m bonus unlocks both daily limit and temporary window
        mConfig.addBonusMinutes(15, day1At10);
        assertTrue(ParentalFilterEngine.evaluateTime(
                policy,
                mConfig.getWatchedSecondsToday(day1At10),
                mConfig.getBonusMinutesToday(day1At10),
                mConfig.getTempUnlockUntilMs(),
                day1At10
        ).allowed);

        // Outside allowed hours (22:00 when window is 08..21)
        assertEquals(BlockReason.TIME_WINDOW,
                ParentalFilterEngine.evaluateTime(policy, 0, 0, 0L, day1At22).reason);

        // Midnight date change resets watched time & bonus
        assertEquals(0, mConfig.getWatchedSecondsToday(day2At10));
        assertEquals(0, mConfig.getBonusMinutesToday(day2At10));
        assertEquals(30 * 60, mConfig.getRemainingSecondsToday(day2At10));

        // Wrap-around window test (22..06)
        assertTrue(ParentalFilterEngine.isHourWithinWindow(23, 22, 6));
        assertTrue(ParentalFilterEngine.isHourWithinWindow(5, 22, 6));
        assertFalse(ParentalFilterEngine.isHourWithinWindow(12, 22, 6));
    }

    @Test
    public void testPinHashingAndVerification() {
        assertFalse(mConfig.hasPin());
        assertTrue(mConfig.verifyPin(null));

        mConfig.setPin("2580");
        assertTrue(mConfig.hasPin());
        assertTrue(mConfig.verifyPin("2580"));
        assertFalse(mConfig.verifyPin("0000"));
        assertFalse(mConfig.verifyPin(null));

        mConfig.clearPin();
        assertFalse(mConfig.hasPin());
    }

    @Test
    public void testJsonRoundTripDoesNotContainPin() {
        mConfig.setPin("9876");

        ParentalPolicy policy = new ParentalPolicy();
        policy.applyProfilePreset(Profile.WHITELIST);
        policy.dailyLimitMinutes = 45;
        policy.allowedStartHour = 9;
        policy.allowedEndHour = 20;
        policy.useDefaultKeywordPresets = false;
        policy.addBlockedKeyword("casino");
        policy.addBlockedKeyword("parola \"con\\virgolette\" e più");
        policy.addApprovedChannel("UC_EDU_1", "Kurzgesagt — Città");
        policy.addBlockedChannel("UC_BAD_1", "SpamTV");

        String json = ParentalPolicyJson.toJson(policy);
        assertFalse(json.contains("9876"));
        assertFalse(json.toLowerCase().contains("pin"));

        ParentalPolicy restored = ParentalPolicyJson.fromJson(json);
        assertEquals(Profile.WHITELIST, restored.profile);
        assertEquals(45, restored.dailyLimitMinutes);
        assertEquals(9, restored.allowedStartHour);
        assertEquals(20, restored.allowedEndHour);
        assertFalse(restored.useDefaultKeywordPresets);
        assertTrue(restored.blockedKeywords.contains("casino"));
        assertTrue(restored.blockedKeywords.contains("parola \"con\\virgolette\" e più"));
        assertTrue(restored.isChannelApproved("UC_EDU_1", null));
        assertTrue(restored.isChannelApproved(null, "Kurzgesagt — Città"));
        assertTrue(restored.isChannelBlocked(null, "SpamTV"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testInvalidJsonThrows() {
        ParentalPolicyJson.fromJson("{not-valid-json");
    }

    private static Calendar calendarAt(int year, int month, int day, int hour, int minute) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Rome"));
        cal.set(year, month, day, hour, minute, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal;
    }

    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> mValues = new HashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new HashMap<>(mValues);
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = mValues.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = mValues.get(key);
            return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = mValues.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = mValues.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object v = mValues.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = mValues.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public boolean contains(String key) {
            return mValues.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new InMemoryEditor();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }

        private final class InMemoryEditor implements Editor {
            private final Map<String, Object> mPending = new HashMap<>();
            private final Set<String> mRemovals = new HashSet<>();
            private boolean mClear = false;

            @Override
            public Editor putString(String key, String value) {
                mPending.put(key, value);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor putStringSet(String key, Set<String> values) {
                mPending.put(key, values != null ? new HashSet<>(values) : null);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor putInt(String key, int value) {
                mPending.put(key, value);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor putLong(String key, long value) {
                mPending.put(key, value);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor putFloat(String key, float value) {
                mPending.put(key, value);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor putBoolean(String key, boolean value) {
                mPending.put(key, value);
                mRemovals.remove(key);
                return this;
            }

            @Override
            public Editor remove(String key) {
                mRemovals.add(key);
                mPending.remove(key);
                return this;
            }

            @Override
            public Editor clear() {
                mClear = true;
                mPending.clear();
                mRemovals.clear();
                return this;
            }

            @Override
            public boolean commit() {
                apply();
                return true;
            }

            @Override
            public void apply() {
                if (mClear) {
                    mValues.clear();
                }
                for (String key : mRemovals) {
                    mValues.remove(key);
                }
                mValues.putAll(mPending);
            }
        }
    }
}
