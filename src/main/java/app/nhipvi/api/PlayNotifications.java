package app.nhipvi.api;

import java.util.Base64;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@RestController
class PlayNotifications {
    static final String PATH = "/v1/play/rtdn";
    private final ObjectMapper json;
    private final PlayBilling billing;

    PlayNotifications(ObjectMapper json, PlayBilling billing) {
        this.json = json;
        this.billing = billing;
    }

    @PostMapping(path=PATH, consumes="application/json")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receive(@RequestBody JsonNode envelope) {
        var data = envelope.path("message").path("data").asString("");
        if (data.isBlank() || data.length() > 32768) throw badMessage();
        JsonNode event;
        try {
            event = json.readTree(Base64.getDecoder().decode(data));
        } catch (RuntimeException ex) { throw badMessage(); }
        if (event == null || !event.path("packageName").isString()) throw badMessage();
        if (!"com.nhipvi.app".equals(event.path("packageName").asString())) return;
        if (event.path("testNotification").isObject()) {
            LoggerFactory.getLogger(getClass()).info("RTDN test received");
            return;
        }
        for (String key : new String[]{"subscriptionNotification","oneTimeProductNotification","voidedPurchaseNotification"}) {
            if (!event.path(key).isObject()) continue;
            String token = event.path(key).path("purchaseToken").asString("");
            if (token.isBlank() || token.length() > 2048) throw badMessage();
            // Delivery can be duplicated or out of order. Never grant from the event itself.
            billing.refreshPurchase(token);
            return;
        }
    }

    private static ResponseStatusException badMessage() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
}
