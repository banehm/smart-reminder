package com.banehm.invoicemajidi;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.OutputStream;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final int REQUEST_OPEN_JSON = 4101;
    private static final int REQUEST_SAVE_JSON = 4102;

    private WebView webView;
    private ValueCallback<Uri[]> fileChooserCallback;
    private byte[] pendingSaveBytes;
    private String pendingSaveName = "invoice-backup.json";
    private WebViewAssetLoader assetLoader;

    private static final String DOWNLOAD_BRIDGE_SCRIPT =
        "(function() {" +
        "  if (window.__invoiceAndroidDownloadHook) return;" +
        "  window.__invoiceAndroidDownloadHook = true;" +
        "  const originalClick = HTMLAnchorElement.prototype.click;" +
        "  HTMLAnchorElement.prototype.click = function() {" +
        "    if (this.download && this.href && this.href.indexOf('blob:') === 0 && window.AndroidBridge) {" +
        "      const fileName = this.download || 'invoice-backup.json';" +
        "      const blobUrl = this.href;" +
        "      fetch(blobUrl).then(r => r.blob()).then(blob => new Promise((resolve, reject) => {" +
        "        const reader = new FileReader();" +
        "        reader.onload = () => resolve(reader.result);" +
        "        reader.onerror = reject;" +
        "        reader.readAsDataURL(blob);" +
        "      })).then(dataUrl => window.AndroidBridge.saveFile(fileName, dataUrl))" +
        "        .catch(() => {});" +
        "      return;" +
        "    }" +
        "    return originalClick.apply(this, arguments);" +
        "  };" +
        "})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        webView.setBackgroundColor(0xFFF4F7F3);

        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowContentAccess(true);
        webView.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        webView.getSettings().setSupportMultipleWindows(false);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(true);
        webView.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        assetLoader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
            .build();

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(
                WebView view, WebResourceRequest request
            ) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return assetLoader.shouldInterceptRequest(Uri.parse(url));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if ("https://appassets.androidplatform.net/assets/index.html".equals(url)) {
                    view.evaluateJavascript(DOWNLOAD_BRIDGE_SCRIPT, null);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return !"https".equalsIgnoreCase(uri.getScheme())
                    || !"appassets.androidplatform.net".equalsIgnoreCase(uri.getHost());
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                WebView view,
                ValueCallback<Uri[]> filePathCallback,
                FileChooserParams fileChooserParams
            ) {
                if (fileChooserCallback != null) {
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = filePathCallback;
                try {
                    Intent intent = fileChooserParams.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, REQUEST_OPEN_JSON);
                    return true;
                } catch (Exception e) {
                    fileChooserCallback = null;
                    Toast.makeText(MainActivity.this, "باز کردن فایل ممکن نشد", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }
        });

        setContentView(webView);
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private class AndroidBridge {
        @JavascriptInterface
        public void copy(String text) {
            runOnUiThread(() -> {
                ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("invoice", text == null ? "" : text));
                    Toast.makeText(MainActivity.this, "متن کپی شد", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void saveBackup(String fileName, String base64) {
            try {
                if (base64 == null || base64.isEmpty()) {
                    throw new IllegalArgumentException("Invalid backup data");
                }
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                queueSave(fileName, bytes);
            } catch (Exception e) {
                runOnUiThread(() ->
                    Toast.makeText(MainActivity.this, "ساخت فایل پشتیبان ناموفق بود", Toast.LENGTH_SHORT).show()
                );
            }
        }

        @JavascriptInterface
        public void saveFile(String fileName, String dataUrl) {
            try {
                if (dataUrl == null || !dataUrl.contains(",")) {
                    throw new IllegalArgumentException("Invalid file data");
                }
                String encoded = dataUrl.substring(dataUrl.indexOf(',') + 1);
                byte[] bytes = Base64.decode(encoded, Base64.DEFAULT);
                queueSave(fileName, bytes);
            } catch (Exception e) {
                runOnUiThread(() ->
                    Toast.makeText(MainActivity.this, "ساخت فایل پشتیبان ناموفق بود", Toast.LENGTH_SHORT).show()
                );
            }
        }

        private void queueSave(String fileName, byte[] bytes) {
            if (bytes == null || bytes.length > 20 * 1024 * 1024) {
                throw new IllegalArgumentException("File is too large");
            }
            pendingSaveBytes = bytes;
            String safeName = fileName == null ? "invoice-backup.json" : fileName;
            safeName = Pattern.compile("[^\\p{L}\\p{N}._-]").matcher(safeName).replaceAll("_");
            if (safeName.isEmpty()) safeName = "invoice-backup.json";
            pendingSaveName = safeName;
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE, pendingSaveName);
                try {
                    startActivityForResult(intent, REQUEST_SAVE_JSON);
                } catch (Exception e) {
                    pendingSaveBytes = null;
                    Toast.makeText(MainActivity.this, "ذخیره فایل ممکن نشد", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_OPEN_JSON) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[] { data.getData() };
            }
            if (fileChooserCallback != null) {
                fileChooserCallback.onReceiveValue(result);
                fileChooserCallback = null;
            }
            return;
        }

        if (requestCode == REQUEST_SAVE_JSON) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingSaveBytes != null) {
                try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
                    if (output == null) throw new IllegalStateException("Cannot open destination");
                    output.write(pendingSaveBytes);
                    output.flush();
                    Toast.makeText(this, "فایل پشتیبان ذخیره شد", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "ذخیره فایل ناموفق بود", Toast.LENGTH_LONG).show();
                }
            }
            pendingSaveBytes = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(null);
            fileChooserCallback = null;
        }
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
