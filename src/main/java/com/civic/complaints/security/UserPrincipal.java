package com.civic.complaints.security;

import com.civic.complaints.entity.Role;
import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Getter
public class UserPrincipal implements UserDetails {

    private final UUID id;
    private final Role role;
    private final String passwordHash;
    private final boolean active;
    private final boolean accountNonLocked;
    private final boolean mustChangePassword;
    private final Integer officerLevel;
    private final UUID departmentId;
    private final UUID wardId;
    private final long tokenVersion;

    public UserPrincipal(UUID id,
                         Role role,
                         String passwordHash,
                         boolean active,
                         boolean accountNonLocked,
                         boolean mustChangePassword,
                         Integer officerLevel,
                         UUID departmentId,
                         UUID wardId) {
        this(id, role, passwordHash, active, accountNonLocked, mustChangePassword, officerLevel, departmentId, wardId, 0L);
    }

    public UserPrincipal(UUID id,
                         Role role,
                         String passwordHash,
                         boolean active,
                         boolean accountNonLocked,
                         boolean mustChangePassword,
                         Integer officerLevel,
                         UUID departmentId,
                         UUID wardId,
                         long tokenVersion) {
        this.id = id;
        this.role = role;
        this.passwordHash = passwordHash;
        this.active = active;
        this.accountNonLocked = accountNonLocked;
        this.mustChangePassword = mustChangePassword;
        this.officerLevel = officerLevel;
        this.departmentId = departmentId;
        this.wardId = wardId;
        this.tokenVersion = tokenVersion;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return id.toString();
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return accountNonLocked;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return active;
    }

    @Override
    public String toString() {
        return "UserPrincipal[id=" + id + ", role=" + role + ", level=" + officerLevel + "]";
    }
}
