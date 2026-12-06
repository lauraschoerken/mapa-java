package com.mapapersonal.config;

import com.mapapersonal.model.AppUser;
import com.mapapersonal.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

@Component
public class AdminAccount implements ApplicationRunner {
    private final String email;
    private final String initialPassword;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    public AdminAccount(@Value("${admin.email:}") String email, @Value("${admin.initial-password:}") String password, UserRepository users, PasswordEncoder encoder) {
        this.email = email.trim().toLowerCase(Locale.ROOT); this.initialPassword = password; this.users = users; this.encoder = encoder;
    }
    public boolean isAdmin(String email) { return !this.email.isBlank() && this.email.equals(email); }
    @Override public void run(ApplicationArguments args) {
        if (email.isBlank() || users.findByEmail(email).isPresent()) return;
        if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") || initialPassword.length() < 10 || initialPassword.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalStateException("Para crear el administrador configura ADMIN_EMAIL y ADMIN_INITIAL_PASSWORD (10–72 bytes).");
        AppUser user = new AppUser(); user.email = email; user.displayName = "Admin"; user.passwordHash = encoder.encode(initialPassword);
        users.saveAndFlush(user);
    }
}
