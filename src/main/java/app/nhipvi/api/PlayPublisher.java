package app.nhipvi.api;

import com.google.auth.oauth2.GoogleCredentials;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class PlayPublisher {
    static final String SUB = "nhipvi_premium", LIFE = "nhipvi_lifetime";
    static final Instant FOREVER = Instant.parse("9999-12-31T00:00:00Z");
    private static final String BASE = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.nhipvi.app/purchases/";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper;
    private GoogleCredentials credentials;
    PlayPublisher(ObjectMapper mapper) { this.mapper = mapper; }

    record Grant(Instant until, boolean acknowledged, String basePlan, String renewal) {
        Grant(Instant until, boolean acknowledged) { this(until, acknowledged, null, null); }
    }
    private synchronized String accessToken() throws Exception {
        if (credentials == null) {
            credentials = GoogleCredentials.getApplicationDefault()
                .createScoped("https://www.googleapis.com/auth/androidpublisher");
        }
        credentials.refreshIfExpired();
        return credentials.getAccessToken().getTokenValue();
    }

    private String call(String path, boolean post) {
        try {
            var request = HttpRequest.newBuilder(URI.create(BASE + path))
                .timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + accessToken());
            if (post) request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{}"));
            var response = client.send(request.build(),HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) return response.body();
            if (!post && Set.of(400,404,410).contains(response.statusCode())) return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Never surface provider URLs, access credentials or purchase tokens.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }

    Grant lookup(String product, String token, String owner) {
        var path = SUB.equals(product) ? "subscriptionsv2/tokens/" : "productsv2/tokens/";
        String body = call(path + UriUtils.encodePathSegment(token,StandardCharsets.UTF_8),false);
        if (body == null) return new Grant(Instant.EPOCH,false);
        try { return parse(mapper.readTree(body),product,owner); }
        catch (ResponseStatusException ex) { throw ex; }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.BAD_GATEWAY); }
    }

    static Grant parse(JsonNode data, String product, String owner) {
        boolean sub = SUB.equals(product);
        String binding = (sub ? data.path("externalAccountIdentifiers") : data)
            .path("obfuscatedExternalAccountId").asString("");
        if (!owner.equals(binding)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        boolean ack = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED".equals(data.path("acknowledgementState").asString(""));
        Instant until = Instant.EPOCH;
        String basePlan = null, renewal = null;
        String state = data.path("subscriptionState").asString("");
        if (sub && Set.of("SUBSCRIPTION_STATE_ACTIVE","SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
                "SUBSCRIPTION_STATE_CANCELED").contains(state)) {
            for (var item : data.path("lineItems")) {
                if (SUB.equals(item.path("productId").asString("")) &&
                    Set.of("monthly","yearly").contains(item.path("offerDetails").path("basePlanId").asString(""))) {
                    Instant expiry = Instant.parse(item.path("expiryTime").asString());
                    if (expiry.isAfter(until)) {
                        until = expiry;
                        basePlan = item.path("offerDetails").path("basePlanId").asString();
                        var auto = item.path("autoRenewingPlan").path("autoRenewEnabled");
                        renewal = switch (state) {
                            case "SUBSCRIPTION_STATE_CANCELED" -> "cancelled";
                            case "SUBSCRIPTION_STATE_IN_GRACE_PERIOD" -> "grace";
                            default -> auto.isBoolean() ? (auto.asBoolean() ? "renewing" : "cancelled") : null;
                        };
                    }
                }
            }
        } else if (LIFE.equals(product) && "PURCHASED".equals(data.path("purchaseStateContext").path("purchaseState").asString(""))) {
            for (var item : data.path("productLineItem")) {
                if (LIFE.equals(item.path("productId").asString(""))) until = FOREVER;
            }
        }
        return new Grant(until,ack,basePlan,renewal);
    }

    void acknowledge(String product, String token) {
        String kind = SUB.equals(product) ? "subscriptions/" : "products/";
        call(kind + product + "/tokens/" + UriUtils.encodePathSegment(token,StandardCharsets.UTF_8) + ":acknowledge",true);
    }
}
