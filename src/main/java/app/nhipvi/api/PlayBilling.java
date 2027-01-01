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
    PlayBilling(JdbcClient db, PlayPublisher publisher, @Value("${PLAY_BILLING_ENABLED:false}") boolean enabled) {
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
            """).param(token).query((row,i) -> new Owner(row.getObject(1, UUID.class),
                row.getString(2),row.getString(3))).optional()
            .ifPresent(owner -> verify(owner.id(),binding(owner.subject()),new Receipt(owner.product(),token),false));
    }

    private PlayPublisher.Grant verify(UUID id, String binding, Receipt receipt, boolean claim) {
        // Order competing RTDN and app checks by their start, not the response arrival.
        var started = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var grant = publisher.lookup(receipt.product(),receipt.token(),binding);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        boolean valid = grant.until().isAfter(now.toInstant());
        if (claim && !valid) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (claim) {
            db.sql("""
                INSERT INTO nv_play_purchase(token, account_id, product, valid_until, checked_at, acknowledged)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """).params(receipt.token(),id,receipt.product(),grant.until().atOffset(ZoneOffset.UTC),started,grant.acknowledged()).update();
        }
        int count = db.sql("""
            UPDATE nv_play_purchase SET valid_until=?, checked_at=?, acknowledged=?
            WHERE token=? AND account_id=? AND product=? AND checked_at <= ?
            """).params(grant.until().atOffset(ZoneOffset.UTC),started,grant.acknowledged(),receipt.token(),id,receipt.product(),started).update();
        if (count != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        // The grant must be durable before acknowledgement. A later sync retries interrupted acknowledgements.
        if (valid && !grant.acknowledged()) {
            publisher.acknowledge(receipt.product(),receipt.token());
            db.sql("UPDATE nv_play_purchase SET acknowledged=true WHERE token=? AND account_id=? AND checked_at=?")
                .params(receipt.token(),id,started).update();
        }
        return grant;
    }

    record Membership(Instant until, String kind, String renewal) {}
    Membership entitlement(UUID id, String subject, Instant manual, boolean refresh, PlayPublisher.Grant latest) {
        var manualPlan = new Membership(manual, manual.isAfter(Instant.EPOCH) ? "manual" : null, null);
        if (!enabled) return manualPlan;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var stale = db.sql("""
            SELECT product, token FROM nv_play_purchase WHERE account_id=? AND valid_until > ?
              AND (acknowledged=false OR checked_at < ? OR (valid_until <= ? AND checked_at < valid_until))
            """).params(id,Instant.EPOCH.atOffset(ZoneOffset.UTC),refresh ? now : now.minusMinutes(15),now)
            .query((row,i)->new Receipt(row.getString(1),row.getString(2))).list();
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
        var dates = db.sql("SELECT valid_until FROM nv_play_purchase WHERE account_id=? AND (acknowledged=true OR valid_until<=?)")
            .params(id,now).query(OffsetDateTime.class).list();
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
