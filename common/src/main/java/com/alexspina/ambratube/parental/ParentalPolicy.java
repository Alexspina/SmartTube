package com.alexspina.ambratube.parental;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared Parental Control policy model (Schema v1), designed to be serializable
 * into {@code ambratube-parental.json} for both Android TV and future Desktop clients.
 */
public class ParentalPolicy {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public enum Profile {
        OFF,
        TEEN,
        KIDS,
        WHITELIST;

        public static Profile fromString(String value) {
            if (value == null) {
                return OFF;
            }
            try {
                return Profile.valueOf(value.trim().toUpperCase(Locale.US));
            } catch (IllegalArgumentException e) {
                return OFF;
            }
        }
    }

    public static class ChannelEntry {
        public final String id;
        public final String name;

        public ChannelEntry(String id, String name) {
            this.id = trimToNull(id);
            this.name = trimToNull(name);
        }

        public boolean matches(String candidateId, String candidateName) {
            String normId = trimToNull(candidateId);
            String normName = trimToNull(candidateName);

            if (id != null && normId != null && id.equalsIgnoreCase(normId)) {
                return true;
            }
            if (name != null && normName != null && name.equalsIgnoreCase(normName)) {
                return true;
            }
            // Allow matching when a user added a UC... channel ID manually as a single entry.
            if (name != null && normId != null && name.equalsIgnoreCase(normId)) {
                return true;
            }
            if (id != null && normName != null && id.equalsIgnoreCase(normName)) {
                return true;
            }
            return false;
        }

