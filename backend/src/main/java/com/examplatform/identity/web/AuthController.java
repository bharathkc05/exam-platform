package com.examplatform.identity.web;

import com.examplatform.identity.application.AccountService;
import com.examplatform.identity.application.AuthService;
import com.examplatform.identity.application.GoogleOAuth;
import com.examplatform.identity.application.SignUpService;
import com.examplatform.identity.application.UserView;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication endpoints (ARCHITECTURE §6.2 identity). All are reachable without an access token but still
 * require the double-submit CSRF header; a SPA first calls {@code GET /api/auth/csrf} to receive the cookie.
 */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 1024) String password) {
        @Override
        public String toString() {
            return "LoginRequest[email=" + email + ", password=redacted]";
        }
    }

    record TokenPasswordRequest(@NotBlank @Size(max = 256) String token, @NotBlank @Size(max = 1024) String password) {
        @Override
        public String toString() {
            return "TokenPasswordRequest[redacted]";
        }
    }

    record ResetRequest(@NotBlank @Size(max = 254) String email) {
    }

    record SignUpRequest(@NotBlank @Size(max = 200) String fullName, @NotBlank @Email @Size(max = 254) String email,
                         @NotBlank @Size(max = 1024) String password) {
        @Override
        public String toString() {
            return "SignUpRequest[email=" + email + ", redacted]";
        }
    }

    /** Which sign-in methods the sign-in page offers. */
    record Providers(boolean password, boolean google) {
    }

    private final AuthService auth;
    private final AccountService accounts;
    private final SignUpService signUps;
    private final GoogleOAuth google;
    private final SessionCookies cookies;

    AuthController(AuthService auth, AccountService accounts, SignUpService signUps, GoogleOAuth google,
                   SessionCookies cookies) {
        this.auth = auth;
        this.accounts = accounts;
        this.signUps = signUps;
        this.google = google;
        this.cookies = cookies;
    }

    @GetMapping("/providers")
    @PreAuthorize("permitAll()")
    Providers providers() {
        return new Providers(true, google.enabled());
    }

    /** PRD AUTH-8: creates a candidate account and signs it in (same cookies as login). */
    @PostMapping("/signup")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.CREATED)
    UserView signUp(@Valid @RequestBody SignUpRequest request, HttpServletRequest http, HttpServletResponse response) {
        AuthService.LoginSucceeded ok = signUps.signUp(request.fullName(), request.email(), request.password(),
                RequestOrigin.of(http));
        cookies.write(response, ok.tokens());
        return ok.user();
    }

    /** Issues the XSRF-TOKEN cookie (the CSRF filter renders it on every response). */
    @GetMapping("/csrf")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void csrf() {
        // The response itself carries the cookie.
    }

    /** PRD AUTH-1/AUTH-2: sets access_token and refresh_token cookies; tokens never appear in the body. */
    @PostMapping("/login")
    @PreAuthorize("permitAll()")
    UserView login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        return switch (auth.login(request.email(), request.password(), RequestOrigin.of(http))) {
            case AuthService.LoginSucceeded ok -> {
                cookies.write(response, ok.tokens());
                yield ok.user();
            }
            case AuthService.LoginFailed failed -> throw new ApiException(HttpStatus.UNAUTHORIZED,
                    ErrorCodes.INVALID_CREDENTIALS, "Invalid email or password, or the account is temporarily locked");
        };
    }

    /** ARCHITECTURE §6.4.3: single-flight refresh after a TOKEN_EXPIRED response. */
    @PostMapping("/refresh")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void refresh(HttpServletRequest http, HttpServletResponse response) {
        switch (auth.refresh(SessionCookies.refreshToken(http), RequestOrigin.of(http))) {
            case AuthService.Refreshed ok -> cookies.write(response, ok.tokens());
            case AuthService.RefreshRejected rejected -> {
                cookies.clear(response);
                throw new ApiException(HttpStatus.UNAUTHORIZED, ErrorCodes.REFRESH_TOKEN_INVALID,
                        "Session expired; please log in again");
            }
        }
    }

    @PostMapping("/logout")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http, HttpServletResponse response) {
        auth.logout(SessionCookies.refreshToken(http), RequestOrigin.of(http));
        cookies.clear(response);
    }

    @PostMapping("/invite/accept")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acceptInvite(@Valid @RequestBody TokenPasswordRequest request, HttpServletRequest http) {
        accounts.acceptInvite(request.token(), request.password(), RequestOrigin.of(http));
    }

    @PostMapping("/password/reset")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resetPassword(@Valid @RequestBody TokenPasswordRequest request, HttpServletRequest http,
                       HttpServletResponse response) {
        accounts.resetPassword(request.token(), request.password(), RequestOrigin.of(http));
        cookies.clear(response);
    }

    /** Always 202: the response never reveals whether the address has an account. */
    @PostMapping("/password/reset-request")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void requestReset(@Valid @RequestBody ResetRequest request, HttpServletRequest http) {
        accounts.requestPasswordReset(request.email(), RequestOrigin.of(http));
    }
}
