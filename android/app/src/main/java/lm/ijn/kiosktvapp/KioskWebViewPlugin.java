package com.kiosktvapp;

import android.net.http.SslError;
import android.net.Uri;
import android.view.View;
import android.view.ContextThemeWrapper;
import lm.ijn.kiosktvapp.R;
import android.view.ViewGroup;
import android.webkit.SslErrorHandler;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.view.Gravity;
import android.view.KeyEvent;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import java.io.ByteArrayOutputStream;
import android.util.Base64;

/**
 * Manages a second, separate Android WebView layered on top of Capacitor's
 * own WebView, used to display the kiosk's assigned URL as a genuine
 * top-level page rather than nesting it in an <iframe> inside the Angular
 * app. This matters because many sites (Google, YouTube, Facebook, etc.)
 * send X-Frame-Options / CSP frame-ancestors specifically to refuse being
 * embedded in someone else's page — an iframe cannot bypass that, but a
 * WebView navigating directly to the URL (same as react-native-webview
 * does) is not framing anything, so it's unaffected.
 *
 * show() brings this WebView to the front, covering the Capacitor WebView.
 * hide() sends it away so the Angular UI underneath (settings screen, boot
 * screen, error screen) becomes visible again.
 *
 * TWO SEPARATE CONCERNS, handled by two independent mechanisms — an
 * earlier version conflated these and broke the first one while fixing
 * the second, which is why this file has both again:
 *
 *  1. Making the DISPLAYED PAGE'S OWN CSS/JS believe it's on a desktop,
 *     not a mobile device — handled by shouldInterceptRequest() below,
 *     which rewrites the page's own <meta name="viewport"> tag (most
 *     pages, including Bootstrap/Metronic-based ones, ship
 *     `width=device-width`, which Android WebView's mobile-oriented
 *     viewport algorithm honors literally, unlike real desktop browsers
 *     which mostly ignore viewport tags entirely) to an explicit real
 *     pixel width. Also sets a desktop User-Agent, since some backends
 *     make this same "mobile vs desktop" decision server-side instead.
 *
 *  2. Fitting the RESULT to the real screen, at whatever zoom/rotation
 *     the admin dashboard or on-device settings choose — handled by
 *     plain Android View transforms (setScaleX/Y, setRotation), NOT
 *     WebView/Chromium-internal zoom mechanisms. Three earlier attempts
 *     at zoom specifically (WebView.zoomBy() — depends on touch pinch-
 *     zoom detection, unreliable on non-touch Android TV hardware;
 *     WebSettings.setInitialScale() — removed from the compile-time SDK
 *     stub at compileSdkVersion 36; baking zoom into the same viewport
 *     rewrite as #1 — made "contained" zoom fight against "correct
 *     desktop width") each broke down differently by depending on
 *     WebView-internal or web-content-specific behavior instead of a
 *     plain View transform.
 */
@CapacitorPlugin(name = "KioskWebView")
public class KioskWebViewPlugin extends Plugin {

  private WebView kioskWebView;
  private ProgressBar loadProgress;
  // Must match the width used in the viewport meta tag rewrite in
  // shouldInterceptRequest() below — the WebView's own canvas size and
  // the width we tell the page it has must stay in sync, or the two
  // fight each other exactly the way "4 screens wide" just did: telling
  // the page it has 1920 CSS px while our own rendering surface was
  // actually narrower (density-adjusted real screen width) meant the
  // wide layout correctly triggered, but had nowhere to fit, so it
  // overflowed instead of being contained.
  private static final int VIRTUAL_WIDTH_DP = 1920;
  private static final int VIRTUAL_HEIGHT_DP = 1080;

  private float realWidthPx;
  private float realHeightPx;
  private float density = 1f;
  // The browser always keeps a full 1920x1080 virtual canvas. Earlier builds
  // shrank this height to short page content, which left the experience
  // looking like a scaled widget instead of a full-screen kiosk browser.
  private float fitScale = 1f;
  private int targetZoomPercent = 100;
  private int targetRotationDegrees = 0; // one of 0, 90, 180, 270
  private boolean navigationAllowed = false;
  private boolean cursorVisible = false;
  private String lockedOrigin = null;
  private String contentTheme = "light";
  private boolean forwardingPageKey = false;

