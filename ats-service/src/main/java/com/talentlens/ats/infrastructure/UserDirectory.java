package com.talentlens.ats.infrastructure;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Local copy of Keycloak users, so history and notes can show names without calling Keycloak. */
@Repository
public class UserDirectory {

    private static final List<String> ROLES_BY_PRIVILEGE =
            List.of(Roles.ADMIN, Roles.HIRING_MANAGER, Roles.RECRUITER, Roles.INTERVIEWER);

    private final JdbcClient jdbc;

    public UserDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts or refreshes the caller. Call before saving rows that reference them. */
    public void record(CurrentUser user) {
        String role = ROLES_BY_PRIVILEGE.stream().filter(user.roles()::contains).findFirst()
                .orElseThrow(() -> new IllegalStateException("User has no application role"));
        jdbc.sql("""
                        INSERT INTO app_user (id, email, display_name, role)
                        VALUES (:id, :email, :name, :role)
                        ON CONFLICT (id) DO UPDATE
                            SET email = excluded.email, display_name = excluded.display_name,
                                role = excluded.role, updated_at = now()
                        """)
                .param("id", user.id())
                .param("email", user.email())
                .param("name", user.displayName())
                .param("role", role)
                .update();
    }

    public Map<UUID, String> displayNames(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT id, display_name FROM app_user WHERE id IN (:ids)")
                .param("ids", Set.copyOf(ids))
                .query((rs, row) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("display_name")))
                .list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
