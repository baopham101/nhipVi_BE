package app.nhipvi.api;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@DependsOnDatabaseInitialization
final class PlayTokenVault {
    private static final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    PlayTokenVault(JdbcClient db, TransactionTemplate tx,
                   @Value("${PLAY_TOKEN_KEY:}") String secret,
                   @Value("${PLAY_BILLING_ENABLED:false}") boolean enabled) {
        if (!secret.isEmpty() && !secret.matches("[a-fA-F0-9]{64}"))
            throw new IllegalStateException("PLAY_TOKEN_KEY must be a random 32-byte hex key");
        key = secret.isEmpty() ? null : new SecretKeySpec(HexFormat.of().parseHex(secret),"AES");
        if (!enabled && key == null) return;
        boolean ready = db.sql("SELECT * FROM nv_play_purchase WHERE 1=0")
            .query((ResultSetExtractor<Boolean>) rows -> {
                var meta = rows.getMetaData();
                Set<String> columns = new HashSet<>();
                for (int i=1;i<=meta.getColumnCount();i++)
                    columns.add(meta.getColumnName(i).toLowerCase(Locale.ROOT));
                if (!columns.contains("token_cipher")) return false;
                if (!columns.containsAll(Set.of("purchase_id","play_state")))
                    throw new IllegalStateException("Apply billing-history.sql first");
                return true;
            });
        if (!ready) {
            if (key != null) throw new IllegalStateException("Apply billing-vault.sql first");
            return;
        }
        tx.executeWithoutResult(status -> initialize(db));
    }

    private void initialize(JdbcClient db) {
        String check = db.sql("SELECT COALESCE(key_check,'') FROM nv_play_vault WHERE id=1 FOR UPDATE")
            .query(String.class).single();
        if (!check.isEmpty()) {
            if (key == null || !"nhipvi".equals(open(check,"key-check:v1")))
                throw new IllegalStateException("Restore the original PLAY_TOKEN_KEY");
            return;
        }
        if (key == null) return;
        // The database guard serializes new inserts with this single cutover.
        if (db.sql("UPDATE nv_play_vault SET key_check=? WHERE id=1 AND key_check IS NULL")
            .param(seal("nhipvi","key-check:v1")).update()!=1) throw invalid();
        int migrated = 0;
        while (true) {
            var batch = db.sql("""
                SELECT purchase_id,account_id,product,token FROM nv_play_purchase
                WHERE token_cipher IS NULL ORDER BY purchase_id LIMIT 100 FOR UPDATE
                """).query((rs,index) -> {
                    UUID owner = rs.getObject(2,UUID.class);
                    String product = rs.getString(3);
                    String token = rs.getString(4);
                    String lookup = lookup(token);
                    String ciphertext = encrypt(owner,product,token);
                    if (!token.equals(decrypt(owner,product,lookup,ciphertext))) throw invalid();
                    return new Object[]{lookup,ciphertext,rs.getObject(1,UUID.class)};
                }).list();
            if (batch.isEmpty()) break;
            for (var row : batch) {
                if (db.sql("UPDATE nv_play_purchase SET token=?,token_cipher=? WHERE purchase_id=? AND token_cipher IS NULL")
                    .params(row).update()!=1) throw invalid();
                migrated++;
            }
        }
        final int count = migrated;
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCommit() {
                    org.slf4j.LoggerFactory.getLogger(PlayTokenVault.class).info("Play token vault initialized: {} migrated",count);
                }
            });
    }

    boolean active() { return key != null; }

    String lookup(String token) {
        if (!active()) return token;
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw invalid(); }
    }

    private String context(UUID owner, String product, String lookup) {
        return "com.nhipvi.app:v1:" + owner + ":" + product + ":" + lookup;
    }

    String encrypt(UUID owner, String product, String token) {
        return seal(token,context(owner,product,lookup(token)));
    }

    String decrypt(UUID owner, String product, String lookup, String ciphertext) {
        String token = open(ciphertext,context(owner,product,lookup));
        if (!lookup(token).equals(lookup)) throw invalid();
        return token;
    }

    private String seal(String value, String aad) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            var encoder = Base64.getEncoder();
            return "v1." + encoder.encodeToString(nonce) + "." +
                encoder.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw invalid(); }
    }

    private String open(String stored, String aad) {
        if (stored == null || key == null) throw invalid();
        try {
            String[] parts = stored.split("[.]",-1);
            if (parts.length != 3 || !"v1".equals(parts[0])) throw invalid();
            var decoder = Base64.getDecoder();
            var nonce = decoder.decode(parts[1]);
            if (nonce.length != 12) throw invalid();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(decoder.decode(parts[2])),StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) { throw invalid(); }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Play token protection failed. Check PLAY_TOKEN_KEY and database integrity.");
    }
}
