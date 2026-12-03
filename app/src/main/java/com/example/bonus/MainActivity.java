package com.example.bonus;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.OutputStream;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final int REQ_FILE = 1;
    private static final int REQ_MIC = 2;

    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private SpeechRecognizer rec;
    private boolean wantListening = false;
    private boolean onDevice = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) {
                return true; // التطبيق لا يفتح أي موقع
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try {
                    startActivityForResult(p.createIntent(), REQ_FILE);
                } catch (Exception e) {
                    chooser = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && chooser != null) {
            chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            chooser = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_MIC) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                wantListening = true;
                begin(true);
            } else {
                js("onNativeState('perm')");
            }
        }
    }

    @Override
    protected void onDestroy() {
        wantListening = false;
        if (rec != null) rec.destroy();
        super.onDestroy();
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript("window." + code, null));
    }

    private void begin(boolean preferOnDevice) {
        if (rec != null) {
            rec.destroy();
            rec = null;
        }
        if (preferOnDevice && Build.VERSION.SDK_INT >= 31
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
            onDevice = true;
        } else {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                wantListening = false;
                js("onNativeState('unavailable')");
                return;
            }
            rec = SpeechRecognizer.createSpeechRecognizer(this);
            onDevice = false;
        }
        rec.setRecognitionListener(listener);
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        rec.startListening(i);
        js("onNativeState('listening')");
    }

    private void restart(boolean device) {
        web.postDelayed(() -> {
            if (wantListening) begin(device);
        }, 300);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle p) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int t, Bundle p) { }

        @Override
        public void onPartialResults(Bundle b) {
            ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (l != null && !l.isEmpty()) js("onNativeSpeech(" + JSONObject.quote(l.get(0)) + ",false)");
        }

        @Override
        public void onResults(Bundle b) {
            ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (l != null && !l.isEmpty()) js("onNativeSpeech(" + JSONObject.quote(l.get(0)) + ",true)");
            if (wantListening) restart(onDevice);
            else js("onNativeState('idle')");
        }

        @Override
        public void onError(int e) {
            // 12 و 13: اللغة غير مثبتة للتعرف على الجهاز، نجرب الخدمة العادية
            if (onDevice && (e == 12 || e == 13)) {
                if (wantListening) restart(false);
                return;
            }
            // 6 و 7: صمت أو لم يفهم، نكمل الاستماع
            if (e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || e == SpeechRecognizer.ERROR_NO_MATCH) {
                if (wantListening) restart(onDevice);
                else js("onNativeState('idle')");
                return;
            }
            wantListening = false;
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) js("onNativeState('perm')");
            else js("onNativeError(" + e + ")");
            js("onNativeState('idle')");
        }
    };

    private class Bridge {
        @JavascriptInterface
        public void startListening() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                wantListening = true;
                begin(true);
            });
        }

        @JavascriptInterface
        public void stopListening() {
            runOnUiThread(() -> {
                wantListening = false;
                if (rec != null) rec.stopListening();
                js("onNativeState('idle')");
            });
        }

        @JavascriptInterface
        public void saveFile(String base64, String name) {
            try {
                byte[] data = Base64.decode(base64, Base64.DEFAULT);
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE,
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new Exception("no uri");
                try (OutputStream o = getContentResolver().openOutputStream(uri)) {
                    o.write(data);
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "الملف اتحفظ في التنزيلات (Downloads)", Toast.LENGTH_LONG).show());
            } catch (Exception ex) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "ما قدرتش أحفظ الملف", Toast.LENGTH_LONG).show());
            }
        }
    }
}
