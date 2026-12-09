// SPDX-License-Identifier: GPL-3.0-or-later
package com.vokadra.voice;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

final class Capture {
    static final int RATE = 16000;
    private static final int FRAME = 640;
    private static final int MAX_SAMPLES = 28 * RATE;

    interface Listener {
        void listening();
        void speech();
        void level(float db);
    }
    interface Reader { int read(short[] frame) throws IOException; }

    @SuppressLint("MissingPermission")
    static byte[] record(Context context, boolean dictation, BooleanSupplier canceled,
                         BooleanSupplier finished, Listener listener) throws IOException {
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalStateException("microphone format");
        var format = new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
        var builder = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(format).setBufferSizeInBytes(Math.max(minimum, FRAME * 4));
        if (Build.VERSION.SDK_INT >= 31) builder.setContext(context);
        AudioRecord input = builder.build();
        try {
            if (input.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("microphone initialization");
            if (canceled.getAsBoolean() || finished.getAsBoolean()) return new byte[0];
            input.startRecording();
            if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("microphone start");
            return collect(frame -> {
                int count = input.read(frame, 0, frame.length);
                if (count < 0) throw new IOException("microphone read");
                return count;
            }, dictation, canceled, finished, listener);
        } finally {
            try { if (input.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) input.stop(); }
            finally { input.release(); }
        }
    }

    static byte[] supplied(InputStream input, boolean dictation, BooleanSupplier canceled,
                           BooleanSupplier finished, Listener listener) throws IOException {
        byte[] bytes = new byte[FRAME * 2];
        return collect(frame -> {
            int filled = 0;
            while (filled < bytes.length) {
                int n = input.read(bytes, filled, bytes.length - filled);
                if (n == -1) break;
                filled += n;
            }
            for (int i = 0; i < filled / 2; i++) frame[i] = (short) ((bytes[2 * i] & 255) | (bytes[2 * i + 1] << 8));
            return filled / 2;
        }, dictation, canceled, finished, listener);
    }

    private static byte[] collect(Reader source, boolean dictation, BooleanSupplier canceled,
                                  BooleanSupplier finished, Listener listener) throws IOException {
        var pcm = ByteBuffer.allocate(MAX_SAMPLES * 4).order(ByteOrder.LITTLE_ENDIAN);
        short[] block = new short[FRAME];
        int size = 0, loud = 0, speechEnd = 0;
        int silenceLimit = (dictation ? 1500 : 2200) * RATE / 1000;
        double floor = 0.000008;
        listener.listening();
        while (size + FRAME <= MAX_SAMPLES && !canceled.getAsBoolean() && !finished.getAsBoolean()) {
            int count = source.read(block);
            if (count == 0) break;
            double sum = 0, squares = 0;
            for (int i = 0; i < count; i++) {
                float value = block[i] / 32768f;
                pcm.putFloat(value);
                sum += value;
                squares += value * value;
            }
            double power = Math.max(0, squares / count - (sum / count) * (sum / count));
            size += count;
            if (size / FRAME % 2 == 0) {
                listener.level((float) Math.max(-12, (10 * Math.log10(power + 1e-10) + 40) / 3));
            }
            if (power >= Math.max(0.000012, floor * 3.5)) {
                loud += count;
                if (loud >= RATE / 12) {
                    if (speechEnd == 0) listener.speech();
                    speechEnd = size;
                }
            } else {
                loud = 0;
                floor += (power - floor) * 0.06;
            }
            if (loud == 0 && size - speechEnd >= (speechEnd == 0 ? 6 * RATE : silenceLimit)) break;
        }
        // A manually stopped or quiet utterance is still sent to TinyASR's own Silero VAD.
        return size >= RATE / 5 && !canceled.getAsBoolean() ? Arrays.copyOf(pcm.array(), size * 4) : new byte[0];
    }
}
