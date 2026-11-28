package app.openrecord.recording;

import android.content.ContentValues;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class ProjectionRecorder {
    private static final String TAG = "OpenRecord";
    private final Context context;
    private final MediaProjection projection;
    private final String resolution;
    private final int fps;
    private final int bitrate;
    private final String audioMode;
    private final int channels;
    private int audioChannels = 1;

    private MediaCodec videoCodec;
    private MediaCodec audioCodec;
    private AudioRecord audioRecord;
    private VirtualDisplay virtualDisplay;
    private MediaMuxer muxer;
    private ParcelFileDescriptor pfd;
    private android.net.Uri outputUri;
    private android.view.Surface inputSurface;
    private Thread videoThread;
    private Thread audioThread;
    private volatile boolean stopping;
    private volatile boolean released;
    private volatile boolean paused;
    public interface FailureListener { void onFailure(Throwable error); }
    private final FailureListener failureListener;
    private boolean muxerStarted;
    private boolean hasAudio;
    private int videoTrack = -1;
    private int audioTrack = -1;
    private final Object muxerLock = new Object();

    public ProjectionRecorder(Context context, MediaProjection projection, String resolution,
                              int fps, int bitrate, String audioMode, int channels, FailureListener failureListener) {
        this.context = context.getApplicationContext();
        this.projection = projection;
        this.resolution = resolution;
        this.fps = fps <= 0 ? 30 : Math.max(24, Math.min(60, fps));
        this.bitrate = Math.max(500_000, Math.min(40_000_000, bitrate));
        this.audioMode = audioMode;
        this.channels = channels == 1 ? 1 : 2;
        this.failureListener = failureListener;
        this.hasAudio = !"NONE".equals(audioMode);
    }

    public void start() throws Exception {
        if ("INTERNAL".equals(audioMode) && Build.VERSION.SDK_INT < 29)
            throw new IllegalStateException("Захват звука телефона доступен с Android 10");

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int sourceW = Math.max(2, metrics.widthPixels);
        int sourceH = Math.max(2, metrics.heightPixels);
        int edge = "144p".equals(resolution) ? 144 : "240p".equals(resolution) ? 240 :
                "360p".equals(resolution) ? 360 : "480p".equals(resolution) ? 480 :
                "720p".equals(resolution) ? 720 : "1440p".equals(resolution) ? 1440 : 1080;
        float scale = Math.min(1f, edge / (float) Math.max(sourceW, sourceH));
        int width = even(sourceW * scale);
        int height = even(sourceH * scale);

        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, "OpenRecord_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4");
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/OpenRecord");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
        }
        outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (outputUri == null) throw new IllegalStateException("Не удалось создать MP4 в Movies/OpenRecord");
        pfd = context.getContentResolver().openFileDescriptor(outputUri, "w");
        if (pfd == null) throw new IllegalStateException("Не удалось открыть MP4");

        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        MediaFormat videoFormat = MediaFormat.createVideoFormat("video/avc", width, height);
        videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        videoFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        videoFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        videoCodec = MediaCodec.createEncoderByType("video/avc");
        videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = videoCodec.createInputSurface();
        videoCodec.start();

        if (hasAudio) setupAudio();

        virtualDisplay = projection.createVirtualDisplay("OpenRecord", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null);
        if (virtualDisplay == null) throw new IllegalStateException("Не удалось создать VirtualDisplay");

        videoThread = new Thread(() -> runWorker(this::drainVideo), "OpenRecord-Video");
        videoThread.start();
        if (hasAudio) {
            audioThread = new Thread(() -> runWorker(this::captureAndDrainAudio), "OpenRecord-Audio");
            audioThread.start();
        }
        Log.i(TAG, "Capture started " + width + "x" + height + " " + fps + "fps, audio=" + audioMode);
    }

    private void setupAudio() throws Exception {
        // Microphone capture is mono for maximum device compatibility.
        // Playback capture may use stereo when explicitly selected.
        int outputChannels = "MIC".equals(audioMode) ? 1 : channels;
        audioChannels = outputChannels;
        int channelMask = outputChannels == 1 ? AudioFormat.CHANNEL_IN_MONO : AudioFormat.CHANNEL_IN_STEREO;
        AudioFormat audioFormat = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(44100)
                .setChannelMask(channelMask)
                .build();
        int min = AudioRecord.getMinBufferSize(44100, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        int bufferSize = Math.max(min * 2, 16384);
        AudioRecord.Builder builder = new AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSize);
        if ("INTERNAL".equals(audioMode)) {
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            builder.setAudioPlaybackCaptureConfig(config);
        } else {
            builder.setAudioSource(android.media.MediaRecorder.AudioSource.MIC);
        }
        audioRecord = builder.build();
        if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED)
            throw new IllegalStateException("Android не смог инициализировать захват аудио");

        MediaFormat format = MediaFormat.createAudioFormat("audio/mp4a-latm", 44100, outputChannels);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferSize);
        audioCodec = MediaCodec.createEncoderByType("audio/mp4a-latm");
        audioCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        audioCodec.start();
        audioRecord.startRecording();
    }

    public void pause() {
        if (paused || stopping) return;
        paused = true;
        if (virtualDisplay != null) virtualDisplay.setSurface(null);
    }

    public void resume() {
        if (!paused || stopping) return;
        paused = false;
        if (virtualDisplay != null) virtualDisplay.setSurface(inputSurface);
    }

    public void stop(boolean delete) {
        if (released) return;
        stopping = true;
        try { if (audioRecord != null && audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop(); } catch (Exception ignored) {}
        try { if (videoCodec != null) videoCodec.signalEndOfInputStream(); } catch (Exception e) { Log.w(TAG, "Video EOS", e); }
        join(audioThread);
        join(videoThread);
        releaseResources(delete);
        released = true;
    }

    private interface Worker { void run(); }

    private void runWorker(Worker worker) {
        try {
            worker.run();
        } catch (Throwable error) {
            Log.e(TAG, "Encoder worker failed", error);
            stopping = true;
            if (failureListener != null) failureListener.onFailure(error);
        }
    }

    private void captureAndDrainAudio() {
        byte[] pcm = new byte[8192];
        long totalBytes = 0;
        boolean eosQueued = false;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            if (!stopping && !paused) {
                int read = audioRecord.read(pcm, 0, pcm.length);
                if (read > 0) {
                    int input = audioCodec.dequeueInputBuffer(10000);
                    if (input >= 0) {
                        ByteBuffer buffer = audioCodec.getInputBuffer(input);
                        if (buffer != null) {
                            buffer.clear();
                            int count = Math.min(read, buffer.remaining());
                            buffer.put(pcm, 0, count);
                            long pts = totalBytes * 1_000_000L / (44100L * audioChannels * 2L);
                            audioCodec.queueInputBuffer(input, 0, count, pts, 0);
                            totalBytes += count;
                        }
                    }
                }
            } else if (stopping && !eosQueued) {
                int input = audioCodec.dequeueInputBuffer(10000);
                if (input >= 0) {
                    long pts = totalBytes * 1_000_000L / (44100L * channels * 2L);
                    audioCodec.queueInputBuffer(input, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    eosQueued = true;
                }
            }
            int output = audioCodec.dequeueOutputBuffer(info, 10000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    audioTrack = muxer.addTrack(audioCodec.getOutputFormat());
                    maybeStartMuxer();
                }
            } else if (output >= 0) {
                ByteBuffer data = audioCodec.getOutputBuffer(output);
                if (data != null && info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    data.position(info.offset);
                    data.limit(info.offset + info.size);
                    writeSample(audioTrack, data, info);
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                audioCodec.releaseOutputBuffer(output, false);
                if (eos) break;
            }
            if (stopping && eosQueued && output == MediaCodec.INFO_TRY_AGAIN_LATER) {
                // Keep draining until the encoder emits EOS.
            }
        }
    }

    private void drainVideo() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean eos = false;
        while (!eos) {
            int output = videoCodec.dequeueOutputBuffer(info, 10000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    videoTrack = muxer.addTrack(videoCodec.getOutputFormat());
                    maybeStartMuxer();
                }
            } else if (output >= 0) {
                ByteBuffer data = videoCodec.getOutputBuffer(output);
                if (data != null && info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    data.position(info.offset);
                    data.limit(info.offset + info.size);
                    writeSample(videoTrack, data, info);
                }
                eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                videoCodec.releaseOutputBuffer(output, false);
            }
        }
    }

    private void maybeStartMuxer() {
        if (!muxerStarted && videoTrack >= 0 && (!hasAudio || audioTrack >= 0)) {
            muxer.start();
            muxerStarted = true;
            muxerLock.notifyAll();
        }
    }

    private void writeSample(int track, ByteBuffer data, MediaCodec.BufferInfo info) {
        synchronized (muxerLock) {
            long until = System.currentTimeMillis() + 8000;
            while (!muxerStarted && !stopping && System.currentTimeMillis() < until) {
                try { muxerLock.wait(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            if (muxerStarted && track >= 0) {
                try { muxer.writeSampleData(track, data, info); }
                catch (Exception e) { Log.e(TAG, "Muxer write failed", e); stopping = true; }
            }
        }
    }

    private void releaseResources(boolean delete) {
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
        virtualDisplay = null;
        try { if (audioRecord != null) audioRecord.release(); } catch (Exception ignored) {}
        audioRecord = null;
        try { if (audioCodec != null) { audioCodec.stop(); audioCodec.release(); } } catch (Exception ignored) {}
        audioCodec = null;
        try { if (videoCodec != null) { videoCodec.stop(); videoCodec.release(); } } catch (Exception ignored) {}
        videoCodec = null;
        try { if (inputSurface != null) inputSurface.release(); } catch (Exception ignored) {}
        inputSurface = null;
        try { if (muxer != null && muxerStarted) muxer.stop(); } catch (Exception e) { Log.w(TAG, "Muxer stop", e); }
        try { if (muxer != null) muxer.release(); } catch (Exception ignored) {}
        muxer = null;
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
        pfd = null;
        if (outputUri != null) {
            if (delete || !muxerStarted) {
                try { context.getContentResolver().delete(outputUri, null, null); } catch (Exception ignored) {}
            } else if (Build.VERSION.SDK_INT >= 29) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Video.Media.IS_PENDING, 0);
                try { context.getContentResolver().update(outputUri, done, null, null); } catch (Exception ignored) {}
            }
        }
        outputUri = null;
    }

    private static int even(float value) {
        int v = Math.max(2, (int) value);
        return v - (v & 1);
    }
    private static void join(Thread thread) {
        if (thread == null) return;
        try { thread.join(7000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
