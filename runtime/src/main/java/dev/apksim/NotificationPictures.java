package dev.apksim;

import android.app.Application;
import android.app.Notification;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Chronometer;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What {@code notifications shell full} adds to each notification, for a shell that draws all of it: a running timer
 * (chronometer), the large icon, the big picture, a ProgressStyle's segments and points, and the views an app made
 * itself (setCustomContentView and the like), drawn as the shade would. The pictures are kept until the notification is
 * posted again, so asking every second is cheap; only one with a timer in its own views is drawn anew.
 */
final class NotificationPictures {
  private static final int LARGE_ICON_PX = 128;
  private static final int BIG_PICTURE_PX = 800;
  /** The heights Android gives an app's own views, in dp: expanded, and as a heads-up. */
  private static final int EXPANDED_DP = 256;
  private static final int HEADS_UP_DP = 136;

  private record Card(View root, List<Chronometer> timers, String[] png) {}

  private record Kept(Notification of, long posted, JSONObject still, Map<String, Card> cards) {}

  private final Application app;
  private final Map<String, Kept> kept = new HashMap<>();

  NotificationPictures(Application app) {
    this.app = app;
  }

  void forgetAllBut(Set<String> keys) {
    kept.keySet().retainAll(keys);
  }

  void describe(JSONObject out, String key, long posted, Notification n) throws JSONException {
    Kept k = kept.get(key);
    if (k == null || k.of != n || k.posted != posted) {
      k = new Kept(n, posted, still(n), cards(n));
      kept.put(key, k);
    }
    for (var names = k.still.keys(); names.hasNext(); ) {
      String name = names.next();
      out.put(name, k.still.get(name));
    }
    if (night()) out.put("night", true);
    for (var card : k.cards.entrySet()) {
      String png = draw(card.getValue());
      if (png != null) out.put(card.getKey(), png);
    }
  }

  private JSONObject still(Notification n) throws JSONException {
    JSONObject o = new JSONObject();
    if (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.when != 0) {
      o.put("chronometer", n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN) ? "down" : "up");
    }
    if (n.getLargeIcon() != null) o.putOpt("largeIcon", icon(n.getLargeIcon(), LARGE_ICON_PX, Bitmap.CompressFormat.PNG));
    Object picture = n.extras.get(Notification.EXTRA_PICTURE);
    if (picture == null) picture = n.extras.get(Notification.EXTRA_PICTURE_ICON);
    if (picture instanceof Bitmap b) picture = Icon.createWithBitmap(b);
    if (picture instanceof Icon i) o.putOpt("picture", icon(i, BIG_PICTURE_PX, Bitmap.CompressFormat.JPEG));
    if ("android.app.Notification$ProgressStyle".equals(n.extras.getString(Notification.EXTRA_TEMPLATE))) {
      if (Notification.Builder.recoverBuilder(app, n).getStyle() instanceof Notification.ProgressStyle style) {
        JSONArray segments = new JSONArray();
        for (Notification.ProgressStyle.Segment s : style.getProgressSegments()) {
          segments.put(new JSONObject().put("length", s.getLength()).put("color", s.getColor()));
        }
        JSONArray points = new JSONArray();
        for (Notification.ProgressStyle.Point p : style.getProgressPoints()) {
          points.put(new JSONObject().put("at", p.getPosition()).put("color", p.getColor()));
        }
        o.put("segments", segments).put("points", points);
      }
    }
    return o;
  }

  private Map<String, Card> cards(Notification n) {
    RemoteViews expanded = n.bigContentView != null ? n.bigContentView : n.contentView;
    RemoteViews headsUp = n.headsUpContentView != null ? n.headsUpContentView : n.contentView != null ? n.contentView : expanded;
    Map<String, Card> out = new HashMap<>();
    if (expanded != null) add(out, "card", expanded, EXPANDED_DP);
    if (headsUp != null && headsUp != expanded) add(out, "headsUpCard", headsUp, HEADS_UP_DP);
    return out;
  }

  private void add(Map<String, Card> out, String name, RemoteViews views, int maxDp) {
    try {
      float dp = app.getResources().getDisplayMetrics().density;
      int width = Math.min(app.getResources().getDisplayMetrics().widthPixels, Math.round(480 * dp)) - Math.round(32 * dp);
      FrameLayout root = new FrameLayout(app);
      root.setPadding(Math.round(16 * dp), Math.round(12 * dp), Math.round(16 * dp), Math.round(12 * dp));
      root.setBackgroundColor(night() ? 0xFF2B2B2E : 0xFFFFFFFF);
      root.addView(views.apply(app, root));
      root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
          View.MeasureSpec.makeMeasureSpec(Math.round((maxDp + 24) * dp), View.MeasureSpec.AT_MOST));
      List<Chronometer> timers = new ArrayList<>();
      timers(root, timers);
      out.put(name, new Card(root, timers, new String[1]));
    } catch (RuntimeException e) {
      System.err.println("[apksim] notifications: cannot draw its own views: " + e);
    }
  }

  private boolean night() {
    return (app.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
  }

  private static void timers(View v, List<Chronometer> out) {
    if (v.getVisibility() != View.VISIBLE) return;
    if (v instanceof Chronometer c) out.add(c);
    if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) timers(g.getChildAt(i), out);
  }

  private String draw(Card card) {
    if (card.png[0] != null && card.timers.isEmpty()) return card.png[0];
    try {
      // Off screen a timer's text stands still; setting its base again writes the time it is now.
      for (Chronometer c : card.timers) c.setBase(c.getBase());
      View root = card.root;
      root.measure(View.MeasureSpec.makeMeasureSpec(root.getMeasuredWidth(), View.MeasureSpec.EXACTLY),
          View.MeasureSpec.makeMeasureSpec(root.getMeasuredHeight(), View.MeasureSpec.EXACTLY));
      root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
      Bitmap b = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
      root.draw(new Canvas(b));
      return card.png[0] = encode(b, Bitmap.CompressFormat.PNG);
    } catch (RuntimeException e) {
      System.err.println("[apksim] notifications: cannot draw its own views: " + e);
      return null;
    }
  }

  private String icon(Icon icon, int maxPx, Bitmap.CompressFormat format) {
    try {
      Drawable d = icon.loadDrawable(app);
      if (d == null) return null;
      int w = d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : maxPx, h = d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : maxPx;
      float scale = Math.min(1f, (float) maxPx / Math.max(w, h));
      Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
      d.setBounds(0, 0, b.getWidth(), b.getHeight());
      d.draw(new Canvas(b));
      return encode(b, format);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static String encode(Bitmap b, Bitmap.CompressFormat format) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    b.compress(format, 85, out);
    b.recycle();
    return Base64.getEncoder().encodeToString(out.toByteArray());
  }
}
