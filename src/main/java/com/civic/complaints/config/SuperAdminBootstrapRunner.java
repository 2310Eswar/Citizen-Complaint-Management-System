package com.civic.complaints.config;

import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.service.PasswordPolicyService;
import com.civic.complaints.service.notification.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.Locale;

@Component
@RequiredArgsConstructor
@Slf4j
public class SuperAdminBootstrapRunner implements SmartInitializingSingleton {

    private final AppSuperAdminProperties superAdminProperties;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicyService passwordPolicyService;
    private final Environment environment;
    private final TransactionTemplate transactionTemplate;

    @Override
    public void afterSingletonsInstantiated() {
        transactionTemplate.executeWithoutResult(status -> bootstrapIfNeeded());
    }

    public void bootstrapIfNeeded() {
        if (userRepository.findFirstByRole(Role.ADMIN).isPresent()) {
            log.info("[SECURITY] Existing super admin account verified; ignoring bootstrap environment variables.");
            return;
        }

        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("prod");
        String emailRaw = superAdminProperties.getEmail();
        String passwordRaw = superAdminProperties.getInitialPassword();

        boolean emailMissing = emailRaw == null || emailRaw.isBlank() || emailRaw.contains("${");
        boolean passwordMissing = passwordRaw == null || passwordRaw.isBlank() || passwordRaw.contains("${");

        if (emailMissing || passwordMissing) {
            if (isProd) {
                throw new IllegalStateException(
                        "SUPER_ADMIN_EMAIL and SUPER_ADMIN_INITIAL_PASSWORD must be configured when no ADMIN account exists in prod profile"
                );
            }
            log.warn("[SECURITY] No ADMIN account found and bootstrap credentials are unset.");
            return;
        }

        String normalizedEmail = emailRaw.trim().toLowerCase(Locale.ROOT);
        passwordPolicyService.validate(passwordRaw);

        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new IllegalStateException(
                    "Cannot bootstrap super admin: configured email is already assigned to another account"
            );
        }

        User superAdmin = User.builder()
                .fullName("Super Administrator")
                .email(normalizedEmail)
                .mobile(null)
                .passwordHash(passwordEncoder.encode(passwordRaw))
                .role(Role.ADMIN)
                .mustChangePassword(true)
                .isActive(true)
                .build();

        userRepository.save(superAdmin);
        log.info("[SECURITY] Bootstrapped initial super admin account (email={}, mustChangePassword=true)",
                EmailService.maskEmail(normalizedEmail));
    }
}
