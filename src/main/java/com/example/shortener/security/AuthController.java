package com.example.shortener.security;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * DEMO / ASSESSMENT ONLY. This assessment has no external identity provider
 * and no user database, so the resource server acts as its own issuer:
 * anyone can mint a token for any subject/role, purely so the API is
 * exercisable end-to-end (curl, tests) without standing up a separate auth
 * service. This is explicitly NOT how authentication would work in
 * production - real deployments would validate tokens issued by an external
 * IdP (e.g. Auth0/Cognito/Keycloak) and this endpoint would not exist. See
 * README "Security Decisions".
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final JwtIssuer jwtIssuer;

    /**
     * DEMO ONLY: mints a signed token for any subject you provide, with USER or ADMIN role.
     * There is no password check and no user database - see the class-level docs on
     * AuthController for why this exists and why it is not production auth.
     */
    @PostMapping("/token")
    public TokenResponse issueToken(@Valid @RequestBody TokenRequest request) {
        List<String> roles = request.admin() ? List.of("ADMIN") : List.of("USER");
        return TokenResponse.bearer(jwtIssuer.issue(request.subject(), roles));
    }
}
