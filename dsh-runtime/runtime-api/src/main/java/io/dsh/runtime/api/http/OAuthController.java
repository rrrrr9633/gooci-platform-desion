package io.dsh.runtime.api.http;

import io.dsh.runtime.api.auth.OAuthFailure;
import io.dsh.runtime.api.auth.TokenService;
import java.util.HashMap;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OAuthController {
    private static final Set<String> PARAMETERS = Set.of("grant_type", "client_id", "client_assertion_type", "client_assertion", "subject_token_type", "subject_token", "requested_token_type", "audience", "resource", "scope", "tenant_id", "app_id");
    private final TokenService tokens;
    public OAuthController(TokenService tokens) { this.tokens = tokens; }
    @PostMapping(value = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<TokenService.TokenResponse> token(@RequestParam MultiValueMap<String, String> input) {
        var form = new HashMap<String, String>();
        input.forEach((key, values) -> {
            if (!PARAMETERS.contains(key) || values.size() != 1) throw new OAuthFailure("invalid_request", 400);
            form.put(key, values.getFirst());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache").body(tokens.exchange(form));
    }
}
