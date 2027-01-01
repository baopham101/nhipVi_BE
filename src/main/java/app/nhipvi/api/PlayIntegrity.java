package app.nhipvi.api;

import com.google.auth.oauth2.GoogleCredentials;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class PlayIntegrity {
    enum Mode { OFF, MONITOR, ENFORCE }
    private static final String APP = "com.nhipvi.app";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final ObjectMapper mapper;
    private final Mode mode;
    private final String project;
    private GoogleCredentials credentials;

    PlayIntegrity(ObjectMapper mapper, @Value("${PLAY_INTEGRITY_MODE:OFF}") Mode mode,
                  @Value("${PLAY_INTEGRITY_PROJECT:}") String project) {
        this.mapper = mapper;
        this.mode = mode;
        this.project = project;
        if (mode != Mode.OFF && !project.matches("[1-9][0-9]{4,17}"))
            throw new IllegalArgumentException("Missing Play Integrity project number");
    }

    String project() { return mode == Mode.OFF ? null : project; }

    private synchronized String accessToken() throws Exception {
        if (credentials == null) credentials = GoogleCredentials.getApplicationDefault()
            .createScoped("https://www.googleapis.com/auth/playintegrity");
        credentials.refreshIfExpired();
        return credentials.getAccessToken().getTokenValue();
    }

    JsonNode decode(String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("https://playintegrity.googleapis.com/v1/"+APP+":decodeIntegrityToken"))
            .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+accessToken())
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("integrity_token",token)))).build();
        var response = client.send(request,HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 400) return mapper.createObjectNode();
        if (response.statusCode() != 200) throw new IllegalStateException();
        return mapper.readTree(response.body()).path("tokenPayloadExternal");
    }

    static String hash(String owner, PlayBilling.Receipt receipt) {
        String input = "nhipvi-v1\n"+owner+"\n"+receipt.product()+"\n"+receipt.token();
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    static boolean valid(JsonNode payload, String hash, long now) {
        var request = payload.path("requestDetails");
        var app = payload.path("appIntegrity");
        long timestamp = request.path("timestampMillis").asLong(0);
        if (!APP.equals(request.path("requestPackageName").asString(""))
            || !hash.equals(request.path("requestHash").asString(""))
            || timestamp < now - 180000 || timestamp > now + 30000
            || !APP.equals(app.path("packageName").asString(""))
            || !"PLAY_RECOGNIZED".equals(app.path("appRecognitionVerdict").asString(""))
            || !"LICENSED".equals(payload.path("accountDetails").path("appLicensingVerdict").asString("")))
            return false;
        for (var label : payload.path("deviceIntegrity").path("deviceRecognitionVerdict"))
            if ("MEETS_DEVICE_INTEGRITY".equals(label.asString(""))) return true;
        return false;
    }

    void check(String owner, PlayBilling.Receipt receipt) {
        if (mode == Mode.OFF) return;
        String token = receipt.integrityToken();
        String result = "missing";
        if (token != null && !token.isBlank() && token.length() <= 32768) {
            try {
                result = valid(decode(token),hash(owner,receipt),System.currentTimeMillis()) ? "ok" : "rejected";
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                result = "unavailable";
            }
        }
        LoggerFactory.getLogger(getClass()).info("Play Integrity {} {}",mode,result);
        if (mode == Mode.ENFORCE && !"ok".equals(result))
            throw new ResponseStatusException("unavailable".equals(result) ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.PRECONDITION_FAILED);
    }
}
