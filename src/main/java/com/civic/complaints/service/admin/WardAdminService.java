package com.civic.complaints.service.admin;

import com.civic.complaints.config.CacheConfig;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.WardDtos.*;
import com.civic.complaints.entity.Ulb;
import com.civic.complaints.entity.Ward;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.UlbRepository;
import com.civic.complaints.repository.WardRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.WKTWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WardAdminService {

    private static final int PROTECTED_WARD_NUMBER = 99;
    private static final double SIMPLIFY_TOLERANCE_DEGREES = 0.0001;
    private static final Set<String> ALLOWED_SORTS = Set.of("wardNumber", "name", "areaSqKm", "createdAt", "updatedAt");

    private final WardRepository wardRepository;
    private final UlbRepository ulbRepository;
    private final WardGeoJsonMapper geoJsonMapper;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;
    private final ObjectMapper objectMapper;

    @Value("${app.ward.max-area-sq-km:500.0}")
    private double maxAreaSqKm;

    @Value("${app.ward.max-overlap-sq-meters:100.0}")
    private double maxOverlapSqMeters;

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_WARD_GEOMETRIES, key = "'ACTIVE'")
    public List<WardDto> listActiveWardsCached() {
        return wardRepository.findByIsActiveTrueAndIsProtectedFalseOrderByWardNumberAsc()
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_ACTIVE_WARDS, key = "'ACTIVE'")
    public List<WardSummaryDto> listActiveSummariesCached() {
        return wardRepository.findByIsActiveTrueOrderByWardNumberAsc()
                .stream()
                .map(w -> WardSummaryDto.builder()
                        .id(w.getId())
                        .wardNumber(w.getWardNumber())
                        .name(w.getName())
                        .ulbName(w.getUlb() != null ? w.getUlb().getName() : null)
                        .districtName(w.getUlb() != null ? w.getUlb().getDistrictName() : null)
                        .build())
                .toList();
    }

    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = CacheConfig.CACHE_WARD_GEOMETRIES,
            key = "'FC|' + (#ulbId != null ? #ulbId.toString() : '') + '|' + (#ulbCode != null ? #ulbCode : '') + '|' + (#district != null ? #district.toLowerCase() : '')"
    )
    public String getPublicWardBoundariesGeoJson(UUID ulbId, String ulbCode, String district) {
        String ulbIdText = ulbId != null ? ulbId.toString() : "";
        String ulbCodeText = ulbCode != null ? ulbCode.trim() : "";
        String districtText = district != null ? district.trim() : "";
        boolean isScoped = !ulbIdText.isEmpty() || !ulbCodeText.isEmpty() || !districtText.isEmpty();
        double tolerance = isScoped ? 0.00025 : 0.0008;
        String fc = wardRepository.findSimplifiedFeatureCollectionGeoJson(ulbIdText, ulbCodeText, districtText, tolerance);
        return (fc != null && !fc.isBlank()) ? fc : "{\"type\":\"FeatureCollection\",\"features\":[]}";
    }

    @Transactional(readOnly = true)
    public List<UlbSummaryDto> listUlbs(String district, String q) {
        String trimmedDistrict = district != null ? district.trim() : "";
        String trimmedQuery = q != null ? q.trim() : "";

        List<Ulb> ulbs;
        if (!trimmedDistrict.isEmpty() && !trimmedQuery.isEmpty()) {
            ulbs = ulbRepository.findByIsActiveTrueAndDistrictNameIgnoreCaseAndNameContainingIgnoreCaseOrderByNameAsc(
                    trimmedDistrict, trimmedQuery);
        } else if (!trimmedDistrict.isEmpty()) {
            ulbs = ulbRepository.findByIsActiveTrueAndDistrictNameIgnoreCaseOrderByNameAsc(trimmedDistrict);
        } else if (!trimmedQuery.isEmpty()) {
            ulbs = ulbRepository.findByIsActiveTrueAndNameContainingIgnoreCaseOrderByDistrictNameAscNameAsc(trimmedQuery);
        } else {
            ulbs = ulbRepository.findByIsActiveTrueOrderByDistrictNameAscNameAsc();
        }
        return ulbs.stream().map(this::toUlbSummaryDto).toList();
    }

    @Transactional(readOnly = true)
    public List<String> listDistricts() {
        return ulbRepository.findDistinctActiveDistrictNames();
    }

    @Transactional(readOnly = true)
    public Optional<Ward> findActiveWardByPoint(double longitude, double latitude) {
        return wardRepository.findActiveWardByPoint(longitude, latitude);
    }

    @Transactional(readOnly = true)
    public WardLookupDto lookupByCoordinates(double lat, double lng) {
        Optional<Ward> matched = wardRepository.findActiveWardByPoint(lng, lat);
        if (matched.isPresent()) {
            Ward w = matched.get();
            return WardLookupDto.builder()
                    .wardId(w.getId())
                    .wardNumber(w.getWardNumber())
                    .wardName(w.getName())
                    .areaSqKm(w.getAreaSqKm())
                    .isProtected(w.isProtected())
                    .fallback(false)
                    .matchedBy("CONTAINS")
                    .ulb(w.getUlb() != null ? toUlbSummaryDto(w.getUlb()) : null)
                    .build();
        }

        Ward fallbackWard = wardRepository.findFirstByIsProtectedTrue()
                .or(() -> wardRepository.findByWardNumber(PROTECTED_WARD_NUMBER))
                .orElseThrow(() -> new ResourceNotFoundException("System Ward 99 (Unassigned) is missing"));

        return WardLookupDto.builder()
                .wardId(fallbackWard.getId())
                .wardNumber(fallbackWard.getWardNumber())
                .wardName(fallbackWard.getName())
                .areaSqKm(fallbackWard.getAreaSqKm())
                .isProtected(fallbackWard.isProtected())
                .fallback(true)
                .matchedBy("FALLBACK_UNASSIGNED")
                .ulb(null)
                .build();
    }

    @Transactional(readOnly = true)
    public PageResponse<WardDto> list(Boolean active, String search, int page, int size, String sortBy, String direction) {
        return list(null, null, null, active, search, page, size, sortBy, direction);
    }

    @Transactional(readOnly = true)
    public PageResponse<WardDto> list(
            UUID ulbId,
            String district,
            String sourceStatus,
            Boolean active,
            String search,
            int page,
            int size,
            String sortBy,
            String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "wardNumber");
        Specification<Ward> spec = (root, query, cb) -> {
            if (query != null && query.getResultType() != Long.class && query.getResultType() != long.class) {
                root.fetch("ulb", JoinType.LEFT);
            }
            List<Predicate> predicates = new ArrayList<>();
            Join<Ward, Ulb> ulbJoin = null;
            if (ulbId != null) {
                ulbJoin = root.join("ulb", JoinType.INNER);
                predicates.add(cb.equal(ulbJoin.get("id"), ulbId));
            } else if (district != null && !district.isBlank()) {
                ulbJoin = root.join("ulb", JoinType.INNER);
                predicates.add(cb.equal(cb.lower(ulbJoin.get("districtName")), district.trim().toLowerCase(Locale.ROOT)));
            }
            if (sourceStatus != null && !sourceStatus.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("sourceStatus")), sourceStatus.trim().toUpperCase(Locale.ROOT)));
            }
            if (active != null) {
                predicates.add(cb.equal(root.get("isActive"), active));
            }
            if (search != null && !search.isBlank()) {
                String trimmed = search.trim();
                String pattern = "%" + trimmed.toLowerCase(Locale.ROOT) + "%";
                List<Predicate> orList = new ArrayList<>();
                orList.add(cb.like(cb.lower(root.get("name")), pattern));
                orList.add(cb.like(cb.lower(root.get("sourceName")), pattern));
                orList.add(cb.like(cb.lower(root.get("wardCode")), pattern));
                try {
                    int parsedNum = Integer.parseInt(trimmed);
                    orList.add(cb.equal(root.get("wardNumber"), parsedNum));
                } catch (NumberFormatException ignored) {
                    // Text search only
                }
                predicates.add(cb.or(orList.toArray(new Predicate[0])));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<Ward> pageResult = wardRepository.findAll(spec, pageable);
        Map<UUID, GeoJsonMultiPolygonDto> simplifiedMap = loadSimplifiedBoundaries(pageResult.getContent());
        Page<WardDto> mapped = pageResult.map(w -> toPreviewDto(w, simplifiedMap.get(w.getId())));
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public WardDto get(UUID id) {
        Ward ward = wardRepository.findByIdWithUlb(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        return toDto(ward);
    }

    @Transactional(readOnly = true)
    public WardBoundaryDto getBoundary(UUID id) {
        Ward w = wardRepository.findByIdWithUlb(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        return WardBoundaryDto.builder()
                .id(w.getId())
                .wardNumber(w.getWardNumber())
                .wardCode(w.getWardCode())
                .name(w.getName())
                .sourceName(w.getSourceName())
                .sourceStatus(w.getSourceStatus())
                .ulbId(w.getUlb() != null ? w.getUlb().getId() : null)
                .ulbCode(w.getUlb() != null ? w.getUlb().getUlbCode() : null)
                .ulbName(w.getUlb() != null ? w.getUlb().getName() : null)
                .districtName(w.getUlb() != null ? w.getUlb().getDistrictName() : null)
                .boundary(geoJsonMapper.toDto(w.getBoundary()))
                .areaSqKm(w.getAreaSqKm())
                .centroidLat(w.getCentroidLat())
                .centroidLng(w.getCentroidLng())
                .minLat(w.getMinLat())
                .minLng(w.getMinLng())
                .maxLat(w.getMaxLat())
                .maxLng(w.getMaxLng())
                .isActive(w.isActive())
                .isProtected(w.isProtected())
                .version(w.getVersion())
                .build();
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_WARD_GEOMETRIES, CacheConfig.CACHE_ACTIVE_WARDS}, allEntries = true)
    public WardDto create(CreateWardRequest req) {
        if (Objects.equals(req.getWardNumber(), PROTECTED_WARD_NUMBER)) {
            throw new ConflictException("Ward 99 (Unassigned) is reserved and protected");
        }
        String name = adminSupport.sanitize(req.getName());
        if (wardRepository.existsByUlbIsNullAndWardNumber(req.getWardNumber())) {
            throw new ConflictException("Ward number already exists: " + req.getWardNumber());
        }
        if (wardRepository.existsByUlbIsNullAndNameIgnoreCase(name)) {
            throw new ConflictException("Ward name already exists: " + name);
        }

        MultiPolygon multi = geoJsonMapper.toMultiPolygon(req.getBoundary());
        BigDecimal computedArea = validateGeometryAndOverlaps(multi, null);

        Ward ward = Ward.builder()
                .wardNumber(req.getWardNumber())
                .name(name)
                .boundary(multi)
                .areaSqKm(computedArea)
                .isActive(true)
                .isProtected(false)
                .build();
        syncEnvelopeAndCentroid(ward, multi);
        Ward saved = wardRepository.save(ward);

        auditService.record("CREATE", "WARD", saved.getId(), null, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_WARD_GEOMETRIES, CacheConfig.CACHE_ACTIVE_WARDS}, allEntries = true)
    public WardDto update(UUID id, UpdateWardRequest req) {
        Ward ward = wardRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        ensureNotProtected(ward);
        adminSupport.requireMatchingVersion(ward.getVersion(), req.getVersion(), "Ward");

        if (ward.getUlb() == null && Objects.equals(req.getWardNumber(), PROTECTED_WARD_NUMBER)) {
            throw new ConflictException("Ward number 99 is reserved and protected");
        }
        String name = adminSupport.sanitize(req.getName());
        if (ward.getUlb() == null) {
            if (wardRepository.existsByUlbIsNullAndWardNumberAndIdNot(req.getWardNumber(), id)) {
                throw new ConflictException("Ward number already exists: " + req.getWardNumber());
            }
            if (wardRepository.existsByUlbIsNullAndNameIgnoreCaseAndIdNot(name, id)) {
                throw new ConflictException("Ward name already exists: " + name);
            }
        } else {
            UUID ulbId = ward.getUlb().getId();
            if (wardRepository.existsByUlb_IdAndWardNumberAndIdNot(ulbId, req.getWardNumber(), id)) {
                throw new ConflictException("Ward number already exists in ULB: " + req.getWardNumber());
            }
            if (wardRepository.existsByUlb_IdAndNameIgnoreCaseAndIdNot(ulbId, name, id)) {
                throw new ConflictException("Ward name already exists in ULB: " + name);
            }
        }

        MultiPolygon multi = geoJsonMapper.toMultiPolygon(req.getBoundary());
        BigDecimal computedArea = validateGeometryAndOverlaps(multi, id);

        Map<String, Object> before = snapshot(ward);
        ward.setWardNumber(req.getWardNumber());
        ward.setName(name);
        ward.setBoundary(multi);
        ward.setAreaSqKm(computedArea);
        syncEnvelopeAndCentroid(ward, multi);

        Ward saved = wardRepository.saveAndFlush(ward);
        auditService.record("UPDATE", "WARD", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_WARD_GEOMETRIES, CacheConfig.CACHE_ACTIVE_WARDS}, allEntries = true)
    public WardDto deactivate(UUID id, Integer version) {
        Ward ward = wardRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        ensureNotProtected(ward);
        adminSupport.requireMatchingVersion(ward.getVersion(), version, "Ward");

        if (!ward.isActive()) {
            throw new ConflictException("Ward is already inactive");
        }

        long activeOfficers = wardRepository.countActiveOfficers(id);
        long openComplaints = wardRepository.countOpenComplaints(id);
        if (activeOfficers > 0 || openComplaints > 0) {
            throw new ConflictException(String.format(
                    "Cannot deactivate ward: %d active officer(s) and %d open complaint(s) remain",
                    activeOfficers, openComplaints
            ));
        }

        Map<String, Object> before = snapshot(ward);
        ward.setActive(false);
        Ward saved = wardRepository.saveAndFlush(ward);
        auditService.record("DEACTIVATE", "WARD", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_WARD_GEOMETRIES, CacheConfig.CACHE_ACTIVE_WARDS}, allEntries = true)
    public WardDto activate(UUID id, ActivateWardRequest req) {
        Ward ward = wardRepository.findByIdWithUlb(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        ensureNotProtected(ward);
        adminSupport.requireMatchingVersion(ward.getVersion(), req.getVersion(), "Ward");

        Map<String, Object> before = snapshot(ward);

        if (req.getWardNumber() != null && !Objects.equals(req.getWardNumber(), ward.getWardNumber())) {
            if (ward.getUlb() == null) {
                if (Objects.equals(req.getWardNumber(), PROTECTED_WARD_NUMBER)) {
                    throw new ConflictException("Ward number 99 is reserved and protected");
                }
                if (wardRepository.existsByUlbIsNullAndWardNumberAndIdNot(req.getWardNumber(), id)) {
                    throw new ConflictException("Ward number already exists: " + req.getWardNumber());
                }
            } else if (wardRepository.existsByUlb_IdAndWardNumberAndIdNot(ward.getUlb().getId(), req.getWardNumber(), id)) {
                throw new ConflictException("Ward number already exists in ULB: " + req.getWardNumber());
            }
            ward.setWardNumber(req.getWardNumber());
        }

        if (req.getName() != null && !req.getName().isBlank()) {
            String nextName = adminSupport.sanitize(req.getName());
            if (!nextName.equalsIgnoreCase(ward.getName())) {
                if (ward.getUlb() == null && wardRepository.existsByUlbIsNullAndNameIgnoreCaseAndIdNot(nextName, id)) {
                    throw new ConflictException("Ward name already exists: " + nextName);
                } else if (ward.getUlb() != null && wardRepository.existsByUlb_IdAndNameIgnoreCaseAndIdNot(ward.getUlb().getId(), nextName, id)) {
                    throw new ConflictException("Ward name already exists in ULB: " + nextName);
                }
            }
            ward.setName(nextName);
        }

        ward.setActive(true);
        Ward saved = wardRepository.saveAndFlush(ward);
        auditService.record("ACTIVATE", "WARD", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_WARD_GEOMETRIES, CacheConfig.CACHE_ACTIVE_WARDS}, allEntries = true)
    public void delete(UUID id) {
        Ward ward = wardRepository.findByIdWithUlb(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
        ensureNotProtected(ward);

        long totalOfficers = wardRepository.countAllOfficers(id);
        long totalComplaints = wardRepository.countAllComplaints(id);
        if (totalOfficers > 0 || totalComplaints > 0) {
            throw new ConflictException(String.format(
                    "Cannot delete ward: %d officer(s) and %d complaint(s) reference this ward. Deactivate it instead.",
                    totalOfficers, totalComplaints
            ));
        }

        Map<String, Object> before = snapshot(ward);
        wardRepository.delete(ward);
        auditService.record("DELETE", "WARD", id, before, null);
    }

    private void ensureNotProtected(Ward ward) {
        if (ward.isProtected() || (ward.getUlb() == null && Objects.equals(ward.getWardNumber(), PROTECTED_WARD_NUMBER))) {
            throw new ConflictException("Ward 99 (Unassigned) is protected and cannot be edited or deactivated");
        }
    }

    private void syncEnvelopeAndCentroid(Ward ward, MultiPolygon multi) {
        if (multi == null || multi.isEmpty()) {
            return;
        }
        Envelope env = multi.getEnvelopeInternal();
        ward.setMinLat(env.getMinY());
        ward.setMinLng(env.getMinX());
        ward.setMaxLat(env.getMaxY());
        ward.setMaxLng(env.getMaxX());
        Point centroid = multi.getCentroid();
        if (!centroid.isEmpty()) {
            ward.setCentroidLat(centroid.getY());
            ward.setCentroidLng(centroid.getX());
        }
    }

    private BigDecimal validateGeometryAndOverlaps(MultiPolygon multi, UUID excludeWardId) {
        String wkt = new WKTWriter().write(multi);
        List<Object[]> rows = wardRepository.validateGeometryWkt(wkt);
        if (rows.isEmpty()) {
            throw new BusinessException("Unable to validate ward geometry");
        }
        Object[] row = rows.get(0);
        boolean isValid = Boolean.TRUE.equals(row[0]);
        String reason = row[1] != null ? row[1].toString() : "Invalid geometry";
        boolean isEmpty = Boolean.TRUE.equals(row[2]);
        double areaSqKm = row[3] instanceof Number num ? num.doubleValue() : 0.0;

        if (!isValid) {
            throw new BusinessException("Invalid ward geometry: " + reason);
        }
        if (isEmpty || areaSqKm <= 0.0) {
            throw new BusinessException("Ward boundary cannot be empty or have zero area");
        }
        if (areaSqKm > maxAreaSqKm) {
            throw new BusinessException(String.format(
                    "Ward polygon area (%.2f sq km) exceeds maximum allowed limit (%.2f sq km)",
                    areaSqKm, maxAreaSqKm
            ));
        }

        List<String> overlapping = wardRepository.findOverlappingActiveWardNames(wkt, excludeWardId, maxOverlapSqMeters);
        if (!overlapping.isEmpty()) {
            throw new ConflictException(
                    "Ward boundary overlaps existing active ward(s): " + String.join(", ", overlapping),
                    Map.of("conflictingWards", String.join(", ", overlapping))
            );
        }

        return BigDecimal.valueOf(areaSqKm).setScale(2, RoundingMode.HALF_UP);
    }

    private Map<UUID, GeoJsonMultiPolygonDto> loadSimplifiedBoundaries(List<Ward> wards) {
        List<UUID> ids = wards.stream()
                .filter(w -> w.getBoundary() != null)
                .map(Ward::getId)
                .toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Object[]> rows = wardRepository.findSimplifiedGeoJsonByIds(ids, SIMPLIFY_TOLERANCE_DEGREES);
        Map<UUID, GeoJsonMultiPolygonDto> result = new HashMap<>(rows.size());
        for (Object[] row : rows) {
            if (row[0] == null || row[1] == null) continue;
            try {
                UUID wardId = UUID.fromString(row[0].toString());
                GeoJsonMultiPolygonDto dto = objectMapper.readValue(row[1].toString(), GeoJsonMultiPolygonDto.class);
                dto.setSrid(4326);
                result.put(wardId, dto);
            } catch (Exception ignored) {
                // Fallback to unsimplified geometry in toPreviewDto if JSON parsing fails
            }
        }
        return result;
    }

    private UlbSummaryDto toUlbSummaryDto(Ulb u) {
        return UlbSummaryDto.builder()
                .id(u.getId())
                .ulbCode(u.getUlbCode())
                .name(u.getName())
                .districtName(u.getDistrictName())
                .districtCode(u.getDistrictCode())
                .stateCode(u.getStateCode())
                .build();
    }

    private WardDto toPreviewDto(Ward w, GeoJsonMultiPolygonDto simplifiedBoundary) {
        GeoJsonMultiPolygonDto boundary = simplifiedBoundary != null
                ? simplifiedBoundary
                : geoJsonMapper.toDto(w.getBoundary());
        return buildWardDto(w, boundary, simplifiedBoundary != null);
    }

    private WardDto toDto(Ward w) {
        return buildWardDto(w, geoJsonMapper.toDto(w.getBoundary()), false);
    }

    private WardDto buildWardDto(Ward w, GeoJsonMultiPolygonDto boundary, boolean simplified) {
        Ulb u = w.getUlb();
        return WardDto.builder()
                .id(w.getId())
                .wardNumber(w.getWardNumber())
                .wardCode(w.getWardCode())
                .name(w.getName())
                .sourceName(w.getSourceName())
                .sourceStatus(w.getSourceStatus())
                .ulbId(u != null ? u.getId() : null)
                .ulbCode(u != null ? u.getUlbCode() : null)
                .ulbName(u != null ? u.getName() : null)
                .districtName(u != null ? u.getDistrictName() : null)
                .centroidLat(w.getCentroidLat())
                .centroidLng(w.getCentroidLng())
                .minLat(w.getMinLat())
                .minLng(w.getMinLng())
                .maxLat(w.getMaxLat())
                .maxLng(w.getMaxLng())
                .boundary(boundary)
                .simplified(simplified)
                .areaSqKm(w.getAreaSqKm())
                .isActive(w.isActive())
                .isProtected(w.isProtected())
                .version(w.getVersion())
                .createdAt(w.getCreatedAt())
                .updatedAt(w.getUpdatedAt())
                .build();
    }

    private Map<String, Object> snapshot(Ward w) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", w.getId().toString());
        map.put("wardNumber", w.getWardNumber());
        map.put("name", w.getName());
        if (w.getUlb() != null) {
            map.put("ulbCode", w.getUlb().getUlbCode());
        }
        map.put("areaSqKm", w.getAreaSqKm());
        map.put("isActive", w.isActive());
        map.put("isProtected", w.isProtected());
        map.put("version", w.getVersion());
        return map;
    }
}
