package org.p8.location.network;

import android.annotation.Nullable;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public final class P8GeocodeService extends Service {
    @Nullable private P8GeocodeProvider mProvider;

    @Override
    public IBinder onBind(Intent intent) {
        if (mProvider == null) {
            mProvider = new P8GeocodeProvider(this);
        }
        return mProvider.getBinder();
    }

    @Override
    public void onDestroy() {
        if (mProvider != null) {
            mProvider.shutdown();
            mProvider = null;
        }
        super.onDestroy();
    }
}