  private WebView ensureWebView() {
    if (kioskWebView == null) {
      ContextThemeWrapper contentContext = new ContextThemeWrapper(getActivity(),
        "dark".equals(contentTheme) ? R.style.KioskContentDark : R.style.KioskContentLight);
      kioskWebView = new WebView(contentContext) {
        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
          if (forwardingPageKey) return super.dispatchKeyEvent(event);
          int key = event.getKeyCode();
          boolean horizontal = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
          boolean vertical = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN;
          if (horizontal || vertical) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
              if (horizontal) routeHorizontalKey(new KeyEvent(event), key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
              else movePageFocus(key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
            }
            // Consume releases/repeats too so held keys cannot scroll the page.
            return true;
          }
          return super.dispatchKeyEvent(event);
        }
      };
      kioskWebView.setBackgroundColor("dark".equals(contentTheme)
        ? android.graphics.Color.rgb(11, 22, 38) : android.graphics.Color.WHITE);
      if (Build.VERSION.SDK_INT >= 33) {
        kioskWebView.getSettings().setAlgorithmicDarkeningAllowed("dark".equals(contentTheme));
      } else if (Build.VERSION.SDK_INT >= 29) {
        kioskWebView.getSettings().setForceDark("dark".equals(contentTheme)
          ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
      }
      kioskWebView.getSettings().setJavaScriptEnabled(true);
      kioskWebView.getSettings().setDomStorageEnabled(true);
      kioskWebView.getSettings().setDatabaseEnabled(true);
      kioskWebView.getSettings().setMediaPlaybackRequiresUserGesture(false);
      kioskWebView.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
      kioskWebView.getSettings().setBuiltInZoomControls(false);
      kioskWebView.getSettings().setDisplayZoomControls(false);
      kioskWebView.getSettings().setSupportZoom(false);
      kioskWebView.getSettings().setAllowContentAccess(true);
      kioskWebView.getSettings().setAllowFileAccess(true);
      kioskWebView.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
      // The displayed page is a separate internal system (not something we
      // control). Android WebView's default User-Agent contains "Mobile",
      // which some backends (including ones using mobile-detection
      // libraries) key off server-side to decide which layout to send —
      // independent of whatever the viewport rewrite below does, since
      // that's a client-side/rendering concern, this is a server-side one.
      // CRITICAL, and was missing: without setUseWideViewPort(true),
      // WebView's documented behavior is that the viewport meta tag is
      // not consulted AT ALL — layout width is always just the WebView's
      // own View size in CSS pixels, full stop. Every rewrite/removal of
      // that tag across several previous rounds has had ZERO possible
      // effect without this, since the tag was never even being read.
      // setLoadWithOverviewMode scales the resulting wide layout to fit
      // the screen on load, the same way a real desktop browser does.
      kioskWebView.getSettings().setUseWideViewPort(true);
      kioskWebView.getSettings().setLoadWithOverviewMode(true);
      kioskWebView.getSettings().setUserAgentString(
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
          "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
      );
      CookieManager cookieManager = CookieManager.getInstance();
      cookieManager.setAcceptCookie(true);
      cookieManager.setAcceptThirdPartyCookies(kioskWebView, true);
      kioskWebView.setWebViewClient(new TrustAllClient());
      kioskWebView.setOverScrollMode(View.OVER_SCROLL_NEVER);
      kioskWebView.setFocusable(true);
      kioskWebView.setFocusableInTouchMode(true);
      kioskWebView.setHorizontalScrollBarEnabled(false);
      kioskWebView.setVerticalScrollBarEnabled(false);

      android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
      getActivity().getWindowManager().getDefaultDisplay().getRealMetrics(dm);
      realWidthPx = dm.widthPixels;
      realHeightPx = dm.heightPixels;
      density = dm.density;
      // fitScale is computed in applyTransform() from this real display size.

      // Actual initial size/position get set by applyTransform() below —
      // this starting size is just a placeholder until that first call.
      ViewGroup.LayoutParams params =
        new ViewGroup.LayoutParams((int) realWidthPx, (int) realHeightPx);
      getActivity().addContentView(kioskWebView, params);
      loadProgress = new ProgressBar(
        getContext(),
        null,
        android.R.attr.progressBarStyleHorizontal
      );
      FrameLayout.LayoutParams progressParams = new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        Math.max(4, (int) (4 * density))
      );
      progressParams.gravity = Gravity.TOP;
      getActivity().addContentView(loadProgress, progressParams);
      loadProgress.setMax(100);
      loadProgress.setVisibility(View.GONE);
      kioskWebView.setWebChromeClient(new WebChromeClient() {
        @Override
        public void onProgressChanged(WebView view, int progress) {
          if (loadProgress == null) return;
          loadProgress.setProgress(progress);
          loadProgress.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
          if (progress < 100) loadProgress.bringToFront();
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
          publishConsoleMessage(
            consoleMessage.messageLevel().name().toLowerCase(),
            consoleMessage.message(),
            consoleMessage.sourceId(),
            consoleMessage.lineNumber()
          );
          return true;
        }
      });
      // Should already be the default for a FrameLayout-based content
      // view, but explicit rather than assumed — this is what makes
      // rotated/zoomed content that extends beyond the real screen size
      // get cropped at the edge instead of overflowing.
      if (kioskWebView.getParent() instanceof ViewGroup) {
        ((ViewGroup) kioskWebView.getParent()).setClipChildren(true);
      }

      applyTransform();
      kioskWebView.setVisibility(View.GONE);
    }
    return kioskWebView;
  }

  @PluginMethod
  public void show(PluginCall call) {
    String url = call.getString("url");
    getActivity().runOnUiThread(() -> {
      WebView wv = ensureWebView();
      if (url != null && !url.isEmpty() && !samePageUrl(url, wv.getUrl())) {
        lockedOrigin = originOf(url);
        wv.loadUrl(url);
      }
      wv.setVisibility(View.VISIBLE);
      wv.bringToFront();
      wv.requestFocus(View.FOCUS_DOWN);
      if (loadProgress != null && loadProgress.getProgress() < 100) {
        loadProgress.setVisibility(View.VISIBLE);
        loadProgress.bringToFront();
      }
    });
    call.resolve();
  }

  @PluginMethod
  public void hide(PluginCall call) {
    getActivity().runOnUiThread(() -> {
      if (kioskWebView != null) kioskWebView.setVisibility(View.GONE);
      if (loadProgress != null) loadProgress.setVisibility(View.GONE);
    });
    call.resolve();
  }

  @PluginMethod
  public void reload(PluginCall call) {
    getActivity().runOnUiThread(() -> {
      if (kioskWebView != null) kioskWebView.reload();
    });
    call.resolve();
  }

  @PluginMethod
  public void clearCacheAndReload(PluginCall call) {
    getActivity().runOnUiThread(() -> {
      if (kioskWebView != null) {
        kioskWebView.clearCache(true);
        kioskWebView.reload();
      }
    });
    call.resolve();
  }

  /** Sets only the content WebView theme, independent of the settings UI. */
  @PluginMethod
  public void setContentTheme(PluginCall call) {
    String theme = call.getString("theme");
    if (!"light".equals(theme) && !"dark".equals(theme)) {
      call.reject("theme must be light or dark");
      return;
    }
    getActivity().runOnUiThread(() -> {
      if (!theme.equals(contentTheme)) {
        contentTheme = theme;
        // Chromium derives prefers-color-scheme from the creation context.
        if (kioskWebView != null) {
          String url = kioskWebView.getUrl();
          boolean visible = kioskWebView.getVisibility() == View.VISIBLE;
          kioskWebView.stopLoading();
          ((ViewGroup) kioskWebView.getParent()).removeView(kioskWebView);
          kioskWebView.destroy();
          kioskWebView = null;
          if (loadProgress != null) {
            ((ViewGroup) loadProgress.getParent()).removeView(loadProgress);
            loadProgress = null;
          }
          WebView replacement = ensureWebView();
          if (url != null) replacement.loadUrl(url);
          replacement.setVisibility(visible ? View.VISIBLE : View.GONE);
          if (visible) { replacement.bringToFront(); replacement.requestFocus(); }
        }
      }
      applyContentTheme();
      call.resolve();
    });
  }

  private void applyContentTheme() {
    if (kioskWebView == null) return;
    String theme = "dark".equals(contentTheme) ? "dark" : "light";
    kioskWebView.evaluateJavascript("(function(){var t='" + theme + "';var r=document.documentElement;"
      + "r.setAttribute('data-bs-theme',t);r.setAttribute('data-bs-theme-mode',t);"
      + "r.setAttribute('data-theme',t);r.style.colorScheme=t;"
      + "try{localStorage.setItem('data-bs-theme',t);}catch(e){}"
      + "window.dispatchEvent(new CustomEvent('kiosk:theme-change',{detail:{theme:t}}));})()", null);
  }

  /**
   * Sets zoom as a pure visual scale (100 = normal). Applied instantly via
   * View.setScaleX/setScaleY — no page reload, no dependency on the
   * displayed page's own CSS/JS. See the class Javadoc for why this
   * replaced three earlier, more fragile attempts.
   */
  @PluginMethod
  public void setZoom(PluginCall call) {
    Integer percent = call.getInt("percent");
    if (percent == null) {
      call.reject("percent is required");
      return;
    }
    targetZoomPercent = percent;
    getActivity().runOnUiThread(() -> {
      applyTransform();
      call.resolve();
    });
  }

  @PluginMethod
  public void getZoom(PluginCall call) {
    JSObject result = new JSObject();
    result.put("percent", targetZoomPercent);
    call.resolve(result);
  }

  @PluginMethod
  public void setNavigationAllowed(PluginCall call) {
    Boolean allowed = call.getBoolean("allowed");
    if (allowed == null) {
      call.reject("allowed is required");
      return;
    }
    navigationAllowed = allowed;
    call.resolve();
  }

  @PluginMethod
  public void setCursorVisible(PluginCall call) {
    Boolean visible = call.getBoolean("visible");
    if (visible == null) {
      call.reject("visible is required");
      return;
    }
    cursorVisible = visible;
    getActivity().runOnUiThread(() -> {
      applyCursorStyle();
      call.resolve();
    });
  }

  /**
   * Manually rotates the displayed content — 0, 90, 180, or 270 degrees.
   * Independent of the device's physical orientation sensor; see the
   * class Javadoc for why (the app is landscape-locked at the manifest
   * level, so this is for a kiosk physically mounted rotated, not for
   * responding to live device tilt).
   */
  @PluginMethod
  public void setRotation(PluginCall call) {
    Integer degrees = call.getInt("degrees");
    if (degrees == null) {
      call.reject("degrees is required");
      return;
    }
    int normalized = ((degrees % 360) + 360) % 360;
    if (normalized != 0 && normalized != 90 && normalized != 180 && normalized != 270) {
      call.reject("degrees must be one of 0, 90, 180, 270");
      return;
    }
    targetRotationDegrees = normalized;
    getActivity().runOnUiThread(() -> {
      applyTransform();
      call.resolve();
    });
  }

  @PluginMethod
  public void getRotation(PluginCall call) {
    JSObject result = new JSObject();
    result.put("degrees", targetRotationDegrees);
    call.resolve(result);
  }

  /**
   * Applies both rotation and zoom together. At 90/270, the WebView's own
   * layout width/height are swapped (so its unrotated shape is the real
   * screen's height x width) and a translation re-centers the result —
   * without this, a landscape-shaped WebView rotated 90 in place would
   * either overflow the landscape-locked container or leave it
   * off-center, since rotating around a view's own center doesn't move
   * that center point, but the container's real center is a different
   * point when width != height. This math was verified with a coordinate
   * simulation before writing it — see the conversation for the numbers.
   */
  private void applyTransform() {
    if (kioskWebView == null) return;

    boolean swapped = (targetRotationDegrees == 90 || targetRotationDegrees == 270);
    // Restore the original density-matched virtual canvas. Capping this at
    // 1920 physical pixels caused some Android TV density combinations to
    // crop the right and bottom of a 1920-CSS-pixel dashboard.
    int layoutWidthPx = (int) ((swapped ? VIRTUAL_HEIGHT_DP : VIRTUAL_WIDTH_DP) * density);
    int layoutHeightPx = (int) ((swapped ? VIRTUAL_WIDTH_DP : VIRTUAL_HEIGHT_DP) * density);

    fitScale = Math.min(
      realWidthPx / layoutWidthPx,
      realHeightPx / layoutHeightPx
    );

    ViewGroup.LayoutParams params = kioskWebView.getLayoutParams();
    if (params == null) {
      params = new ViewGroup.LayoutParams(layoutWidthPx, layoutHeightPx);
    } else {
      params.width = layoutWidthPx;
      params.height = layoutHeightPx;
    }
    kioskWebView.setLayoutParams(params);

    kioskWebView.setPivotX(layoutWidthPx / 2f);
    kioskWebView.setPivotY(layoutHeightPx / 2f);
    kioskWebView.setRotation(targetRotationDegrees);

    // Re-centers the (virtual-canvas-sized) view within the real screen.
    // Rotating/scaling around a view's own center doesn't move that
    // center point, so this same formula works regardless of scale
    // factor or rotation angle — verified with a coordinate simulation
    // before writing it (both properties independently confirmed: this
    // formula centers correctly, and it does so the same way whether
    // fitScale is 1.0 or 0.3).
    kioskWebView.setTranslationX((realWidthPx - layoutWidthPx) / 2f);
    kioskWebView.setTranslationY((realHeightPx - layoutHeightPx) / 2f);

    // fitScale shrinks/grows the fixed 1920x1080 virtual canvas to match
    // the real screen; the user's zoom multiplies on top of that same
    // factor, so both are just one combined View-level scale.
    float combinedScale = fitScale * (targetZoomPercent / 100f);
    kioskWebView.setScaleX(combinedScale);
    kioskWebView.setScaleY(combinedScale);
  }

  private void applyCursorStyle() {
    if (kioskWebView == null) return;
    String cursor = cursorVisible ? "auto" : "none";
    kioskWebView.evaluateJavascript(
      "(function(){document.documentElement.style.cursor='" + cursor +
        "';if(document.body){document.body.style.cursor='" + cursor + "';}})()",
      null
    );
  }

  /** Filters take priority over slides; text fields keep native caret behavior. */
  private void routeHorizontalKey(KeyEvent event, int direction) {
    if (kioskWebView == null) return;
    WebView target = kioskWebView;
    target.evaluateJavascript("(function(d){var e=document.activeElement;"
      + "if(e&&e.tagName==='SELECT'&&!e.disabled){"
      + "var options=Array.prototype.slice.call(e.options),i=e.selectedIndex+d;"
      + "while(i>=0&&i<options.length){if(!options[i].disabled&&!options[i].hidden&&!(options[i].parentElement.tagName==='OPTGROUP'&&options[i].parentElement.disabled)){"
      + "e.selectedIndex=i;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));break;}i+=d;}return 'filter';}"
      + "if(e&&(e.isContentEditable||e.matches('input,textarea,[role=slider],[role=combobox],[role=listbox]')))return 'native';"
      + "return 'slide';})(" + direction + ")", result -> {
        if (target != kioskWebView) return;
        if (org.json.JSONObject.quote("native").equals(result)) {
          forwardingPageKey = true;
          try {
            target.dispatchKeyEvent(event);
            target.dispatchKeyEvent(KeyEvent.changeAction(event, KeyEvent.ACTION_UP));
          } finally { forwardingPageKey = false; }
        } else if (org.json.JSONObject.quote("slide").equals(result)) {
          moveCarousel(direction);
        }
      });
  }

  /** Lets a TV remote reach filter and alert controls without scrolling. */
  private void movePageFocus(int direction) {
    if (kioskWebView == null) return;
    kioskWebView.evaluateJavascript("(function(d){"
      + "var items=Array.prototype.slice.call(document.querySelectorAll('button:not(:disabled),select:not(:disabled),input:not(:disabled),a[href],[tabindex=\"0\"]'));"
      + "items=items.filter(function(e){return e.getClientRects().length&&getComputedStyle(e).visibility!=='hidden';});"
      + "if(!items.length)return;var i=items.indexOf(document.activeElement);"
      + "i=i<0?(d>0?0:items.length-1):Math.max(0,Math.min(items.length-1,i+d));"
      + "items[i].focus({preventScroll:true});window.scrollTo(0,0);})(" + direction + ")", null);
  }

  /** Maps TV D-pad Left/Right to the common carousel APIs and controls used
   * by Bootstrap, Swiper, Slick and generic accessible sliders. If no known
   * carousel is present, the page receives a normal ArrowLeft/ArrowRight
   * keyboard event so custom sites can handle it themselves. */
  private void moveCarousel(int direction) {
    if (kioskWebView == null) return;
    String dir = direction < 0 ? "-1" : "1";
    String key = direction < 0 ? "ArrowLeft" : "ArrowRight";
    publishConsoleMessage("info", "Remote " + key + " received", "KioskWebView", 0);
    kioskWebView.evaluateJavascript(
      "(function(d){" +
        "try{" +
          "var handled=false,method='keyboard',root=null,visible=function(e){return !!(e&&e.getClientRects().length);};" +
          "var roots=document.querySelectorAll('.carousel,.swiper,.swiper-container,.slick-slider,[role=\"region\"][aria-roledescription=\"carousel\"]');" +
          "for(var i=0;i<roots.length;i++){if(visible(roots[i])){root=roots[i];break;}}" +
          "if(root&&root.swiper){d<0?root.swiper.slidePrev():root.swiper.slideNext();handled=true;method='swiper';}" +
          "if(!handled&&root&&root.slick&&typeof root.slick==='function'){root.slick(d<0?'slickPrev':'slickNext');handled=true;method='slick';}" +
          "if(!handled){var selectors=d<0?'.carousel-control-prev,.swiper-button-prev,.slick-prev,[data-bs-slide=\"prev\"],[bs-slide=\"prev\"],[aria-label*=\"Previous\" i]':'.carousel-control-next,.swiper-button-next,.slick-next,[data-bs-slide=\"next\"],[bs-slide=\"next\"],[aria-label*=\"Next\" i]';" +
            "var buttons=(root||document).querySelectorAll(selectors);for(var j=0;j<buttons.length;j++){if(visible(buttons[j])){buttons[j].click();handled=true;method='button-click';break;}}}" +
          "if(!handled&&root&&window.bootstrap&&bootstrap.Carousel){var c=bootstrap.Carousel.getOrCreateInstance(root);d<0?c.prev():c.next();handled=true;method='bootstrap';}" +
          "if(!handled){var k=d<0?'ArrowLeft':'ArrowRight',code=d<0?37:39,target=document.activeElement||document.body;" +
            "var init={key:k,code:k,keyCode:code,which:code,bubbles:true,cancelable:true};" +
            "target.dispatchEvent(new KeyboardEvent('keydown',init));document.dispatchEvent(new KeyboardEvent('keydown',init));window.dispatchEvent(new KeyboardEvent('keydown',init));" +
            "target.dispatchEvent(new KeyboardEvent('keyup',init));}" +
          "return JSON.stringify({ok:true,handled:handled,method:method,key:d<0?'ArrowLeft':'ArrowRight'});" +
        "}catch(e){return JSON.stringify({ok:false,error:String(e),key:d<0?'ArrowLeft':'ArrowRight'});}" +
      "})(" + dir + ")",
      result -> publishConsoleMessage("debug", "Remote navigation result: " + result, "KioskWebView", 0)
    );
  }

  private void publishConsoleMessage(String level, String message, String source, int line) {
    JSObject data = new JSObject();
    data.put("level", level == null ? "log" : level);
    data.put("message", message == null ? "" : message);
    data.put("source", source == null ? "" : source);
    data.put("line", line);
    data.put("timestamp", System.currentTimeMillis());
    notifyListeners("consoleMessage", data, true);
  }

  private boolean samePageUrl(String requested, String current) {
    if (requested == null || current == null) return false;
    try {
      Uri a = Uri.parse(requested);
      Uri b = Uri.parse(current);
      String pathA = a.getPath() == null ? "" : a.getPath().replaceAll("/+$", "");
      String pathB = b.getPath() == null ? "" : b.getPath().replaceAll("/+$", "");
      return String.valueOf(a.getScheme()).equalsIgnoreCase(String.valueOf(b.getScheme())) &&
        String.valueOf(a.getHost()).equalsIgnoreCase(String.valueOf(b.getHost())) &&
        a.getPort() == b.getPort() && pathA.equals(pathB) &&
        String.valueOf(a.getQuery()).equals(String.valueOf(b.getQuery()));
    } catch (Exception ignored) {
      return requested.equals(current);
    }
  }

  /** Removes the browser-default document gutter that otherwise appears as
   * a white strip around pages without their own reset stylesheet. */
  private void applyFullBleedPageStyle() {
    if (kioskWebView == null) return;
    kioskWebView.evaluateJavascript(
      "(function(){var id='ijn-kiosk-full-bleed',s=document.getElementById(id);" +
        "if(!s){s=document.createElement('style');s.id=id;s.textContent=" +
        "'html,body{margin:0!important;padding:0!important;width:100%!important;height:100%!important;min-width:100%!important;min-height:100%!important;overflow:hidden!important;overscroll-behavior:none!important;}' +" +
        "'#ads.carousel-fade .carousel-item{transition:none!important;transition-duration:0s!important;}';" +
        "(document.head||document.documentElement).appendChild(s);}" +
        "window.scrollTo(0,0);document.documentElement.scrollTop=0;if(document.body){document.body.scrollTop=0;}})()",
      null
    );
  }

  /** Returns a kiosk document to its fixed origin. Android WebView normally
   * treats D-pad Up/Down as page scrolling when no element accepts focus. */
  private void resetDocumentScroll() {
    if (kioskWebView == null) return;
    kioskWebView.evaluateJavascript(
      "(function(){window.scrollTo(0,0);document.documentElement.scrollTop=0;if(document.body){document.body.scrollTop=0;}})()",
      null
    );
  }

  /** The MIS display rewrites its clock text every second. On some Android TV
   * WebView/GPU combinations that tiny DOM mutation invalidates the entire
   * density-scaled kiosk surface and produces a visible full-screen flash.
   * Replace only the visible clock node: the site's existing interval keeps
   * updating its now-detached node, while this lightweight copy updates once
   * per minute. Other sites are unaffected because the selectors are specific. */
  private void stabilizeDashboardClock() {
    if (kioskWebView == null) return;
    kioskWebView.evaluateJavascript(
      "(function(){" +
        "var oldClock=document.getElementById('misClock');" +
        "if(!oldClock||oldClock.getAttribute('data-ijn-stable-clock')==='1'||!oldClock.parentNode){return;}" +
        "var clock=oldClock.cloneNode(true);clock.setAttribute('data-ijn-stable-clock','1');" +
        "oldClock.parentNode.replaceChild(clock,oldClock);" +
        "var timeEl=clock.querySelector('.mis-clock-time'),dateEl=clock.querySelector('.mis-clock-date');" +
        "function tick(){var now=new Date();" +
          "if(timeEl){timeEl.textContent=now.toLocaleTimeString('en-MY',{hour:'2-digit',minute:'2-digit'});}" +
          "if(dateEl){dateEl.textContent=now.toLocaleDateString('en-MY',{weekday:'long',day:'numeric',month:'long',year:'numeric'});}" +
        "}" +
        "tick();var delay=60050-(Date.now()%60000);" +
        "setTimeout(function(){tick();setInterval(tick,60000);},delay);" +
      "})()",
      result -> publishConsoleMessage("debug", "Dashboard clock stabilized", "KioskWebView", 0)
    );
  }

  private String originOf(String rawUrl) {
    try {
      Uri uri = Uri.parse(rawUrl);
      String scheme = uri.getScheme();
      String authority = uri.getEncodedAuthority();
      if (scheme == null || authority == null) return null;
      return scheme.toLowerCase() + "://" + authority.toLowerCase();
    } catch (Exception ignored) {
      return null;
    }
  }

  private boolean shouldBlockNavigation(String targetUrl) {
    if (navigationAllowed || lockedOrigin == null) return false;
    String targetOrigin = originOf(targetUrl);
    return targetOrigin != null && !lockedOrigin.equals(targetOrigin);
  }

  /** Captures the visible kiosk screen as JPEG. On Android 8+ PixelCopy reads
   * the already-composited window asynchronously, avoiding view.draw()'s
   * expensive repaint of the density-scaled 1920x1080 virtual WebView. */
  @PluginMethod
  public void captureScreenshot(PluginCall call) {
    getActivity().runOnUiThread(() -> {
      if (kioskWebView == null || kioskWebView.getWidth() == 0 || kioskWebView.getHeight() == 0) {
        call.reject("kiosk WebView not ready — nothing visible to capture yet");
        return;
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        try {
          View decor = getActivity().getWindow().getDecorView();
          int width = decor.getWidth();
          int height = decor.getHeight();
          if (width <= 0 || height <= 0) {
            call.reject("activity window not ready — nothing visible to capture yet");
            return;
          }
          Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
          PixelCopy.request(
            getActivity().getWindow(),
            bitmap,
            result -> {
              if (result == PixelCopy.SUCCESS) {
                encodeScreenshot(call, bitmap);
              } else {
                bitmap.recycle();
                captureScreenshotWithViewDraw(call);
              }
            },
            new Handler(Looper.getMainLooper())
          );
          return;
        } catch (Exception ignored) {
          // Fall through to the compatible view.draw() capture below.
        }
      }
      captureScreenshotWithViewDraw(call);
    });
  }

  /** Compatibility fallback for Android versions/devices where PixelCopy is
   * unavailable. Drawing remains on the UI thread; encoding does not. */
  private void captureScreenshotWithViewDraw(PluginCall call) {
    try {
      Bitmap bitmap = Bitmap.createBitmap(
        kioskWebView.getWidth(),
        kioskWebView.getHeight(),
        Bitmap.Config.ARGB_8888
      );
      Canvas canvas = new Canvas(bitmap);
      kioskWebView.draw(canvas);
      encodeScreenshot(call, bitmap);
    } catch (Exception e) {
      call.reject("screenshot capture failed: " + e.getMessage());
    }
  }

  private void encodeScreenshot(PluginCall call, Bitmap bitmap) {
    new Thread(() -> {
      try {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream);
        String base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP);
        bitmap.recycle();

        JSObject result = new JSObject();
        result.put("base64", base64);
        getActivity().runOnUiThread(() -> call.resolve(result));
      } catch (Exception e) {
        bitmap.recycle();
        getActivity().runOnUiThread(() -> call.reject("screenshot encoding failed: " + e.getMessage()));
      }
    }, "kiosk-screenshot-encoder").start();
  }

  private class TrustAllClient extends WebViewClient {
    @Override
    public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
      // Same internal-network-only trade-off as MainActivity's WebViewClient.
      handler.proceed();
    }

    @Override
    public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
      super.onPageStarted(view, url, favicon);
      JSObject data = new JSObject();
      data.put("url", url);
      notifyListeners("pageLoadStart", data);
    }

    @Override
    public void onPageFinished(WebView view, String url) {
      super.onPageFinished(view, url);
      // setScaleX/Y/setRotation are properties of the Android View itself,
      // not the page content, so they aren't reset by navigating to a new
      // URL (the viewport rewrite in shouldInterceptRequest below IS
      // content-level and gets freshly applied on every fetch
      // automatically). The virtual canvas remains full 1920x1080 so short
      // pages still occupy a real browser-sized viewport.
      applyContentTheme();
      applyCursorStyle();
      applyFullBleedPageStyle();
      stabilizeDashboardClock();
      JSObject data = new JSObject();
      data.put("url", url);
      notifyListeners("pageLoadFinished", data);
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
      return shouldBlockNavigation(request.getUrl().toString());
    }

    @SuppressWarnings("deprecation")
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
      return shouldBlockNavigation(url);
    }

    @Override
    public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
      super.onReceivedError(view, errorCode, description, failingUrl);
      JSObject data = new JSObject();
      data.put("url", failingUrl);
      data.put("description", description);
      notifyListeners("pageLoadError", data);
    }

    /**
     * Rewrites the page's own viewport meta tag to an explicit, large
     * numeric width (e.g. Bootstrap/Metronic's default
     * `width=device-width, initial-scale=1` becomes `width=1920,
     * initial-scale=1`) BEFORE WebView ever parses the original HTML —
     * not via a JS fixup afterward. Chromium computes the viewport's
     * layout effect very early during initial parsing; mutating an
     * already-existing meta tag via JS later isn't reliably re-evaluated
     * the same way a live CSS change would be. Rewriting the actual HTML
     * bytes at the network level guarantees it's correct from the very
     * first parse pass.
     *
     * An earlier version of this just deleted the tag, relying on
     * WebView's own "wide viewport" fallback (which requires
     * setUseWideViewPort(true) in ensureWebView() above — genuinely
     * required for ANY of this to matter, and was accidentally left out
     * for several rounds before this) to take over. That fallback turned
     * out to be a fixed, undocumented internal default (historically
     * around 980px) that isn't wide enough to clear every page's own CSS
     * breakpoints (confirmed: a dashboard using Bootstrap's common 992px
     * "lg" breakpoint still rendered its narrow layout even with the tag
     * correctly removed). Writing an explicit large width instead removes
     * that guesswork entirely.
     *
     * Zoom is handled entirely by the View-level setScaleX/Y in
     * applyTransform() above, unrelated to this tag — an earlier version
     * baked a computed scale into this same rewrite, which made
     * "contained" zoom fight against "correct desktop width"; keeping
     * these two concerns fully separate.
     *
     * Only intercepts the main-frame document itself (not images/CSS/JS/
     * API calls/WebSocket) — anything else, or any failure in this
     * process, falls back to null (WebView loads it normally), so this
     * can never break the page, only fail to fix the viewport in the
     * worst case.
     */
    @Override
    public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
      String reqUrl = request.getUrl().toString();
      if (!request.isForMainFrame()) {
        return null;
      }
      android.util.Log.d("KioskViewport", "intercepting main-frame request: " + reqUrl);
      String method = request.getMethod();
      if (method != null && !method.equalsIgnoreCase("GET")) {
        android.util.Log.d("KioskViewport", "skipping non-GET method: " + method);
        return null;
      }

      try {
        java.net.URL url = new java.net.URL(reqUrl);
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
        if (conn instanceof javax.net.ssl.HttpsURLConnection) {
          javax.net.ssl.HttpsURLConnection httpsConn = (javax.net.ssl.HttpsURLConnection) conn;
          javax.net.ssl.SSLContext sslContext = javax.net.ssl.SSLContext.getInstance("SSL");
          sslContext.init(null, new javax.net.ssl.TrustManager[] {
            new javax.net.ssl.X509TrustManager() {
              public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
              public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
              public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
            }
          }, new java.security.SecureRandom());
          httpsConn.setSSLSocketFactory(sslContext.getSocketFactory());
          httpsConn.setHostnameVerifier((hostname, session) -> true);
        }
        conn.setRequestProperty("User-Agent",
          "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        // Explicitly request no compression — simpler and safer than
        // trying to correctly detect/decompress every possible encoding
        // a server might use; HttpURLConnection would otherwise sometimes
        // auto-decompress gzip and sometimes not depending on Android
        // version/configuration, which was a plausible silent-failure
        // mode worth ruling out entirely rather than guessing about.
        conn.setRequestProperty("Accept-Encoding", "identity");
        String cookies = android.webkit.CookieManager.getInstance().getCookie(reqUrl);
        if (cookies != null) conn.setRequestProperty("Cookie", cookies);
        conn.setInstanceFollowRedirects(true);
        conn.connect();

        int status = conn.getResponseCode();
        String contentType = conn.getContentType();
        android.util.Log.d("KioskViewport", "fetch status=" + status + " contentType=" + contentType);

        java.util.List<String> setCookies = conn.getHeaderFields().get("Set-Cookie");
        if (setCookies != null) {
          for (String sc : setCookies) {
            android.webkit.CookieManager.getInstance().setCookie(reqUrl, sc);
          }
        }

        boolean isHtml = contentType != null && contentType.toLowerCase().contains("text/html");

        java.io.InputStream in = (status >= 400) ? conn.getErrorStream() : conn.getInputStream();
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) buffer.write(chunk, 0, read);
        in.close();

        byte[] bodyBytes = buffer.toByteArray();
        android.util.Log.d("KioskViewport", "fetched " + bodyBytes.length + " bytes, isHtml=" + isHtml);

        if (isHtml) {
          String html = new String(bodyBytes, "UTF-8");
          boolean hadViewportBefore = html.toLowerCase().contains("name=\"viewport\"") || html.toLowerCase().contains("name='viewport'");
          android.util.Log.d("KioskViewport", "hadViewportBefore=" + hadViewportBefore);

          // Deliberately NOT just deleting the tag and relying on
          // WebView's own "wide viewport" fallback default — that
          // default is a fixed, undocumented internal value (historically
          // around 980px), which isn't wide enough to clear some pages'
          // own CSS breakpoints (e.g. Bootstrap's common 992px "lg"
          // breakpoint) — confirmed by this specific page still rendering
          // its narrow layout even with the tag correctly removed and
          // setUseWideViewPort(true) correctly enabled. Explicitly setting
          // a real, large numeric width instead removes that guesswork —
          // 1920 clears every standard Bootstrap breakpoint (max is
          // xl=1200) with real margin, rather than hoping an internal
          // default happens to be wide enough.
          final int explicitWidthPx = VIRTUAL_WIDTH_DP;
          String desiredContent = "width=" + explicitWidthPx + ", initial-scale=1";

          // Find every <meta ...> tag independently rather than assuming
          // name="viewport" appears before content="..." in a fixed order
          // — some pages write it the other way around (or with single
          // quotes, or extra attributes in between).
          java.util.regex.Pattern metaTagPattern =
            java.util.regex.Pattern.compile("<meta\\s+[^>]*>", java.util.regex.Pattern.CASE_INSENSITIVE);
          java.util.regex.Matcher m = metaTagPattern.matcher(html);
          StringBuffer sb = new StringBuffer();
          boolean foundViewportTag = false;

          while (m.find()) {
            String tag = m.group();
            boolean isViewportTag = tag.toLowerCase().matches(".*name\\s*=\\s*[\"']viewport[\"'].*");
            if (isViewportTag) {
              foundViewportTag = true;
              String newTag = "<meta name=\"viewport\" content=\"" + desiredContent + "\">";
              android.util.Log.d("KioskViewport", "replacing tag: " + tag + " -> " + newTag);
              m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(newTag));
            } else {
              m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(tag));
            }
          }
          m.appendTail(sb);
          html = sb.toString();

          if (!foundViewportTag) {
            android.util.Log.d("KioskViewport", "no viewport tag found, inserting one after <head>");
            html = html.replaceFirst(
              "(?i)(<head[^>]*>)",
              "$1<meta name=\"viewport\" content=\"" + desiredContent + "\">"
            );
          }

          boolean hasDeviceWidthAfter = html.contains("device-width");
          android.util.Log.d("KioskViewport", "rewrite complete, foundViewportTag=" + foundViewportTag + " hasDeviceWidthAfter=" + hasDeviceWidthAfter);

          bodyBytes = html.getBytes("UTF-8");
        }

        String mimeType = isHtml ? "text/html" : (contentType != null ? contentType.split(";")[0].trim() : "application/octet-stream");
        return new android.webkit.WebResourceResponse(
          mimeType, "UTF-8", new java.io.ByteArrayInputStream(bodyBytes)
        );
      } catch (Exception e) {
        // Logged with full stack trace — previously silent, which meant
        // any failure here (network error, cert issue, parsing problem)
        // looked identical to "working as intended" from the outside:
        // either way the original unmodified page just loaded. Check
        // `adb logcat | grep KioskViewport` after testing to see exactly
        // what's happening.
        android.util.Log.e("KioskViewport", "interception failed for " + reqUrl, e);
        return null;
      }
    }
  }
}
