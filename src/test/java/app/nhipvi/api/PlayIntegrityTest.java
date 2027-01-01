package app.nhipvi.api;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayIntegrityTest {
    private final ObjectMapper json = new ObjectMapper();
    private final PlayBilling.Receipt receipt = new PlayBilling.Receipt(PlayPublisher.SUB,"token","proof");

    @Test void pushIdentity() {
        String audience = "https://example.org/v1/play/rtdn";
        var validator = SecurityConfiguration.pushValidator(audience,"push@example.org");
        var token = Jwt.withTokenValue("test").header("alg","RS256").subject("user")
            .claim("iss","https://accounts.google.com").claim("aud",audience)
            .issuedAt(Instant.now().minusSeconds(10)).expiresAt(Instant.now().plusSeconds(60))
            .claim("email","push@example.org").claim("email_verified",true);
        assertFalse(validator.validate(token.build()).hasErrors());
        assertTrue(validator.validate(token.claim("email_verified",false).build()).hasErrors());
        assertTrue(validator.validate(token.claim("email_verified",true).claim("email","other@example.org").build()).hasErrors());
        assertTrue(validator.validate(token.claim("email","push@example.org").claim("aud","web").build()).hasErrors());
    }

    @Test void bindsRequestAndChecksGoogleVerdicts() throws Exception {
        long now = System.currentTimeMillis();
        String hash = PlayIntegrity.hash("owner",receipt);
        String raw = """
            {"requestDetails":{"requestPackageName":"com.nhipvi.app","requestHash":"%s","timestampMillis":"%d"},
             "appIntegrity":{"packageName":"com.nhipvi.app","appRecognitionVerdict":"PLAY_RECOGNIZED"},
             "accountDetails":{"appLicensingVerdict":"LICENSED"},
             "deviceIntegrity":{"deviceRecognitionVerdict":["MEETS_DEVICE_INTEGRITY"]}}
            """.formatted(hash,now);
        var data = json.readTree(raw);
        assertTrue(PlayIntegrity.valid(data,hash,now));
        assertFalse(PlayIntegrity.valid(data,hash,now+180001));
        assertFalse(PlayIntegrity.valid(data,hash,now-30001));
        assertFalse(PlayIntegrity.valid(data,PlayIntegrity.hash("other",receipt),now));
        assertFalse(PlayIntegrity.valid(data,PlayIntegrity.hash("owner",new PlayBilling.Receipt(PlayPublisher.SUB,"other")),now));
        for (String item : new String[]{"com.nhipvi.app","LICENSED","PLAY_RECOGNIZED","MEETS_DEVICE_INTEGRITY"})
            assertFalse(PlayIntegrity.valid(json.readTree(raw.replace(item,"invalid")),hash,now));
        var strict = spy(new PlayIntegrity(json,PlayIntegrity.Mode.ENFORCE,"123456"));
        doReturn(data).when(strict).decode("proof");
        strict.check("owner",receipt);
        assertEquals(412,assertThrows(ResponseStatusException.class,()->strict.check("bad",receipt)).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->strict.check("owner",new PlayBilling.Receipt("a","b")));
        doThrow(new java.io.IOException()).when(strict).decode("proof");
        assertEquals(503,assertThrows(ResponseStatusException.class,()->strict.check("owner",receipt)).getStatusCode().value());
        var monitor = spy(new PlayIntegrity(json,PlayIntegrity.Mode.MONITOR,"123456"));
        doThrow(new java.io.IOException()).when(monitor).decode("proof");
        monitor.check("owner",receipt);
        monitor.check("owner",new PlayBilling.Receipt("a","b"));
        assertNull(new PlayIntegrity(json,PlayIntegrity.Mode.OFF,"").project());
    }
}
