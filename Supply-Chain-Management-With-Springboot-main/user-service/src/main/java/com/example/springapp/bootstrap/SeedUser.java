package com.example.springapp.bootstrap;

import com.example.springapp.models.Role;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.example.springapp.util.TextUtils.isBlank;

/**
 * One account to create at start-up, read from the JSON seed file named by {@code app.seed.users-file}
 * (env {@code SEED_USERS_FILE}). No account data lives in the code: without a seed file only the bootstrap
 * administrator is created. Example file: {@code infra/seed/demo-users.json}.
 *
 * <pre>
 * [ { "username": "manager", "fullName": "Demo Manager", "email": "manager@example.com",
 *     "role": "MANAGER", "password": "...", "supplierId": null } ]
 * </pre>
 */
public record SeedUser(String username, String fullName, String email, Role role, String password,
        String supplierId) {

    /** Loads the seed file; an empty location means "no seed users". A missing or invalid file stops start-up. */
    static List<SeedUser> load(ObjectMapper mapper, String location) {
        if (isBlank(location)) {
            return List.of();
        }
        Path path = Path.of(location.trim());
        if (!Files.isReadable(path)) {
            throw new IllegalStateException("Seed users file not found or not readable: " + path.toAbsolutePath()
                    + " (app.seed.users-file / SEED_USERS_FILE)");
        }
        try {
            List<SeedUser> users = mapper.readValue(path.toFile(), new TypeReference<List<SeedUser>>() {
            });
            for (SeedUser user : users) {
                user.validate(path);
            }
            return List.copyOf(users);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read seed users file " + path.toAbsolutePath() + ": "
                    + e.getMessage(), e);
        }
    }

    private void validate(Path source) {
        if (isBlank(username) || isBlank(email) || isBlank(password) || role == null) {
            throw new IllegalStateException("Invalid entry in seed users file " + source.toAbsolutePath()
                    + ": username, email, password and role are required (entry: " + username + ")");
        }
    }
}
