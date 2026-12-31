package app.nhipvi.api;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/me")
class AccountController {
    private final JdbcClient db;

    AccountController(JdbcClient db) { this.db = db; }

    record Account(UUID accountId, String plan, Instant premiumUntil, Instant checkedAt) {}

    // A background refresh must never recreate a deleted account.
    @PostMapping
    @Transactional
    Account register(@AuthenticationPrincipal Jwt identity) {
        db.sql("INSERT INTO nv_account (id, google_subject) VALUES (?, ?) ON CONFLICT DO NOTHING")
          .param(UUID.randomUUID()).param(identity.getSubject()).update();
        return current(identity);
    }

    @GetMapping
    Account current(@AuthenticationPrincipal Jwt identity) {
        return db.sql("""
            SELECT a.id, p.valid_until FROM nv_account a
            LEFT JOIN nv_premium p ON p.account_id = a.id
            WHERE a.google_subject = ?
            """).param(identity.getSubject()).query((row, ignored) -> {
                OffsetDateTime until = row.getObject("valid_until", OffsetDateTime.class);
                Instant now = Instant.now();
                boolean premium = until != null && until.toInstant().isAfter(now);
                return new Account(row.getObject("id", UUID.class), premium ? "premium" : "free",
                    premium ? until.toInstant() : null, now);
            }).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt identity) {
        db.sql("DELETE FROM nv_account WHERE google_subject = ?").param(identity.getSubject()).update();
    }
}
