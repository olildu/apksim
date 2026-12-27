package dev.apksim.resultfixture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

/** A running app, so the host drives its stack and delivers the child activity's result. */
public class Client extends Activity {
  private int page;
  private String state;
  private boolean waiting;
  private boolean lateDone;

  private static void note(String text) {
    Log.i("ResultCheck", text);
  }

  @Override protected void onStart() {
    super.onStart();
    state = "started";
  }

  @Override protected void onStop() {
    state = "stopped";
    super.onStop();
  }

  @Override protected void onPause() {
    state = "paused";
    super.onPause();
  }

  @Override protected void onResume() {
    super.onResume();
    state = "resumed";
    note("resume " + page);
    if (lateDone) {
      note("done");
      finish();
      return;
    }
    if (!waiting) getWindow().getDecorView().postDelayed(this::next, 750);
  }

  private void next() {
    note("focus " + page + " " + hasWindowFocus());
    if (page == 7) {  // Late: a dialog of an activity stopped under another, then the answer to this one
      waiting = true;
      page = 8;
      startActivityForResult(new Intent(this, Late.class), 108);
      return;
    }
    waiting = true;
    page = page == 5 ? 7 : page + 1;
    startActivityForResult(new Intent(this, page == 3 ? DialogPage.class : Page.class)
        .putExtra("page", page), 100 + page);
  }

  @Override protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == 108) {  // Late is done; this activity ends when Cover, over it, has checked its focus (onResume)
      lateDone = true;
      return;
    }
    waiting = false;
    boolean ok = request == 100 + page && (page == 2
        ? result == RESULT_CANCELED && data == null
        : result == RESULT_OK && data != null && !data.hasExtra("late")
            && data.getBundleExtra("nested").getInt("page") == page
            && data.getByteArrayExtra("bytes")[0] == page);
    note("result " + page + " " + state + " data=" + ok);
  }

  public static class Page extends Activity {
    private int page;

    @Override protected void onCreate(Bundle saved) {
      super.onCreate(saved);
      page = getIntent().getIntExtra("page", 0);
      if (page == 4) answer();
      else if (page == 5) getWindow().getDecorView().postDelayed(() ->
          startActivityForResult(new Intent(this, Page.class).putExtra("page", 6), 106), 500);
      else if (page == 7) {
        getWindow().getDecorView().postDelayed(() -> {
          AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Alert").setMessage("Focus").show();
          View decor = dialog.getWindow().getDecorView();
          Runnable finishWhenFocused = new Runnable() {
            @Override public void run() {
              if (decor.hasWindowFocus()) {
                note("dialogFocus true");
                answer();
              } else {
                decor.postDelayed(this, 50);
              }
            }
          };
          decor.post(finishWhenFocused);
        }, 250);
      } else getWindow().getDecorView().postDelayed(this::answer, 1000);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
      super.onActivityResult(request, result, data);
      note("nested " + request + " " + (result == RESULT_OK));
      answer();
    }

    private void answer() {
      if (page == 2) {
        finish();
        return;
      }
      Bundle nested = new Bundle();
      nested.putInt("page", page);
      byte[] bytes = {(byte) page};
      Intent data = new Intent().putExtra("nested", nested).putExtra("bytes", bytes);
      setResult(RESULT_OK, data);
      finish();
      data.putExtra("late", true);
      nested.putInt("page", -1);
      bytes[0] = -1;
      if (page == 3) setResult(RESULT_CANCELED);
    }

    @Override protected void onDestroy() {
      note("destroy " + page);
      super.onDestroy();
    }
  }

  public static class DialogPage extends Page {}

  /**
   * Stopped under {@link Cover}, it posts a dialog 500 ms after its onStop, as a late callback does, and the dialog is
   * made and shown on a thread of its own (its own looper), which then holds for 300 ms. Nothing hides it here: apksim
   * hides a stopped activity's late window, and Cover, which had the focus before the dialog came, must have it back.
   */
  public static class Late extends Activity {
    @Override protected void onCreate(Bundle saved) {
      super.onCreate(saved);
      startActivityForResult(new Intent(this, Cover.class), 109);
    }

    @Override protected void onStop() {
      super.onStop();
      getWindow().getDecorView().postDelayed(() -> {
        HandlerThread thread = new HandlerThread("late-dialog");
        thread.start();
        new Handler(thread.getLooper()).post(() -> {
          new AlertDialog.Builder(this).setTitle("Late").setMessage("Posted after stop").show();
          SystemClock.sleep(300);
        });
      }, 500);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
      super.onActivityResult(request, result, data);
      setResult(RESULT_OK);
      finish();
    }
  }

  /** The activity on top while {@link Late} posts its dialog: it logs its focus, and checks it 3 s after its start. */
  public static class Cover extends Activity {
    @Override protected void onCreate(Bundle saved) {
      super.onCreate(saved);
      getWindow().getDecorView().postDelayed(() -> {
        note("cover check " + hasWindowFocus());
        setResult(RESULT_OK);
        finish();
      }, 3000);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
      super.onWindowFocusChanged(focus);
      note("cover focus " + focus);
    }
  }
}
