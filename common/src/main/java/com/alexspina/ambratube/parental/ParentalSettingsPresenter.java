package com.alexspina.ambratube.parental;

import android.annotation.SuppressLint;
import android.content.Context;

import com.alexspina.ambratube.parental.ParentalPolicy.ChannelEntry;
import com.alexspina.ambratube.parental.ParentalPolicy.Profile;
import com.alexspina.ambratube.parental.ParentalPolicyJson.SyncCallback;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter.VideoMenuCallback;
import com.liskovsoft.smartyoutubetv2.common.utils.SimpleEditDialog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * TV-remote-friendly settings UI and PIN gate for AmbraTube Parental Control.
 */
public class ParentalSettingsPresenter extends BasePresenter<Void> {
    private static final int MIN_PIN_LENGTH = 4;
    private static final int[] DAILY_LIMIT_OPTIONS = {0, 15, 30, 45, 60, 90, 120};

    @SuppressLint("StaticFieldLeak")
    private static ParentalSettingsPresenter sInstance;

    private ParentalSettingsPresenter(Context context) {
        super(context);
    }

    public static ParentalSettingsPresenter instance(Context context) {
        if (sInstance == null) {
            sInstance = new ParentalSettingsPresenter(context);
        }
        sInstance.setContext(context);
        return sInstance;
    }

    public void show() {
        requirePinIfSet(this::showMainDialog);
    }

    /**
     * Context-menu hook used by {@code VideoMenuPresenter} to quickly approve/unapprove a channel.
     */
    public static void appendApproveChannelMenuItem(
            Context context,
            AppDialogPresenter dialogPresenter,
            Video video,
            VideoMenuCallback callback
    ) {
        if (context == null || dialogPresenter == null || video == null) {
            return;
        }
        String channelId = video.channelId;
        String channelName = video.getAuthor();
        if ((channelId == null || channelId.trim().isEmpty()) && (channelName == null || channelName.trim().isEmpty())) {
            return;
        }

        ParentalConfigData config = ParentalConfigData.instance(context);
        ParentalPolicy policy = config.getPolicy();
        boolean isApproved = policy.isChannelApproved(channelId, channelName);

        String label = context.getString(isApproved
                ? R.string.ambratube_channel_unapprove_action
                : R.string.ambratube_channel_approve_action);

        dialogPresenter.appendSingleButton(UiOptionItem.from(label, option -> {
            Runnable toggleAction = () -> {
                ParentalPolicy updated = config.getPolicy();
                if (isApproved) {
                    updated.removeApprovedChannel(channelId, channelName);
                    MessageHelpers.showMessage(context, R.string.ambratube_channel_unapproved_toast);
                } else {
                    updated.addApprovedChannel(channelId, channelName);
                    MessageHelpers.showMessage(context, R.string.ambratube_channel_approved_toast);
                }
                config.setPolicy(updated);
                if (isApproved && updated.profile == Profile.WHITELIST && callback != null) {
                    callback.onItemAction(video, VideoMenuCallback.ACTION_REMOVE);
                }
                dialogPresenter.closeDialog();
            };

            if (!config.hasPin()) {
                toggleAction.run();
                return;
            }

            SimpleEditDialog.showPassword(
                    context,
                    context.getString(R.string.ambratube_pin_enter),
                    null,
                    enteredPin -> {
                        if (config.verifyPin(enteredPin)) {
                            toggleAction.run();
                            return true;
                        }
                        MessageHelpers.showMessage(context, R.string.ambratube_pin_wrong);
                        return false;
                    }
            );
        }));
    }

    private void showMainDialog() {
        AppDialogPresenter settingsPresenter = AppDialogPresenter.instance(getContext());

        appendProfileCategory(settingsPresenter);
        appendPinMenu(settingsPresenter);
        appendContentFiltersCategory(settingsPresenter);
        appendChannelsMenus(settingsPresenter);
        appendKeywordsMenu(settingsPresenter);
        appendTimeLimitsMenu(settingsPresenter);
        appendJsonSyncMenu(settingsPresenter);

        settingsPresenter.showDialog(buildStatusTitle());
    }

