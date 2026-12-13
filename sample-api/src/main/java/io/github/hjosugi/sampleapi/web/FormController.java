package io.github.hjosugi.sampleapi.web;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login with an {@code application/x-www-form-urlencoded} body. The body is parsed from the raw bytes so that the
 * result does not depend on whether the servlet container already consumed the input stream.
 */
@RestController
@RequestMapping("/api")
public class FormController {

    private final UserController users;

    FormController(UserController users) {
        this.users = users;
    }

    @PostMapping(path = "/form-login", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    UserController.LoginResponse formLogin(HttpServletRequest request) throws IOException {
        Map<String, String> form = parse(new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        return users.login(new UserController.LoginRequest(form.get("username"), form.get("password")));
    }

    private static Map<String, String> parse(String body) {
        Map<String, String> form = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            form.putIfAbsent(URLDecoder.decode(name, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return form;
    }
}
