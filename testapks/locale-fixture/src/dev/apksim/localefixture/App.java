package dev.apksim.localefixture;

import android.app.Application;
import android.util.Log;
import java.util.Locale;

public class App extends Application {
  @Override
  public void onCreate() {
    super.onCreate();
    Log.i("localefixture", "default=" + Locale.getDefault().toLanguageTag()
        + " configuration=" + getResources().getConfiguration().getLocales().get(0).toLanguageTag()
        + " greeting=" + getString(R.string.greeting));
  }
}