    private String buildStatusTitle() {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        Calendar now = Calendar.getInstance();
        int watchedMin = config.getWatchedSecondsToday(now) / 60;
        int remainingSec = config.getRemainingSecondsToday(now);
        String timeText = remainingSec < 0
                ? getContext().getString(R.string.ambratube_time_unlimited)
                : getContext().getString(R.string.ambratube_time_remaining_fmt, watchedMin, remainingSec / 60);
        return getContext().getString(
                R.string.ambratube_parental_summary_status,
                getProfileLabel(policy.profile),
                timeText
        );
    }

    private String getProfileLabel(Profile profile) {
        switch (profile) {
            case TEEN:
                return getContext().getString(R.string.ambratube_profile_teen);
            case KIDS:
                return getContext().getString(R.string.ambratube_profile_kids);
            case WHITELIST:
                return getContext().getString(R.string.ambratube_profile_whitelist);
            case OFF:
            default:
                return getContext().getString(R.string.ambratube_profile_off);
        }
    }

    private void appendProfileCategory(AppDialogPresenter presenter) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy current = config.getPolicy();

        List<OptionItem> options = new ArrayList<>();
        for (Profile profile : Profile.values()) {
            options.add(UiOptionItem.from(getProfileLabel(profile), option -> {
                ParentalPolicy updated = config.getPolicy();
                updated.applyProfilePreset(profile);
                config.setPolicy(updated);
            }, current.profile == profile));
        }

