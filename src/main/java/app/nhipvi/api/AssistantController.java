package app.nhipvi.api;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
class AssistantController {
    static final String PATH = "/v1/me/assistant";
    record Turn(String question, String response) {}
    record Request(String language, String question, List<Turn> history, boolean consent) {}
    record Reply(String message) {}

    private final AccountController accounts;
    private final ObjectMapper json;
    private final String token;
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    private final Semaphore slots = new Semaphore(3);
    private final Set<UUID> pending = new HashSet<>();
    private final Map<UUID,Integer> counts = new HashMap<>();
    private LocalDate day;

    AssistantController(AccountController accounts, ObjectMapper json,
            @Value("${CLOUDFLARE_ACCOUNT_ID:}") String account,
            @Value("${CLOUDFLARE_API_TOKEN:}") String token) {
        this.accounts = accounts;
        this.json = json;
        this.token = token.trim();
        endpoint = account.trim().matches("[a-fA-F0-9]{32}") && !this.token.isBlank()
            ? URI.create("https://api.cloudflare.com/client/v4/accounts/" + account.trim() + "/ai/v1/chat/completions")
            : null;
    }

    private static void validate(String text) {
        if (text == null || text.isBlank() || text.length() > 300)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    static Map<String,Object> payload(Request input) {
        if (!input.consent() || !("vi".equals(input.language()) || "en".equals(input.language()))
                || input.history() == null || input.history().size() > 2)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        validate(input.question());
        var messages = new ArrayList<Map<String,String>>();
        messages.add(Map.of("role","system","content",
            "You are Nhịp Ví, a budgeting assistant. Reply in " +
            (input.language().equals("vi") ? "Vietnamese" : "English") +
            " in at most three short sentences. Use only facts in the chat. Ask when information is missing. " +
            "You cannot access the ledger or perform actions. Never claim to record payments or ask for credentials."));
        for (var t : input.history()) {
            if (t == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            validate(t.question());
            validate(t.response());
            messages.add(Map.of("role","user","content",t.question()));
            messages.add(Map.of("role","assistant","content",t.response()));
        }
        messages.add(Map.of("role","user","content",input.question()));
        return Map.of("model","@cf/qwen/qwen3.8-27b","messages",messages,
            "max_tokens",256,"stream",false,"store",false,
            "chat_template_kwargs",Map.of("enable_thinking",false));
    }

    // Single Render instance. Only successful free replies count. No transcript storage.
    private synchronized LocalDate reserve(UUID id, boolean free) {
        var today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        if (!today.equals(day)) {
            counts.clear();
            day = today;
        }
        if (pending.contains(id) || (free && counts.getOrDefault(id,0) >= 5) || !slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        pending.add(id);
        return day;
    }

    private synchronized void finish(UUID id, LocalDate reserved, boolean charge) {
        pending.remove(id);
        slots.release();
        if (charge && reserved.equals(day)) counts.merge(id,1,Integer::sum);
    }

    @PostMapping(path=PATH, consumes="application/json")
    ResponseEntity<Reply> chat(@AuthenticationPrincipal Jwt identity, @RequestBody Request input) {
        var body = payload(input);
        if (endpoint == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        var owner = accounts.current(identity);
        boolean free = !"premium".equals(owner.plan());
        var reserved = reserve(owner.accountId(), free);
        boolean success = false;
        try {
            var reply = ask(body);
            success = true;
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reply);
        } finally {
            finish(owner.accountId(), reserved, free && success);
        }
    }

    Reply ask(Map<String,Object> body) {
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(35))
                .header("Authorization","Bearer " + token).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var response = http.send(request,HttpResponse.BodyHandlers.ofString());
            return decode(json,response.statusCode(),response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (java.io.IOException | tools.jackson.core.JacksonException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
    }

    static Reply decode(ObjectMapper json, int status, String body) {
        if (status == 429) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        if (status != 200) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        var text = json.readTree(body).at("/choices/0/message/content").asString("")
            .replaceAll("(?s)<think>.*?(</think>|$)", "").strip();
        if (text.isBlank() || text.length() > 4000) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return new Reply(text);
    }
}
