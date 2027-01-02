package app.nhipvi.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AssistantController.Request question = new AssistantController.Request("vi","Xin chào",List.of(),true);

    @Test void validatesConsentAndLimits() {
        assertThrows(ResponseStatusException.class,()->AssistantController.payload(
            new AssistantController.Request("vi","hello",List.of(),false)));
        assertThrows(ResponseStatusException.class,()->AssistantController.payload(
            new AssistantController.Request("vi","a".repeat(301),List.of(),true)));
        assertEquals(false,AssistantController.payload(question).get("store"));
        assertEquals("Chào",AssistantController.decode(json,200,
            """
            {"choices":[{"message":{"content":"<think>internal</think>Chào"}}]}
            """).message());
        assertEquals(429,assertThrows(ResponseStatusException.class,()->
            AssistantController.decode(json,429,"private")).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->AssistantController.decode(json,200,"{}"));
    }

    @Test void freeQuotaSkipsFailuresAndPremiumIsUnlimited() {
        var accounts = mock(AccountController.class);
        var jwt = mock(Jwt.class);
        var id = UUID.randomUUID();
        when(accounts.current(jwt)).thenReturn(new AccountController.Account(id,"free",null,null,null,null,null,null));
        var controller = new AssistantController(accounts,json,"a".repeat(32),"test"){
            int attempts;
            @Override Reply ask(Map<String,Object> body) {
                if (++attempts == 1) throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY);
                return new Reply("Hello");
            }
        };
        assertThrows(ResponseStatusException.class,()->controller.chat(jwt,question));
        for(int i=0;i<5;i++) assertEquals("Hello",controller.chat(jwt,question).getBody().message());
        assertEquals(429,assertThrows(ResponseStatusException.class,()->controller.chat(jwt,question)).getStatusCode().value());
        when(accounts.current(jwt)).thenReturn(new AccountController.Account(id,"premium",null,null,null,null,null,null));
        assertEquals("Hello",controller.chat(jwt,question).getBody().message());
    }
}
