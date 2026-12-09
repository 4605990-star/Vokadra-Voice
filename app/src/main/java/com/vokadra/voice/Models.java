// SPDX-License-Identifier: GPL-3.0-or-later
package com.vokadra.voice;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HttpsURLConnection;

final class Models {
    private static final String ORIGIN = "https://raw.githubusercontent.com/4605990-star/Vokadra-Voice/v1.0.0/models/";
    record Asset(String name, int bytes, String hash) {}
    static final Asset RU = new Asset("en-ru-uk.tzf.gz", 33400935,
        "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53");
    static final Asset ZH = new Asset("zh.tzf.gz", 37248441,
        "5c381dab6ed388ac485c957835e3fe0d67edaebf00c98163b0666dabab478eea");
    static final Asset VAD = new Asset("silero_vad.onnx.gz", 1936861,
        "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13");

    private final File directory;
    Models(Context context) {
        directory = new File(context.getNoBackupFilesDir(), "verified-models-v1");
    }

    private File file(Asset asset) {
        return new File(directory, asset.name());
    }

    void ensure(Asset asset, Progress progress) throws Exception {
        File target = file(asset);
        if (target.isFile() && target.length() == asset.bytes()) return;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("model directory");
        File partial = File.createTempFile("model-", ".part", directory);
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL(ORIGIN + asset.name()).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (connection.getResponseCode() != 200) throw new IOException("model unavailable");
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            int total = 0;
            int reported = -1;
            try (var input = connection.getInputStream(); var output = new FileOutputStream(partial)) {
                byte[] buffer = new byte[65536];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("download interrupted");
                    total += count;
                    if (total > asset.bytes()) throw new IOException("unexpected model length");
                    sha.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                    int percent = total * 100 / asset.bytes();
                    if (percent / 5 != reported) {
                        reported = percent / 5;
                        progress.update(percent);
                    }
                }
                output.getFD().sync();
            }
            StringBuilder hex = new StringBuilder();
            for (byte value : sha.digest()) {
                hex.append(Character.forDigit((value >> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            if (total != asset.bytes() || !asset.hash().equals(hex.toString())) throw new IOException("model digest");
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (connection != null) connection.disconnect();
            partial.delete();
        }
    }

    GZIPInputStream open(Asset asset) throws IOException {
        return new GZIPInputStream(Files.newInputStream(file(asset).toPath()), 32768);
    }

    interface Progress { void update(int percent); }
}
