package com.example.bonus;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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

import org.json.JSONArray;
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
    private Bitmap lastBin;
    private boolean waitingLens = false;
    private String clipBefore = "";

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

    private Bitmap binarize(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] g = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            g[i] = (int) (0.299 * ((c >> 16) & 255) + 0.587 * ((c >> 8) & 255) + 0.114 * (c & 255));
        }
        int W = w + 1;
        int[] integ = new int[W * (h + 1)];
        for (int y = 0; y < h; y++) {
            int row = 0;
            for (int x = 0; x < w; x++) {
                row += g[y * w + x];
                integ[(y + 1) * W + (x + 1)] = integ[y * W + (x + 1)] + row;
            }
        }
        int r = Math.max(15, w / 80);
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r), y1 = Math.min(h, y + r + 1);
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - r), x1 = Math.min(w, x + r + 1);
                long sum = (long) integ[y1 * W + x1] - integ[y0 * W + x1] - integ[y1 * W + x0] + integ[y0 * W + x0];
                int mean = (int) (sum / ((long) (x1 - x0) * (y1 - y0)));
                px[y * w + x] = g[y * w + x] < mean * 0.86 ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        int minH = Math.max(40, w / 25), minV = Math.max(40, w / 28);
        for (int y = 0; y < h; y++) {
            int x = 0;
            while (x < w) {
                if (px[y * w + x] == 0xFF000000) {
                    int s = x;
                    while (x < w && px[y * w + x] == 0xFF000000) x++;
                    if (x - s >= minH) for (int k = s; k < x; k++) px[y * w + k] = 0xFFFFFFFE;
                } else x++;
            }
        }
        for (int x = 0; x < w; x++) {
            int y = 0;
            while (y < h) {
                if (px[y * w + x] == 0xFF000000 || px[y * w + x] == 0xFFFFFFFE) {
                    int s = y;
                    while (y < h && (px[y * w + x] == 0xFF000000 || px[y * w + x] == 0xFFFFFFFE)) y++;
                    if (y - s >= minV) for (int k = s; k < y; k++) px[k * w + x] = 0xFFFFFFFE;
                } else y++;
            }
        }
        for (int i = 0; i < px.length; i++) if (px[i] == 0xFFFFFFFE) px[i] = 0xFFFFFFFF;
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    private void runOcr(Uri u) {
        try {
            File dir = new File(getFilesDir(), "tessdata");
            dir.mkdirs();
            File mark = new File(dir, "v2.ok");
            if (!mark.exists()) {
                for (String l : new String[]{"ara", "eng"}) {
                    try (InputStream in = getAssets().open("tessdata/" + l + ".traineddata");
                         FileOutputStream out = new FileOutputStream(new File(dir, l + ".traineddata"))) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
                mark.createNewFile();
            }
            Bitmap bm = loadBitmap(u);
            if (bm == null) { js("onOcrErr('الصورة مش مفهومة')"); return; }
            Bitmap bin = binarize(bm);
            bm.recycle();
            lastBin = bin;
            TessBaseAPI a = new TessBaseAPI();
            if (!a.init(getFilesDir().getAbsolutePath(), "ara+eng")) { a.recycle(); js("onOcrErr('محرك القراءة ما اشتغلش')"); return; }
            a.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
            a.setImage(bin);
            String hA = a.getHOCRText(0);
            a.recycle();
            TessBaseAPI d = new TessBaseAPI();
            String hB = "";
            if (d.init(getFilesDir().getAbsolutePath(), "eng")) {
                d.setVariable(TessBaseAPI.VAR_CHAR_WHITELIST, "0123456789");
                d.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
                d.setImage(bin);
                hB = d.getHOCRText(0);
            }
            d.recycle();
            js("onOcr2(" + JSONObject.quote(hA == null ? "" : hA) + "," + JSONObject.quote(hB == null ? "" : hB) + ")");
        } catch (Throwable t) {
            js("onOcrErr(" + JSONObject.quote("مش قادر أقرا الصورة: " + t.getClass().getSimpleName()) + ")");
        }
    }

    private String ocrRect(Bitmap bin, JSONArray r, String lang) throws Exception {
        int x0 = Math.max(0, r.getInt(0)), y0 = Math.max(0, r.getInt(1));
        int x1 = Math.min(bin.getWidth(), r.getInt(2)), y1 = Math.min(bin.getHeight(), r.getInt(3));
        if (x1 - x0 < 20 || y1 - y0 < 20) return "";
        Bitmap c = Bitmap.createBitmap(bin, x0, y0, x1 - x0, y1 - y0);
        TessBaseAPI t = new TessBaseAPI();
        if (!t.init(getFilesDir().getAbsolutePath(), lang)) { t.recycle(); return ""; }
        t.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
        t.setImage(c);
        String h = t.getHOCRText(0);
        t.recycle();
        return h == null ? "" : h;
    }

    private void runStrips(String json) {
        try {
            if (lastBin == null) { js("onOcrErr('الصورة اتمسحت، صوّر تاني')"); return; }
            JSONObject o = new JSONObject(json);
            JSONArray n = o.getJSONArray("n"), a = o.getJSONArray("a");
            String hN = ocrRect(lastBin, n, "ara");
            String hA = ocrRect(lastBin, a, "ara+eng");
            js("onOcr3(" + JSONObject.quote(hN) + "," + JSONObject.quote(hA) + "," + Math.max(0, n.getInt(0)) + "," + Math.max(0, n.getInt(1)) + "," + Math.max(0, a.getInt(0)) + "," + Math.max(0, a.getInt(1)) + ")");
        } catch (Throwable t) {
            js("onOcrErr(" + JSONObject.quote("مش قادر أقرا الأعمدة: " + t.getClass().getSimpleName()) + ")");
        }
    }

    private String clipText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return "";
            ClipData d = cm.getPrimaryClip();
            if (d == null || d.getItemCount() == 0) return "";
            CharSequence t = d.getItemAt(0).coerceToText(this);
            return t == null ? "" : t.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && waitingLens) {
            String t = clipText();
            if (t.length() > 30 && !t.equals(clipBefore)) {
                waitingLens = false;
                js("onLensText(" + JSONObject.quote(t) + ")");
            }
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
        public void ocrStrips(String json) {
            new Thread(() -> runStrips(json)).start();
        }

        @JavascriptInterface
        public void openLens() {
            runOnUiThread(() -> {
                clipBefore = clipText();
                waitingLens = true;
                String how = "none";
                for (String u : new String[]{"googleapp://lens", "google://lens"}) {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                        i.setPackage("com.google.android.googlequicksearchbox");
                        startActivity(i);
                        how = "lens";
                        break;
                    } catch (Exception e) { }
                }
                if (how.equals("none")) {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens"));
                        startActivity(i);
                        how = "lens";
                    } catch (Exception e) { }
                }
                if (how.equals("none")) {
                    try {
                        Intent i = getPackageManager().getLaunchIntentForPackage("com.google.ar.lens");
                        if (i == null) i = getPackageManager().getLaunchIntentForPackage("com.google.android.googlequicksearchbox");
                        if (i != null) { startActivity(i); how = "google"; }
                    } catch (Exception e) { }
                }
                Toast.makeText(MainActivity.this, how.equals("none") ? "مقدرتش أفتح لينس" : how.equals("lens") ? "فتحت لينس" : "فتحت تطبيق جوجل", Toast.LENGTH_LONG).show();
                js("onLensOpen('" + how + "')");
            });
        }

        @JavascriptInterface
        public String readClip() {
            return clipText();
        }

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
