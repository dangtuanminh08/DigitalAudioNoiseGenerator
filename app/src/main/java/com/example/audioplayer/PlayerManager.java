package com.example.audioplayer;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.flac.FlacExtractor;
import androidx.media3.extractor.mp3.Mp3Extractor;
import androidx.media3.session.CommandButton;
import androidx.media3.session.MediaSession;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionError;
import androidx.media3.session.SessionResult;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;

//"Global" instance of the ExoPlayer and its MediaSession.
@OptIn(markerClass = UnstableApi.class)
public class PlayerManager {

    private static final String TAG = "PlayerManager";
    private static final String CUSTOM_ACTION_RELEASE = "ACTION_RELEASE";
    private static final SessionCommand RELEASE_COMMAND = new SessionCommand(CUSTOM_ACTION_RELEASE, Bundle.EMPTY);
    private static final boolean ENABLE_AUDIO_OFFLOAD = false;
    private static final long PREVIOUS_RESTART_THRESHOLD_MS = 7000;

    private static ExoPlayer player;
    private static MediaSession mediaSession;
    @SuppressLint("StaticFieldLeak")
    private static Context appContext;
    private static PlaybackNotificationManager notificationManager;
    private static SessionListener sessionListener;

    private PlayerManager() {
    }

    public static ExoPlayer getPlayer(Context context) {
        if (player == null) {
            appContext = context.getApplicationContext();

            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build();

            DefaultExtractorsFactory extractorsFactory = new DefaultExtractorsFactory()
                    .setMp3ExtractorFlags(Mp3Extractor.FLAG_DISABLE_ID3_METADATA)
                    .setFlacExtractorFlags(FlacExtractor.FLAG_DISABLE_ID3_METADATA);

            player = new ExoPlayer.Builder(appContext)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(appContext, extractorsFactory))
                    .setAudioAttributes(audioAttributes, true)
                    .setHandleAudioBecomingNoisy(true)
                    .setWakeMode(C.WAKE_MODE_LOCAL)
                    .build();

            if (ENABLE_AUDIO_OFFLOAD) {
                enableAudioOffload(player);
            }

            mediaSession = createMediaSession(appContext, player);
            notificationManager = new PlaybackNotificationManager(appContext, mediaSession, player);
            notificationManager.start();

            sessionListener = new SessionListener();
            player.addListener(sessionListener);
        }
        return player;
    }

    private static MediaSession createMediaSession(Context context, ExoPlayer exoPlayer) {
        CommandButton releaseButton = new CommandButton.Builder()
                .setDisplayName(context.getString(R.string.action_release)).setCustomIconResId(R.drawable.exit)
                .setSessionCommand(RELEASE_COMMAND)
                .build();

        MediaSession.Builder builder = new MediaSession.Builder(context, new SessionPlayer(exoPlayer))
                .setId("Minh")
                .setCallback(new SessionCallback())
                .setCustomLayout(ImmutableList.of(releaseButton));

        Intent launchIntent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launchIntent != null) {
            builder.setSessionActivity(PendingIntent.getActivity(
                    context, 0, launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }

        return builder.build();
    }

    private static void enableAudioOffload(ExoPlayer exoPlayer) {
        exoPlayer.setTrackSelectionParameters(
                exoPlayer.getTrackSelectionParameters().buildUpon()
                        .setAudioOffloadPreferences(
                                new TrackSelectionParameters.AudioOffloadPreferences.Builder()
                                        .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                                        .setIsGaplessSupportRequired(true)
                                        .setIsSpeedChangeSupportRequired(true)
                                        .build())
                        .build());
    }

    public static void playQueue(Context context, List<Item> items, int startIndex) {
        ExoPlayer exoPlayer = getPlayer(context);
        List<MediaItem> mediaItems = new ArrayList<>(items.size());
        for (Item item : items) {
            mediaItems.add(toMediaItem(item));
        }
        exoPlayer.setMediaItems(mediaItems, startIndex, 0L);
        exoPlayer.prepare();
        play();
    }

    public static MediaItem toMediaItem(Item item) {
        return new MediaItem.Builder()
                .setMediaId(item.getMediaId())
                .setUri(item.getUri())
                .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(item.getTitle())
                        .setArtist(item.getArtist())
                        .build())
                .build();
    }

    public static void updateItemMetadata(Item item) {
        if (player == null) return;
        int index = indexOfMediaId(item.getMediaId());
        if (index < 0) return;
        player.replaceMediaItem(index, toMediaItem(item));
        if (notificationManager != null) {
            notificationManager.refresh();
        }
    }

    public static void removeItem(int index) {
        if (player == null || index < 0 || index >= player.getMediaItemCount()) return;
        player.removeMediaItem(index);
    }

    public static int indexOfMediaId(String mediaId) {
        if (player == null) return -1;
        for (int i = 0; i < player.getMediaItemCount(); i++) {
            if (mediaId.equals(player.getMediaItemAt(i).mediaId)) return i;
        }
        return -1;
    }

    @Nullable
    public static String getCurrentMediaId() {
        MediaItem item = player != null ? player.getCurrentMediaItem() : null;
        return item != null ? item.mediaId : null;
    }

    @Nullable
    public static CharSequence getCurrentTitle() {
        MediaItem item = player != null ? player.getCurrentMediaItem() : null;
        return item != null ? item.mediaMetadata.title : null;
    }

    @Nullable
    public static CharSequence getCurrentArtist() {
        MediaItem item = player != null ? player.getCurrentMediaItem() : null;
        return item != null ? item.mediaMetadata.artist : null;
    }

    public static void play() {
        if (player == null) return;
        int state = player.getPlaybackState();
        if (state == Player.STATE_ENDED) {
            player.seekTo(0, 0);
        } else if (state == Player.STATE_IDLE && player.getMediaItemCount() > 0) {
            player.prepare();
        }
        player.play();
    }

    public static void togglePlayPause() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
        } else {
            play();
        }
    }

    public static void skipToNext() {
        if (player == null || player.getMediaItemCount() == 0) return;
        int next = player.getNextMediaItemIndex();
        player.seekTo(next == C.INDEX_UNSET ? 0 : next, 0);
        play();
    }

    public static void skipToPrevious() {
        if (player == null || player.getMediaItemCount() == 0) return;
        if (player.getCurrentPosition() < PREVIOUS_RESTART_THRESHOLD_MS) {
            int previous = player.getPreviousMediaItemIndex();
            player.seekTo(previous == C.INDEX_UNSET ? player.getMediaItemCount() - 1 : previous, 0);
        } else {
            player.seekTo(0);
        }
        play();
    }

    public static Notification buildNotification(Context context) {
        getPlayer(context);
        return notificationManager.buildNotification();
    }

    private static void startPlaybackService() {
        if (appContext == null) return;
        try {
            ContextCompat.startForegroundService(appContext, new Intent(appContext, ForegroundService.class));
        } catch (IllegalStateException e) {
            Log.w(TAG, "Foreground service start refused", e);
        }
    }

    public static void shutdown(Context context) {
        Context app = context.getApplicationContext();
        if (player != null && sessionListener != null) {
            player.removeListener(sessionListener);
        }
        if (notificationManager != null) {
            notificationManager.release();
        }
        if (player != null) {
            player.release();
        }
        player = null;
        mediaSession = null;
        notificationManager = null;
        sessionListener = null;
        app.stopService(new Intent(app, ForegroundService.class));
    }

    private static void refreshSession() {
        if (notificationManager != null) notificationManager.refresh();
    }

    private static class SessionPlayer extends ForwardingPlayer {
        SessionPlayer(Player wrappedPlayer) {
            super(wrappedPlayer);
        }

        @Override
        public void play() {
            PlayerManager.play();
        }

        @Override
        public void seekToNext() {
            skipToNext();
        }

        @Override
        public void seekToNextMediaItem() {
            skipToNext();
        }

        @Override
        public void seekToPrevious() {
            skipToPrevious();
        }

        @Override
        public void seekToPreviousMediaItem() {
            skipToPrevious();
        }
    }

    private static class SessionCallback implements MediaSession.Callback {
        @NonNull
        @Override
        public MediaSession.ConnectionResult onConnect(@NonNull MediaSession session,
                                                       @NonNull MediaSession.ControllerInfo controller) {
            MediaSession.ConnectionResult defaults = MediaSession.Callback.super.onConnect(session, controller);
            SessionCommands commands = defaults.availableSessionCommands.buildUpon()
                    .add(RELEASE_COMMAND)
                    .build();
            return MediaSession.ConnectionResult.accept(commands, defaults.availablePlayerCommands);
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onCustomCommand(@NonNull MediaSession session,
                                                               @NonNull MediaSession.ControllerInfo controller,
                                                               @NonNull SessionCommand customCommand,
                                                               @NonNull Bundle args) {
            if (CUSTOM_ACTION_RELEASE.equals(customCommand.customAction)) {
                // Releasing the session from inside its own callback is unsafe, so defer it.
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (appContext != null) shutdown(appContext);
                });
                return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
            }
            return Futures.immediateFuture(new SessionResult(SessionError.ERROR_NOT_SUPPORTED));
        }
    }

    private static class SessionListener implements Player.Listener {
        private int consecutiveErrors = 0;

        @Override
        public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            if (playWhenReady) startPlaybackService();
            refreshSession();
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            refreshSession();
        }

        @Override
        public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            refreshSession();
        }

        @Override
        public void onTimelineChanged(@NonNull Timeline timeline, int reason) {
            refreshSession();
        }

        @Override
        public void onPlaybackStateChanged(int playbackState) {
            if (playbackState == Player.STATE_READY) consecutiveErrors = 0;
            refreshSession();
        }

        @Override
        public void onPlayerError(@NonNull PlaybackException error) {
            ExoPlayer exoPlayer = player;
            if (exoPlayer == null) return;

            consecutiveErrors++;
            Log.e(TAG, "Playback error (" + consecutiveErrors + " in a row)", error);
            if (consecutiveErrors >= exoPlayer.getMediaItemCount()) return;

            int next = exoPlayer.getNextMediaItemIndex();
            exoPlayer.seekTo(next == C.INDEX_UNSET ? 0 : next, 0);
            exoPlayer.prepare();
            exoPlayer.play();
        }
    }
}