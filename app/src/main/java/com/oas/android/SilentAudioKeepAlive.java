// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

/** 循环播放静音 PCM：让系统把本应用视为正在播放媒体，降低后台被杀概率。 */
public final class SilentAudioKeepAlive {
    private final AudioTrack track;
    private final Thread thread;
    private volatile boolean running = true;

    private SilentAudioKeepAlive() {
        int rate = 8000;
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) min = 2048;
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build();
        track = new AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(Math.max(min, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        thread = new Thread(this::loop, "oasa-silent-audio");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        byte[] zeros = new byte[1024];
        try {
            track.play();
            while (running) track.write(zeros, 0, zeros.length);
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Silent audio keep-alive stopped", error);
        }
    }

    public static SilentAudioKeepAlive start() {
        try {
            return new SilentAudioKeepAlive();
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Silent audio keep-alive start failed", error);
            return null;
        }
    }

    public static void stop(SilentAudioKeepAlive audio) {
        if (audio != null) audio.shutdown();
    }

    private void shutdown() {
        running = false;
        try { track.stop(); } catch (Throwable ignored) {}
        try { track.release(); } catch (Throwable ignored) {}
        try { thread.join(300); } catch (Throwable ignored) {}
    }
}
