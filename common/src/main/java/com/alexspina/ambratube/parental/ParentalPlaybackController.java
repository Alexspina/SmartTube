package com.alexspina.ambratube.parental;

import android.os.Handler;
import android.os.Looper;

import com.alexspina.ambratube.parental.ParentalFilterEngine.Decision;
import com.alexspina.ambratube.parental.ParentalPolicy.Profile;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.utils.SimpleEditDialog;

import java.util.Calendar;

/**
 * Tracks active playback watch time and enforces daily limits & viewing-hour windows.
 */
public class ParentalPlaybackController extends BasePlayerController {
    private static final long TICK_INTERVAL_MS = 5_000L;
    private static final int UNLOCK_BONUS_MINUTES = 15;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private long mLastTickUptimeMs = 0L;
    private boolean mTicking = false;
    private boolean mLimitDialogShown = false;

    private final Runnable mTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mTicking) {
                return;
            }
            flushElapsedAndCheckLimit();
            if (mTicking) {
                mHandler.postDelayed(this, TICK_INTERVAL_MS);
            }
        }
    };

    @Override
    public void onNewVideo(Video item) {
        mLimitDialogShown = false;
    }

    @Override
    public void onPlay() {
        mLimitDialogShown = false;
        startTracking();
    }

    @Override
    public void onPause() {
        stopTracking();
    }

    @Override
    public void onPlayEnd() {
        stopTracking();
    }

    @Override
    public void onEngineReleased() {
        stopTracking();
    }

    @Override
    public void onViewDestroyed() {
        stopTracking();
    }

    @Override
    public void onFinish() {
        stopTracking();
    }

    private void startTracking() {
        if (getContext() == null) {
            return;
        }
        if (mTicking) {
            return;
        }
        mLastTickUptimeMs = android.os.SystemClock.uptimeMillis();
        mTicking = true;
        flushElapsedAndCheckLimit();
        if (mTicking) {
            mHandler.postDelayed(mTickRunnable, TICK_INTERVAL_MS);
        }
    }

    private void stopTracking() {
        mHandler.removeCallbacks(mTickRunnable);
        if (mTicking && getContext() != null) {
            flushElapsedSecondsOnly();
        }
        mTicking = false;
        mLastTickUptimeMs = 0L;
    }

    private void flushElapsedSecondsOnly() {
        long nowMs = android.os.SystemClock.uptimeMillis();
        if (mLastTickUptimeMs <= 0L) {
            mLastTickUptimeMs = nowMs;
            return;
        }
        int elapsedSec = (int) ((nowMs - mLastTickUptimeMs) / 1_000L);
        if (elapsedSec > 0) {
            // Cap single delta in case device slept between ticks
            int cappedSec = Math.min(elapsedSec, 15);
            ParentalConfigData.instance(getContext()).addWatchedSeconds(cappedSec, Calendar.getInstance());
            mLastTickUptimeMs = nowMs;
        }
    }

    private void flushElapsedAndCheckLimit() {
        if (getContext() == null) {
            stopTracking();
            return;
        }
        PlaybackView player = getPlayer();
        if (player == null) {
            stopTracking();
            return;
        }

        ParentalConfigData config = ParentalConfigData.instance(getContext());
        ParentalPolicy policy = config.getPolicy();
        if (policy.profile == Profile.OFF) {
            return;
        }

        if (player.isPlaying()) {
            flushElapsedSecondsOnly();
        } else {
            mLastTickUptimeMs = android.os.SystemClock.uptimeMillis();
        }

        Calendar now = Calendar.getInstance();
        Decision timeDecision = ParentalFilterEngine.evaluateTime(
                policy,
                config.getWatchedSecondsToday(now),
                config.getBonusMinutesToday(now),
                config.getTempUnlockUntilMs(),
                now
        );

        if (!timeDecision.allowed) {
            player.setPlayWhenReady(false);
            mTicking = false;
            mHandler.removeCallbacks(mTickRunnable);
            showTimeBlockedDialog(player, timeDecision);
        }
    }

    private void showTimeBlockedDialog(PlaybackView player, Decision decision) {
        if (mLimitDialogShown || getContext() == null) {
            return;
        }
        mLimitDialogShown = true;

        String reasonText = ParentalFilterEngine.getLocalizedReason(getContext(), decision);
        AppDialogPresenter dialog = AppDialogPresenter.instance(getContext());

        dialog.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_close_video), option -> {
            dialog.closeDialog();
            player.finish();
        }));

        dialog.appendSingleButton(UiOptionItem.from(getContext().getString(R.string.ambratube_unlock_15min_pin), option -> {
            ParentalConfigData config = ParentalConfigData.instance(getContext());
            Runnable unlockAction = () -> {
                config.addBonusMinutes(UNLOCK_BONUS_MINUTES, Calendar.getInstance());
                mLimitDialogShown = false;
                dialog.closeDialog();
                MessageHelpers.showMessage(getContext(), R.string.ambratube_grant_15min_done);
                player.setPlayWhenReady(true);
            };

            if (!config.hasPin()) {
                unlockAction.run();
                return;
            }

            SimpleEditDialog.showPassword(
                    getContext(),
                    getContext().getString(R.string.ambratube_pin_enter),
                    null,
                    enteredPin -> {
                        if (config.verifyPin(enteredPin)) {
                            unlockAction.run();
                            return true;
                        }
                        MessageHelpers.showMessage(getContext(), R.string.ambratube_pin_wrong);
                        return false;
                    }
            );
        }));

        dialog.showDialog(reasonText);
    }
}
