package de.marcely.notifsyncer.carapps;

import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.service.media.MediaBrowserService;

import java.util.ArrayList;
import java.util.List;

/**
 * Fake media apps for {@link MediaBrowseBridgeTest}, declared in the test APK's manifest. They run
 * in the test APK's own process, which has no Kotlin runtime or AndroidX: plain Java and framework
 * classes only.
 */
public final class FakeMediaServices {

    private FakeMediaServices() {}

    static final String RECENT = "android.service.media.extra.RECENT";
    static final String ROOT = "root";
    static final String SONGS = "songs";
    static final int SONG_COUNT = 150;

    /** Behaviour shared by the fakes: a library with two categories and a session. */
    public abstract static class Base extends MediaBrowserService {
        private MediaSession session;

        @Override
        public void onCreate() {
            super.onCreate();
            session = new MediaSession(this, getClass().getSimpleName());
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlayFromMediaId(String mediaId, Bundle extras) {
                    // What the test checks: the item that was asked for is now playing.
                    session.setMetadata(new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, "played:" + mediaId)
                        .build());
                    session.setPlaybackState(new PlaybackState.Builder()
                        .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                        .build());
                }
            });
            session.setActive(true);
            setSessionToken(session.getSessionToken());
        }

        @Override
        public void onDestroy() {
            session.release();
            super.onDestroy();
        }

        /** Null refuses the caller. */
        abstract BrowserRoot root(Bundle hints);

        @Override
        public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
            return root(rootHints == null ? new Bundle() : rootHints);
        }

        @Override
        public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
            List<MediaBrowser.MediaItem> items = new ArrayList<>();
            if (ROOT.equals(parentId)) {
                items.add(item(SONGS, "Songs", MediaBrowser.MediaItem.FLAG_BROWSABLE));
                items.add(item("podcasts", "Podcasts", MediaBrowser.MediaItem.FLAG_BROWSABLE));
            } else if (SONGS.equals(parentId)) {
                for (int i = 0; i < SONG_COUNT; i++) {
                    items.add(item("song" + i, "Song " + i, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                }
            } else if ("recent".equals(parentId)) {
                items.add(item("song7", "Song 7", MediaBrowser.MediaItem.FLAG_PLAYABLE));
            }
            result.sendResult(items);
        }

        private static MediaBrowser.MediaItem item(String id, String title, int flags) {
            MediaDescription description = new MediaDescription.Builder()
                .setMediaId(id)
                .setTitle(title)
                .build();
            return new MediaBrowser.MediaItem(description, flags);
        }
    }

    /** Lets anyone browse everything. */
    public static final class Open extends Base {
        @Override
        BrowserRoot root(Bundle hints) {
            return new BrowserRoot(ROOT, null);
        }
    }

    /** Like many big apps: strangers only get the recent root (what media resumption asks for). */
    public static final class RecentOnly extends Base {
        @Override
        BrowserRoot root(Bundle hints) {
            return hints.getBoolean(RECENT, false) ? new BrowserRoot("recent", null) : null;
        }
    }

    /**
     * Like Spotify and many others: strangers may connect (for play/pause) but get an empty
     * library; the recent root works for them.
     */
    public static final class EmptyForStrangers extends Base {
        @Override
        BrowserRoot root(Bundle hints) {
            return new BrowserRoot(hints.getBoolean(RECENT, false) ? "recent" : "empty", null);
        }
    }

    /** Connects, but never shows anything, not even recent items. */
    public static final class AlwaysEmpty extends Base {
        @Override
        BrowserRoot root(Bundle hints) {
            return new BrowserRoot("empty", null);
        }
    }

    /** Refuses everyone. */
    public static final class Closed extends Base {
        @Override
        BrowserRoot root(Bundle hints) {
            return null;
        }
    }
}
