package com.civic.complaints.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Configuration
@EnableAsync
@RequiredArgsConstructor
@Slf4j
public class AppMailConfig {

    private final Environment environment;
    private final AppMailProperties mailProperties;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    @PostConstruct
    public void configureAndLogMailTransport() {
        ListProfileFlags flags = resolveFlags();
        JavaMailSender rawSender = mailSenderProvider.getIfAvailable();

        String activeHost = environment.getProperty("spring.mail.host", "localhost");
        int activePort = environment.getProperty("spring.mail.port", Integer.class, 1025);
        boolean fellBackToMailHog = false;

        if (rawSender instanceof JavaMailSenderImpl impl) {
            String configuredPassword = impl.getPassword();
            boolean missingPassword = configuredPassword == null || configuredPassword.isBlank();

            if (flags.isDev() && !flags.isProd() && flags.isGmail() && missingPassword) {
                String fallbackHost = environment.getProperty("DEV_MAILHOG_HOST", "localhost");
                int fallbackPort = environment.getProperty("DEV_MAILHOG_PORT", Integer.class, 1025);
                impl.setHost(fallbackHost);
                impl.setPort(fallbackPort);
                impl.setUsername(null);
                impl.setPassword(null);
                Properties props = impl.getJavaMailProperties();
                props.put("mail.smtp.auth", "false");
                props.put("mail.smtp.starttls.enable", "false");
                props.put("mail.smtp.starttls.required", "false");
                activeHost = fallbackHost;
                activePort = fallbackPort;
                fellBackToMailHog = true;
                log.warn("[MAIL] MAIL_PASSWORD is missing in dev profile; falling back automatically to MailHog ({}:{}).",
                        fallbackHost, fallbackPort);
            } else {
                activeHost = impl.getHost();
                activePort = impl.getPort();
            }
        }

        if (flags.isProd() && mailProperties.getRedirectTo() != null && !mailProperties.getRedirectTo().isBlank()) {
            throw new IllegalStateException("app.mail.redirect-to must not be configured when prod profile is active");
        }

        boolean redirectActive = flags.isDev()
                && !flags.isProd()
                && mailProperties.isRedirectEnabled()
                && mailProperties.getRedirectTo() != null
                && !mailProperties.getRedirectTo().isBlank();
        String redirectDisplay = redirectActive ? "****" : "disabled";
        log.info("[MAIL] SMTP initialized: profiles={}, host={}, port={}, username=****, password=****, from=****, redirectTo={}, dailyCap={}, consoleOtpLogging={}",
                String.join(",", environment.getActiveProfiles()),
                activeHost,
                activePort,
                redirectDisplay,
                mailProperties.getDailyCap(),
                mailProperties.isConsoleOtpLogging());

        if (redirectActive) {
            log.info("[MAIL] redirect: ACTIVE to {}", com.civic.complaints.service.notification.EmailService.maskEmail(mailProperties.getRedirectTo()));
        } else {
            log.info("[MAIL] redirect: off");
        }

        if (flags.isGmail() && !fellBackToMailHog && rawSender instanceof JavaMailSenderImpl impl) {
            verifyGmailConnection(impl);
        }
    }

    void verifyGmailConnection(JavaMailSenderImpl impl) {
        try {
            impl.testConnection();
            log.info("[MAIL] Gmail SMTP check: OK");
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : "";
            Throwable cause = ex.getCause();
            String causeMsg = (cause != null && cause.getMessage() != null) ? cause.getMessage() : "";
            String combined = msg + " " + causeMsg;
            if (combined.contains("535")) {
                log.error("[MAIL] Gmail SMTP check: FAILED code=535 (check app password)");
            } else if (combined.contains("534")) {
                log.error("[MAIL] Gmail SMTP check: FAILED code=534 (enable 2-Step Verification and use an App Password)");
            } else {
                log.error("[MAIL] Gmail SMTP check: FAILED ({})", ex.getClass().getSimpleName());
            }
        }
    }

    @Bean(name = "otpMailExecutor")
    public Executor otpMailExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setThreadPriority(Thread.MAX_PRIORITY);
        executor.setThreadNamePrefix("mail-otp-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    @Bean(name = "notificationMailExecutor")
    public Executor notificationMailExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        executor.setThreadPriority(Thread.NORM_PRIORITY);
        executor.setThreadNamePrefix("mail-notify-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    private ListProfileFlags resolveFlags() {
        var profiles = Arrays.asList(environment.getActiveProfiles());
        return new ListProfileFlags(
                profiles.contains("dev"),
                profiles.contains("prod"),
                profiles.contains("gmail")
        );
    }

    private record ListProfileFlags(boolean isDev, boolean isProd, boolean isGmail) {}
}
