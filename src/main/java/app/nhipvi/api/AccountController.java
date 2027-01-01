package app.nhipvi.api;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/me")
class AccountController {
    private final JdbcClient db;

    private final PlayBilling billing;
    AccountController(JdbcClient db, PlayBilling billing) { this.db = db; this.billing = billing; }

    record Account(UUID accountId, String plan, Instant premiumUntil, Instant checkedAt, String billingId) {}
    record LocalAccount(UUID id, OffsetDateTime manual) {}

    // A background refresh must never recreate a deleted account.
    @PostMapping
    Account register(@AuthenticationPrincipal Jwt identity) {
        db.sql("INSERT INTO nv_account (id, google_subject) VALUES (?, ?) ON CONFLICT DO NOTHING")
          .param(UUID.randomUUID()).param(identity.getSubject()).update();
        return current(identity);
    }

    private LocalAccount local(Jwt identity) {
        return db.sql("""
            SELECT a.id, p.valid_until FROM nv_account a
            LEFT JOIN nv_premium p ON p.account_id = a.id
            WHERE a.google_subject = ?
            """).param(identity.getSubject()).query((row, ignored) ->
                new LocalAccount(row.getObject("id", UUID.class), row.getObject("valid_until", OffsetDateTime.class)))
            .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping
    Account current(@AuthenticationPrincipal Jwt identity) {
        var local = local(identity);
        Instant manual = local.manual() == null ? Instant.EPOCH : local.manual().toInstant();
        Instant until = billing.entitlement(local.id(),identity.getSubject(),manual);
        Instant now = Instant.now();
        boolean premium = until.isAfter(now);
        return new Account(local.id(),premium ? "premium" : "free",premium ? until : null,now,
            billing.binding(identity.getSubject()));
    }

    @PostMapping("/play")
    Account claim(@AuthenticationPrincipal Jwt identity, @RequestBody PlayBilling.Receipt receipt) {
        billing.claim(local(identity).id(),identity.getSubject(),receipt);
        return current(identity);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt identity) {
        db.sql("DELETE FROM nv_account WHERE google_subject = ?").param(identity.getSubject()).update();
    }
}
