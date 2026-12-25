package io.github.loredcast.wirelessprosync;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.webkit.MimeTypeMap;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Files on the phone: in Music through MediaStore, or in a folder the user picked. */
final class Storage {
    private final ContentResolver cr;
    private final Settings settings;
    private final String mime;

    Storage(Context c, Settings settings) {
        cr = c.getContentResolver();
        this.settings = settings;
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension("wav");
        mime = m == null ? "audio/x-wav" : m;
    }

    /** Creates an empty file for a recording. */
    Uri create(Take t) throws IOException {
        String name = t.entry.name;
        LocalDateTime when = t.started();
        if (settings.dateInName() && when != null) {
            name = when.format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm_")) + name;
        }
        String sub = settings.folderPerTransmitter() ? t.card.id() : null;
        Uri tree = settings.folder(), uri;
        if (tree == null) {
            ContentValues v = new ContentValues();
            v.put(MediaColumns.DISPLAY_NAME, name);
            v.put(MediaColumns.MIME_TYPE, mime);
            v.put(MediaColumns.RELATIVE_PATH, settings.defaultFolder() + (sub == null ? "" : "/" + sub));
            v.put(MediaColumns.IS_PENDING, 1);
            uri = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        } else {
            try {
                Uri dir = DocumentsContract.buildDocumentUriUsingTree(tree,
                        DocumentsContract.getTreeDocumentId(tree));
                if (sub != null) dir = subfolder(tree, dir, sub);
                uri = DocumentsContract.createDocument(cr, dir, mime, name);
            } catch (IOException | RuntimeException e) {
                throw new IOException("The chosen folder is not available. Pick another one in the settings.", e);
            }
        }
        if (uri == null) throw new IOException("Could not create the file");
        return uri;
    }

    private Uri subfolder(Uri tree, Uri dir, String name) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir));
        try (Cursor c = cr.query(children, new String[]{Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                if (name.equals(c.getString(1)) && Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                }
            }
        }
        Uri made = DocumentsContract.createDocument(cr, dir, Document.MIME_TYPE_DIR, name);
        if (made == null) throw new IOException("Could not create a folder");
        return made;
    }

    /** Makes a finished file visible to other apps. */
    void publish(Uri uri) {
        if (isDocument(uri)) return;
        ContentValues v = new ContentValues();
        v.put(MediaColumns.IS_PENDING, 0);
        cr.update(uri, v, null, null);
    }

    void delete(Uri uri) throws IOException {
        if (isDocument(uri)) DocumentsContract.deleteDocument(cr, uri);
        else cr.delete(uri, null, null);
    }

    /** Size of the file, or -1 if it is no longer there. */
    long size(Uri uri) {
        // Both kinds call the column "_size".
        try (Cursor c = cr.query(uri, new String[]{Document.COLUMN_SIZE}, null, null, null)) {
            return c != null && c.moveToFirst() ? c.getLong(0) : -1;
        } catch (RuntimeException e) {
            return -1; // deleted, or access to its folder is gone
        }
    }

    private static boolean isDocument(Uri uri) {
        return !MediaStore.AUTHORITY.equals(uri.getAuthority());
    }
}
