package org.p8.performance;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: shows the active performance profile and toggles high performance. */
public class PerformanceTileService extends TileService {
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
}
