package io.github.loredcast.wirelessprosync;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;

/** What the user can choose. */
final class Settings {
    private static final String DEFAULT_FOLDER = Environment.DIRECTORY_MUSIC + "/Wireless PRO";
    private final SharedPreferences p;

    Settings(Context c) {
        p = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** The folder picked by the user, or null for the default one in Music. */
    Uri folder() {
        String s = p.getString("folder", null);
        return s == null ? null : Uri.parse(s);
    }

    void setFolder(Uri tree) {
        p.edit().putString("folder", tree == null ? null : tree.toString()).apply();
    }

    String defaultFolder() {
        return DEFAULT_FOLDER;
    }

    /** The folder in words. */
    String folderName() {
        Uri f = folder();
        if (f == null) return DEFAULT_FOLDER;
        String id = DocumentsContract.getTreeDocumentId(f);
        int colon = id.indexOf(':');
        if (colon < 0) return id;
        String path = id.substring(colon + 1);
        String volume = id.startsWith("primary:") ? "" : "SD card";
        return path.isEmpty() ? volume.isEmpty() ? "Internal storage" : volume
                : volume.isEmpty() ? path : volume + "/" + path;
    }

    boolean folderPerTransmitter() {
        return p.getBoolean("subfolders", true);
    }

    void setFolderPerTransmitter(boolean v) {
        p.edit().putBoolean("subfolders", v).apply();
    }

    boolean dateInName() {
        return p.getBoolean("dates", false);
    }

    void setDateInName(boolean v) {
        p.edit().putBoolean("dates", v).apply();
    }

    boolean selectNew() {
        return p.getBoolean("selectNew", true);
    }

    void setSelectNew(boolean v) {
        p.edit().putBoolean("selectNew", v).apply();
    }
}
