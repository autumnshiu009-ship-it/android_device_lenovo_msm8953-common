package org.p8.performance;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

/** Quick Settings tile: shows the active performance profile and toggles high performance. */
public class PerformanceTileService extends TileService {
    private static final String TAG = "PerformanceTileService";

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        final int mode = PerformanceModeManager.getMode(this);
        final int next = mode == PerformanceModeManager.MODE_PERFORMANCE
                ? PerformanceModeManager.MODE_BALANCED
                : PerformanceModeManager.MODE_PERFORMANCE;
        PerformanceModeManager.setMode(this, next);
        updateTile();
    }

    private void updateTile() {
        final Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        final int mode = PerformanceModeManager.getMode(this);
        final int labelRes;
        if (mode == PerformanceModeManager.MODE_PERFORMANCE) {
            labelRes = R.string.profile_performance;
        } else if (mode == PerformanceModeManager.MODE_POWER_SAVE) {
            labelRes = R.string.profile_power_save;
        } else {
            labelRes = R.string.profile_balanced;
        }
        final String label = getString(labelRes);
        tile.setLabel(label);
        tile.setContentDescription(getString(R.string.tile_content_description, label));
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_performance));
        tile.setState(mode == PerformanceModeManager.MODE_PERFORMANCE
                ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    /** Trampoline activity handling QS tile long-press preferences. */
    public static final class TilePreferencesActivity extends Activity {
        private static final String ACTION_PERFORMANCE_SETTINGS =
                "com.android.settings.p8.ACTION_PERFORMANCE_SETTINGS";
        private static final String SETTINGS_PACKAGE = "com.android.settings";

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            try {
                final Intent intent = new Intent(ACTION_PERFORMANCE_SETTINGS)
                        .setPackage(SETTINGS_PACKAGE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "Unable to open P8 performance settings, falling back", e);
                try {
                    startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException fallbackError) {
                    Log.w(TAG, "Unable to open battery usage summary", fallbackError);
                }
            } finally {
                finish();
            }
        }
    }
}
