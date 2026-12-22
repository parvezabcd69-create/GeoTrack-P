package app.export;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.widget.Toast;
import java.io.*;

/** Only the installed standalone APK can be opened. No user files or backups. */
public final class ApkExport extends Activity {
    private static final String MIME = "application/vnd.android.package-archive";
    private static final int SAVE = 481;
    private boolean english;

    public static void show(Activity host, boolean english) {
        host.startActivity(new Intent(host, ApkExport.class).putExtra("en", english));
    }
    private String t(String bn, String en) { return english ? en : bn; }

    private static File standalone(Context c) {
        ApplicationInfo info = c.getApplicationInfo();
        if (info.splitSourceDirs != null && info.splitSourceDirs.length > 0) return null;
        File apk = new File(info.sourceDir);
        return apk.isFile() && apk.canRead() && apk.length() > 0 ? apk : null;
    }
    private static Uri uri(Context c) {
        try {
            String id = c.getPackageName();
            PackageInfo p = c.getPackageManager().getPackageInfo(id, 0);
            String name = c.getApplicationInfo().loadLabel(c.getPackageManager()).toString();
            String file = (name+"-"+p.versionName+"-"+p.versionCode).replaceAll("[^\\p{L}\\p{M}0-9._-]", "_")+".apk";
            return new Uri.Builder().scheme("content").authority(id+".apkexport").appendPath(file).build();
        } catch (PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        english = getIntent().getBooleanExtra("en", false);
        if (standalone(this) == null) {
            message(t("সম্পূর্ণ APK পাওয়া যায়নি। একক APK প্রয়োজন।","A complete standalone APK is required."));
            return;
        }
        if (state != null && state.getBoolean("waiting")) { waiting = true; return; }
        Uri apk = uri(this);
        new AlertDialog.Builder(this)
            .setTitle(t("ইনস্টল করা সংস্করণ","Installed version"))
            .setMessage(apk.getLastPathSegment()+"\n\n"+t("শুধু অ্যাপের ফাইল যাবে। ব্যক্তিগত ডেটা যাবে না।","Only the app installer is included. No personal data."))
            .setNegativeButton(android.R.string.cancel, (d,w)->finish())
            .setOnCancelListener(d->finish())
            .setPositiveButton(t("শেয়ার","Share"), (d,w)->{
                Intent send = new Intent(Intent.ACTION_SEND).setType(MIME)
                    .putExtra(Intent.EXTRA_STREAM, apk).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                send.setClipData(ClipData.newRawUri("APK", apk));
                try { startActivity(Intent.createChooser(send, t("APK শেয়ার","Share APK"))); finish(); }
                catch (RuntimeException e) { error(); }
            })
            .setNeutralButton(t("সেভ","Save"), (d,w)->{
                try {
                    waiting = true;
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType(MIME)
                        .putExtra(Intent.EXTRA_TITLE, apk.getLastPathSegment()), SAVE);
                } catch (RuntimeException e) { error(); }
            }).show();
    }
    private boolean waiting;
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putBoolean("waiting", waiting);
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != SAVE || result != RESULT_OK || data == null || data.getData() == null) { finish(); return; }
        Uri dest = data.getData();
        File file = standalone(this);
        if (file == null || !"content".equals(dest.getScheme())) { error(); return; }
        Context app = getApplicationContext();
        String ok = t("APK সেভ হয়েছে","APK saved");
        String fail = t("সেভ ব্যর্থ। অসম্পূর্ণ কপি ব্যবহার করবেন না।","Save failed. Discard any incomplete copy.");
        new Thread(()->{
            boolean saved = false;
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = app.getContentResolver().openOutputStream(dest, "wt")) {
                if (out == null) throw new IOException();
                copy(in, out, file.length());
                saved = true;
            } catch (Exception e) { saved = false; }
            String status = saved ? ok : fail;
            new Handler(Looper.getMainLooper()).post(()->Toast.makeText(app,status,Toast.LENGTH_LONG).show());
        }, "SaveAPK").start();
        finish();
    }
    static void copy(InputStream in, OutputStream out, long expected) throws IOException {
        byte[] block = new byte[65536];
        long count = 0;
        for (int n; (n = in.read(block)) != -1;) { out.write(block,0,n); count += n; }
        out.flush();
        if (count != expected || count == 0) throw new IOException();
    }
    private void error() { message(t("APK পাঠানো বা সেভ করা যায়নি","Could not share or save APK")); }
    private void message(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); finish(); }

    public static final class Provider extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri u) { return MIME; }
        @Override public ParcelFileDescriptor openFile(Uri u,String mode) throws FileNotFoundException {
            File f = standalone(getContext());
            if (!"r".equals(mode) || f == null || !uri(getContext()).equals(u)) throw new FileNotFoundException();
            return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Cursor query(Uri u,String[] cols,String selection,String[] args,String sort) {
            File f = standalone(getContext());
            if (f == null || !uri(getContext()).equals(u)) return null;
            if (cols == null) cols = new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
            MatrixCursor result = new MatrixCursor(cols);
            MatrixCursor.RowBuilder row = result.newRow();
            for (String key : cols) {
                if (OpenableColumns.DISPLAY_NAME.equals(key)) row.add(u.getLastPathSegment());
                else if (OpenableColumns.SIZE.equals(key)) row.add(f.length());
                else row.add(null);
            }
            return result;
        }
        @Override public Uri insert(Uri u,ContentValues v) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri u,ContentValues v,String s,String[] a) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }
    }
}
