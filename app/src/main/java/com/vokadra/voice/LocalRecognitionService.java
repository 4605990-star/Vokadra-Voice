// SPDX-License-Identifier: GPL-3.0-or-later
package com.vokadra.voice;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.ContextParams;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.HashMap;
import java.util.concurrent.Executors;

public final class LocalRecognitionService extends RecognitionService {
    private static final String HOST = "offline.vokadra-voice.invalid";
    private static final String PROGRESS_KEY = "com.vokadra.voice.PROGRESS";
    private static final String DICTATION_KEY = "com.vokadra.voice.DICTATION";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private Models models;
    private Session active;
    private volatile Session decoding;
    private WebView web;
    private boolean pageReady;
    private int nextId;

    private static final class Session {
        final int id;
        final Callback callback;
        final String language;
        final boolean dictation;
        final ParcelFileDescriptor input;
        volatile boolean canceled;
        volatile boolean finish;
        volatile byte[] audio;
        Session(int id, Callback callback, String language, boolean dictation, ParcelFileDescriptor input) {
            this.id = id;
            this.callback = callback;
            this.language = language;
            this.dictation = dictation;
            this.input = input;
        }
        void closeInput() {
            if (input != null) try { input.close(); } catch (IOException ignored) {}
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        models = new Models(this);
    }

