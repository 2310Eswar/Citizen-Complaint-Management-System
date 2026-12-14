package com.civic.complaints.service.admin;

import com.civic.complaints.config.AppGeoProperties;
import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.config.CacheConfig;
import com.civic.complaints.dto.admin.SystemAdminDtos.*;
import com.civic.complaints.entity.SystemSetting;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.SystemSettingRepository;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class SystemSettingAdminService {

    public static final String KEY_SLA_TIME_SCALE = "sla_time_scale";

    private final SystemSettingRepository systemSettingRepository;
    private final AccessPolicy accessPolicy;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;
    private final AppGeoProperties geoProperties;
    private final AppSecurityProperties securityProperties;

    @Value("${app.sla.min-time-scale:0.001}")
    private double minTimeScale;

    @Value("${app.sla.max-time-scale:10.0}")
    private double maxTimeScale;

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_SYSTEM_SETTINGS, key = "'SCALE'")
    public double getCurrentSlaTimeScale() {
        return systemSettingRepository.findById(KEY_SLA_TIME_SCALE)
                .map(s -> parseScale(s.getValue()))
                .orElse(1.0);
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_SYSTEM_SETTINGS, key = "'PUBLIC'")
    public PublicSettingsDto getPublicSettings() {
        double scale = systemSettingRepository.findById(KEY_SLA_TIME_SCALE)
                .map(s -> parseScale(s.getValue()))
                .orElse(1.0);
        var center = geoProperties.getDefaultCenter();
        var areas = geoProperties.getEffectiveServiceAreas().stream()
                .map(a -> ServiceAreaDto.builder()
                        .name(a.getName())
                        .minLat(a.getMinLat())
                        .maxLat(a.getMaxLat())
                        .minLng(a.getMinLng())
                        .maxLng(a.getMaxLng())
                        .centerLat(a.getCenterLat())
                        .centerLng(a.getCenterLng())
                        .build())
                .toList();
        String rawClientId = securityProperties.getGoogle() != null
                ? securityProperties.getGoogle().getClientId()
                : "";
        String googleClientId = (rawClientId != null && !rawClientId.isBlank() && !rawClientId.contains("${"))
                ? rawClientId.trim()
                : null;
        return PublicSettingsDto.builder()
                .demoTimingActive(isDemoScale(scale))
                .defaultMapCenter(GeoPointDto.builder().lat(center.getLat()).lng(center.getLng()).build())
                .serviceAreas(areas)
                .googleClientId(googleClientId)
                .googleSignInEnabled(googleClientId != null)
                .build();
    }

    @Transactional(readOnly = true)
    public SlaScaleSettingDto getSlaScaleSetting() {
        SystemSetting setting = systemSettingRepository.findById(KEY_SLA_TIME_SCALE)
                .orElseThrow(() -> new ResourceNotFoundException("System setting sla_time_scale not initialized"));
        return toDto(setting);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_SYSTEM_SETTINGS, allEntries = true)
    public SlaScaleSettingDto updateSlaScale(UpdateSlaScaleRequest req) {
        double scale = req.getSlaTimeScale();
        if (!Double.isFinite(scale) || scale < minTimeScale || scale > maxTimeScale) {
            throw new BusinessException("slaTimeScale must be between " + minTimeScale + " and " + maxTimeScale);
        }

        SystemSetting setting = systemSettingRepository.findById(KEY_SLA_TIME_SCALE)
                .orElseThrow(() -> new ResourceNotFoundException("System setting sla_time_scale not initialized"));
        adminSupport.requireMatchingVersion(setting.getVersion(), req.getVersion(), "SystemSetting");

        Map<String, Object> before = snapshot(setting);
        UserPrincipal actor = accessPolicy.currentUser();

        setting.setValue(String.valueOf(scale));
        setting.setUpdatedByUserId(actor != null ? actor.getId() : null);

        SystemSetting saved = systemSettingRepository.saveAndFlush(setting);
        auditService.record("UPDATE_SETTING", "SYSTEM_SETTING", null, before, snapshot(saved));
        return toDto(saved);
    }

    private SlaScaleSettingDto toDto(SystemSetting s) {
        double scale = parseScale(s.getValue());
        return SlaScaleSettingDto.builder()
                .key(s.getKey())
                .slaTimeScale(scale)
                .demoTimingActive(isDemoScale(scale))
                .description(s.getDescription())
                .updatedByUserId(s.getUpdatedByUserId())
                .version(s.getVersion())
                .updatedAt(s.getUpdatedAt())
                .build();
    }

    private double parseScale(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ex) {
            return 1.0;
        }
    }

    private boolean isDemoScale(double scale) {
        return Math.abs(scale - 1.0) > 1e-6;
    }

    private Map<String, Object> snapshot(SystemSetting s) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", s.getKey());
        map.put("value", s.getValue());
        map.put("updatedByUserId", s.getUpdatedByUserId() != null ? s.getUpdatedByUserId().toString() : null);
        map.put("version", s.getVersion());
        return map;
    }
}
