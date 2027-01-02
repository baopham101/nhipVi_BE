package app.nhipvi.api;

import java.time.Instant;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:accounts;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "nhipvi.google-audience=test.apps.googleusercontent.com"
})
class AccountTest {
    @Autowired WebApplicationContext context;
    @Autowired JdbcClient db;

    @Test void lifecycle() throws Exception {
        MockMvc client = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        client.perform(post(PlayNotifications.PATH).with(jwt())).andExpect(status().isForbidden());
        String path = "/v1/me";
        client.perform(post(AssistantController.PATH)).andExpect(status().isUnauthorized());
        client.perform(post(DemoController.PATH)).andExpect(status().isNotFound());
        var alice = jwt().jwt(j -> j.subject("alice"));
        var bob = jwt().jwt(j -> j.subject("bob"));
        client.perform(get(path)).andExpect(status().isUnauthorized());
        client.perform(delete(path)).andExpect(status().isUnauthorized());
        client.perform(post(path).header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        client.perform(post(path).with(alice).param("plan","premium")).andExpect(jsonPath("$.plan").value("free"));
        client.perform(post(path).with(alice)).andExpect(status().isOk());
        client.perform(get(path).with(bob)).andExpect(status().isNotFound());
        client.perform(post(path).with(bob)).andExpect(status().isOk());
        client.perform(put(path).with(alice)).andExpect(status().isForbidden());
        db.sql("INSERT INTO nv_premium SELECT id, ? FROM nv_account WHERE google_subject='alice'")
          .param(OffsetDateTime.now().plusDays(1)).update();
        client.perform(get(path).with(alice)).andExpect(jsonPath("$.plan").value("premium"));
        client.perform(get(path).with(bob)).andExpect(jsonPath("$.plan").value("free"));
        db.sql("UPDATE nv_premium SET valid_until=?").param(OffsetDateTime.now().minusDays(1)).update();
        client.perform(get(path).with(alice)).andExpect(jsonPath("$.plan").value("free"));
        client.perform(delete(path).with(alice)).andExpect(status().isNoContent());
        client.perform(get(path).with(alice)).andExpect(status().isNotFound());
        client.perform(get(path).with(bob)).andExpect(status().isOk());
        assertEquals(0,db.sql("SELECT COUNT(*) FROM nv_premium").query(Integer.class).single());
    }

    @Test void claims() {
        var check = SecurityConfiguration.validator("web");
        var now = Instant.now();
        var token = Jwt.withTokenValue("test").header("alg","RS256").subject("user")
            .claim("iss","https://accounts.google.com").claim("aud","web")
            .issuedAt(now.minusSeconds(120)).expiresAt(now.plusSeconds(60));
        assertFalse(check.validate(token.build()).hasErrors());
        assertTrue(check.validate(token.claim("aud","wrong").build()).hasErrors());
        assertTrue(check.validate(token.claim("aud","web").claim("iss","https://example.org").build()).hasErrors());
        assertTrue(check.validate(token.claim("iss","accounts.google.com").expiresAt(now.minusSeconds(1)).build()).hasErrors());
    }
}
