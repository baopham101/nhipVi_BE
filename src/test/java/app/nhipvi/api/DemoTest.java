package app.nhipvi.api;

import java.util.HexFormat;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:demo;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "nhipvi.google-audience=test.apps.googleusercontent.com"
})
class DemoTest {
    static final String code = java.util.UUID.randomUUID().toString().replace("-", "");
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256").digest(code.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        registry.add("DEMO_CODE_SHA256", () -> HexFormat.of().formatHex(digest));
    }

    @Test void access(@Autowired WebApplicationContext context) throws Exception {
        var client = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var auth = "Demo " + code;
        client.perform(post(DemoController.PATH).header("Authorization",auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("demo"))
            .andExpect(jsonPath("$.seconds").value(14400)).andExpect(jsonPath("$.billingId").doesNotExist())
            .andExpect(header().string("Cache-Control",org.hamcrest.Matchers.containsString("no-store")));
        client.perform(get("/v1/me").header("Authorization",auth)).andExpect(status().isUnauthorized());
        client.perform(delete("/v1/me").header("Authorization",auth)).andExpect(status().isUnauthorized());
        client.perform(post("/v1/me/play").header("Authorization",auth)).andExpect(status().isUnauthorized());
        for(int i=0;i<8;i++) client.perform(post(DemoController.PATH).header("Authorization","Demo " + "a".repeat(32)))
            .andExpect(status().isUnauthorized());
        client.perform(post(DemoController.PATH)).andExpect(status().isTooManyRequests());
    }
}
