package org.p8.dolby;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings toggle for Dolby Atmos. Long-press opens DolbyMainActivity directly. */
public class DolbyTileService extends TileService {
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        final Context appContext = getApplicationContext();
        DolbyEngine.get(appContext).postTask(() -> {
            final DolbyState state = DolbyState.load(appContext);
            mMainHandler.post(() -> updateTile(state));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        final Context appContext = getApplicationContext();
        DolbyEngine.get(appContext).postTask(() -> {
            final DolbyEngine engine = DolbyEngine.get(appContext);
            final DolbyState cur = DolbyState.load(appContext);
            final boolean target = !cur.master;
            engine.setMasterOnly(target);
            final DolbyState updated = DolbyState.load(appContext);
            mMainHandler.post(() -> updateTile(updated));
        });
    }

    private void updateTile(DolbyState state) {
        final Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        final boolean enabled = state != null && state.master;
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(getString(R.string.tile_label));
        if (enabled && state.profile >= 0 && state.profile < DolbyState.PROFILE_NAMES.length) {
            tile.setSubtitle(DolbyState.PROFILE_NAMES[state.profile]);
        } else {
            tile.setSubtitle(getString(R.string.tile_off));
        }
        tile.updateTile();
    }
}
