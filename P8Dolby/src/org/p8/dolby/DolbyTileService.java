package org.p8.dolby;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

/** Quick Settings toggle. Delegates DAP IPC to the shared DolbyEngine worker thread. */
public class DolbyTileService extends TileService {
    private static final String TAG = "DolbyTileService";
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        final Context appContext = getApplicationContext();
        DolbyEngine.get(appContext).postTask(() -> {
            final boolean enabled = DolbyState.load(appContext).master;
            mMainHandler.post(() -> updateTile(enabled));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        final Context appContext = getApplicationContext();
        DolbyEngine.get(appContext).postTask(() -> {
            final DolbyEngine engine = DolbyEngine.get(appContext);
            final boolean target = !DolbyState.load(appContext).master;
            final boolean ok = engine.setMasterOnly(target);
            final boolean actual = ok ? target : DolbyState.load(appContext).master;
            mMainHandler.post(() -> updateTile(actual));
        });
    }

    private void updateTile(boolean enabled) {
        final Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(getString(R.string.tile_label));
        tile.updateTile();
    }

    /** Trampoline activity handling QS tile long-press preferences. */
    public static final class TilePreferencesActivity extends Activity {
        private static final String ACTION_DOLBY_SETTINGS =
                "com.android.settings.p8.ACTION_DOLBY_SETTINGS";
        private static final String SETTINGS_PACKAGE = "com.android.settings";

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            try {
                final Intent intent = new Intent(ACTION_DOLBY_SETTINGS)
                        .setPackage(SETTINGS_PACKAGE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "Unable to open P8 Dolby settings, falling back", e);
                try {
                    startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException fallbackError) {
                    Log.w(TAG, "Unable to open sound settings", fallbackError);
                }
            } finally {
                finish();
            }
        }
    }
}