        public String getDisplayName() {
            if (name != null && id != null && !name.equalsIgnoreCase(id)) {
                return name + " (" + id + ")";
            }
            return name != null ? name : (id != null ? id : "");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ChannelEntry)) return false;
            ChannelEntry other = (ChannelEntry) o;
            if (id != null && other.id != null) {
                return id.equalsIgnoreCase(other.id);
            }
            if (name != null && other.name != null) {
                return name.equalsIgnoreCase(other.name);
            }
            return false;
        }

        @Override
        public int hashCode() {
            if (id != null) {
                return id.toLowerCase(Locale.US).hashCode();
            }
            return name != null ? name.toLowerCase(Locale.US).hashCode() : 0;
        }
    }

    public int schemaVersion = CURRENT_SCHEMA_VERSION;
    public Profile profile = Profile.OFF;
    public boolean blockAgeRestricted = false;
    public boolean blockShorts = false;
    public boolean blockLive = false;
    public boolean disableSearch = false;
    public boolean disableSuggestions = false;
    public boolean useDefaultKeywordPresets = true;
    public List<String> blockedKeywords = new ArrayList<>();
    public List<ChannelEntry> approvedChannels = new ArrayList<>();
    public List<ChannelEntry> blockedChannels = new ArrayList<>();
    public int dailyLimitMinutes = 0; // 0 = unlimited
    public int allowedStartHour = -1; // -1 = disabled, else 0..23
    public int allowedEndHour = -1;   // -1 = disabled, else 0..23

    public ParentalPolicy copy() {
        ParentalPolicy clone = new ParentalPolicy();
        clone.schemaVersion = schemaVersion;
        clone.profile = profile;
        clone.blockAgeRestricted = blockAgeRestricted;
        clone.blockShorts = blockShorts;
        clone.blockLive = blockLive;
        clone.disableSearch = disableSearch;
        clone.disableSuggestions = disableSuggestions;
        clone.useDefaultKeywordPresets = useDefaultKeywordPresets;
        clone.blockedKeywords = new ArrayList<>(blockedKeywords);
        clone.approvedChannels = new ArrayList<>(approvedChannels);
        clone.blockedChannels = new ArrayList<>(blockedChannels);
        clone.dailyLimitMinutes = dailyLimitMinutes;
        clone.allowedStartHour = allowedStartHour;
        clone.allowedEndHour = allowedEndHour;
        return clone;
    }

    /**
     * Applies preset flags for the chosen profile while keeping user-defined
     * channel lists, custom keywords, and time limits intact.
     */
    public void applyProfilePreset(Profile targetProfile) {
        this.profile = targetProfile != null ? targetProfile : Profile.OFF;
        switch (this.profile) {
            case OFF:
                blockAgeRestricted = false;
                blockShorts = false;
                blockLive = false;
                disableSearch = false;
                disableSuggestions = false;
                break;
            case TEEN:
                blockAgeRestricted = true;
                blockShorts = false;
                blockLive = false;
                disableSearch = false;
                disableSuggestions = false;
                useDefaultKeywordPresets = true;
                break;
            case KIDS:
                blockAgeRestricted = true;
                blockShorts = true;
                blockLive = true;
                disableSearch = false;
                disableSuggestions = true;
                useDefaultKeywordPresets = true;
                break;
            case WHITELIST:
                blockAgeRestricted = true;
                blockShorts = true;
                blockLive = true;
                disableSearch = false;
                disableSuggestions = true;
                useDefaultKeywordPresets = true;
                break;
        }
    }

    public boolean isChannelApproved(String channelId, String channelName) {
        return containsChannel(approvedChannels, channelId, channelName);
    }

    public boolean isChannelBlocked(String channelId, String channelName) {
        return containsChannel(blockedChannels, channelId, channelName);
    }

    public boolean addApprovedChannel(String channelId, String channelName) {
        return addChannelUnique(approvedChannels, channelId, channelName);
    }

    public boolean removeApprovedChannel(String channelId, String channelName) {
        return removeChannelMatching(approvedChannels, channelId, channelName);
    }

    public boolean addBlockedChannel(String channelId, String channelName) {
        return addChannelUnique(blockedChannels, channelId, channelName);
    }

    public boolean removeBlockedChannel(String channelId, String channelName) {
        return removeChannelMatching(blockedChannels, channelId, channelName);
    }

    public boolean addBlockedKeyword(String keyword) {
        String normalized = trimToNull(keyword);
        if (normalized == null) {
            return false;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        for (String existing : blockedKeywords) {
            if (existing != null && existing.toLowerCase(Locale.ROOT).equals(lower)) {
                return false;
            }
        }
        blockedKeywords.add(normalized);
        return true;
    }

    public boolean removeBlockedKeyword(String keyword) {
        if (keyword == null) {
            return false;
        }
        String lower = keyword.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < blockedKeywords.size(); i++) {
            String item = blockedKeywords.get(i);
            if (item != null && item.trim().toLowerCase(Locale.ROOT).equals(lower)) {
                blockedKeywords.remove(i);
                return true;
            }
        }
        return false;
    }

    private static boolean containsChannel(List<ChannelEntry> list, String channelId, String channelName) {
        for (ChannelEntry entry : list) {
            if (entry != null && entry.matches(channelId, channelName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean addChannelUnique(List<ChannelEntry> list, String channelId, String channelName) {
        ChannelEntry candidate = new ChannelEntry(channelId, channelName);
        if (candidate.id == null && candidate.name == null) {
            return false;
        }
        for (int i = 0; i < list.size(); i++) {
            ChannelEntry existing = list.get(i);
            if (existing != null && existing.matches(candidate.id, candidate.name)) {
                // Upgrade entry if new metadata adds missing id or name
                String mergedId = existing.id != null ? existing.id : candidate.id;
                String mergedName = existing.name != null ? existing.name : candidate.name;
                list.set(i, new ChannelEntry(mergedId, mergedName));
                return false;
            }
        }
        list.add(candidate);
        return true;
    }

    private static boolean removeChannelMatching(List<ChannelEntry> list, String channelId, String channelName) {
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            ChannelEntry existing = list.get(i);
            if (existing != null && existing.matches(channelId, channelName)) {
                list.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
