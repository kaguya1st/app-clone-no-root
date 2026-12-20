package id.arul.appcloner;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * FileProvider mandiri (tanpa AndroidX) untuk fallback install
 * ACTION_VIEW: menyajikan file APK clone ke installer sistem.
 *
 * HANYA melayani file di getFilesDir()/clones/ dengan nama
 * "<package>.apk" — path lain (termasuk ".." / traversal) ditolak.
 * Tanpa ini, ACTION_VIEW dengan file:// URI akan melempar
 * FileUriExposedException di API 24+ (targetSdk 28).
 *
 * Didaftarkan di AndroidManifest.xml (exported + grantUriPermissions)
 * supaya installer sistem bisa membaca URI yang diberikan lewat
 * FLAG_GRANT_READ_URI_PERMISSION.
 */
public class CloneFileProvider extends ContentProvider {

    public static final String AUTHORITY = "id.arul.appcloner.fileprovider";
    private static final String APK_TYPE = "application/vnd.android.package-archive";

    /** URI content:// untuk satu file APK clone (harus di bawah clones/). */
    public static Uri uriForFile(Context ctx, File apkFile) {
        if (apkFile == null || apkFile.getName() == null
                || !isSafeName(apkFile.getName())) {
            throw new IllegalArgumentException("nama file APK tidak valid");
        }
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("clones")
                .appendPath(apkFile.getName())
                .build();
    }

    private static boolean isSafeName(String name) {
        if (name == null || name.length() == 0) return false;
        if (!name.endsWith(".apk")) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        return true;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return APK_TYPE;
    }

    /** Hanya /clones/<nama>.apk di bawah getFilesDir() — selain itu tolak. */
    private File fileForUri(Uri uri) {
        if (uri == null) return null;
        List<String> seg = uri.getPathSegments();
        if (seg == null || seg.size() != 2) return null;
        if (!"clones".equals(seg.get(0))) return null;
        if (!isSafeName(seg.get(1))) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        return new File(new File(ctx.getFilesDir(), "clones"), seg.get(1));
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = fileForUri(uri);
        if (f == null || !f.exists()) {
            throw new FileNotFoundException("clone tidak ditemukan: " + uri);
        }
        // Installer hanya butuh baca ("r").
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = fileForUri(uri);
        if (f == null || !f.exists()) return null;
        MatrixCursor c = new MatrixCursor(new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
