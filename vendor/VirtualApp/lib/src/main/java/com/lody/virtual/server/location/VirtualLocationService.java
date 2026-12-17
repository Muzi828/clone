// CloneBox: serialize per-user location changes and keep reads free of side effects.
package com.lody.virtual.server.location;

import android.os.Parcel;
import android.os.Parcelable;
import android.os.RemoteException;

import com.lody.virtual.helper.PersistenceLayer;
import com.lody.virtual.helper.collection.SparseArray;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.remote.vloc.VCell;
import com.lody.virtual.remote.vloc.VLocation;
import com.lody.virtual.server.IVirtualLocationManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Lody
 */

public class VirtualLocationService extends IVirtualLocationManager.Stub {

    private static final VirtualLocationService sInstance = new VirtualLocationService();
    private final SparseArray<Map<String, VLocConfig>> mLocConfigs = new SparseArray<>();
    private final VLocConfig mGlobalConfig = new VLocConfig();

    private static final int MODE_CLOSE = 0;
    private static final int MODE_USE_GLOBAL = 1;
    private static final int MODE_USE_SELF = 2;

    private static class VLocConfig implements Parcelable {
        int mode;
        VCell cell;
        List<VCell> allCell;
        List<VCell> neighboringCell;
        VLocation location;

        public void set(VLocConfig other) {
            this.mode = other.mode;
            this.cell = other.cell;
            this.allCell = other.allCell;
            this.neighboringCell = other.neighboringCell;
            this.location = other.location;
        }

        VLocConfig() {
        }

        @Override
        public int describeContents() {
            return 0;
        }

        @Override
        public void writeToParcel(Parcel dest, int flags) {
            dest.writeInt(this.mode);
            dest.writeParcelable(this.cell, flags);
            dest.writeTypedList(this.allCell);
            dest.writeTypedList(this.neighboringCell);
            dest.writeParcelable(this.location, flags);
        }

        VLocConfig(Parcel in) {
            this.mode = in.readInt();
            this.cell = in.readParcelable(VCell.class.getClassLoader());
            this.allCell = in.createTypedArrayList(VCell.CREATOR);
            this.neighboringCell = in.createTypedArrayList(VCell.CREATOR);
            this.location = in.readParcelable(VLocation.class.getClassLoader());
        }

        public static final Creator<VLocConfig> CREATOR = new Creator<VLocConfig>() {
            @Override
            public VLocConfig createFromParcel(Parcel source) {
                return new VLocConfig(source);
            }

            @Override
            public VLocConfig[] newArray(int size) {
                return new VLocConfig[size];
            }
        };
    }

    private final PersistenceLayer mPersistenceLayer = new PersistenceLayer(VEnvironment.getVirtualLocationFile()) {
        @Override
        public int getCurrentVersion() {
            return 1;
        }

        // Preserve the original Parcel layout. Publish a complete snapshot only, so
        // an interrupted update cannot truncate other users' last committed data.
        @Override
        public void save() {
            File target = getPersistenceFile();
            File pending = new File(target.getPath() + ".new");
            Parcel p = Parcel.obtain();
            try {
                writeMagic(p);
                p.writeInt(getCurrentVersion());
                writePersistenceData(p);
                try (FileOutputStream out = new FileOutputStream(pending)) {
                    out.write(p.marshall());
                    out.getFD().sync();
                }
                if (!pending.renameTo(target)) throw new IOException("Cannot commit location settings");
            } catch (IOException error) {
                throw new IllegalStateException("Cannot persist location settings", error);
            } finally {
                p.recycle();
                if (pending.exists()) pending.delete();
            }
        }

        @Override
        public void writePersistenceData(Parcel p) {
            mGlobalConfig.writeToParcel(p, 0);
            p.writeInt(mLocConfigs.size());
            for (int i = 0; i < mLocConfigs.size(); i++) {
                int userId = mLocConfigs.keyAt(i);
                Map<String, VLocConfig> pkgs = mLocConfigs.valueAt(i);
                p.writeInt(userId);
                p.writeMap(pkgs);
            }
        }

        @Override
        public void readPersistenceData(Parcel p) {
            mGlobalConfig.set(new VLocConfig(p));
            mLocConfigs.clear();
            int size = p.readInt();
            while (size-- > 0) {
                int userId = p.readInt();
                //noinspection unchecked
                Map<String, VLocConfig> pkgs = p.readHashMap(getClass().getClassLoader());
                mLocConfigs.put(userId, pkgs);
            }
        }
    };

