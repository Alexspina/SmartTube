package com.alexspina.ambratube.parental;

import android.content.Context;

import com.alexspina.ambratube.parental.ParentalPolicy.Profile;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure filtering engine for AmbraTube Parental Control.
 * Evaluates browse cards, playback attempts, search queries, and screen-time limits.
 */
public final class ParentalFilterEngine {
    public enum BlockReason {
        NONE,
        TIME_LIMIT,
        TIME_WINDOW,
        NOT_IN_WHITELIST,
        CHANNEL_BLOCKED,
        SHORTS_BLOCKED,
        LIVE_BLOCKED,
        KEYWORD_BLOCKED,
        SEARCH_DISABLED,
        SEARCH_KEYWORD_BLOCKED
    }

    public static final class Decision {
        public static final Decision ALLOWED = new Decision(true, BlockReason.NONE, null);

        public final boolean allowed;
        public final BlockReason reason;
        public final String detail;

        private Decision(boolean allowed, BlockReason reason, String detail) {
            this.allowed = allowed;
            this.reason = reason;
            this.detail = detail;
        }

        public static Decision block(BlockReason reason, String detail) {
            return new Decision(false, reason, detail);
        }
    }

    public static final class VideoSnapshot {
        public final String title;
        public final String channelId;
        public final String author;
        public final boolean isShorts;
        public final boolean isLive;
        public final boolean isChapter;
        public final boolean isSection;

        public VideoSnapshot(String title, String channelId, String author,
                             boolean isShorts, boolean isLive, boolean isChapter, boolean isSection) {
            this.title = title;
            this.channelId = channelId;
            this.author = author;
            this.isShorts = isShorts;
            this.isLive = isLive;
            this.isChapter = isChapter;
            this.isSection = isSection;
        }

        public static VideoSnapshot from(Video video) {
            if (video == null) {
                return null;
            }
            return new VideoSnapshot(
                    video.getTitle(),
                    video.channelId,
                    video.getAuthor(),
                    video.isShorts,
                    video.isLive,
                    video.isChapter,
                    video.isContinuation() || (!video.hasVideo() && !video.hasChannel())
            );
        }
    }

