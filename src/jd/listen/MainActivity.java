package jd.listen;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** The JD Listen page from the PC, with what a browser tab cannot do: see PlayService and the share menu. */
public class MainActivity extends Activity {
    static MainActivity open; // the player lives in this page; PlayService passes its buttons on
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View panel;
    private Voice book, sample;
    private ValueCallback<Uri[]> picking;
    private String waiting; // shared text, until the page is there

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = this;
        book = new Voice(this, what -> heard("book", what));
        sample = new Voice(this, what -> heard("sample", what));
        root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.paper));
        root.setOnApplyWindowInsetsListener((v, all) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                Insets i = all.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            }
            return v.onApplyWindowInsets(all);
        });
        setContentView(root);
        bars();
        start();
        take(getIntent());
    }

    private void bars() {
        root.setBackgroundColor(getColor(R.color.paper));
        WindowInsetsController c = android.os.Build.VERSION.SDK_INT >= 30 ? getWindow().getInsetsController() : null;
        int both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (c != null) c.setSystemBarsAppearance(getResources().getBoolean(R.bool.light_bars) ? both : 0, both);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        bars();
    }

    String server() {
        return getPreferences(MODE_PRIVATE).getString("server", "");
    }

    // ---------- the page ----------
    private void start() {
        if (server().isEmpty()) ask("");
        else show();
    }

    private void show() {
        if (panel != null) {
            root.removeView(panel);
            panel = null;
        }
        if (web == null) {
            web = new Awake(this);
            web.setBackgroundColor(getColor(R.color.paper));
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false); // the glasses and the headset may press play too
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false); // keeps playing with the screen off
            web.addJavascriptInterface(new Page(), "JDAndroid");
            web.setWebViewClient(new Client());
            web.setWebChromeClient(new Chrome());
            root.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        }
        book.unload();
        sample.unload();
        web.loadUrl(server() + "/");
    }

    /** Chromium puts a silent page in the background to sleep, and then no button could start it again. While a book
     *  is open the page is not told that it left the screen. */
    private static final class Awake extends WebView {
        Awake(android.content.Context c) {
            super(c);
        }

        @Override
        protected void onWindowVisibilityChanged(int v) {
            super.onWindowVisibilityChanged(PlayService.on != null ? VISIBLE : v);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        call("dark", 0);
        call("here", 0); // it did not notice being away: catch up with the other devices
    }

    @Override
    protected void onStop() {
        super.onStop();
        call("dark", 1); // the page goes on with the screen off, but need not light every word
    }

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl(), home = Uri.parse(server());
            if (home.getAuthority() != null && home.getAuthority().equals(u.getAuthority()) && "https".equals(u.getScheme())) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, u));
            } catch (RuntimeException e) {
                Toast.makeText(MainActivity.this, "No app opens this link.", Toast.LENGTH_SHORT).show();
            }
            return true;
        }

        @Override
        public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (r.isForMainFrame()) unreachable();
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            if (waiting != null && panel == null) {
                call("shared", waiting);
                waiting = null;
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            root.removeView(v);
            v.destroy();
            web = null;
            book.unload();
            stopService(new Intent(MainActivity.this, PlayService.class));
            show();
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> to, FileChooserParams p) {
            if (picking != null) picking.onReceiveValue(null);
            picking = to;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .putExtra(Intent.EXTRA_MIME_TYPES, String.join(",", p.getAcceptTypes()).startsWith("image") ? new String[] {"image/*"} : TYPES);
            try {
                startActivityForResult(i, 1);
                return true;
            } catch (RuntimeException e) {
                picking = null;
                return false;
            }
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent i) {
        if (code != 1 || picking == null) return;
        List<Uri> got = result == RESULT_OK && i != null ? files(i) : new ArrayList<>();
        picking.onReceiveValue(got.isEmpty() ? null : got.toArray(new Uri[0]));
        picking = null;
    }

    /** What the page may ask of the phone. */
    private final class Page {
        @JavascriptInterface
        public void state(String json) {
            MAIN.post(() -> PlayService.update(MainActivity.this, json));
        }

        @JavascriptInterface
        public void address() {
            MAIN.post(() -> ask(server()));
        }

        /** The page asks what this version of the app can do. */
        @JavascriptInterface
        public boolean can(String what) {
            return "files".equals(what);
        }

        /** Saves a book (MP3), its text or his notes in Downloads; Android shows how far it is. */
        @JavascriptInterface
        public void save(String path, String title) {
            if (!path.startsWith("/api/books/")) return;
            String name = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").trim();
            if (name.length() > 100) name = name.substring(0, 100).trim();
            String file = path.split("\\?")[0], end = file.endsWith(".md") ? ".md" : file.endsWith(".txt") ? ".txt" : ".mp3";
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(server() + path)).setTitle(title).setMimeType(end.equals(".mp3") ? "audio/mpeg" : "text/plain")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, (name.isEmpty() ? "Book" : name) + end);
            getSystemService(DownloadManager.class).enqueue(r);
        }

        // The sound: "book" is the book, "sample" a voice being tried.
        @JavascriptInterface
        public boolean load(String id, String base64) {
            return voice(id).load(Base64.decode(base64, Base64.DEFAULT));
        }

        @JavascriptInterface
        public boolean start(String id) {
            return voice(id).start();
        }

        @JavascriptInterface
        public void stop(String id) {
            voice(id).stop();
        }

        @JavascriptInterface
        public void unload(String id) {
            voice(id).unload();
        }

        @JavascriptInterface
        public void seek(String id, double seconds) {
            voice(id).seek(seconds);
        }

        @JavascriptInterface
        public void speed(String id, double v) {
            voice(id).speed(v);
        }

        @JavascriptInterface
        public double at(String id) {
            return voice(id).at();
        }

        @JavascriptInterface
        public void music(String how) {
            voice("book").music(how);
        }
    }

    private Voice voice(String id) {
        return id.equals("sample") ? sample : book;
    }

    private void heard(String id, String what) {
        MAIN.post(() -> {
            if (web != null) web.evaluateJavascript("window.jdSound&&jdSound('" + id + "','" + what + "')", null);
        });
    }

    /** Calls jdPhone(what, value) in the page. */
    void call(String what, Object value) {
        if (web != null) web.evaluateJavascript("window.jdPhone&&jdPhone(" + JSONObject.quote(what) + "," + (value instanceof String ? JSONObject.quote((String) value) : String.valueOf(value)) + ")", null);
    }

    // ---------- the PC's address ----------
    private LinearLayout board(String title, String text) {
        LinearLayout b = new LinearLayout(this);
        int p = Math.round(24 * getResources().getDisplayMetrics().density);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(p, p, p, p);
        b.setBackgroundColor(getColor(R.color.paper));
        b.addView(words(title, 26, R.color.ink));
        TextView t = words(text, 16, R.color.soft);
        t.setPadding(0, p / 2, 0, p / 2);
        b.addView(t);
        if (panel != null) root.removeView(panel);
        panel = b;
        root.addView(b, new FrameLayout.LayoutParams(-1, -1));
        return b;
    }

    private TextView words(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        return t;
    }

    private Button button(String s, Runnable go) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(v -> go.run());
        return b;
    }

    private void ask(String was) {
        LinearLayout b = board("Where is your PC?", "Enter the address of JD Listen on your PC. Tailscale has to be on.");
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setHint("https://your-pc.example.ts.net:8443");
        e.setText(was);
        b.addView(e);
        b.addView(button("Connect", () -> {
            String s = tidy(e.getText().toString());
            if (s.isEmpty()) e.setError("An address starting with https://");
            else connect(s);
        }));
        if (web != null && !server().isEmpty()) b.addView(button("Cancel", () -> {
            root.removeView(panel);
            panel = null;
        }));
    }

    private static String tidy(String s) {
        s = s.trim().replaceAll("[/\\s]+$", "");
        if (!s.contains("://")) s = "https://" + s;
        Uri u = Uri.parse(s);
        return "https".equals(u.getScheme()) && u.getHost() != null && u.getHost().contains(".") ? "https://" + u.getAuthority() : "";
    }

    private void connect(String s) {
        getPreferences(MODE_PRIVATE).edit().putString("server", s).apply();
        show();
    }

    private void unreachable() {
        LinearLayout b = board("Your PC is out of reach", "Check that the PC is on and that Tailscale is connected on this phone.");
        b.addView(button("Try again", this::show));
        b.addView(button("Change the address", () -> ask(server())));
    }

    // ---------- shared files and links ----------
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        take(i);
    }

    private void take(Intent i) {
        String a = i == null ? null : i.getAction();
        if (a == null || Intent.ACTION_MAIN.equals(a) || i.getBooleanExtra("taken", false)) return;
        i.putExtra("taken", true);
        Uri d = i.getData();
        if (d != null && "jdlisten".equals(d.getScheme())) {
            String s = tidy(String.valueOf(d.getQueryParameter("server")));
            if (s.isEmpty() || s.equals(server())) return;
            if (server().isEmpty()) ask(s); // he presses Connect himself: a web page could have sent this link
            else new AlertDialog.Builder(this).setTitle("Change your PC's address?").setMessage(s).setPositiveButton("Change", (x, y) -> connect(s)).setNegativeButton("Cancel", null).show();
            return;
        }
        List<Uri> f = files(i);
        if (!f.isEmpty()) {
            if (server().isEmpty()) Toast.makeText(this, "First enter your PC's address.", Toast.LENGTH_LONG).show();
            else send(f);
        } else if (i.getStringExtra(Intent.EXTRA_TEXT) != null) {
            try {
                String t = new JSONObject().put("text", i.getStringExtra(Intent.EXTRA_TEXT)).put("title", String.valueOf(i.getStringExtra(Intent.EXTRA_SUBJECT) == null ? "" : i.getStringExtra(Intent.EXTRA_SUBJECT))).toString();
                if (web != null && web.getProgress() == 100 && panel == null) call("shared", t);
                else waiting = t;
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static List<Uri> files(Intent i) {
        List<Uri> out = new ArrayList<>();
        ClipData c = i.getClipData();
        for (int n = 0; c != null && n < c.getItemCount(); n++) if (c.getItemAt(n).getUri() != null) out.add(c.getItemAt(n).getUri());
        if (out.isEmpty() && i.getData() != null) out.add(i.getData());
        if (out.isEmpty() && Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) out.add(u);
        }
        return out;
    }

    private void send(List<Uri> files) {
        String to = server();
        Toast.makeText(this, files.size() == 1 ? "Sending to JD Listen…" : "Sending " + files.size() + " files to JD Listen…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int added = 0, there = 0;
            String bad = null;
            for (Uri u : files) {
                try {
                    JSONObject r = upload(to, u);
                    added += r.getJSONArray("books").length();
                    there += r.getJSONArray("already").length();
                } catch (IOException | JSONException | RuntimeException e) {
                    bad = e instanceof java.net.ConnectException || e instanceof java.net.UnknownHostException || e instanceof java.net.SocketTimeoutException ? "Your PC is out of reach. Is Tailscale on?" : String.valueOf(e.getMessage());
                }
            }
            String say = bad != null ? "Not added: " + bad : added == 0 && there > 0 ? "Already in your library." : "Added to JD Listen.";
            MAIN.post(() -> {
                Toast.makeText(this, say, Toast.LENGTH_LONG).show();
                call("refresh", 0);
            });
        }).start();
    }

    private static final String[] TYPES = {"application/pdf", "application/epub+zip", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation", "application/rtf", "text/*", "audio/*"};

    private JSONObject upload(String to, Uri u) throws IOException, JSONException {
        String name = null, k = UUID.randomUUID().toString().replace("-", "");
        try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        }
        if (name == null) name = "Shared file";
        String type = String.valueOf(getContentResolver().getType(u));
        if (!name.matches("(?i).*\\.(pdf|epub|docx|pptx|rtf|html?|txt|md|mp3|m4a|wav|flac|ogg|opus|aac|webm|mp4)")) name += type.contains("pdf") ? ".pdf" : type.contains("epub") ? ".epub" : type.contains("word") ? ".docx" : type.contains("presentation") ? ".pptx" : type.contains("rtf") ? ".rtf" : type.contains("html") ? ".html" : type.contains("audio/mpeg") ? ".mp3" : type.contains("wav") ? ".wav" : type.contains("ogg") || type.contains("opus") ? ".ogg" : type.startsWith("audio") ? ".m4a" : ".txt";
        HttpURLConnection h = (HttpURLConnection) new URL(to + "/api/upload").openConnection();
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException("the file could not be opened");
            h.setConnectTimeout(15000);
            h.setReadTimeout(120000);
            h.setDoOutput(true);
            h.setChunkedStreamingMode(1 << 16);
            h.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + k);
            try (OutputStream out = h.getOutputStream()) {
                out.write(("--" + k + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name.replaceAll("[\"\\r\\n\\\\]", "_") + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                out.write(("\r\n--" + k + "--\r\n").getBytes(StandardCharsets.UTF_8));
            }
            boolean ok = h.getResponseCode() == 200;
            try (InputStream back = ok ? h.getInputStream() : h.getErrorStream()) {
                JSONObject j = new JSONObject(back == null ? "{}" : new String(all(back), StandardCharsets.UTF_8));
                if (!ok) throw new IOException(j.optString("error", "error " + h.getResponseCode()));
                return j;
            }
        } finally {
            h.disconnect();
        }
    }

    static byte[] all(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[1 << 14];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    // ---------- leaving ----------
    @Override
    public void onBackPressed() {
        if (panel == null && web != null && web.canGoBack()) web.goBack();
        else moveTaskToBack(true); // not finished: the book keeps playing
    }

    @Override
    protected void onDestroy() {
        if (open == this) open = null;
        book.close();
        sample.close();
        stopService(new Intent(this, PlayService.class));
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
