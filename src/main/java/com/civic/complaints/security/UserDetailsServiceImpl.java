package com.civic.complaints.security;

import com.civic.complaints.entity.Officer;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserDetailsServiceImpl implements UserDetailsService {

    private final UserRepository userRepository;
    private final OfficerRepository officerRepository;
    private final Clock clock;

    @Override
    public UserDetails loadUserByUsername(String identifier) throws UsernameNotFoundException {
        User user = userRepository.findByEmailOrMobile(identifier)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return toPrincipal(user);
    }

    public UserPrincipal loadByUserId(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return toPrincipal(user);
    }

    public UserPrincipal toPrincipal(User user) {
        Integer level = null;
        UUID deptId = null;
        UUID wardId = null;
        if (user.getRole() == Role.OFFICER) {
            Officer officer = officerRepository.findByUserId(user.getId()).orElse(null);
            if (officer != null) {
                level = officer.getLevel();
                deptId = officer.getDepartmentId();
                wardId = officer.getWardId();
            }
        }
        boolean nonLocked = user.getLockedUntil() == null || user.getLockedUntil().isBefore(clock.instant());
        return new UserPrincipal(
                user.getId(),
                user.getRole(),
                user.getPasswordHash(),
                user.isActive(),
                nonLocked,
                user.isMustChangePassword(),
                level,
                deptId,
                wardId,
                user.getTokenVersion()
        );
    }
}