    public static final List<String> DEFAULT_BLOCKED_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "18+",
            "nsfw",
            "porn",
            "porno",
            "xxx",
            "hentai",
            "onlyfans",
            "gore",
            "creepypasta",
            "jumpscare",
            "skibidi",
            "brainrot",
            "gambling",
            "casino",
            "scommesse",
            "droga",
            "bestemmie",
            "horror estremo",
            "prank estremo"
    ));

    private ParentalFilterEngine() {
    }

    // ---- Pure Evaluation Methods ----

    public static Decision evaluateTime(
            ParentalPolicy policy,
            int watchedSecondsToday,
            int bonusMinutesToday,
            long tempUnlockUntilMs,
            Calendar now
    ) {
        if (policy == null || policy.profile == Profile.OFF) {
            return Decision.ALLOWED;
        }

        Calendar current = now != null ? now : Calendar.getInstance();
        if (tempUnlockUntilMs > 0 && current.getTimeInMillis() < tempUnlockUntilMs) {
            return Decision.ALLOWED;
        }

        if (policy.allowedStartHour >= 0 && policy.allowedEndHour >= 0
                && policy.allowedStartHour != policy.allowedEndHour) {
            int hour = current.get(Calendar.HOUR_OF_DAY);
            if (!isHourWithinWindow(hour, policy.allowedStartHour, policy.allowedEndHour)) {
                return Decision.block(BlockReason.TIME_WINDOW,
                        String.format(Locale.US, "%02d:00-%02d:00", policy.allowedStartHour, policy.allowedEndHour));
            }
        }

        if (policy.dailyLimitMinutes > 0) {
            int totalAllowedSeconds = (policy.dailyLimitMinutes + Math.max(0, bonusMinutesToday)) * 60;
            if (watchedSecondsToday >= totalAllowedSeconds) {
                return Decision.block(BlockReason.TIME_LIMIT, String.valueOf(policy.dailyLimitMinutes));
            }
        }

        return Decision.ALLOWED;
    }

    public static Decision evaluateVideo(ParentalPolicy policy, VideoSnapshot video) {
        if (policy == null || policy.profile == Profile.OFF || video == null || video.isChapter) {
            return Decision.ALLOWED;
        }

        boolean hasChannelMetadata = hasText(video.channelId) || hasText(video.author);

        if (policy.profile == Profile.WHITELIST && !video.isSection) {
            if (hasChannelMetadata && !policy.isChannelApproved(video.channelId, video.author)) {
                return Decision.block(BlockReason.NOT_IN_WHITELIST, video.author != null ? video.author : video.channelId);
            }
        }

        if (hasChannelMetadata && policy.isChannelBlocked(video.channelId, video.author)) {
            return Decision.block(BlockReason.CHANNEL_BLOCKED, video.author != null ? video.author : video.channelId);
        }

        if (policy.blockShorts && video.isShorts) {
            return Decision.block(BlockReason.SHORTS_BLOCKED, null);
        }

        if (policy.blockLive && video.isLive) {
            return Decision.block(BlockReason.LIVE_BLOCKED, null);
        }

        String matchedKeyword = findBlockedKeyword(policy, video.title, video.author);
        if (matchedKeyword != null) {
            return Decision.block(BlockReason.KEYWORD_BLOCKED, matchedKeyword);
        }

        return Decision.ALLOWED;
    }

    public static Decision evaluatePlayback(
            ParentalPolicy policy,
            VideoSnapshot video,
            int watchedSecondsToday,
            int bonusMinutesToday,
            long tempUnlockUntilMs,
            Calendar now
    ) {
        Decision timeDecision = evaluateTime(policy, watchedSecondsToday, bonusMinutesToday, tempUnlockUntilMs, now);
        if (!timeDecision.allowed) {
            return timeDecision;
        }
        return evaluateVideo(policy, video);
    }

    public static Decision evaluateSearch(ParentalPolicy policy, String query) {
        if (policy == null || policy.profile == Profile.OFF) {
            return Decision.ALLOWED;
        }
        if (policy.disableSearch) {
            return Decision.block(BlockReason.SEARCH_DISABLED, null);
        }
        String matchedKeyword = findBlockedKeyword(policy, query);
        if (matchedKeyword != null) {
            return Decision.block(BlockReason.SEARCH_KEYWORD_BLOCKED, matchedKeyword);
        }
        return Decision.ALLOWED;
    }

    public static boolean isHourWithinWindow(int currentHour, int startHour, int endHour) {
        if (startHour < endHour) {
            return currentHour >= startHour && currentHour < endHour;
        }
        // Wrap-around window (e.g., 22 -> 6)
        return currentHour >= startHour || currentHour < endHour;
    }

    public static String findBlockedKeyword(ParentalPolicy policy, String... texts) {
        if (policy == null || texts == null) {
            return null;
        }
        if (policy.useDefaultKeywordPresets) {
            String hit = matchAnyKeyword(DEFAULT_BLOCKED_KEYWORDS, texts);
            if (hit != null) {
                return hit;
            }
        }
        return matchAnyKeyword(policy.blockedKeywords, texts);
    }

    private static String matchAnyKeyword(List<String> keywords, String... texts) {
        if (keywords == null || keywords.isEmpty()) {
            return null;
        }
        for (String rawKeyword : keywords) {
            if (!hasText(rawKeyword)) {
                continue;
            }
            String keyword = rawKeyword.trim().toLowerCase(Locale.ROOT);
            for (String text : texts) {
                if (containsKeyword(text, keyword)) {
                    return rawKeyword.trim();
                }
            }
        }
        return null;
    }

    static boolean containsKeyword(String text, String normalizedLowerKeyword) {
        if (!hasText(text) || !hasText(normalizedLowerKeyword)) {
            return false;
        }
        String lowerText = text.toLowerCase(Locale.ROOT);
        // If keyword contains non-alphanumeric chars (e.g. "18+") or multiple words, use substring match,
        // otherwise require word boundaries so short tokens like "xxx" don't false-match inside larger tokens.
        boolean simpleWord = true;
        for (int i = 0; i < normalizedLowerKeyword.length(); i++) {
            char c = normalizedLowerKeyword.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                simpleWord = false;
                break;
            }
        }
        if (!simpleWord) {
            return lowerText.contains(normalizedLowerKeyword);
        }
        Pattern pattern = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(normalizedLowerKeyword) + "(?![\\p{L}\\p{N}])");
        Matcher matcher = pattern.matcher(lowerText);
        return matcher.find();
    }

    // ---- Android Convenience Entry Points (called by minimal upstream hooks) ----

    public static boolean isVideoHidden(Video video) {
        Context context = GlobalPreferences.context();
        if (context == null || video == null) {
            return false;
        }
        ParentalPolicy policy = ParentalConfigData.instance(context).getPolicy();
        return !evaluateVideo(policy, VideoSnapshot.from(video)).allowed;
    }

    public static Decision evaluatePlayback(Context context, Video video) {
        if (context == null) {
            return Decision.ALLOWED;
        }
        ParentalConfigData config = ParentalConfigData.instance(context);
        Calendar now = Calendar.getInstance();
        return evaluatePlayback(
                config.getPolicy(),
                VideoSnapshot.from(video),
                config.getWatchedSecondsToday(now),
                config.getBonusMinutesToday(now),
                config.getTempUnlockUntilMs(),
                now
        );
    }

    public static Decision evaluateSearch(Context context, String query) {
        if (context == null) {
            return Decision.ALLOWED;
        }
        ParentalPolicy policy = ParentalConfigData.instance(context).getPolicy();
        return evaluateSearch(policy, query);
    }

    public static boolean shouldBlockAgeRestricted(Context context) {
        if (context == null) {
            return false;
        }
        ParentalPolicy policy = ParentalConfigData.instance(context).getPolicy();
        return policy.profile != Profile.OFF && policy.blockAgeRestricted;
    }

    public static boolean shouldDisableSuggestions(Context context) {
        if (context == null) {
            return false;
        }
        ParentalPolicy policy = ParentalConfigData.instance(context).getPolicy();
        return policy.profile != Profile.OFF && policy.disableSuggestions;
    }

    public static String getLocalizedReason(Context context, Decision decision) {
        if (context == null || decision == null || decision.allowed) {
            return "";
        }
        switch (decision.reason) {
            case TIME_LIMIT:
                return context.getString(R.string.ambratube_block_time_limit);
            case TIME_WINDOW:
                return context.getString(R.string.ambratube_block_time_window);
            case NOT_IN_WHITELIST:
                return context.getString(R.string.ambratube_block_not_whitelisted);
            case CHANNEL_BLOCKED:
                return context.getString(R.string.ambratube_block_channel);
            case SHORTS_BLOCKED:
                return context.getString(R.string.ambratube_msg_block_shorts);
            case LIVE_BLOCKED:
                return context.getString(R.string.ambratube_msg_block_live);
            case KEYWORD_BLOCKED:
                return context.getString(R.string.ambratube_block_keyword, decision.detail != null ? decision.detail : "");
            case SEARCH_DISABLED:
                return context.getString(R.string.ambratube_block_search_disabled);
            case SEARCH_KEYWORD_BLOCKED:
                return context.getString(R.string.ambratube_block_search_keyword);
            default:
                return "";
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
