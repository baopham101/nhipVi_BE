package app.nhipvi.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class PlayBilling {
    private final JdbcClient db;
    private final PlayPublisher publisher;
    private final boolean enabled;
    private final PlayTokenVault vault;

    PlayBilling(JdbcClient db, PlayPublisher publisher, PlayTokenVault vault, @Value("${PLAY_BILLING_ENABLED:false}") boolean enabled) {
        this.vault = vault;
        this.db = db;
        this.publisher = publisher;
        this.enabled = enabled;
    }

    record Receipt(String product, String token, String integrityToken) {
        Receipt(String product, String token) { this(product,token,null); }
        @Override public String toString() { return "Receipt[redacted]"; }
    }

    // Stable for the same Google identity even after account deletion and re-registration.
    String binding(String subject) {
        if (!enabled) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("com.nhipvi.app/play/" + subject).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    PlayPublisher.Grant claim(UUID owner, String subject, Receipt receipt) {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (receipt.product() == null || !Set.of(PlayPublisher.LIFE,PlayPublisher.SUB).contains(receipt.product())
            || receipt.token() == null || !receipt.token().matches("[A-Za-z0-9._=+~-]{1,2048}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return verify(owner, binding(subject), receipt, true);
    }

    void refreshPurchase(String token) {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        record Owner(UUID id, String subject, String product) {}
        db.sql("""
            SELECT a.id, a.google_subject, p.product FROM nv_play_purchase p
            JOIN nv_account a ON a.id=p.account_id WHERE p.token=?
            """).param(vault.lookup(token)).query((row,i) -> new Owner(row.getObject(1, UUID.class),
                row.getString(2),row.getString(3))).optional()
            .ifPresent(owner -> verify(owner.id(),binding(owner.subject()),new Receipt(owner.product(),token),false));
    }

    // A rolling deploy may precede the Supabase migration. Recheck until it is visible.
    private volatile boolean migrated;
    private boolean historyEnabled() {
        if (!migrated) {
            boolean ready = db.sql("SELECT * FROM nv_play_purchase WHERE 1=0")
                .query((org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rows -> {
                    var columns = rows.getMetaData();
                    for (int i = 1; i <= columns.getColumnCount(); i++)
                        if ("play_state".equalsIgnoreCase(columns.getColumnName(i))) return true;
                    return false;
                });
            if (ready) migrated = true;
        }
        return migrated;
    }

    static OffsetDateTime accessEnd(PlayPublisher.Grant grant, Instant now) {
        if (!grant.until().equals(Instant.EPOCH)) return grant.until().atOffset(ZoneOffset.UTC);
        // Only an elapsed expiry may stand in for a disabled grant.
        var expiry = grant.reportedExpiry();
        return expiry != null && expiry.isAfter(Instant.EPOCH) && !expiry.isAfter(now)
            ? expiry.atOffset(ZoneOffset.UTC) : null;
    }

    private PlayPublisher.Grant verify(UUID id, String binding, Receipt receipt, boolean claim) {
        // Order competing RTDN and app checks by their start, not the response arrival.
        var started = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var grant = publisher.lookup(receipt.product(),receipt.token(),binding);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        boolean valid = grant.until().isAfter(now.toInstant());
        if (claim && !valid) throw new ResponseStatusException(HttpStatus.CONFLICT);
        String lookup = vault.lookup(receipt.token());
        int count;
        if (historyEnabled()) {
            var end = accessEnd(grant,now.toInstant());
            var expiry = grant.reportedExpiry() == null ? null : grant.reportedExpiry().atOffset(ZoneOffset.UTC);
            if (claim && vault.active()) {
                db.sql("""
                    INSERT INTO nv_play_purchase(token,account_id,product,valid_until,checked_at,acknowledged,
                        play_state,play_expires_at,base_plan,renewal,token_cipher)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """).params(lookup,id,receipt.product(),end,started,grant.acknowledged(),
                        grant.state(),expiry,grant.basePlan(),grant.renewal(),vault.encrypt(id,receipt.product(),receipt.token())).update();
            } else if (claim) {
                db.sql("""
                    INSERT INTO nv_play_purchase(token,account_id,product,valid_until,checked_at,acknowledged,
                        play_state,play_expires_at,base_plan,renewal)
                    VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """).params(lookup,id,receipt.product(),end,started,grant.acknowledged(),
                        grant.state(),expiry,grant.basePlan(),grant.renewal()).update();
            }
            count = db.sql("""
                UPDATE nv_play_purchase SET valid_until=?, checked_at=?, acknowledged=?,
                    play_state=?, play_expires_at=COALESCE(?,play_expires_at), base_plan=COALESCE(?,base_plan), renewal=?
                WHERE token=? AND account_id=? AND product=? AND checked_at <= ?
                """).params(end,started,grant.acknowledged(),grant.state(),expiry,grant.basePlan(),grant.renewal(),
                    lookup,id,receipt.product(),started).update();
        } else {
            if (claim) {
                db.sql("""
                    INSERT INTO nv_play_purchase(token, account_id, product, valid_until, checked_at, acknowledged)
                    VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """).params(lookup,id,receipt.product(),grant.until().atOffset(ZoneOffset.UTC),started,grant.acknowledged()).update();
            }
            count = db.sql("""
                UPDATE nv_play_purchase SET valid_until=?, checked_at=?, acknowledged=?
                WHERE token=? AND account_id=? AND product=? AND checked_at <= ?
                """).params(grant.until().atOffset(ZoneOffset.UTC),started,grant.acknowledged(),lookup,id,receipt.product(),started).update();
        }
        if (count != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        // The grant must be durable before acknowledgement. A later sync retries interrupted acknowledgements.
        if (valid && !grant.acknowledged()) {
            publisher.acknowledge(receipt.product(),receipt.token());
            db.sql("UPDATE nv_play_purchase SET acknowledged=true WHERE token=? AND account_id=? AND checked_at=?")
                .params(lookup,id,started).update();
        }
        return grant;
    }

    record Membership(Instant until, String kind, String renewal) {}
    Membership entitlement(UUID id, String subject, Instant manual, boolean refresh, PlayPublisher.Grant latest) {
        var manualPlan = new Membership(manual, manual.isAfter(Instant.EPOCH) ? "manual" : null, null);
        if (!enabled) return manualPlan;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        String columns = vault.active() ? "product,token,token_cipher" : "product,token";
        var stale = db.sql("SELECT " + columns + " " + """
             FROM nv_play_purchase WHERE account_id=? AND valid_until > checked_at
              AND (acknowledged=false OR checked_at < ? OR valid_until <= ?)
            """).params(id,refresh ? now : now.minusMinutes(15),now)
            .query((row,i)->new Receipt(row.getString(1),vault.active()
                ? vault.decrypt(id,row.getString(1),row.getString(2),row.getString(3)) : row.getString(2))).list();
        for (var receipt : stale) {
            try {
                var grant = verify(id,binding(subject),receipt,false);
                if (latest == null || grant.until().isAfter(latest.until())) latest = grant;
            } catch (ResponseStatusException ex) {
                // A publisher outage must not block independent manual access.
                if (!manual.isAfter(Instant.now()) || !ex.getStatusCode().is5xxServerError()) throw ex;
                return manualPlan;
            }
        }
        var dates = db.sql("SELECT COALESCE(valid_until,?) FROM nv_play_purchase WHERE account_id=? AND (acknowledged=true OR valid_until<=? OR valid_until IS NULL)")
            .params(Instant.EPOCH.atOffset(ZoneOffset.UTC),id,now).query(OffsetDateTime.class).list();
        if (dates.isEmpty()) return manualPlan;
        var until = dates.stream().map(OffsetDateTime::toInstant).max(Instant::compareTo).orElseThrow();
        if (manual.isAfter(until)) return manualPlan;
        if (!until.isAfter(now.toInstant())) return new Membership(until,"expired",null);
        if (until.equals(PlayPublisher.FOREVER)) return new Membership(until,"lifetime",null);
        // A cached expiry alone cannot tell us whether auto-renewal is on.
        if (latest != null && latest.basePlan()!=null && latest.until().toEpochMilli()==until.toEpochMilli())
            return new Membership(until,latest.basePlan(),latest.renewal());
        return new Membership(until,"subscription",null);
    }
}
