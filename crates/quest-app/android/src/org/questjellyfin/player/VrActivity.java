package org.questjellyfin.player;

import android.app.Activity;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Displays the Android media player's output on the DeskQuest OpenXR surface. */
public class VrActivity extends Activity {
    static { System.loadLibrary("quest_app"); }
    private native String nativeRun(int width, int height, String format, String order, String projection, boolean swapEyes, boolean comfortMono, boolean passthrough, float screenWidth, float screenDistance, long epoch);
    private native void nativeStop();
    private native void nativeVideoState(long epoch, int state);
    private native long nativeArm();
    private native void nativePlaybackStatus(long epoch, boolean playing);
    private native void nativeVideoSize(long epoch, int width, int height);
    private final ExecutorService xrThread = Executors.newSingleThreadExecutor();
    private final ExecutorService reports = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean resumed;
    private JSONObject data;
    private String server, device, item;
    private MediaPlayer player;
    private HttpMediaDataSource mediaSource;
    private Runnable afterSeek;
    private Surface surface;
    private boolean started;
    private boolean completed;
    private String failure;
    private boolean outcomeReported;
    private volatile boolean videoLayerSubmitted;
    private volatile boolean sphericalLayerSubmitted;
    private volatile int videoLayerCount;
    private boolean awaitingResizedSurface;
    private long lastTicks;
    private int generation;
    private volatile long xrEpoch;
    private PlaybackGate playbackGate = new PlaybackGate();
    private boolean prepared;
    private long diagnosticAt;
    private int bufferedPercent;
    private boolean readyToPlay;
    private volatile String videoTitle = "Jellyfin";
    private volatile String statusLabel = "Preparing…";
    private volatile String transportTime = "0:00 / 0:00";
    private volatile String playLabel = "Pause";
    private volatile float progressFraction;
    private volatile String screenStatus = "Flat screen";
    private volatile String audioLabel = "Audio";
    private volatile String subtitleLabel = "Subs";
    private volatile String subtitleCue = "";
    private volatile boolean controlsSubmitted;
    private volatile boolean swapped;
    private volatile boolean comfortMono;
    private volatile float alignmentDegrees;
    private volatile boolean buffering;
    private int selectedSubtitle = -1;
    private int[] subtitleTracks = new int[0];
    private java.util.List<SrtSubtitles.Cue> externalCues = java.util.Collections.emptyList();
    private boolean externalSubtitleActive;
    private final ExecutorService subtitleFetch = Executors.newSingleThreadExecutor();
    private VideoPresentation presentation = new VideoPresentation();
    private final android.content.BroadcastReceiver screenOff = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) interruptPlayback();
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        android.widget.FrameLayout window = new android.widget.FrameLayout(this);
        window.setBackgroundColor(android.graphics.Color.BLACK); setContentView(window);
        android.util.Log.i("Jellyfin3D", "VR created: display=" + getDisplay().getDisplayId() + " task=" + getTaskId());
        registerReceiver(screenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF), android.content.Context.RECEIVER_NOT_EXPORTED);
        HorizonStyle.initialize(getResources(), getPackageName());
        loadPlaybackIntent();
    }
    private void loadPlaybackIntent() {
        failure = null; outcomeReported = false; completed = false; videoLayerSubmitted = false;
        playbackGate = new PlaybackGate(); lastTicks = 0;
        try {
            data = new JSONObject(getIntent().getStringExtra("playback"));
            videoTitle = data.optString("title", "Jellyfin");
            swapped = getSharedPreferences("app",0).getBoolean("swap_eyes."+getIntent().getStringExtra("item"),false);
            comfortMono = getSharedPreferences("app",0).getBoolean("comfort_mono."+getIntent().getStringExtra("item"),false);
            alignmentDegrees = QuestPreferences.stereoAlignment(getSharedPreferences("app",0).getFloat("stereo_alignment."+getIntent().getStringExtra("item"),0f));
            server = getIntent().getStringExtra("server"); device = getIntent().getStringExtra("device"); item = getIntent().getStringExtra("item");
        } catch (Exception e) { fail("Unable to read the selected playback source."); }
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); deliverOutcome(); setIntent(intent); loadPlaybackIntent();
    }
    @Override protected void onResume() {
        super.onResume(); android.util.Log.i("Jellyfin3D", "VR resumed"); if (data == null) return; resumed = true;
        final int current = ++generation;
        final long epoch = nativeArm();
        xrEpoch = epoch; videoLayerCount = 0; videoLayerSubmitted = false; sphericalLayerSubmitted = false; controlsSubmitted = false;
        prepared = false; readyToPlay = false;
        presentation = new VideoPresentation(); buffering = false; statusLabel = "Preparing…";
        screenStatus = isSpherical() ? (data.optString("projection").equals("Equirectangular180") ? "VR180°" : data.optString("projection").equals("Fisheye") ? "Fisheye" : "VR360°") : String.format(java.util.Locale.ROOT, "%.1f m · %s", getIntent().getFloatExtra("screen_width", 4f), initialCurve() > 0 ? "curved" : "flat");
        updateTransport(current);
        ui.postDelayed(() -> {
            if (resumed && generation == current && playbackGate.canPlay() && !videoLayerSubmitted) fail("Cinema could not present video on the headset. Try reopening Cinema or use the Quest panel.");
        }, 30000);
        xrThread.execute(() -> {
            if (!resumed || current != generation) return;
            String error = nativeRun(data.optInt("width"), data.optInt("height"), data.optString("format"), data.optString("eye_order"), data.optString("projection", "Flat"), swapped, comfortMono, getIntent().getBooleanExtra("passthrough", false), QuestPreferences.screenWidth(getIntent().getFloatExtra("screen_width", 4f)), QuestPreferences.screenDistance(getIntent().getFloatExtra("screen_distance", 2.2f)), epoch);
            ui.post(() -> { if (resumed && current == generation) { if (error != null && !error.isEmpty()) fail("Immersive playback could not start: " + error); else finish(); } });
        });
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        android.util.Log.i("Jellyfin3D", "VR window focus=" + focused);
        if (!focused) interruptPlayback();
    }
    private void interruptPlayback() { playbackGate.interrupt(); applyPlaybackGate(); }
    /** Snapshot artwork only: native rendering positions it inside the movie surface. */
    public byte[] controlsPixels(int hovered, boolean tools, float opacity) {
        return controlsPixelsWithState(hovered,-1,tools,opacity);
    }
    public byte[] controlsPixelsWithState(int hovered, int pressed, boolean tools, float opacity) {
        return PlayerArtwork.pixels(videoTitle, statusLabel, transportTime, audioLabel, subtitleLabel, screenStatus,
            "Pause".equals(playLabel), isSpherical(), buffering || statusLabel.startsWith("Preparing"), progressFraction,
            hovered,pressed,tools,opacity,comfortMono || data.optString("format","Mono").equals("Mono"),swapped,alignmentDegrees,hasStereoAlignment());
    }
    public byte[] environmentPixels() { return PlayerArtwork.environmentPixels(this); }
    /** Empty when Off or between cues so the native layer can omit the overlay. */
    public String currentSubtitleCue() { return subtitleCue == null ? "" : subtitleCue; }
    public byte[] subtitlePixels() { return PlayerArtwork.subtitlePixels(subtitleCue); }
    public float initialAlignment() { return alignmentDegrees; }
    public boolean hasStereoAlignment() { return isSpherical() && (data.optString("format").endsWith("SideBySide") || data.optString("format").endsWith("OverUnder")); }
    public void onXrAlignmentChanged(long epoch, float degrees) {
        if (epoch != xrEpoch) return;
        alignmentDegrees = QuestPreferences.stereoAlignment(degrees);
        final float saved = alignmentDegrees;
        ui.post(() -> { if (epoch == xrEpoch) getSharedPreferences("app",0).edit().putFloat("stereo_alignment."+item,saved).apply(); });
    }
    public void onXrStereoChanged(long epoch, boolean swap, boolean mono) {
        if (epoch != xrEpoch) return;
        swapped=swap;comfortMono=mono;
        ui.post(() -> { if(epoch==xrEpoch) getSharedPreferences("app",0).edit()
            .putBoolean("swap_eyes."+item,swap).putBoolean("comfort_mono."+item,mono).apply(); });
    }
    public void onXrControlsSubmitted(long epoch) { if (epoch == xrEpoch) controlsSubmitted = true; }
    public boolean hasSubmittedControls() { return controlsSubmitted; }
    public void onXrProjectionChanged(long epoch, int coverage, float tilt) {
        if (epoch != xrEpoch) return;
        String label = coverage == 0 ? "Fisheye" : String.format(java.util.Locale.ROOT, "VR%d°", coverage);
        screenStatus = String.format(java.util.Locale.ROOT, "%s · tilt %.0f°", label, tilt);
        ui.post(() -> {
            if (epoch != xrEpoch) return;
            String projection = coverage == 180 ? "Equirectangular180" : coverage == 360 ? "Equirectangular360" : "Fisheye";
            getSharedPreferences("app", 0).edit().putString("projection."+item, projection).apply();
        });
    }
    public void onXrScreenChanged(float width, float distance, float angle) {
        screenStatus = String.format(java.util.Locale.ROOT, "%.1f m · %s", width, angle > 0 ? "curved" : "flat");
        ui.post(() -> getSharedPreferences("app", MODE_PRIVATE).edit()
            .putFloat("screen_width", QuestPreferences.screenWidth(width))
            .putFloat("screen_distance", QuestPreferences.screenDistance(distance)).putFloat("screen_curve", angle).apply());
    }
    public float initialCurve() { return getSharedPreferences("app", MODE_PRIVATE).getFloat("screen_curve", 0f); }
    public boolean isSpherical() { return !data.optString("projection","Flat").equals("Flat"); }
    public boolean isLoft() { return "loft".equals(getIntent().getStringExtra("environment")); }
    /** OpenXR focus is lost when removed or when the system menu takes over, without onPause. */
    public void onXrFocusChanged(long epoch, boolean focused) {
        ui.post(() -> {
            if (!resumed || epoch != xrEpoch) return;
            playbackGate.focus(focused);
            applyPlaybackGate();
            android.util.Log.i("Jellyfin3D", "XR focus=" + focused + " playbackAllowed=" + playbackGate.canPlay());
        });
    }
    private void applyPlaybackGate() {
        if (player == null || !readyToPlay) return;
        try {
            if (playbackGate.canPlay()) { if (!player.isPlaying()) player.start(); }
            else if (player.isPlaying()) player.pause();
            nativePlaybackStatus(xrEpoch, player.isPlaying() && !buffering);
            if (started) { lastTicks = (long)player.getCurrentPosition() * 10000; report("progress", !player.isPlaying()); }
        } catch (IllegalStateException ignored) {}
    }
    public boolean isVideoPlaying() { return player != null && readyToPlay && player.isPlaying(); }
    public void onXrSeek(int fraction) {
        ui.post(() -> {
            if (!resumed || !readyToPlay || player == null) return;
            try {
                int duration = player.getDuration();
                if (duration > 0) { presentation.seeking(true); publishPresentation(); player.seekTo((long)duration * Math.max(0, Math.min(1000, fraction)) / 1000, MediaPlayer.SEEK_CLOSEST); }
            } catch (IllegalStateException ignored) {}
        });
    }
    private void updateTransport(int current) {
        if (!resumed || generation != current) return;
        if (player != null && prepared) try {
            int position = player.getCurrentPosition(), duration = player.getDuration();
            boolean playing = readyToPlay && player.isPlaying();
            presentation.observePosition(position, playing, android.os.SystemClock.elapsedRealtime()); publishPresentation();
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - diagnosticAt >= 2000) {
                diagnosticAt = now;
                if (mediaSource != null) android.util.Log.i("Jellyfin3D", "Video range cache "+mediaSource.diagnostics());
                android.os.PersistableBundle metrics = player.getMetrics();
                android.util.Log.i("Jellyfin3D", "Video decoder="+metrics.getString(MediaPlayer.MetricsConstants.CODEC_VIDEO,"pending")+" frames="+metrics.getInt(MediaPlayer.MetricsConstants.FRAMES,-1)+" dropped="+metrics.getInt(MediaPlayer.MetricsConstants.FRAMES_DROPPED,-1));
                android.util.Log.i("Jellyfin3D", "Video progress ms="+position+" playing="+playing+" buffered="+bufferedPercent+" layers="+videoLayerCount+" "+presentation.diagnostics());
            }
            playLabel = playing ? "Pause" : "Play";
            progressFraction = duration > 0 ? Math.max(0f, Math.min(1f, (float)position / duration)) : 0f;
            transportTime = clock(position) + " / " + clock(duration);
            statusLabel = !readyToPlay || presentation.state() == 0 ? "Preparing…" : buffering ? "Buffering…" : playing ? "Playing" : "Paused";
            if (externalSubtitleActive) {
                String next = SrtSubtitles.at(externalCues, position);
                if (next == null) next = "";
                if (!next.equals(subtitleCue)) subtitleCue = next;
            }
            nativePlaybackStatus(xrEpoch, playing && !buffering);
        } catch (IllegalStateException ignored) {}
        ui.postDelayed(() -> updateTransport(current), 250);
    }
    private void publishPresentation() {
        buffering = presentation.waiting(); nativeVideoState(xrEpoch, presentation.state());
    }
    private static String clock(int millis) { int seconds = Math.max(0, millis / 1000); return seconds >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60) : String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60); }
    private void fail(String message) {
        android.util.Log.e("Jellyfin3D", message);
        failure = message;
        finish();
    }
    /** Called by the native OpenXR thread after the session and surface are ready. */
    public void onXrSurface(Surface nativeSurface) {
        ui.post(() -> {
            if (!resumed || isFinishing()) { nativeSurface.release(); return; }
            surface = nativeSurface;
            try {
                if (player != null) {
                    player.setSurface(surface);
                    android.util.Log.i("Jellyfin3D", "Video surface rebound");
                    if (awaitingResizedSurface) { awaitingResizedSurface = false; beginPlayback(player); }
                    return;
                }
                player = new MediaPlayer(); player.setSurface(surface);
                HashMap<String, String> headers = new HashMap<>(); headers.put("Authorization", data.getString("authorization")); headers.put("android-allow-cross-domain-redirect", "0");
                if (data.optString("method").equals("DirectPlay")) {
                    mediaSource = new HttpMediaDataSource(data.getString("url"), data.getString("authorization"));
                    player.setDataSource(mediaSource);
                } else player.setDataSource(this, Uri.parse(data.getString("url")), headers);
                player.setOnTimedTextListener((mp, text) -> {
                    if (!resumed || player != mp || externalSubtitleActive) return;
                    CharSequence value = text != null ? text.getText() : null;
                    subtitleCue = value == null ? "" : value.toString().trim();
                });
                player.setOnInfoListener((mp, what, extra) -> {
                    if (!resumed || player != mp) return false;
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && resumed && player == mp && !started) {
                        presentation.firstFrame(); publishPresentation();
                        android.util.Log.i("Jellyfin3D", "Decoder produced first video frame");
                        lastTicks = (long)mp.getCurrentPosition() * 10000;
                    }
                    android.util.Log.i("Jellyfin3D", "Video info="+what+" extra="+extra);
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { presentation.buffering(true); publishPresentation(); }
                    else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) { presentation.buffering(false); publishPresentation(); }
                    return false;
                });
                player.setOnBufferingUpdateListener((mp, percent) -> { if (player == mp) bufferedPercent = percent; });
                player.setOnSeekCompleteListener(mp -> {
                    if (player != mp) return;
                    android.util.Log.i("Jellyfin3D", "Video seek complete ms="+mp.getCurrentPosition());
                    presentation.seeking(false); publishPresentation();
                    Runnable completion = afterSeek; afterSeek = null;
                    if (completion != null) completion.run();
                    else if (started) { lastTicks = (long)mp.getCurrentPosition() * 10000; report("progress", !mp.isPlaying()); }
                });
                player.setOnPreparedListener(mp -> {
                    if (!resumed || player != mp) return;
                    prepared = true;
                    int width = mp.getVideoWidth(), height = mp.getVideoHeight();
                    android.util.Log.i("Jellyfin3D", "Prepared video " + width + "x" + height);
                    refreshSubtitleTracks(mp);
                    if (SurfacePreparation.needsResize(data.optInt("width"), data.optInt("height"), width, height)) {
                        // Rebind while the decoder is prepared but before it starts producing buffers.
                        awaitingResizedSurface = true;
                        nativeVideoSize(xrEpoch, width, height);
                    } else beginPlayback(mp);
                });
                player.setOnCompletionListener(mp -> { if (player == mp) { lastTicks = (long)mp.getDuration() * 10000; completed = true; finish(); } });
                player.setOnErrorListener((mp, what, extra) -> { fail("The headset could not play this video (" + what + ", " + extra + "). Try the 2D preview or another source."); return true; });
                player.prepareAsync();
            } catch (Exception e) { fail("Unable to open the video. Check the server connection and try again."); }
        });
    }
    /** A decoder callback alone is not proof that a compositor layer was submitted. */
    public void onXrVideoLayerSubmitted(long epoch) {
        ui.post(() -> {
            if (!resumed || epoch != xrEpoch || player == null || videoLayerSubmitted) return;
            videoLayerSubmitted = true; started = true;
            lastTicks = (long)player.getCurrentPosition() * 10000;
            report("start", !player.isPlaying()); scheduleProgress(generation);
        });
    }
    public void onXrSphericalLayerSubmitted(long epoch) {
        if (epoch == xrEpoch) sphericalLayerSubmitted = true;
    }
    public boolean hasSubmittedSphericalLayer() { return sphericalLayerSubmitted; }
    public void onXrPresentationChanged(long epoch,int layers,boolean mono) { if(epoch==xrEpoch) videoLayerCount=layers; }
    public int currentVideoLayerCount() { return videoLayerCount; }
    public boolean hasSubmittedVideoLayer() { return videoLayerSubmitted; }
    private void beginPlayback(MediaPlayer mp) {
        long resumeMs = Math.max(lastTicks, data.optLong("resume")) / 10000L;
        Runnable begin = () -> {
            if (!resumed || isFinishing() || player != mp) return;
            readyToPlay = true; applyPlaybackGate();
            int current = generation;
            ui.postDelayed(() -> {
                if (resumed && current == generation && player == mp && playbackGate.canPlay() && !videoLayerSubmitted)
                    fail("Cinema did not present a video frame. Try reopening Cinema or use the Quest panel.");
            }, 15000);
        };
        if (resumeMs > 0 && resumeMs <= Integer.MAX_VALUE) {
            android.util.Log.i("Jellyfin3D", "Video resume seek ms="+resumeMs);
            afterSeek = begin; presentation.seeking(true); publishPresentation();
            mp.seekTo(resumeMs, MediaPlayer.SEEK_CLOSEST);
        } else begin.run();
    }
    /** Detach the producer on the UI thread before OpenXR replaces its swapchain. */
    public boolean onXrDetachSurface() {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean detached = new java.util.concurrent.atomic.AtomicBoolean(false);
        ui.post(() -> {
            try {
                if (resumed && player != null) {
                    player.setSurface(null);
                    if (surface != null) { surface.release(); surface = null; }
                    detached.set(true);
                }
            } catch (IllegalStateException ignored) {} finally { latch.countDown(); }
        });
        try { return latch.await(3, java.util.concurrent.TimeUnit.SECONDS) && detached.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }
    /** Controller shortcuts delivered by the OpenXR action set. */
    public void onXrCommand(int command) {
        ui.post(() -> {
            if (!resumed) return;
            if (command == 4) { finish(); return; }
            if (!readyToPlay || player == null) return;
            try {
                if (command == 0) {
                    playbackGate.toggle(); applyPlaybackGate();
                } else if (command == 3) {
                    MediaPlayer.TrackInfo[] tracks = player.getTrackInfo();
                    int selected = player.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                    java.util.ArrayList<Integer> audio = new java.util.ArrayList<>();
                    for (int i = 0; i < tracks.length; i++) {
                        if (tracks[i].getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) audio.add(i);
                    }
                    int[] indices = new int[audio.size()];
                    for (int i = 0; i < indices.length; i++) indices[i] = audio.get(i);
                    int choice = AudioTrackSelector.next(indices, selected);
                    if (choice >= 0) { player.selectTrack(choice); audioLabel = "Audio " + tracks[choice].getLanguage(); }
                    else audioLabel = "No audio";
                } else if (command == 5) {
                    cycleSubtitleTrack();
                } else if (command == 1 || command == 2) {
                    int position = player.getCurrentPosition();
                    long target = Math.max(0L, (long)position + (command == 1 ? -10000L : 10000L));
                    int duration = player.getDuration();
                    if (duration > 0) target = Math.min(target, duration);
                    presentation.seeking(true); publishPresentation(); player.seekTo(Math.min(target, Integer.MAX_VALUE), MediaPlayer.SEEK_CLOSEST);
                }
            } catch (IllegalStateException e) { Toast.makeText(this, "Playback control unavailable", Toast.LENGTH_SHORT).show(); }
        });
    }
    private void refreshSubtitleTracks(MediaPlayer mp) {
        try {
            MediaPlayer.TrackInfo[] tracks = mp.getTrackInfo();
            java.util.ArrayList<Integer> ids = new java.util.ArrayList<>();
            for (int i = 0; i < tracks.length; i++) {
                int type = tracks[i].getTrackType();
                if (type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                    || type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) ids.add(i);
            }
            subtitleTracks = new int[ids.size()];
            for (int i = 0; i < ids.size(); i++) subtitleTracks[i] = ids.get(i);
            int selected = -1;
            try { selected = mp.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT); } catch (RuntimeException ignored) {}
            if (selected < 0) {
                try { selected = mp.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE); } catch (RuntimeException ignored) {}
            }
            boolean known = false;
            for (int id : subtitleTracks) if (id == selected) { known = true; break; }
            selectedSubtitle = known ? selected : -1;
            if (selectedSubtitle < 0) {
                try { if (selected >= 0) mp.deselectTrack(selected); } catch (RuntimeException ignored) {}
                subtitleCue = "";
            }
            updateSubtitleLabel(mp);
            maybeLoadExternalSubtitles();
        } catch (RuntimeException e) {
            subtitleTracks = new int[0];
            selectedSubtitle = -1;
            subtitleLabel = "No subs";
        }
    }
    private void updateSubtitleLabel(MediaPlayer mp) {
        String language = null;
        if (selectedSubtitle >= 0 && mp != null) {
            try {
                MediaPlayer.TrackInfo[] tracks = mp.getTrackInfo();
                if (selectedSubtitle < tracks.length) language = tracks[selectedSubtitle].getLanguage();
            } catch (RuntimeException ignored) {}
        }
        subtitleLabel = SubtitleTrackSelector.label(subtitleTracks, selectedSubtitle, language);
    }
    private void cycleSubtitleTrack() {
        if (player == null) return;
        if (subtitleTracks.length > 0) {
            applySubtitleSelection(SubtitleTrackSelector.next(subtitleTracks, selectedSubtitle));
            return;
        }
        // No embedded tracks: toggle Jellyfin text delivery when PlaybackInfo listed one.
        if (externalSubtitleActive) {
            externalSubtitleActive = false;
            externalCues = java.util.Collections.emptyList();
            subtitleCue = "";
            subtitleLabel = firstExternalSubtitle() == null ? "No subs" : "Subs off";
        } else if (firstExternalSubtitle() != null) {
            loadExternalSubtitle(firstExternalSubtitle(), true);
        } else {
            subtitleLabel = "No subs";
        }
    }
    private void applySubtitleSelection(int choice) {
        if (player == null) return;
        try {
            if (selectedSubtitle >= 0) {
                try { player.deselectTrack(selectedSubtitle); } catch (RuntimeException ignored) {}
            }
            externalSubtitleActive = false;
            externalCues = java.util.Collections.emptyList();
            subtitleCue = "";
            selectedSubtitle = choice;
            if (choice >= 0) player.selectTrack(choice);
            updateSubtitleLabel(player);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Subtitle track unavailable", Toast.LENGTH_SHORT).show();
            selectedSubtitle = -1;
            subtitleLabel = SubtitleTrackSelector.label(subtitleTracks, -1, null);
        }
    }
    private org.json.JSONObject firstExternalSubtitle() {
        if (data == null) return null;
        org.json.JSONArray streams = data.optJSONArray("subtitles");
        if (streams == null || streams.length() == 0) return null;
        String[] codecs = new String[streams.length()];
        boolean[] takeNow = new boolean[streams.length()];
        org.json.JSONObject[] objects = new org.json.JSONObject[streams.length()];
        for (int i = 0; i < streams.length(); i++) {
            org.json.JSONObject stream = streams.optJSONObject(i);
            objects[i] = stream;
            if (stream == null) continue;
            codecs[i] = stream.optString("codec");
            takeNow[i] = stream.optBoolean("is_default", false)
                || stream.optBoolean("is_forced", false)
                || stream.optBoolean("external", false);
        }
        int pick = SubtitleTrackSelector.preferredText(codecs, takeNow);
        return pick < 0 ? null : objects[pick];
    }
    private void maybeLoadExternalSubtitles() {
        if (selectedSubtitle >= 0 || subtitleTracks.length > 0 || data == null) {
            if (subtitleTracks.length == 0 && firstExternalSubtitle() == null) subtitleLabel = "No subs";
            return;
        }
        org.json.JSONObject pick = firstExternalSubtitle();
        if (pick == null) { subtitleLabel = "No subs"; return; }
        // Match Jellyfin default/forced selection; otherwise leave Off until Subs is pressed.
        if (pick.optBoolean("is_default", false) || pick.optBoolean("is_forced", false)) {
            loadExternalSubtitle(pick, false);
        } else {
            subtitleLabel = "Subs off";
        }
    }
    private void loadExternalSubtitle(org.json.JSONObject pick, boolean userRequested) {
        final int index = pick.optInt("index", -1);
        final String language = pick.optString("language", "");
        final String codec = pick.optString("codec", "subrip");
        final String authorization;
        try { authorization = data.getString("authorization"); } catch (Exception e) { return; }
        final String sourceId = data.optString("source", "");
        if (userRequested) subtitleLabel = "Subs…";
        subtitleFetch.execute(() -> {
            try {
                String body = fetchSubtitleStream(index, sourceId, codec, authorization);
                java.util.List<SrtSubtitles.Cue> cues = SrtSubtitles.parse(body);
                ui.post(() -> {
                    if (!resumed || selectedSubtitle >= 0) return;
                    externalCues = cues;
                    externalSubtitleActive = !cues.isEmpty();
                    subtitleLabel = externalSubtitleActive
                        ? SubtitleTrackSelector.label(new int[]{0}, 0, language)
                        : (userRequested ? "No subs" : SubtitleTrackSelector.label(new int[]{0}, -1, language));
                    if (!externalSubtitleActive) subtitleCue = "";
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (!resumed) return;
                    externalSubtitleActive = false;
                    externalCues = java.util.Collections.emptyList();
                    subtitleCue = "";
                    subtitleLabel = "No subs";
                });
            }
        });
    }
    private String fetchSubtitleStream(int index, String sourceId, String codec, String authorization) throws Exception {
        if (index < 0 || server == null || item == null) throw new IllegalArgumentException("subtitle");
        String extension = "srt";
        String lower = codec == null ? "" : codec.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("vtt") || lower.equals("webvtt")) extension = "vtt";
        else if (lower.equals("ass") || lower.equals("ssa")) extension = "ass";
        String base = server.endsWith("/") ? server.substring(0, server.length() - 1) : server;
        String path = base + "/Videos/" + Uri.encode(item) + "/" + Uri.encode(sourceId)
            + "/Subtitles/" + index + "/Stream." + extension;
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(path).openConnection();
        try {
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Authorization", authorization);
            connection.setInstanceFollowRedirects(false);
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new java.io.IOException("subtitle http " + code);
            try (java.io.InputStream in = connection.getInputStream();
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) >= 0) {
                    total += read;
                    if (total > 2_000_000) throw new java.io.IOException("subtitle too large");
                    out.write(buffer, 0, read);
                }
                return out.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }
    // Called on the XR thread before its surface is destroyed.
    public void onXrClosing() {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        ui.post(() -> { releasePlayer(); latch.countDown(); });
        try { latch.await(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    private void releasePlayer() {
        awaitingResizedSurface = false; prepared = false; readyToPlay = false;
        externalSubtitleActive = false; externalCues = java.util.Collections.emptyList();
        subtitleCue = ""; selectedSubtitle = -1; subtitleTracks = new int[0];
        if (mediaSource != null) { mediaSource.close(); mediaSource = null; }
        if (player != null) {
            if (started && !completed) { try { lastTicks = (long)player.getCurrentPosition() * 10000; } catch (IllegalStateException ignored) {} }
            player.release(); player = null;
        }
        if (surface != null) { surface.release(); surface = null; }
        if (started) { report("stop", false); started = false; }
    }
    private void report(String action, boolean paused) {
        try {
            JSONObject req = new JSONObject().put("action", action).put("server", server).put("device", device)
                .put("store", getFilesDir().getAbsolutePath() + "/jellyfin-session.json").put("user_id",data.optString("user_id",""))
                .put("item", item).put("source", data.getString("source")).put("session", data.opt("session"))
                .put("ticks", lastTicks).put("paused", paused).put("method", data.optString("method", "DirectPlay"));
            String raw = req.toString(); reports.execute(() -> MainActivity.nativeRequest(raw));
        } catch (Exception ignored) {}
    }
    private void scheduleProgress(int current) {
        ui.postDelayed(() -> {
            if (current != generation || !resumed || player == null || !started) return;
            lastTicks = (long)player.getCurrentPosition() * 10000; report("progress", !player.isPlaying()); scheduleProgress(current);
        }, 10000);
    }
    @Override protected void onPause() {
        android.util.Log.i("Jellyfin3D", "VR paused");
        playbackGate.focus(false);
        resumed = false; generation++;
        releasePlayer();
        nativeStop();
        super.onPause();
    }
    private void deliverOutcome() {
        if (outcomeReported) return;
        outcomeReported = true;
        android.os.ResultReceiver receiver = getIntent().getParcelableExtra("cinema_result");
        if (receiver != null) {
            Bundle result = new Bundle(); if (failure != null) result.putString("error", failure);
            receiver.send(failure == null ? RESULT_OK : RESULT_CANCELED, result);
        }
    }
    @Override protected void onDestroy() {
        unregisterReceiver(screenOff);
        if (!isChangingConfigurations()) deliverOutcome();
        xrThread.shutdown(); reports.shutdown(); subtitleFetch.shutdown(); super.onDestroy();
    }
}
