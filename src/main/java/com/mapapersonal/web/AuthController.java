package com.mapapersonal.web;

import com.mapapersonal.model.AppUser;
import com.mapapersonal.repository.UserRepository;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import static com.mapapersonal.web.ApiModels.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final com.mapapersonal.config.AdminAccount admin;
    public AuthController(UserRepository users, PasswordEncoder encoder, com.mapapersonal.config.AdminAccount admin) {
        this.users = users;
        this.encoder = encoder;
        this.admin = admin;
    }

    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @PostMapping("/register") @ResponseStatus(HttpStatus.CREATED)
    public UserView register(@Valid @RequestBody Register input) {
        String email = input.email().trim().toLowerCase(Locale.ROOT);
        if (admin.isAdmin(email)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta cuenta se configura en el despliegue");
        if (input.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La contraseña no puede superar 72 bytes");
        }
        if (users.findByEmail(email).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ese email ya está registrado");
        }
        AppUser user = new AppUser();
        user.email = email;
        user.displayName = input.displayName().trim();
        user.passwordHash = encoder.encode(input.password());
        return view(users.saveAndFlush(user));
    }

    @GetMapping("/me")
    public UserView me(Authentication auth) {
        return view(users.findByEmail(auth.getName()).orElseThrow());
    }

    private UserView view(AppUser user) { return new UserView(user.id, user.email, user.displayName, admin.isAdmin(user.email)); }
}
