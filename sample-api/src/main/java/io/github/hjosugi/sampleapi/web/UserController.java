package io.github.hjosugi.sampleapi.web;

import java.net.URI;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.hjosugi.sampleapi.Digests;
import io.github.hjosugi.sampleapi.SampleApiSettings;
import io.github.hjosugi.sampleapi.SampleApiSettings.Account;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * User endpoints. The API keeps no state and derives every value from the request, so calling it twice with the
 * same request returns the same response. The old/new comparison relies on that.
 */
@RestController
@RequestMapping("/api")
public class UserController {

    private final Map<String, Account> accounts;

    UserController(SampleApiSettings settings) {
        this.accounts = settings.accounts().stream().collect(Collectors.toMap(Account::username, Function.identity()));
    }

    public record LoginRequest(String username, String password) {
    }

    public record LoginResponse(String username, String displayName, String token) {
    }

    public record RegisterRequest(String username, String password, String email) {
    }

    public record PasswordChangeRequest(String password) {
    }

    public record UserView(String id, String username, String displayName, String email) {
    }

    @PostMapping("/login")
    LoginResponse login(@RequestBody LoginRequest request) {
        Account account = request.username() == null ? null : accounts.get(request.username());
        if (account == null || !account.password().equals(request.password())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Username or password is wrong");
        }
        return new LoginResponse(account.username(), account.displayName(), Digests.sha256Hex("token:" + account.username()));
    }

    @PostMapping("/users")
    ResponseEntity<UserView> register(@RequestBody RegisterRequest request) {
        if (request.username() == null || request.username().isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "invalid_username", "username is required");
        }
        if (request.password() == null || request.password().length() < 8) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "weak_password",
                    "password must be at least 8 characters");
        }
        if (accounts.containsKey(request.username())) {
            throw new ApiException(HttpStatus.CONFLICT, "username_taken", "username is already registered");
        }
        UserView created = new UserView(userId(request.username()), request.username(), request.username(),
                request.email());
        return ResponseEntity.created(URI.create("/api/users/" + request.username())).body(created);
    }

    @GetMapping("/users/{username}")
    UserView find(@PathVariable String username) {
        Account account = requireAccount(username);
        return new UserView(userId(account.username()), account.username(), account.displayName(), account.email());
    }

    @PutMapping("/users/{username}/password")
    ResponseEntity<Void> changePassword(@PathVariable String username, @RequestBody PasswordChangeRequest request) {
        requireAccount(username);
        if (request.password() == null || request.password().length() < 8) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "weak_password",
                    "password must be at least 8 characters");
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/users/{username}")
    ResponseEntity<Void> delete(@PathVariable String username) {
        requireAccount(username);
        return ResponseEntity.noContent().build();
    }

    private Account requireAccount(String username) {
        Account account = accounts.get(username);
        if (account == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "No such user");
        }
        return account;
    }

    private static String userId(String username) {
        return "u-" + Digests.sha256Hex("user:" + username).substring(0, 12);
    }

}