    @Override public void onStartListening(Intent intent, Callback callback) {
        if (active != null) {
            send(() -> callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY));
            return;
        }
        String requested = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        String language = Locale.forLanguageTag(requested == null ? "ru" : requested).getLanguage();
        if (!language.equals("ru") && !language.equals("zh")) {
            send(() -> callback.error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED));
            return;
        }
        ParcelFileDescriptor input = Build.VERSION.SDK_INT >= 33
            ? intent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ParcelFileDescriptor.class) : null;
        if (input == null && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            send(() -> callback.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS));
            return;
        }
        if (input != null && (intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Capture.RATE) != Capture.RATE
                || intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1) != 1
                || intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, 2) != 2)) {
            try { input.close(); } catch (IOException ignored) {}
            send(() -> callback.error(SpeechRecognizer.ERROR_AUDIO));
            return;
        }
        Context microphone = Build.VERSION.SDK_INT >= 31
            ? createContext(new ContextParams.Builder().setNextAttributionSource(callback.getCallingAttributionSource()).build())
            : this;
        var session = new Session(++nextId, callback, language, intent.getBooleanExtra(DICTATION_KEY, false), input);
        active = session;
        worker.execute(() -> record(session, microphone));
    }

    private void record(Session session, Context microphone) {
        try {
            models.ensure(session.language.equals("ru") ? Models.RU : Models.ZH, percent -> progress(session, percent));
            if (session.canceled) return;
            models.ensure(Models.VAD, percent -> progress(session, 100));
        } catch (Exception error) {
            main.post(() -> fail(session, SpeechRecognizer.ERROR_NETWORK));
            return;
        }
        try {
            if (session.canceled) return;
            Capture.Listener listener = new Capture.Listener() {
                    @Override public void listening() { post(session, () -> session.callback.readyForSpeech(new Bundle())); }
                    @Override public void speech() { post(session, session.callback::beginningOfSpeech); }
                    @Override public void level(float level) { post(session, () -> session.callback.rmsChanged(level)); }
                };
            byte[] audio;
            if (session.input == null) {
                audio = Capture.record(microphone, session.dictation, () -> session.canceled, () -> session.finish, listener);
            } else {
                try (var input = new ParcelFileDescriptor.AutoCloseInputStream(session.input)) {
                    audio = Capture.supplied(input, session.dictation, () -> session.canceled, () -> session.finish, listener);
                }
            }
            main.post(() -> decode(session, audio));
        } catch (SecurityException error) {
            main.post(() -> fail(session, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS));
        } catch (IOException | RuntimeException error) {
            main.post(() -> fail(session, SpeechRecognizer.ERROR_AUDIO));
        }
    }

    private void progress(Session session, int percent) {
        Bundle report = new Bundle();
        report.putInt(PROGRESS_KEY, percent);
        post(session, () -> session.callback.partialResults(report));
    }

    @Override public void onStopListening(Callback callback) {
        if (active != null && active.callback == callback && active.input == null) active.finish = true;
    }

    @Override public void onCancel(Callback callback) {
        if (active == null || active.callback != callback) return;
        active.canceled = true;
        active.closeInput();
        active.audio = null;
        if (decoding == active) abandonDecoder();
        active = null;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void decode(Session session, byte[] audio) {
        if (active != session || session.canceled) return;
        if (audio.length == 0) {
            fail(session, SpeechRecognizer.ERROR_NO_MATCH);
            return;
        }
        session.audio = audio;
        decoding = session;
        send(session.callback::endOfSpeech);
        if (web == null) {
            web = new WebView(this);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setAllowFileAccess(false);
            web.getSettings().setAllowContentAccess(false);
            web.addJavascriptInterface(new NativeSpeech(), "NativeSpeech");
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return true;
                }
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    return localResponse(request);
                }
            });
            web.loadUrl("https://" + HOST + "/");
        } else if (pageReady) runDecode();
        main.postDelayed(() -> {
            if (decoding == session) {
                abandonDecoder();
                fail(session, SpeechRecognizer.ERROR_SERVER);
            }
        }, 45000);
    }

    private void runDecode() {
        Session session = decoding;
        if (web != null && session != null) {
            web.evaluateJavascript("window.recognize(" + session.id + ",'" + session.language + "')", null);
        }
    }

    private WebResourceResponse localResponse(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (!"GET".equals(request.getMethod()) || !"https".equals(uri.getScheme()) || !HOST.equals(uri.getHost())
                || uri.getQuery() != null || uri.getPort() != -1) return missing();
        try {
            String path = uri.getPath();
            if ("/".equals(path)) return asset("index.html", "text/html");
            if ("/index.js".equals(path)) return asset("index.js", "application/javascript");
            if ("/decoder.js".equals(path)) return asset("decoder.js", "application/javascript");
            if ("/tinyasr.wasm".equals(path)) return asset("tinyasr.wasm", "application/wasm");
            Session session = decoding;
            if (session == null || session.canceled) return missing();
            if ("/vad".equals(path)) return response("application/octet-stream", models.open(Models.VAD));
            if (("/model/" + session.language).equals(path)) {
                return response("application/octet-stream", models.open(session.language.equals("ru") ? Models.RU : Models.ZH));
            }
            byte[] audio = session.audio;
            if (audio != null && ("/audio/" + session.id).equals(path)) {
                return response("application/octet-stream", new ByteArrayInputStream(audio));
            }
        } catch (IOException ignored) {}
        return missing();
    }

    private WebResourceResponse asset(String file, String mime) throws IOException {
        return response(mime, getAssets().open(file));
    }

    private static WebResourceResponse response(String mime, InputStream data) {
        var headers = new HashMap<String, String>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers, data);
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", Collections.emptyMap(),
            new ByteArrayInputStream(new byte[0]));
    }

    private final class NativeSpeech {
        @JavascriptInterface public void ready() {
            main.post(() -> { pageReady = true; runDecode(); });
        }
        @JavascriptInterface public void failure() {
            main.post(() -> {
                Session session = decoding;
                abandonDecoder();
                if (session != null) fail(session, SpeechRecognizer.ERROR_SERVER);
            });
        }
        @JavascriptInterface public void result(int id, String text) {
            main.post(() -> {
                Session session = decoding;
                if (session == null || session.id != id || active != session) return;
                session.audio = null;
                decoding = null;
                if (text == null) {
                    abandonDecoder();
                    fail(session, SpeechRecognizer.ERROR_SERVER);
                } else if (text.trim().isEmpty()) {
                    fail(session, SpeechRecognizer.ERROR_NO_MATCH);
                } else {
                    active = null;
                    Bundle result = new Bundle();
                    result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, new ArrayList<>(Collections.singletonList(text)));
                    send(() -> session.callback.results(result));
                }
            });
        }
    }

    private void abandonDecoder() {
        decoding = null;
        pageReady = false;
        if (web != null) {
            web.removeJavascriptInterface("NativeSpeech");
            web.destroy();
            web = null;
        }
    }

    private void fail(Session session, int code) {
        if (active != session || session.canceled) return;
        active = null;
        session.closeInput();
        session.audio = null;
        send(() -> session.callback.error(code));
    }

    private interface Delivery { void deliver() throws RemoteException; }

    private static void send(Delivery delivery) {
        try { delivery.deliver(); }
        catch (RemoteException ignored) {}
    }

    private void post(Session session, Delivery delivery) {
        main.post(() -> { if (session == active && !session.canceled) send(delivery); });
    }

    @Override public void onDestroy() {
        if (active != null) {
            active.canceled = true;
            active.closeInput();
            active.audio = null;
            active = null;
        }
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        abandonDecoder();
        super.onDestroy();
    }
}
