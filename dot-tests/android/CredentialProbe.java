package bridge.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;

public class CredentialProbe extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle args) { this.args = args; start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            final String alias = "ruto.dot.mcp.test.isolated.v1";
            final String id = "tunnel_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            final String secret = "sk-fake-keystore-test-NOT-REAL-00000";
            Class<?> type = getTargetContext().getClassLoader().loadClass("com.rosan.ruto.dot.DotMcpCredentialStore");
            Object store = type.getConstructor(android.content.Context.class, String.class)
                .newInstance(getTargetContext(), alias);
            java.lang.reflect.Method load = type.getMethod("load");
            java.lang.reflect.Method save = type.getMethod("save", String.class, String.class);
            java.lang.reflect.Method forget = type.getMethod("forget");
            File file = new File(getTargetContext().getNoBackupFilesDir(), alias + ".bin");
            if ("write".equals(args.getString("phase"))) {
                forget.invoke(store);
                save.invoke(store, id, secret);
                byte[] first = Files.readAllBytes(file.toPath());
                save.invoke(store, id, secret);
                byte[] second = Files.readAllBytes(file.toPath());
                if (Arrays.equals(Arrays.copyOfRange(first, 4, 16), Arrays.copyOfRange(second, 4, 16)))
                    throw new AssertionError("IV not randomized");
                String raw = new String(second, StandardCharsets.ISO_8859_1);
                if (raw.contains(id) || raw.contains(secret)) throw new AssertionError("plaintext in record");
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                javax.crypto.SecretKey key = (javax.crypto.SecretKey)ks.getKey(alias, null);
                android.security.keystore.KeyInfo info = (android.security.keystore.KeyInfo)
                    javax.crypto.SecretKeyFactory.getInstance("AES", "AndroidKeyStore")
                        .getKeySpec(key, android.security.keystore.KeyInfo.class);
                if (info.getKeySize() != 256 || key.getEncoded() != null)
                    throw new AssertionError("wrong Keystore key characteristics");
            } else {
                try {
                    Object value = load.invoke(store);
                    if (value == null || !id.equals(value.getClass().getMethod("getFirst").invoke(value))
                        || !secret.equals(value.getClass().getMethod("getSecond").invoke(value)))
                        throw new AssertionError("restart readback mismatch");
                    byte[] bytes = Files.readAllBytes(file.toPath());
                    bytes[bytes.length - 1] ^= 1;
                    Files.write(file.toPath(), bytes);
                    try {
                        load.invoke(store);
                        throw new AssertionError("tampered data accepted");
                    } catch (java.lang.reflect.InvocationTargetException ex) {
                        if (!(ex.getCause() instanceof javax.crypto.AEADBadTagException)) throw ex;
                    }
                } finally {
                    forget.invoke(store);
                }
                if (file.exists() || load.invoke(store) != null) throw new AssertionError("forget failed");
            }
            result.putString("stream", "KEYSTORE_PROBE_PASS " + args.getString("phase") + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable err) {
            result.putString("stream", "KEYSTORE_PROBE_FAIL " + android.util.Log.getStackTraceString(err));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