    public static VirtualLocationService get() {
        return sInstance;
    }

    private VirtualLocationService() {
        mPersistenceLayer.read();
    }

    // The user manager may enter here under its package lock. Never call back
    // into the user/package managers while holding this service's monitor.
    public synchronized boolean hasUserConfig(int userId) {
        return mLocConfigs.get(userId) != null;
    }

    public synchronized void removeUserConfig(int userId) {
        if (userId <= 0) return;
        Map<String, VLocConfig> removed = mLocConfigs.removeReturnOld(userId);
        if (removed == null) return;
        try {
            mPersistenceLayer.save();
        } catch (RuntimeException error) {
            // Keep this ID reserved if cleanup fails, without blocking user removal.
            mLocConfigs.put(userId, removed);
            android.util.Log.w("VirtualLocation", "Could not persist retired user cleanup");
        }
    }

    private VLocConfig findConfig(int userId, String pkg) {
        Map<String, VLocConfig> pkgs = mLocConfigs.get(userId);
        return pkgs == null ? null : pkgs.get(pkg);
    }

    private VLocConfig activeConfig(int userId, String pkg) {
        VLocConfig config = findConfig(userId, pkg);
        if (config == null) return null;
        if (config.mode == MODE_USE_GLOBAL) return mGlobalConfig;
        return config.mode == MODE_USE_SELF ? config : null;
    }

    @Override
    public synchronized int getMode(int userId, String pkg) throws RemoteException {
        VLocConfig config = findConfig(userId, pkg);
        return config == null ? MODE_CLOSE : config.mode;
    }

    @Override
    public synchronized void setMode(int userId, String pkg, int mode) throws RemoteException {
        getOrCreateConfig(userId, pkg).mode = mode;
        mPersistenceLayer.save();
    }

    private VLocConfig getOrCreateConfig(int userId, String pkg) {
        Map<String, VLocConfig> pkgs = mLocConfigs.get(userId);
        if (pkgs == null) {
            pkgs = new HashMap<>();
            mLocConfigs.put(userId, pkgs);
        }
        VLocConfig config = pkgs.get(pkg);
        if (config == null) {
            config = new VLocConfig();
            config.mode = MODE_CLOSE;
            pkgs.put(pkg, config);
        }
        return config;
    }

    @Override
    public synchronized void setCell(int userId, String pkg, VCell cell) throws RemoteException {
        getOrCreateConfig(userId, pkg).cell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized void setAllCell(int userId, String pkg, List<VCell> cell) throws RemoteException {
        getOrCreateConfig(userId, pkg).allCell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized void setNeighboringCell(int userId, String pkg, List<VCell> cell) throws RemoteException {
        getOrCreateConfig(userId, pkg).neighboringCell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized void setGlobalCell(VCell cell) throws RemoteException {
        mGlobalConfig.cell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized void setGlobalAllCell(List<VCell> cell) throws RemoteException {
        mGlobalConfig.allCell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized void setGlobalNeighboringCell(List<VCell> cell) throws RemoteException {
        mGlobalConfig.neighboringCell = cell;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized VCell getCell(int userId, String pkg) throws RemoteException {
        VLocConfig config = activeConfig(userId, pkg);
        return config == null ? null : config.cell;
    }

    @Override
    public synchronized List<VCell> getAllCell(int userId, String pkg) throws RemoteException {
        VLocConfig config = activeConfig(userId, pkg);
        return config == null ? null : config.allCell;
    }

    @Override
    public synchronized List<VCell> getNeighboringCell(int userId, String pkg) throws RemoteException {
        VLocConfig config = activeConfig(userId, pkg);
        return config == null ? null : config.neighboringCell;
    }

    @Override
    public synchronized void setLocation(int userId, String pkg, VLocation loc) throws RemoteException {
        getOrCreateConfig(userId, pkg).location = loc;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized VLocation getLocation(int userId, String pkg) throws RemoteException {
        VLocConfig config = activeConfig(userId, pkg);
        return config == null ? null : config.location;
    }

    @Override
    public synchronized void setGlobalLocation(VLocation loc) throws RemoteException {
        mGlobalConfig.location = loc;
        mPersistenceLayer.save();
    }

    @Override
    public synchronized VLocation getGlobalLocation() throws RemoteException {
        return mGlobalConfig.location;
    }

}
