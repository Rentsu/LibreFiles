package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;

import java.util.List;

final class CipherDialog {
    static void show(final MainActivity host, final List<String> paths, final boolean decrypt) {
        View view = host.getLayoutInflater().inflate(R.layout.dialog_cipher, null);
        final EditText password = view.findViewById(R.id.cipher_password);
        final EditText confirmation = view.findViewById(R.id.cipher_confirmation);
        final android.widget.CheckBox stage = view.findViewById(R.id.cipher_stage);
        if (decrypt) stage.setVisibility(View.GONE);
        TextView notice = view.findViewById(R.id.cipher_notice);
        notice.setText(decrypt ? R.string.cipher_output : R.string.cipher_warning);
        if (decrypt) confirmation.setVisibility(View.GONE);
        final int title = decrypt ? R.string.decrypt_files : R.string.encrypt_files;
        final AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(host.getString(title) + " · " + paths.size())
                .setView(view)
                .setPositiveButton(decrypt ? R.string.decrypt_files : R.string.cipher_encrypt, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                password.getText().clear();
                confirmation.getText().clear();
            }
        });
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (password.length() < 12 || (!decrypt
                        && !TextUtils.equals(password.getText(), confirmation.getText()))) {
                    password.setError(host.getString(R.string.cipher_invalid));
                    return;
                }
                final char[] secret = new char[password.length()];
                password.getText().getChars(0, password.length(), secret, 0);
                final boolean moveToTrash = !decrypt && stage.isChecked();
                dialog.dismiss();
                Ops.runSafe(host, host.getString(title), new Ops.SafeJob() {
                    @Override
                    public void run(SafeArchive.Progress progress) throws Exception {
                        if (moveToTrash) {
                            TrashStore store = new TrashStore(android.os.Environment.getExternalStorageDirectory(),
                                    host.getFilesDir());
                            FileCipher.encryptAndStage(paths, secret, progress, store);
                        } else {
                            FileCipher.process(paths, decrypt, secret, progress);
                        }
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        host.refreshPanes();
                        android.widget.Toast.makeText(host, host.getString(moveToTrash ? R.string.cipher_staged : R.string.cipher_completed, paths.size()),
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                }, new Runnable() {
                    @Override public void run() { host.refreshPanes(); }
                });
            }
        });
    }
}