        presenter.appendRadioCategory(getContext().getString(R.string.ambratube_profile_category), options);
    }

    private void appendPinMenu(AppDialogPresenter presenter) {
        String title = getContext().getString(R.string.ambratube_pin_category);
        presenter.appendSingleButton(UiOptionItem.from(title, option -> {
            ParentalConfigData config = ParentalConfigData.instance(getContext());
            AppDialogPresenter sub = AppDialogPresenter.instance(getContext());

            String setLabel = getContext().getString(config.hasPin() ? R.string.ambratube_pin_change : R.string.ambratube_pin_set);
            sub.appendSingleButton(UiOptionItem.from(setLabel, opt ->
                    SimpleEditDialog.showPassword(
                            getContext(),
                            getContext().getString(R.string.ambratube_pin_enter_new),
                            null,
                            newValue -> {
                                if (newValue == null || newValue.trim().length() < MIN_PIN_LENGTH) {
                                    MessageHelpers.showMessage(getContext(), R.string.ambratube_pin_too_short);
                                    return false;
                                }
                                config.setPin(newValue);
                                MessageHelpers.showMessage(getContext(), R.string.ambratube_pin_saved);
                                sub.closeDialog();
                                return true;
                            }
                    )));

            if (config.hasPin()) {
                sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_pin_remove), opt -> {
                    config.clearPin();
                    MessageHelpers.showMessage(getContext(), R.string.ambratube_pin_removed);
                    sub.closeDialog();
                }));
            }

            sub.showDialog(title);
        }));
    }

    private void appendContentFiltersCategory(AppDialogPresenter presenter) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        List<OptionItem> options = new ArrayList<>();

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_block_age_restricted), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.blockAgeRestricted = opt.isSelected();
            config.setPolicy(updated);
        }, policy.blockAgeRestricted));

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_block_shorts), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.blockShorts = opt.isSelected();
            config.setPolicy(updated);
        }, policy.blockShorts));

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_block_live), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.blockLive = opt.isSelected();
            config.setPolicy(updated);
        }, policy.blockLive));

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_disable_search), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.disableSearch = opt.isSelected();
            config.setPolicy(updated);
        }, policy.disableSearch));

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_disable_suggestions), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.disableSuggestions = opt.isSelected();
            config.setPolicy(updated);
        }, policy.disableSuggestions));

        presenter.appendCheckedCategory(getContext().getString(R.string.ambratube_filters_category), options);
    }

    private void appendChannelsMenus(AppDialogPresenter presenter) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();

        String approvedTitle = getContext().getString(R.string.ambratube_channels_approved_title, policy.approvedChannels.size());
        presenter.appendSingleButton(UiOptionItem.from(approvedTitle, opt -> showChannelListDialog(true)));

        String blockedTitle = getContext().getString(R.string.ambratube_channels_blocked_title, policy.blockedChannels.size());
        presenter.appendSingleButton(UiOptionItem.from(blockedTitle, opt -> showChannelListDialog(false)));
    }

    private void showChannelListDialog(boolean approvedList) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        List<ChannelEntry> entries = approvedList ? policy.approvedChannels : policy.blockedChannels;
        String title = getContext().getString(
                approvedList ? R.string.ambratube_channels_approved_title : R.string.ambratube_channels_blocked_title,
                entries.size()
        );

        AppDialogPresenter sub = AppDialogPresenter.instance(getContext());

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_channel_add_manual), opt ->
                SimpleEditDialog.show(
                        getContext(),
                        getContext().getString(R.string.ambratube_channel_add_manual),
                        getContext().getString(R.string.ambratube_channel_enter_hint),
                        null,
                        newValue -> {
                            if (newValue == null || newValue.trim().isEmpty()) {
                                return false;
                            }
                            String trimmed = newValue.trim();
                            String id = trimmed.startsWith("UC") && trimmed.length() >= 16 ? trimmed : null;
                            String name = id == null ? trimmed : null;
                            ParentalPolicy updated = config.getPolicy();
                            if (approvedList) {
                                updated.addApprovedChannel(id, name);
                            } else {
                                updated.addBlockedChannel(id, name);
                            }
                            config.setPolicy(updated);
                            MessageHelpers.showMessage(getContext(), R.string.ambratube_channel_added_toast);
                            sub.closeDialog();
                            showChannelListDialog(approvedList);
                            return true;
                        }
                )));

        if (entries.isEmpty()) {
            sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_list_empty), opt -> {}));
        } else {
            for (ChannelEntry entry : entries) {
                String label = entry.getDisplayName();
                sub.appendSingleButton(UiOptionItem.from("✕ " + label, opt -> {
                    ParentalPolicy updated = config.getPolicy();
                    if (approvedList) {
                        updated.removeApprovedChannel(entry.id, entry.name);
                    } else {
                        updated.removeBlockedChannel(entry.id, entry.name);
                    }
                    config.setPolicy(updated);
                    MessageHelpers.showMessage(getContext(), getContext().getString(R.string.ambratube_channel_removed_toast, label));
                    sub.closeDialog();
                    showChannelListDialog(approvedList);
                }));
            }
        }

        sub.showDialog(title);
    }

    private void appendKeywordsMenu(AppDialogPresenter presenter) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        String title = getContext().getString(R.string.ambratube_keywords_title, config.getPolicy().blockedKeywords.size());
        presenter.appendSingleButton(UiOptionItem.from(title, opt -> showKeywordsDialog()));
    }

    private void showKeywordsDialog() {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        String title = getContext().getString(R.string.ambratube_keywords_title, policy.blockedKeywords.size());

        AppDialogPresenter sub = AppDialogPresenter.instance(getContext());

        sub.appendSingleSwitch(UiOptionItem.from(getContext().getString(R.string.ambratube_keywords_use_presets), opt -> {
            ParentalPolicy updated = config.getPolicy();
            updated.useDefaultKeywordPresets = opt.isSelected();
            config.setPolicy(updated);
        }, policy.useDefaultKeywordPresets));

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_keywords_add), opt ->
                SimpleEditDialog.show(
                        getContext(),
                        getContext().getString(R.string.ambratube_keywords_add),
                        getContext().getString(R.string.ambratube_keywords_hint),
                        null,
                        newValue -> {
                            if (newValue == null || newValue.trim().isEmpty()) {
                                return false;
                            }
                            ParentalPolicy updated = config.getPolicy();
                            updated.addBlockedKeyword(newValue);
                            config.setPolicy(updated);
                            MessageHelpers.showMessage(getContext(), getContext().getString(R.string.ambratube_keyword_added_toast, newValue.trim()));
                            sub.closeDialog();
                            showKeywordsDialog();
                            return true;
                        }
                )));

        if (policy.blockedKeywords.isEmpty()) {
            sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_list_empty), opt -> {}));
        } else {
            for (String kw : policy.blockedKeywords) {
                sub.appendSingleButton(UiOptionItem.from("✕ " + kw, opt -> {
                    ParentalPolicy updated = config.getPolicy();
                    updated.removeBlockedKeyword(kw);
                    config.setPolicy(updated);
                    MessageHelpers.showMessage(getContext(), getContext().getString(R.string.ambratube_keyword_removed_toast, kw));
                    sub.closeDialog();
                    showKeywordsDialog();
                }));
            }
        }

        sub.showDialog(title);
    }

    private void appendTimeLimitsMenu(AppDialogPresenter presenter) {
        String title = getContext().getString(R.string.ambratube_time_title);
        presenter.appendSingleButton(UiOptionItem.from(title, opt -> showTimeLimitsDialog()));
    }

    private void showTimeLimitsDialog() {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        String title = getContext().getString(R.string.ambratube_time_title);

        AppDialogPresenter sub = AppDialogPresenter.instance(getContext());

        // Daily limit radio group
        List<OptionItem> limitOptions = new ArrayList<>();
        for (int minutes : DAILY_LIMIT_OPTIONS) {
            String label = minutes == 0
                    ? getContext().getString(R.string.ambratube_daily_limit_off)
                    : getContext().getString(R.string.ambratube_daily_limit_minutes, minutes);
            limitOptions.add(UiOptionItem.from(label, opt -> {
                ParentalPolicy updated = config.getPolicy();
                updated.dailyLimitMinutes = minutes;
                config.setPolicy(updated);
            }, policy.dailyLimitMinutes == minutes));
        }
        String limitText = policy.dailyLimitMinutes <= 0
                ? getContext().getString(R.string.ambratube_daily_limit_off)
                : getContext().getString(R.string.ambratube_daily_limit_minutes, policy.dailyLimitMinutes);
        sub.appendRadioCategory(getContext().getString(R.string.ambratube_daily_limit_title, limitText), limitOptions);

        // Allowed start & end hours
        sub.appendRadioCategory(
                getContext().getString(R.string.ambratube_time_window_start, formatHour(policy.allowedStartHour)),
                buildHourOptions(true, policy.allowedStartHour)
        );
        sub.appendRadioCategory(
                getContext().getString(R.string.ambratube_time_window_end, formatHour(policy.allowedEndHour)),
                buildHourOptions(false, policy.allowedEndHour)
        );

        // Quick +15m and reset counter buttons
        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_grant_15min), opt -> {
            config.addBonusMinutes(15, Calendar.getInstance());
            MessageHelpers.showMessage(getContext(), R.string.ambratube_grant_15min_done);
        }));

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_reset_timer_today), opt -> {
            config.resetWatchTimeToday(Calendar.getInstance());
            MessageHelpers.showMessage(getContext(), R.string.ambratube_reset_timer_done);
        }));

        sub.showDialog(title);
    }

    private List<OptionItem> buildHourOptions(boolean isStart, int selectedHour) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        List<OptionItem> options = new ArrayList<>();

        options.add(UiOptionItem.from(getContext().getString(R.string.ambratube_hour_disabled), opt -> {
            ParentalPolicy updated = config.getPolicy();
            if (isStart) {
                updated.allowedStartHour = -1;
            } else {
                updated.allowedEndHour = -1;
            }
            config.setPolicy(updated);
        }, selectedHour < 0));

        for (int hour = 0; hour < 24; hour++) {
            final int h = hour;
            options.add(UiOptionItem.from(formatHour(h), opt -> {
                ParentalPolicy updated = config.getPolicy();
                if (isStart) {
                    updated.allowedStartHour = h;
                } else {
                    updated.allowedEndHour = h;
                }
                config.setPolicy(updated);
            }, selectedHour == h));
        }

        return options;
    }

    private String formatHour(int hour) {
        if (hour < 0 || hour > 23) {
            return getContext().getString(R.string.ambratube_hour_disabled);
        }
        return getContext().getString(R.string.ambratube_hour_fmt, hour);
    }

    private void appendJsonSyncMenu(AppDialogPresenter presenter) {
        String title = getContext().getString(R.string.ambratube_sync_title);
        presenter.appendSingleButton(UiOptionItem.from(title, opt -> showJsonSyncDialog()));
    }

    private void showJsonSyncDialog() {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        String title = getContext().getString(R.string.ambratube_sync_title);
        AppDialogPresenter sub = AppDialogPresenter.instance(getContext());

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_export_json), opt -> {
            try {
                String path = ParentalPolicyJson.exportToLocalFile(getContext(), config.getPolicy());
                MessageHelpers.showLongMessage(getContext(), getContext().getString(R.string.ambratube_export_done, path));
            } catch (IOException e) {
                MessageHelpers.showLongMessage(getContext(), getContext().getString(R.string.ambratube_remote_sync_err, e.getMessage()));
            }
        }));

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_import_json), opt -> {
            try {
                ParentalPolicyJson.importFromLocalFile(getContext());
                MessageHelpers.showMessage(getContext(), R.string.ambratube_import_done);
            } catch (IOException | IllegalArgumentException e) {
                MessageHelpers.showLongMessage(getContext(), getContext().getString(R.string.ambratube_import_missing,
                        ParentalPolicyJson.getLocalExportFile(getContext()).getAbsolutePath()));
            }
        }));

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_remote_url_set), opt ->
                SimpleEditDialog.show(
                        getContext(),
                        getContext().getString(R.string.ambratube_remote_url_set),
                        getContext().getString(R.string.ambratube_remote_url_hint),
                        config.getRemoteConfigUrl(),
                        newValue -> {
                            config.setRemoteConfigUrl(newValue);
                            return true;
                        }
                )));

        sub.appendSingleSwitch(UiOptionItem.from(getContext().getString(R.string.ambratube_remote_auto_sync), opt ->
                config.setAutoSyncOnStartup(opt.isSelected()), config.isAutoSyncOnStartup()));

        sub.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_remote_sync_now), opt -> {
            String url = config.getRemoteConfigUrl();
            if (url == null || url.trim().isEmpty()) {
                MessageHelpers.showMessage(getContext(), R.string.ambratube_remote_sync_no_url);
                return;
            }
            ParentalPolicyJson.syncFromUrlAsync(getContext(), url, new SyncCallback() {
                @Override
                public void onSuccess(ParentalPolicy policy) {
                    MessageHelpers.showMessage(getContext(), R.string.ambratube_remote_sync_ok);
                }

                @Override
                public void onError(String message) {
                    MessageHelpers.showLongMessage(getContext(), getContext().getString(R.string.ambratube_remote_sync_err, message));
                }
            });
        }));

        sub.showDialog(title);
    }

    private void requirePinIfSet(Runnable onAuthorized) {
        ParentalConfigData config = ParentalConfigData.instance(getContext());
        if (!config.hasPin()) {
            onAuthorized.run();
            return;
        }
        SimpleEditDialog.showPassword(
                getContext(),
                getContext().getString(R.string.ambratube_pin_enter),
                null,
                enteredPin -> {
                    if (config.verifyPin(enteredPin)) {
                        onAuthorized.run();
                        return true;
                    }
                    MessageHelpers.showMessage(getContext(), R.string.ambratube_pin_wrong);
                    return false;
                }
        );
    }
}
