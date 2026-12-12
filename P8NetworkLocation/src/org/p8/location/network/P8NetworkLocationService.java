package org.p8.location.network;

import android.annotation.Nullable;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

import java.io.FileDescriptor;
import java.io.PrintWriter;

public final class P8NetworkLocationService extends Service {
    @Nullable private P8NetworkLocationProvider mProvider;

    @Override
    public IBinder onBind(Intent intent) {
        if (mProvider == null) {
            mProvider = new P8NetworkLocationProvider(this);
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

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        if (mProvider != null) {
            mProvider.dump(writer);
        }
    }
}
