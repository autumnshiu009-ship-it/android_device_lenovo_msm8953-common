package org.p8.dolby;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings toggle. No persistent state beyond SharedPreferences. */
public class DolbyTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        DolbyState state = DolbyState.load(this);
        state.master = !state.master;
        state.initialized = true;
        state.save(this);

        DolbyEngine.get(this).apply(state);
        updateTile();
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        boolean enabled = DolbyState.load(this).master;
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(getString(R.string.tile_label));
        tile.updateTile();
    }
}
