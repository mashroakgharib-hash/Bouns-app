package com.example.bonus;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final int REQ_FILE = 1;
    private static final int REQ_MIC = 2;
    private static final int REQ_SCAN = 3;
    private Uri camUri;

    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private SpeechRecognizer rec;
    private boolean wantListening = false;
    private int retries = 0;
    private String lang = "ar-EG";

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
        if (req == REQ_SCAN) {
            if (res != Activity.RESULT_OK) { js("onOcrErr('اتلغى التصوير')"); return; }
            Uri u = (data != null && data.getData() != null) ? data.getData() : camUri;
            if (u == null) { js("onOcrErr('ما لقيتش الصورة')"); return; }
            final Uri uu = u;
            new Thread(() -> runOcr(uu)).start();
            return;
        }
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
                retries = 0;
                begin();
            } else {
                js("onNativeState('perm')");
            }
        }
    }

    @Override
    protected void onPause() {
        wantListening = false;
        destroyRec();
        js("onNativeState('idle')");
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        wantListening = false;
        destroyRec();
        super.onDestroy();
    }

    private void destroyRec() {
        if (!wantListening) mute(false);
        if (rec != null) {
            try { rec.destroy(); } catch (Exception ignored) { }
            rec = null;
        }
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript("window." + code, null));
    }

    private String lastPartial = "";
    private String lastSent = "";
    private boolean muteBeep = true;
    private boolean muted = false;

    private void mute(boolean on) {
        if (on == muted) return;
        muted = on;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            int d = on ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE;
            int[] st = {android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.STREAM_NOTIFICATION};
            for (int x : st) am.adjustStreamVolume(x, d, 0);
        } catch (Exception ignored) { }
    }

    private void begin() { begin(true); }

    private void begin(boolean fresh) {
        if (fresh || rec == null) destroyRec();
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            wantListening = false;
            js("onNativeState('unavailable')");
            return;
        }
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(this);
            rec.setRecognitionListener(listener);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
        if (muteBeep) mute(true);
        lastPartial = "";
        rec.startListening(i);
        js("onNativeState('listening')");
    }

    private void restart(long ms) { restart(ms, true); }

    private void restart(long ms, boolean fresh) {
        web.postDelayed(() -> {
            if (wantListening) begin(fresh);
        }, ms);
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
            retries = 0;
            ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (l != null && !l.isEmpty()) {
                lastPartial = l.get(0);
                js("onNativeSpeech(" + JSONObject.quote(l.get(0)) + ",false)");
            }
        }

        @Override
        public void onResults(Bundle b) {
            retries = 0;
            ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (l != null && !l.isEmpty()) {
                lastSent = l.get(0);
                js("onNativeSpeech(" + JSONObject.quote(l.get(0)) + ",true)");
            }
            lastPartial = "";
            if (wantListening) restart(80, false);
            else js("onNativeState('idle')");
        }

        @Override
        public void onError(int e) {
            if (!lastPartial.isEmpty() && !lastPartial.equals(lastSent)
                    && (e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || e == SpeechRecognizer.ERROR_NO_MATCH)) {
                lastSent = lastPartial;
                js("onNativeSpeech(" + JSONObject.quote(lastPartial) + ",true)");
            }
            lastPartial = "";
            // 6 صمت، 7 ما فهمش: نكمل الاستماع
            if (e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || e == SpeechRecognizer.ERROR_NO_MATCH) {
                if (wantListening) restart(120, false);
                else js("onNativeState('idle')");
                return;
            }
            // 8 المايك مشغول: نستنى شوية
            if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                if (wantListening) restart(800);
                return;
            }
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                wantListening = false;
                js("onNativeState('perm')");
                js("onNativeState('idle')");
                return;
            }
            if (e == 12 || e == 13) {
                if (lang.equals("ar-EG")) { lang = "ar-SA"; if (wantListening) restart(200); return; }
                if (lang.equals("ar-SA")) { lang = "ar"; if (wantListening) restart(200); return; }
            }
            // أي خطأ تاني: نعيد المحاولة كذا مرة قبل ما نوقف
            if (wantListening && retries < 5) {
                retries++;
                js("onNativeState('retry')");
                restart(600L * retries);
                return;
            }
            wantListening = false;
            mute(false);
            js("onNativeError(" + e + ")");
            js("onNativeState('idle')");
        }
    };

    private Bitmap loadBitmap(Uri u) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(u)) { BitmapFactory.decodeStream(in, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > 2600) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bm;
        try (InputStream in = getContentResolver().openInputStream(u)) { bm = BitmapFactory.decodeStream(in, null, o2); }
        int rot = 0;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            int ori = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            if (ori == 6) rot = 90; else if (ori == 3) rot = 180; else if (ori == 8) rot = 270;
        } catch (Exception ignored) { }
        if (rot != 0 && bm != null) {
            Matrix m = new Matrix();
            m.postRotate(rot);
            bm = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
        }
        return bm;
    }

    private void runOcr(Uri u) {
        try {
            File dir = new File(getFilesDir(), "tessdata");
            dir.mkdirs();
            String[] langs = {"ara", "eng"};
            for (String l : langs) {
                File f = new File(dir, l + ".traineddata");
                if (!f.exists() || f.length() < 1000) {
                    try (InputStream in = getAssets().open("tessdata/" + l + ".traineddata");
                         FileOutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
            }
            Bitmap bm = loadBitmap(u);
            if (bm == null) { js("onOcrErr('الصورة مش مفهومة')"); return; }
            TessBaseAPI api = new TessBaseAPI();
            if (!api.init(getFilesDir().getAbsolutePath(), "ara+eng")) { api.recycle(); js("onOcrErr('محرك القراءة ما اشتغلش')"); return; }
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
            api.setImage(bm);
            String text = api.getUTF8Text();
            api.recycle();
            js("onOcr(" + JSONObject.quote(text == null ? "" : text) + ")");
        } catch (Throwable t) {
            js("onOcrErr(" + JSONObject.quote("مش قادر أقرا الصورة: " + t.getClass().getSimpleName()) + ")");
        }
    }

    private void startScan() {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, "scan_" + System.currentTimeMillis() + ".jpg");
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            camUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            cam.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            Intent ch = Intent.createChooser(pick, "صوّر الجدول أو اختار صورة");
            ch.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam});
            startActivityForResult(ch, REQ_SCAN);
        } catch (Exception e) {
            js("onOcrErr('الكاميرا ما فتحتش')");
        }
    }

    private class Bridge {
        @JavascriptInterface
        public void scanPhoto() {
            runOnUiThread(() -> startScan());
        }
        @JavascriptInterface
        public void startListening() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                wantListening = true;
                retries = 0;
                begin();
            });
        }

        @JavascriptInterface
        public void setMute(boolean on) {
            muteBeep = on;
            if (!on) runOnUiThread(() -> mute(false));
        }

        @JavascriptInterface
        public void stopListening() {
            runOnUiThread(() -> {
                wantListening = false;
                mute(false);
                if (rec != null) rec.stopListening();
                js("onNativeState('idle')");
            });
        }

        @JavascriptInterface
        public void saveFile(String base64, String name) {
            try {
                store(Base64.decode(base64, Base64.DEFAULT), name);
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "الملف اتحفظ في التنزيلات (Downloads)", Toast.LENGTH_LONG).show());
            } catch (Exception ex) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "ما قدرتش أحفظ الملف", Toast.LENGTH_LONG).show());
            }
        }

        @JavascriptInterface
        public void shareFile(String base64, String name) {
            try {
                final Uri uri = store(Base64.decode(base64, Base64.DEFAULT), name);
                runOnUiThread(() -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(MIME);
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.setClipData(android.content.ClipData.newRawUri("", uri));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "مشاركة الكشف"));
                });
            } catch (Exception ex) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "ما قدرتش أشارك الملف", Toast.LENGTH_LONG).show());
            }
        }
    }

    private static final String MIME =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private Uri store(byte[] data, String name) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, MIME);
        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new Exception("no uri");
        try (OutputStream o = getContentResolver().openOutputStream(uri)) {
            o.write(data);
        }
        return uri;
    }
}
