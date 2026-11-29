package com.example.springapp.repositories;

import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import org.springframework.data.jpa.domain.Specification;

import java.util.Locale;

/** Filters for the paged user listing. They become part of the SQL query; a filter that returns null does nothing. */
public final class UserSpecifications {

    private static final char ESCAPE = '\\';

    private UserSpecifications() {
    }

    /** Only accounts that were not deleted: a deleted (retired) account is never listed. */
    public static Specification<Users> notRetired() {
        return (root, query, cb) -> cb.isNull(root.get("deletedAt"));
    }

    public static Specification<Users> hasRole(Role role) {
        return (root, query, cb) -> {
            if (role == null) {
                return null;
            }
            return cb.equal(root.get("role"), role);
        };
    }

    /** Username, full name or email contains the search text (upper/lower case does not matter). */
    public static Specification<Users> matches(String search) {
        return (root, query, cb) -> {
            if (search == null || search.isBlank()) {
                return null;
            }
            String pattern = "%" + escapeLike(search.trim().toLowerCase(Locale.ROOT)) + "%";
            return cb.or(
                    cb.like(cb.lower(root.get("id")), pattern, ESCAPE),
                    cb.like(cb.lower(root.get("fullName")), pattern, ESCAPE),
                    cb.like(cb.lower(root.get("email")), pattern, ESCAPE));
        };
    }

    /** Puts a backslash before "%", "_" and "\", so that LIKE searches for them as normal characters. */
    static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
