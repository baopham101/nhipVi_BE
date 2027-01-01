package app.nhipvi.api;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class DemoController {
    static final String PATH = "/v1/demo";
    private final byte[] expected;
    private final LinkedHashMap<String, Attempts> failures = new LinkedHashMap<>();
    private record Attempts(long since, int count) {}
    record Grant(String mode, int seconds) {}

    DemoController(@Value("${DEMO_CODE_SHA256:}") String digest) {
        expected = digest.matches("[0-9a-f]{64}") ? HexFormat.of().parseHex(digest) : null;
    }

    // No JWT, billing identity or account is issued for demo access.
    @PostMapping(PATH)
    synchronized Grant login(HttpServletRequest request) throws NoSuchAlgorithmException {
        if (expected == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String address = request.getRemoteAddr();
        long now = System.nanoTime();
        Attempts recent = failures.get(address);
        if (recent == null || now - recent.since >= TimeUnit.MINUTES.toNanos(1))
            recent = new Attempts(now, 0);
        if (recent.count >= 8) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        String header = request.getHeader("Authorization");
        if (header == null || !header.matches("Demo [0-9a-f]{32}") ||
            !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256")
                .digest(header.substring(5).getBytes(StandardCharsets.US_ASCII)))) {
            if (failures.size() >= 4096 && !failures.containsKey(address)) failures.pollFirstEntry();
            failures.put(address, new Attempts(recent.since, recent.count + 1));
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        failures.remove(address);
        return new Grant("demo", 14400);
    }
}
